// Seagull License Server - Cloudflare Worker
// ES module 风格，export default { fetch }
// 所有时间用 Unix 秒 INTEGER

// ============================================================================
// 工具函数
// ============================================================================

// Base32 字母表（剔除 0/1/I/L/O/U）
const BASE32_ALPHABET = '23456789ABCDEFGHJKMNPQRSTVWXYZ';

// SHA-256 哈希（返回 hex）
async function sha256Hex(data) {
  const encoder = new TextEncoder();
  const buffer = await crypto.subtle.digest('SHA-256', encoder.encode(data));
  return Array.from(new Uint8Array(buffer))
    .map(b => b.toString(16).padStart(2, '0'))
    .join('');
}

// 生成随机码（12 位 Base32）
function generateCode() {
  let code = '';
  for (let i = 0; i < 12; i++) {
    code += BASE32_ALPHABET[Math.floor(Math.random() * BASE32_ALPHABET.length)];
  }
  return code;
}

// 授权档位 → 有效天数。永久用 null（不下发到期时间）。
// 与端侧 LicenseState.durationSec 一一对应，改一处必须同时改另一处（两端 selftest 都钉着数字）。
export const KINDS = ['trial', 'week', 'month', 'year', 'perm'];
export function daysFor(kind) {
  switch (kind) {
    case 'trial': return 3;
    case 'week': return 7;
    case 'month': return 30;
    case 'year': return 365;
    case 'perm': return null;
    default: return null;
  }
}

// 格式化码（XXXX-XXXX-XXXX）
function formatCode(code) {
  return `${code.slice(0, 4)}-${code.slice(4, 8)}-${code.slice(8, 12)}`;
}

// CORS 头（允许任意来源的 POST/GET + content-type）
const CORS_HEADERS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'POST, GET, OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type, Authorization',
  'Content-Type': 'application/json'
};

// 统一响应信封
// 成功：{ok: true, data: {...}}
// 失败：{ok: false, err: "ERROR_CODE", msg: "中文提示"}
// msg 面向车主，不泄露内部状态（如撤销原因不外泄）
function jsonResponse(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: CORS_HEADERS
  });
}

function okResp(data) {
  return jsonResponse({ ok: true, data });
}

function errResp(err, msg, status = 400) {
  return jsonResponse({ ok: false, err, msg }, status);
}

/**
 * 请求体解析：坏 JSON 当场说清楚，不许伪装成「参数没传」。
 *
 * 2026-10-27 的激活事故就是被 `request.json().catch(() => ({}))` 掩盖的：客户端拼出的
 * 请求体不是合法 JSON，服务端拿到空对象，回「缺少设备指纹或激活码」——排查的人据此以为
 * 参数没传，实际是格式坏了。返回 `{body}` 或 `{err}`，调用方必须先看 err。
 *
 * 空请求体仍算 `{}`：那是「没带参数」，由各自的参数校验回 MISSING_*，语义不混。
 */
export async function readBody(request) {
  let text;
  try {
    text = await request.text();
  } catch (e) {
    return { err: errResp('BAD_JSON', '读不到请求体') };
  }
  if (!text || !text.trim()) return { body: {} };
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch (e) {
    return { err: errResp('BAD_JSON', '请求体不是合法 JSON，请检查拼写（客户端 bug，不是参数缺失）') };
  }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
    return { err: errResp('BAD_JSON', '请求体必须是 JSON 对象') };
  }
  return { body: parsed };
}

// ============================================================================
// 限流与锁定
// ============================================================================

// 检查限流（60 次/分钟，按 IP+端点+分钟窗口）
async function checkRateLimit(db, ip, endpoint) {
  const now = Math.floor(Date.now() / 1000);
  const windowStart = now - (now % 60); // 当前分钟窗口起始
  const key = `${ip}:${endpoint}:${windowStart}`;

  const existing = await db.prepare('SELECT count FROM rl WHERE key = ?')
    .bind(key)
    .first();

  if (existing && existing.count >= 60) {
    return false; // 超限
  }

  if (existing) {
    await db.prepare('UPDATE rl SET count = count + 1 WHERE key = ?')
      .bind(key)
      .run();
  } else {
    await db.prepare('INSERT INTO rl (key, window_start, count) VALUES (?, ?, 1)')
      .bind(key, windowStart)
      .run();
  }

  return true;
}

// 检查 IP 是否被锁定（连错 5 次锁 15 分钟）
async function checkIpLocked(db, ip) {
  const now = Math.floor(Date.now() / 1000);
  const fifteenMinAgo = now - 900;

  const row = await db.prepare(
    'SELECT COUNT(*) as cnt FROM admin_fails WHERE ip = ? AND failed_at > ?'
  )
    .bind(ip, fifteenMinAgo)
    .first();

  return row.cnt >= 5;
}

// 记录管理端登录失败
async function recordAdminFail(db, ip) {
  const now = Math.floor(Date.now() / 1000);
  await db.prepare('INSERT INTO admin_fails (ip, failed_at) VALUES (?, ?)')
    .bind(ip, now)
    .run();
}

// 清理过期的限流记录（超过 1 小时的）
async function cleanupRateLimits(db) {
  const oneHourAgo = Math.floor(Date.now() / 1000) - 3600;
  await db.prepare('DELETE FROM rl WHERE window_start < ?')
    .bind(oneHourAgo)
    .run();
}

// ============================================================================
// 管理端鉴权
// ============================================================================

// 验证管理员身份（支持 Bearer token 或 body pw）
// 返回 {ok: true} 或 {ok: false, err, msg}
async function verifyAdmin(env, db, request, body) {
  const ip = request.headers.get('CF-Connecting-IP') || 'unknown';

  // 检查 IP 是否被锁定
  if (await checkIpLocked(db, ip)) {
    return { ok: false, err: 'IP_LOCKED', msg: '登录失败次数过多，请 15 分钟后再试' };
  }

  // 方式 1：Bearer token（给 tools/*.py 用）
  const authHeader = request.headers.get('Authorization');
  if (authHeader && authHeader.startsWith('Bearer ')) {
    const token = authHeader.slice(7);
    if (token === env.ADMIN_TOKEN) {
      return { ok: true };
    }
    // token 不对也算失败
    await recordAdminFail(db, ip);
    return { ok: false, err: 'INVALID_TOKEN', msg: '管理员令牌无效' };
  }

  // 方式 2：body pw（给管理 APK 用，比对 SHA-256）
  if (body && body.pw) {
    const config = await db.prepare('SELECT value FROM config WHERE key = ?')
      .bind('admin_pw_sha256')
      .first();

    if (config && config.value) {
      const pwHash = await sha256Hex(body.pw);
      if (pwHash === config.value) {
        return { ok: true };
      }
    }

    // 密码错误，记录失败
    await recordAdminFail(db, ip);
    return { ok: false, err: 'INVALID_PASSWORD', msg: '管理员密码错误' };
  }

  return { ok: false, err: 'UNAUTHORIZED', msg: '需要管理员身份验证' };
}

// ============================================================================
// 记录事件（每次公共调用一条，用于审计与排障）
// ============================================================================
async function logEvent(db, endpoint, ip, fp, code, result, details) {
  const now = Math.floor(Date.now() / 1000);
  await db.prepare(
    'INSERT INTO events (ts, endpoint, ip, fp, code, result, details) VALUES (?, ?, ?, ?, ?, ?, ?)'
  )
    .bind(now, endpoint, ip, fp || null, code || null, result, details ? JSON.stringify(details) : null)
    .run();
}

// ============================================================================
// 裁决逻辑（纯函数，供 selftest.mjs 复用）
// ============================================================================

// 裁决优先级：blacklist > revoked > expired > active
// 返回 {verdict, remaining}
export function adjudicate(device, codeRow, now, blacklisted) {
  // 黑名单最高优先
  if (blacklisted) {
    return { verdict: 'blacklisted', remaining: 0 };
  }

  // 码被撤销
  if (codeRow && codeRow.status === 'revoked') {
    return { verdict: 'revoked', remaining: 0 };
  }

  // 作者「停用」：可恢复，恢复后无需重新激活（撤销则不可恢复）
  if (device.status === 'paused') {
    return { verdict: 'paused', remaining: 0 };
  }

  // 永久码 expiresAt=0，永远不过期
  if (device.expires_at === 0) {
    return { verdict: 'active', remaining: -1 };
  }

  // 检查是否过期
  if (device.expires_at < now) {
    return { verdict: 'expired', remaining: 0 };
  }

  // 有效
  return { verdict: 'active', remaining: device.expires_at - now };
}

// 试用是否可用（一指纹一次，重装不给第二次）
export function isTrialAvailable(existingDevice) {
  return !existingDevice;
}

// 自助换绑上限（记在码上：这条码一共换过几台机器）
export const REBIND_MAX = 2;

export function isRebindAllowed(rebindsUsed) {
  return (rebindsUsed || 0) < REBIND_MAX;
}

/**
 * 激活决策（纯函数，不碰数据库，能被 selftest 直接钉住）。
 *
 * 三种动作：
 *   bind   首次绑定（码还没主人，或本来就绑在这台）——**不消耗换绑额度**
 *   rebind 码在别的机器上，自助搬过来——消耗 1 次，旧机器要被收回
 *   noop   同一台机器贴同一张码——幂等，**绝不重算到期时间**（否则天天重贴就能免费续期）
 *
 * @returns {{ok:true, action:string, expiresAt:number, rebindsUsed:number, dropFp:string|null}}
 *        | {{ok:false, err:string, msg:string}}
 */
export function planActivate(device, codeRow, fp, now) {
  if (!codeRow) {
    return { ok: false, err: 'INVALID_CODE', msg: '激活码无效' };
  }
  if (codeRow.status === 'revoked') {
    return { ok: false, err: 'CODE_REVOKED', msg: '该激活码不可用' };
  }

  // 永久码 expiresAt=0；年码从激活时刻起算
  const days = codeRow.days == null ? daysFor(codeRow.kind) : codeRow.days;
  const expiresAt = codeRow.kind === 'perm' ? 0 : now + (days || 365) * 86400;
  const used = codeRow.rebinds_used || 0;
  const bound = codeRow.bound_fp || null;

  // 1) 同一台设备重复贴同一张码：返回原样，不动到期时间、不消耗额度
  if (device && device.code && device.code === codeRow.code) {
    return { ok: true, action: 'noop', expiresAt: device.expires_at, rebindsUsed: used, dropFp: null };
  }

  // 2) 码本来就绑在这台机器（设备行丢了绑定，比如用户清了数据）：补绑定，不消耗额度
  if (bound === fp) {
    return { ok: true, action: 'bind', expiresAt, rebindsUsed: used, dropFp: null };
  }

  // 3) 码绑在别的机器：自助换绑，最多 REBIND_MAX 次
  if (bound && bound !== fp) {
    if (!isRebindAllowed(used)) {
      return { ok: false, err: 'REBIND_LIMIT', msg: '该激活码已换过 ' + REBIND_MAX + ' 次设备，请联系作者' };
    }
    return { ok: true, action: 'rebind', expiresAt, rebindsUsed: used + 1, dropFp: bound };
  }

  // 4) 首次绑定：额度一分不动
  return { ok: true, action: 'bind', expiresAt, rebindsUsed: used, dropFp: null };
}

// ============================================================================
// 公共端点
// ============================================================================

// POST /api/trial - 试用激活
async function handleTrial(db, body, ip) {
  const { fp, app, hw } = body;

  if (!fp) {
    return errResp('MISSING_FP', '缺少设备指纹');
  }

  const now = Math.floor(Date.now() / 1000);

  // 检查设备是否已存在（试用只给一次，重装不给第二次）
  const existing = await db.prepare('SELECT * FROM devices WHERE fp = ?')
    .bind(fp)
    .first();

  if (existing) {
    // 设备已存在，返回当前状态（不给第二次试用）
    const remaining = existing.expires_at === 0 ? -1 : Math.max(0, existing.expires_at - now);

    await logEvent(db, 'trial', ip, fp, null, existing.status, { kind: existing.kind, repeat: true });

    return okResp({
      verdict: existing.status,
      kind: existing.kind,
      expiresAt: existing.expires_at,
      serverTs: now,
      remaining
    });
  }

  // 新设备，给 3 天试用
  const expiresAt = now + 3 * 24 * 3600;

  await db.prepare(
    'INSERT INTO devices (fp, kind, code, status, activated_at, expires_at, last_seen, app, hw, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
  )
    .bind(fp, 'trial', null, 'active', now, expiresAt, now, app || null, hw || null, now)
    .run();

  await logEvent(db, 'trial', ip, fp, null, 'active', { kind: 'trial' });

  return okResp({
    verdict: 'active',
    kind: 'trial',
    expiresAt,
    serverTs: now,
    remaining: 3 * 24 * 3600
  });
}

// POST /api/activate - 激活码绑定
// 决策全在 planActivate()，这里只负责落库：先收旧机器，再写信码与设备。
async function handleActivate(db, body, ip) {
  const { fp, code, app, hw } = body;

  if (!fp || !code) {
    return errResp('MISSING_PARAMS', '缺少设备指纹或激活码');
  }

  const cleanCode = code.replace(/-/g, '');
  const now = Math.floor(Date.now() / 1000);

  const codeRow = await db.prepare('SELECT * FROM codes WHERE code = ?')
    .bind(cleanCode)
    .first();
  const device = codeRow
    ? await db.prepare('SELECT * FROM devices WHERE fp = ?').bind(fp).first()
    : null;

  const plan = planActivate(device, codeRow, fp, now);

  if (!plan.ok) {
    await logEvent(db, 'activate', ip, fp, cleanCode, plan.err.toLowerCase());
    return errResp(plan.err, plan.msg);
  }

  // 幂等：同一台机器重复贴同一张码。不算换绑、不重置到期
  if (plan.action === 'noop') {
    await logEvent(db, 'activate', ip, fp, cleanCode, 'noop');
    const alive = plan.expiresAt === 0 || plan.expiresAt > now;
    return okResp({
      verdict: alive ? 'active' : 'expired',
      kind: codeRow.kind,
      activatedAt: device.activated_at || now,
      expiresAt: plan.expiresAt,
      serverTs: now,
      rebindsUsed: plan.rebindsUsed
    });
  }

  // 换绑：旧机器立刻收回（与 unbind 同一口径，否则一条码能点亮两台机器）
  if (plan.dropFp) {
    await db.prepare(
      'UPDATE devices SET code = NULL, status = ?, expires_at = ? WHERE fp = ? AND code = ?'
    ).bind('expired', now - 1, plan.dropFp, cleanCode).run();
  }

  await db.prepare(
    'UPDATE codes SET bound_fp = ?, status = ?, rebinds_used = ? WHERE code = ?'
  ).bind(fp, 'active', plan.rebindsUsed, cleanCode).run();

  // 设备自己换过码（不是首次绑定）时，设备侧的换绑计数才 +1
  const deviceMoved = device && device.code && device.code !== cleanCode ? 1 : 0;

  if (device) {
    await db.prepare(
      'UPDATE devices SET kind = ?, code = ?, status = ?, activated_at = ?, expires_at = ?, last_seen = ?, app = ?, hw = ?, rebinds_used = COALESCE(rebinds_used, 0) + ? WHERE fp = ?'
    ).bind(codeRow.kind, cleanCode, 'active', now, plan.expiresAt, now,
      app || device.app, hw || device.hw, deviceMoved, fp).run();
  } else {
    await db.prepare(
      'INSERT INTO devices (fp, kind, code, status, activated_at, expires_at, last_seen, app, hw, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
    ).bind(fp, codeRow.kind, cleanCode, 'active', now, plan.expiresAt, now,
      app || null, hw || null, now).run();
  }

  await logEvent(db, 'activate', ip, fp, cleanCode, 'active', {
    kind: codeRow.kind,
    rebind: plan.action === 'rebind',
    rebindsUsed: plan.rebindsUsed
  });

  return okResp({
    verdict: 'active',
    kind: codeRow.kind,
    activatedAt: now,
    expiresAt: plan.expiresAt,
    serverTs: now,
    rebindsUsed: plan.rebindsUsed
  });
}

// POST /api/verify - 验证授权状态
// 裁决优先级：blacklist > revoked > expired > active
// 更新 last_seen 并返回 offlineDays/remaining
async function handleVerify(db, body, ip) {
  const { fp, code, emgId } = body;

  if (!fp) {
    return errResp('MISSING_FP', '缺少设备指纹');
  }

  const now = Math.floor(Date.now() / 1000);

  // 第一步之一：应急码记账（批次 E2 补）。
  //   必须放在裁决分支**之前**：一条没绑定的应急码恰恰是在「服务器这边查无授权
  //   （none/expired/blacklisted）」时被用上的，放在 active 分支里等于永远记不到账。
  //   status 原样回给端侧，端侧看到 revoked 就清掉本地应急窗口 —— 没有这一步，
  //   应急码就成了撤不掉的永久后门。
  let emgStatus = null;
  if (emgId) {
    const emgRow = await db.prepare('SELECT * FROM emg WHERE emg_id = ?')
      .bind(emgId)
      .first();
    if (!emgRow) {
      emgStatus = 'unknown';        // 端侧贴了张没登记过的码，只记账不拦截（拦截靠验签）
    } else {
      emgStatus = emgRow.status;
      if (emgStatus === 'issued') {
        await db.prepare('UPDATE emg SET status = ?, used_at = ?, used_by = ? WHERE emg_id = ?')
          .bind('used', now, fp, emgId)
          .run();
        emgStatus = 'used';
      } else if (emgStatus === 'used' && emgRow.used_by && emgRow.used_by !== fp) {
        // 同一条应急码出现在第二台机器上：不改变裁决（端侧已验签），但要留痕可查
        emgStatus = 'shared';
        await logEvent(db, 'emg_shared', ip, fp, emgId, `first=${emgRow.used_by}`);
      }
    }
  }

  // 第二步：检查黑名单（最高优先级）
  const blacklist = await db.prepare('SELECT value FROM config WHERE key = ?')
    .bind(`blacklist:${fp}`)
    .first();

  const isBlacklisted = blacklist && blacklist.value === '1';

  if (isBlacklisted) {
    await logEvent(db, 'verify', ip, fp, code || null, 'blacklisted');
    return okResp({
      verdict: 'blacklisted',
      kind: null,
      expiresAt: 0,
      serverTs: now,
      remaining: 0,
      offlineDays: 0,
      blacklist: 1,
      emgStatus
    });
  }

  // 第三步：查询设备
  const device = await db.prepare('SELECT * FROM devices WHERE fp = ?')
    .bind(fp)
    .first();

  if (!device) {
    await logEvent(db, 'verify', ip, fp, code || null, 'none');
    return okResp({
      verdict: 'none',
      kind: null,
      expiresAt: 0,
      serverTs: now,
      remaining: 0,
      offlineDays: 0,
      blacklist: 0,
      emgStatus
    });
  }

  // 第四步：查询码状态（检查 revoked）
  let codeRow = null;
  if (device.code) {
    codeRow = await db.prepare('SELECT * FROM codes WHERE code = ?')
      .bind(device.code)
      .first();
  }

  // 第五步：裁决
  const verdict = adjudicate(device, codeRow, now, false);

  // 更新 last_seen（每次 verify 都更新，用于计算 offlineDays）
  const offlineDays = device.last_seen ? Math.floor((now - device.last_seen) / 86400) : 0;

  if (verdict.verdict === 'revoked') {
    // 码被撤销，同步更新设备状态
    await db.prepare('UPDATE devices SET status = ?, last_seen = ? WHERE fp = ?')
      .bind('revoked', now, fp)
      .run();

    await logEvent(db, 'verify', ip, fp, device.code, 'revoked');

    return okResp({
      verdict: 'revoked',
      kind: device.kind,
      expiresAt: device.expires_at,
      serverTs: now,
      remaining: 0,
      offlineDays,
      blacklist: 0,
      emgStatus
    });
  }

  if (verdict.verdict === 'paused') {
    await db.prepare('UPDATE devices SET status = ?, last_seen = ? WHERE fp = ?')
      .bind('paused', now, fp)
      .run();

    await logEvent(db, 'verify', ip, fp, device.code, 'paused');

    return okResp({
      verdict: 'paused',
      kind: device.kind,
      expiresAt: device.expires_at,
      serverTs: now,
      remaining: 0,
      offlineDays,
      blacklist: 0,
      emgStatus
    });
  }

  if (verdict.verdict === 'expired') {
    await db.prepare('UPDATE devices SET status = ?, last_seen = ? WHERE fp = ?')
      .bind('expired', now, fp)
      .run();

    await logEvent(db, 'verify', ip, fp, device.code, 'expired');

    return okResp({
      verdict: 'expired',
      kind: device.kind,
      expiresAt: device.expires_at,
      serverTs: now,
      remaining: 0,
      offlineDays,
      blacklist: 0,
      emgStatus
    });
  }

  // active（含永久码 remaining=-1）
  await db.prepare('UPDATE devices SET status = ?, last_seen = ? WHERE fp = ?')
    .bind('active', now, fp)
    .run();

  await logEvent(db, 'verify', ip, fp, device.code, 'active');

  return okResp({
    verdict: 'active',
    kind: device.kind,
    expiresAt: device.expires_at,
    serverTs: now,
    remaining: verdict.remaining,
    offlineDays,
    blacklist: 0,
    emgStatus
  });
}

// GET /health - 健康检查（供外部监视器打点）
async function handleHealth(db) {
  const now = Math.floor(Date.now() / 1000);

  const devices = await db.prepare('SELECT COUNT(*) as cnt FROM devices').first();
  const codes = await db.prepare('SELECT COUNT(*) as cnt FROM codes').first();

  return okResp({
    ts: now,
    devices: devices.cnt,
    codes: codes.cnt
  });
}

// ============================================================================
// 管理端端点
// ============================================================================

// POST /api/admin/setup - 首次设置管理员密码（无需鉴权）
async function handleAdminSetup(db, body) {
  const { pw } = body;

  if (!pw) {
    return errResp('MISSING_PW', '缺少密码');
  }

  // 检查是否已设置过
  const existing = await db.prepare('SELECT value FROM config WHERE key = ?')
    .bind('admin_pw_sha256')
    .first();

  if (existing) {
    return errResp('ALREADY_SETUP', '管理员密码已设置，不可重复设置');
  }

  // 存储 SHA-256 哈希
  const pwHash = await sha256Hex(pw);
  await db.prepare('INSERT INTO config (key, value) VALUES (?, ?)')
    .bind('admin_pw_sha256', pwHash)
    .run();

  return okResp({});
}

// POST /api/admin/stats - 统计信息
async function handleAdminStats(db) {
  const now = Math.floor(Date.now() / 1000);

  const devices = await db.prepare('SELECT COUNT(*) as cnt FROM devices').first();
  const active = await db.prepare('SELECT COUNT(*) as cnt FROM devices WHERE status = ?').bind('active').first();
  const expired = await db.prepare('SELECT COUNT(*) as cnt FROM devices WHERE status = ?').bind('expired').first();
  const revoked = await db.prepare('SELECT COUNT(*) as cnt FROM devices WHERE status = ?').bind('revoked').first();
  const trials = await db.prepare('SELECT COUNT(*) as cnt FROM devices WHERE kind = ?').bind('trial').first();

  // 按天统计（最近 7 天）
  const byDay = [];
  for (let i = 6; i >= 0; i--) {
    const dayStart = now - i * 86400 - (now % 86400); // 当天 00:00 UTC
    const dayEnd = dayStart + 86400;

    const count = await db.prepare(
      'SELECT COUNT(*) as cnt FROM events WHERE ts >= ? AND ts < ?'
    ).bind(dayStart, dayEnd).first();

    byDay.push({
      date: new Date(dayStart * 1000).toISOString().split('T')[0],
      count: count.cnt
    });
  }

  return okResp({
    devices: devices.cnt,
    active: active.cnt,
    expired: expired.cnt,
    revoked: revoked.cnt,
    trials: trials.cnt,
    byDay
  });
}

// POST /api/admin/list.devices - 设备列表
async function handleAdminListDevices(db, body) {
  const { q, status, sort, limit, offset } = body;
  const now = Math.floor(Date.now() / 1000);

  let sql = 'SELECT * FROM devices';
  const params = [];
  const conditions = [];

  if (q) {
    conditions.push('(fp LIKE ? OR code LIKE ? OR notes LIKE ?)');
    params.push(`%${q}%`, `%${q}%`, `%${q}%`);
  }

  if (status) {
    conditions.push('status = ?');
    params.push(status);
  }

  if (conditions.length > 0) {
    sql += ' WHERE ' + conditions.join(' AND ');
  }

  // 排序（只允许安全字段）
  const sortField = sort || 'last_seen';
  const validSorts = ['last_seen', 'created_at', 'fp', 'status'];
  if (validSorts.includes(sortField)) {
    sql += ` ORDER BY ${sortField} DESC`;
  } else {
    sql += ' ORDER BY last_seen DESC';
  }

  // 分页
  const lim = Math.min(limit || 50, 200);
  const off = offset || 0;
  sql += ' LIMIT ? OFFSET ?';
  params.push(lim, off);

  const results = await db.prepare(sql).bind(...params).all();

  const devices = results.results.map(d => ({
    fp: d.fp,
    kind: d.kind,
    code: d.code,
    status: d.status,
    activatedAt: d.activated_at,
    expiresAt: d.expires_at,
    lastSeen: d.last_seen,
    offlineDays: d.last_seen ? Math.floor((now - d.last_seen) / 86400) : null,
    app: d.app,
    hw: d.hw,
    notes: d.notes
  }));

  return okResp(devices);
}

// POST /api/admin/list.codes - 码列表
async function handleAdminListCodes(db, body) {
  const { q, status, kind, limit, offset } = body;

  let sql = 'SELECT * FROM codes';
  const params = [];
  const conditions = [];

  if (q) {
    conditions.push('(code LIKE ? OR note LIKE ? OR bound_fp LIKE ?)');
    params.push(`%${q}%`, `%${q}%`, `%${q}%`);
  }

  if (status) {
    conditions.push('status = ?');
    params.push(status);
  }

  if (kind) {
    conditions.push('kind = ?');
    params.push(kind);
  }

  if (conditions.length > 0) {
    sql += ' WHERE ' + conditions.join(' AND ');
  }

  sql += ' ORDER BY issued_at DESC';

  const lim = Math.min(limit || 50, 200);
  const off = offset || 0;
  sql += ' LIMIT ? OFFSET ?';
  params.push(lim, off);

  const results = await db.prepare(sql).bind(...params).all();

  const codes = results.results.map(c => ({
    code: formatCode(c.code),
    kind: c.kind,
    status: c.status,
    boundFp: c.bound_fp,
    issuedAt: c.issued_at,
    expiresAt: c.expires_at,
    // 管理端要显示「换绑 1 / 2 次」：这条不带上，APK 里就永远是 0
    rebindsUsed: c.rebinds_used || 0,
    note: c.note
  }));

  return okResp(codes);
}

// POST /api/admin/get.device - 设备详情（含最近 20 条事件）
async function handleAdminGetDevice(db, body) {
  const { fp } = body;

  if (!fp) {
    return errResp('MISSING_FP', '缺少设备指纹');
  }

  const device = await db.prepare('SELECT * FROM devices WHERE fp = ?')
    .bind(fp)
    .first();

  if (!device) {
    return errResp('NOT_FOUND', '设备不存在', 404);
  }

  const events = await db.prepare(
    'SELECT * FROM events WHERE fp = ? ORDER BY ts DESC LIMIT 20'
  ).bind(fp).all();

  const now = Math.floor(Date.now() / 1000);

  return okResp({
    fp: device.fp,
    kind: device.kind,
    code: device.code,
    status: device.status,
    activatedAt: device.activated_at,
    expiresAt: device.expires_at,
    lastSeen: device.last_seen,
    offlineDays: device.last_seen ? Math.floor((now - device.last_seen) / 86400) : null,
    rebindsUsed: device.rebinds_used,
    app: device.app,
    hw: device.hw,
    notes: device.notes,
    events: events.results
  });
}

// POST /api/admin/issue - 发放激活码
async function handleAdminIssue(db, body) {
  const { kind, days, note } = body;

  if (!kind || !['week', 'month', 'year', 'perm'].includes(kind)) {
    return errResp('INVALID_KIND', '码类型必须是 week / month / year / perm');
  }

  const code = generateCode();
  const now = Math.floor(Date.now() / 1000);
  const codeDays = kind === 'perm' ? null : (days || daysFor(kind));

  await db.prepare(
    'INSERT INTO codes (code, kind, status, issued_at, days, note) VALUES (?, ?, ?, ?, ?, ?)'
  ).bind(code, kind, 'issued', now, codeDays, note || null).run();

  return okResp({
    code: formatCode(code),
    kind,
    days: codeDays
  });
}

// POST /api/admin/revoke - 撤销码
async function handleAdminRevoke(db, body) {
  const { code } = body;

  if (!code) {
    return errResp('MISSING_CODE', '缺少激活码');
  }

  const cleanCode = code.replace(/-/g, '');

  const codeRow = await db.prepare('SELECT * FROM codes WHERE code = ?')
    .bind(cleanCode)
    .first();

  if (!codeRow) {
    return errResp('NOT_FOUND', '码不存在', 404);
  }

  await db.prepare('UPDATE codes SET status = ? WHERE code = ?')
    .bind('revoked', cleanCode)
    .run();

  // 同步更新绑定设备的状态
  if (codeRow.bound_fp) {
    await db.prepare('UPDATE devices SET status = ? WHERE fp = ?')
      .bind('revoked', codeRow.bound_fp)
      .run();
  }

  return okResp({
    code: formatCode(cleanCode),
    status: 'revoked'
  });
}

// POST /api/admin/unrevoke - 取消撤销
async function handleAdminUnrevoke(db, body) {
  const { code } = body;

  if (!code) {
    return errResp('MISSING_CODE', '缺少激活码');
  }

  const cleanCode = code.replace(/-/g, '');

  const codeRow = await db.prepare('SELECT * FROM codes WHERE code = ?')
    .bind(cleanCode)
    .first();

  if (!codeRow) {
    return errResp('NOT_FOUND', '码不存在', 404);
  }

  await db.prepare('UPDATE codes SET status = ? WHERE code = ?')
    .bind('active', cleanCode)
    .run();

  if (codeRow.bound_fp) {
    await db.prepare('UPDATE devices SET status = ? WHERE fp = ?')
      .bind('active', codeRow.bound_fp)
      .run();
  }

  return okResp({
    code: formatCode(cleanCode),
    status: 'active'
  });
}

// POST /api/admin/unbind - 解绑码（解绑后该码可再次 activate，仍计入 2 次换绑）
async function handleAdminUnbind(db, body) {
  const { code } = body;

  if (!code) {
    return errResp('MISSING_CODE', '缺少激活码');
  }

  const cleanCode = code.replace(/-/g, '');

  const codeRow = await db.prepare('SELECT * FROM codes WHERE code = ?')
    .bind(cleanCode)
    .first();

  if (!codeRow) {
    return errResp('NOT_FOUND', '码不存在', 404);
  }

  const prevFp = codeRow.bound_fp;
  const now = Math.floor(Date.now() / 1000);

  await db.prepare('UPDATE codes SET bound_fp = ? WHERE code = ?')
    .bind(null, cleanCode)
    .run();

  // 一码一机：解绑必须**同时**把这台设备的授权收回，否则「解绑 → 换台机器激活」
  // 会让两台机器同时有效，绑定就成了摆设。这里让它立刻过期（expires_at=now-1），
  // 端侧下一次在线验证就会降级；离线最多顶到自己那份宽限期。
  if (prevFp) {
    await db.prepare(
      'UPDATE devices SET code = NULL, status = ?, expires_at = ? WHERE fp = ? AND code = ?'
    ).bind('expired', now - 1, prevFp, cleanCode).run();
  }

  await logEvent(db, 'admin_unbind', 'admin', prevFp, cleanCode, 'unbound');

  return okResp({
    code: formatCode(cleanCode),
    prevFp
  });
}

// POST /api/admin/grant - 直接授权（作者在管理端点一下，不用把码抄到车上）
//
// 落库方式和 activate 保持一致：**也生成一张码**并绑到这台机器，
// 只是码不发给用户。这样「撤销 / 解绑 / 换绑 / 台账」全走同一套路径，
// 不会多出一类"没有码的授权"要单独照顾。
async function handleAdminGrant(db, body) {
  const { fp, kind, note } = body;

  if (!fp) {
    return errResp('MISSING_FP', '缺少设备指纹');
  }
  if (!['week', 'month', 'year', 'perm'].includes(kind)) {
    return errResp('INVALID_KIND', '授权档位必须是 week / month / year / perm');
  }

  const now = Math.floor(Date.now() / 1000);
  const days = kind === 'perm' ? null : daysFor(kind);
  const expiresAt = kind === 'perm' ? 0 : now + days * 86400;
  const code = generateCode();

  await db.prepare(
    'INSERT INTO codes (code, kind, status, bound_fp, issued_at, expires_at, days, note) VALUES (?, ?, ?, ?, ?, ?, ?, ?)'
  ).bind(code, kind, 'active', fp, now, expiresAt, days, note || '管理员直接授权').run();

  const device = await db.prepare('SELECT * FROM devices WHERE fp = ?').bind(fp).first();

  if (device) {
    // 直接授权覆盖旧授权：到期时间从这一刻重新起算（作者点到哪台就是哪台）
    await db.prepare(
      'UPDATE devices SET kind = ?, code = ?, status = ?, activated_at = ?, expires_at = ?, last_seen = COALESCE(last_seen, ?) WHERE fp = ?'
    ).bind(kind, code, 'active', now, expiresAt, now, fp).run();
  } else {
    await db.prepare(
      'INSERT INTO devices (fp, kind, code, status, activated_at, expires_at, last_seen, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)'
    ).bind(fp, kind, code, 'active', now, expiresAt, now, now).run();
  }

  await logEvent(db, 'admin_grant', 'admin', fp, code, 'active', { kind, days });

  return okResp({
    fp,
    code: formatCode(code),
    kind,
    days,
    expiresAt
  });
}

// POST /api/admin/pause - 停用（可恢复，码不动）
async function handleAdminPause(db, body) {
  const { fp } = body;

  if (!fp) {
    return errResp('MISSING_FP', '缺少设备指纹');
  }

  const device = await db.prepare('SELECT * FROM devices WHERE fp = ?').bind(fp).first();
  if (!device) {
    return errResp('NOT_FOUND', '设备不存在', 404);
  }

  await db.prepare('UPDATE devices SET status = ? WHERE fp = ?').bind('paused', fp).run();
  await logEvent(db, 'admin_pause', 'admin', fp, device.code, 'paused');

  return okResp({ fp, status: 'paused' });
}

// POST /api/admin/resume - 恢复正常（停用的反向操作）
async function handleAdminResume(db, body) {
  const { fp } = body;

  if (!fp) {
    return errResp('MISSING_FP', '缺少设备指纹');
  }

  const device = await db.prepare('SELECT * FROM devices WHERE fp = ?').bind(fp).first();
  if (!device) {
    return errResp('NOT_FOUND', '设备不存在', 404);
  }

  // 恢复后到底算 active 还是 expired，交给下一次 verify 按到期时间重新裁决；
  // 这里只把"停用"这个人为状态摘掉。
  await db.prepare('UPDATE devices SET status = ? WHERE fp = ?').bind('active', fp).run();
  await logEvent(db, 'admin_resume', 'admin', fp, device.code, 'active');

  return okResp({ fp, status: 'active' });
}

// POST /api/admin/blacklist - 加入黑名单
async function handleAdminBlacklist(db, body) {
  const { fp } = body;

  if (!fp) {
    return errResp('MISSING_FP', '缺少设备指纹');
  }

  await db.prepare('INSERT OR REPLACE INTO config (key, value) VALUES (?, ?)')
    .bind(`blacklist:${fp}`, '1')
    .run();

  return okResp({ fp, blacklisted: true });
}

// POST /api/admin/unblacklist - 移出黑名单
async function handleAdminUnblacklist(db, body) {
  const { fp } = body;

  if (!fp) {
    return errResp('MISSING_FP', '缺少设备指纹');
  }

  await db.prepare('DELETE FROM config WHERE key = ?')
    .bind(`blacklist:${fp}`)
    .run();

  return okResp({ fp, blacklisted: false });
}

// POST /api/admin/note - 设置备注
async function handleAdminNote(db, body) {
  const { fp, notes } = body;

  if (!fp) {
    return errResp('MISSING_FP', '缺少设备指纹');
  }

  await db.prepare('UPDATE devices SET notes = ? WHERE fp = ?')
    .bind(notes || null, fp)
    .run();

  return okResp({});
}

// POST /api/admin/emg.record - 登记应急码
async function handleAdminEmgRecord(db, body) {
  const { emgId, hash, kind, fp, exp } = body;

  if (!emgId || !hash || !kind) {
    return errResp('MISSING_PARAMS', '缺少必要参数（emgId, hash, kind）');
  }

  const validKinds = ['unbound72', 'boundTemp', 'boundPerm'];
  if (!validKinds.includes(kind)) {
    return errResp('INVALID_KIND', `kind 必须是 ${validKinds.join('/')}`);
  }

  const now = Math.floor(Date.now() / 1000);

  await db.prepare(
    'INSERT INTO emg (emg_id, payload_hash, kind, fp, exp, status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)'
  ).bind(emgId, hash, kind, fp || null, exp || 0, 'issued', now).run();

  return okResp({ emgId });
}

// POST /api/admin/emg.revoke - 撤销应急码
async function handleAdminEmgRevoke(db, body) {
  const { emgId } = body;

  if (!emgId) {
    return errResp('MISSING_EMG_ID', '缺少应急码 ID');
  }

  await db.prepare('UPDATE emg SET status = ? WHERE emg_id = ?')
    .bind('revoked', emgId)
    .run();

  return okResp({ emgId });
}

// POST /api/admin/export - 导出全量 CSV（供 tools/export.py 落盘审计）
async function handleAdminExport(db) {
  const now = Math.floor(Date.now() / 1000);

  // 导出设备
  const devices = await db.prepare('SELECT * FROM devices ORDER BY last_seen DESC').all();

  let csv = 'fp,kind,code,status,activated_at,expires_at,last_seen,offline_days,rebinds_used,app,hw,notes\n';
  for (const d of devices.results) {
    const offlineDays = d.last_seen ? Math.floor((now - d.last_seen) / 86400) : '';
    csv += `${d.fp},${d.kind || ''},${d.code || ''},${d.status},${d.activated_at || ''},${d.expires_at},${d.last_seen || ''},${offlineDays},${d.rebinds_used},"${(d.app || '').replace(/"/g, '""')}","${(d.hw || '').replace(/"/g, '""')}","${(d.notes || '').replace(/"/g, '""')}"\n`;
  }

  // 导出码
  const codes = await db.prepare('SELECT * FROM codes ORDER BY issued_at DESC').all();

  csv += '\n\ncode,kind,status,bound_fp,issued_at,expires_at,days,note,rebinds_used\n';
  for (const c of codes.results) {
    csv += `${c.code},${c.kind},${c.status},${c.bound_fp || ''},${c.issued_at},${c.expires_at},${c.days || ''},"${(c.note || '').replace(/"/g, '""')}",${c.rebinds_used}\n`;
  }

  return new Response(csv, {
    headers: {
      'Content-Type': 'text/csv; charset=utf-8',
      'Content-Disposition': 'attachment; filename="seagull-license-export.csv"'
    }
  });
}

// ============================================================================
// 主路由
// ============================================================================

export default {
  async fetch(request, env, ctx) {
    const db = env.SEAGULL_LIC;

    // CORS 预检（OPTIONS）——管理 APK 与调试页面都会用到
    if (request.method === 'OPTIONS') {
      return new Response(null, {
        status: 204,
        headers: {
          'Access-Control-Allow-Origin': '*',
          'Access-Control-Allow-Methods': 'POST, GET, OPTIONS',
          'Access-Control-Allow-Headers': 'Content-Type, Authorization',
          'Access-Control-Max-Age': '86400'
        }
      });
    }

    const url = new URL(request.url);
    const path = url.pathname;
    const ip = request.headers.get('CF-Connecting-IP') || 'unknown';

    try {
      // ------------------------------------------------------------------
      // GET /health - 健康检查（无需鉴权，供外部监视器打点）
      // ------------------------------------------------------------------
      if (path === '/health' && request.method === 'GET') {
        return await handleHealth(db);
      }

      // ------------------------------------------------------------------
      // 公共端点（需要限流 60 次/分钟）
      // ------------------------------------------------------------------
      if (path.startsWith('/api/') && !path.startsWith('/api/admin/')) {
        // 检查限流
        if (!(await checkRateLimit(db, ip, path))) {
          return errResp('RATE_LIMITED', '调用过于频繁，请稍后再试', 429);
        }

        if (request.method !== 'POST') {
          return errResp('METHOD_NOT_ALLOWED', '只支持 POST', 405);
        }

        const parsed = await readBody(request);
        if (parsed.err) return parsed.err;
        const body = parsed.body;

        if (path === '/api/trial') {
          return await handleTrial(db, body, ip);
        }
        if (path === '/api/activate') {
          return await handleActivate(db, body, ip);
        }
        if (path === '/api/verify') {
          return await handleVerify(db, body, ip);
        }

        return errResp('NOT_FOUND', '端点不存在', 404);
      }

      // ------------------------------------------------------------------
      // 管理端端点
      // ------------------------------------------------------------------
      if (path.startsWith('/api/admin/')) {
        if (request.method !== 'POST') {
          return errResp('METHOD_NOT_ALLOWED', '只支持 POST', 405);
        }

        const parsed = await readBody(request);
        if (parsed.err) return parsed.err;
        const body = parsed.body;
        const action = path.replace('/api/admin/', '');

        // /api/admin/setup 不需要鉴权（首次设置管理员密码）
        if (action === 'setup') {
          return await handleAdminSetup(db, body);
        }

        // /api/admin/setpw 只认 ADMIN_TOKEN：密码的唯一重置通道，
        // 否则 setup 是个单向门，设错了就再也改不了。
        if (action === 'setpw') {
          const h = request.headers.get('Authorization') || '';
          if (h !== 'Bearer ' + (env.ADMIN_TOKEN || '')) {
            return errResp('UNAUTHORIZED', 'setpw 需要 ADMIN_TOKEN', 401);
          }
          const pw = String(body.pw || '');
          if (pw.length < 8) return errResp('MISSING_PW', '密码至少 8 位');
          const hash = await sha256Hex(pw);
          await db.prepare(
            'INSERT INTO config (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value'
          ).bind('admin_pw_sha256', hash).run();
          return okResp({});
        }

        // 其他管理端点需要鉴权
        const auth = await verifyAdmin(env, db, request, body);
        if (!auth.ok) {
          return errResp(auth.err, auth.msg, 401);
        }

        const handlers = {
          'stats': () => handleAdminStats(db),
          'list.devices': () => handleAdminListDevices(db, body),
          'list.codes': () => handleAdminListCodes(db, body),
          'get.device': () => handleAdminGetDevice(db, body),
          'issue': () => handleAdminIssue(db, body),
          'revoke': () => handleAdminRevoke(db, body),
          'unrevoke': () => handleAdminUnrevoke(db, body),
          'unbind': () => handleAdminUnbind(db, body),
          'grant': () => handleAdminGrant(db, body),
          'pause': () => handleAdminPause(db, body),
          'resume': () => handleAdminResume(db, body),
          'blacklist': () => handleAdminBlacklist(db, body),
          'unblacklist': () => handleAdminUnblacklist(db, body),
          'note': () => handleAdminNote(db, body),
          'emg.record': () => handleAdminEmgRecord(db, body),
          'emg.revoke': () => handleAdminEmgRevoke(db, body),
          'export': () => handleAdminExport(db)
        };

        if (handlers[action]) {
          return await handlers[action]();
        }

        return errResp('NOT_FOUND', '端点不存在', 404);
      }

      // ------------------------------------------------------------------
      // 其他路径
      // ------------------------------------------------------------------
      return errResp('NOT_FOUND', '端点不存在', 404);

    } catch (err) {
      console.error('Worker error:', err);
      return errResp('INTERNAL_ERROR', '服务器内部错误', 500);
    } finally {
      // 清理过期限流记录（异步，不阻塞响应）
      ctx.waitUntil(cleanupRateLimits(db));
    }
  }
};

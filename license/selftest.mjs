// selftest.mjs —— 纯函数级自测
// 用法：node license/selftest.mjs
//
// **直接 import src/index.js 的导出函数**，不再复制一份。
// 之前这里是把函数抄一遍（"避免 import 路径问题"），结果两边迟早走偏：
// 改了实现忘了改自测，自测还是绿的 —— 那比没有自测更危险。

import { adjudicate, isTrialAvailable, isRebindAllowed,
         planActivate, daysFor, KINDS, REBIND_MAX, readBody } from './src/index.js';

// ============================================================================
// 断言工具
// ============================================================================

let passCount = 0;
let failCount = 0;

function assert(condition, message) {
  if (condition) {
    passCount++;
    console.log(`  ✓ ${message}`);
  } else {
    failCount++;
    console.error(`  ✗ ${message}`);
  }
}

function assertEq(actual, expected, message) {
  const pass = JSON.stringify(actual) === JSON.stringify(expected);
  if (pass) {
    passCount++;
    console.log(`  ✓ ${message}`);
  } else {
    failCount++;
    console.error(`  ✗ ${message}`);
    console.error(`    期望: ${JSON.stringify(expected)}`);
    console.error(`    实际: ${JSON.stringify(actual)}`);
  }
}

// ============================================================================
// 测试用例
// ============================================================================

console.log('\n=== 裁决逻辑测试 ===\n');

// 1. 黑名单优先
console.log('测试：黑名单优先于一切');
{
  const device = { expires_at: 0 }; // 永久码
  const codeRow = { status: 'active' };
  const now = Math.floor(Date.now() / 1000);
  const result = adjudicate(device, codeRow, now, true);
  assertEq(result.verdict, 'blacklisted', '黑名单时返回 blacklisted');
  assertEq(result.remaining, 0, '黑名单时 remaining=0');
}

// 2. 撤销优先于未过期
console.log('\n测试：撤销优先于未过期');
{
  const device = { expires_at: Math.floor(Date.now() / 1000) + 86400 }; // 明天过期
  const codeRow = { status: 'revoked' };
  const now = Math.floor(Date.now() / 1000);
  const result = adjudicate(device, codeRow, now, false);
  assertEq(result.verdict, 'revoked', '码被撤销时返回 revoked');
  assertEq(result.remaining, 0, '撤销时 remaining=0');
}

// 3. 永久码 expiresAt=0
console.log('\n测试：永久码 expiresAt=0');
{
  const device = { expires_at: 0 };
  const codeRow = { status: 'active' };
  const now = Math.floor(Date.now() / 1000);
  const result = adjudicate(device, codeRow, now, false);
  assertEq(result.verdict, 'active', '永久码返回 active');
  assertEq(result.remaining, -1, '永久码 remaining=-1');
}

// 4. 年码过期
console.log('\n测试：年码过期');
{
  const device = { expires_at: Math.floor(Date.now() / 1000) - 86400 }; // 昨天过期
  const codeRow = { status: 'active' };
  const now = Math.floor(Date.now() / 1000);
  const result = adjudicate(device, codeRow, now, false);
  assertEq(result.verdict, 'expired', '过期码返回 expired');
  assertEq(result.remaining, 0, '过期时 remaining=0');
}

// 5. 年码有效
console.log('\n测试：年码有效');
{
  const device = { expires_at: Math.floor(Date.now() / 1000) + 86400 * 30 }; // 30 天后过期
  const codeRow = { status: 'active' };
  const now = Math.floor(Date.now() / 1000);
  const result = adjudicate(device, codeRow, now, false);
  assertEq(result.verdict, 'active', '有效码返回 active');
  assert(result.remaining > 0, '有效时 remaining>0');
  assert(result.remaining <= 86400 * 30, 'remaining 不超过 30 天');
}

// ============================================================================
console.log('\n=== 试用逻辑测试 ===\n');

// 6. 试用重复申请
console.log('测试：试用重复申请被拒');
{
  const existingDevice = { fp: 'ABCD1234', kind: 'trial' };
  assert(!isTrialAvailable(existingDevice), '设备已存在时不可再试用');
}

// 7. 新设备可试用
console.log('\n测试：新设备可试用');
{
  assert(isTrialAvailable(null), '设备不存在时可试用');
  assert(isTrialAvailable(undefined), '设备 undefined 时可试用');
}

// ============================================================================
console.log('\n=== 换绑逻辑测试 ===\n');

// 8. 第 3 次换绑被拒
console.log('测试：第 3 次换绑被拒');
{
  assert(!isRebindAllowed(2), 'rebindsUsed=2 时不可换绑');
  assert(!isRebindAllowed(3), 'rebindsUsed=3 时不可换绑');
}

// 9. 前 2 次换绑允许
console.log('\n测试：前 2 次换绑允许');
{
  assert(isRebindAllowed(0), 'rebindsUsed=0 时可换绑');
  assert(isRebindAllowed(1), 'rebindsUsed=1 时可换绑');
}

// ============================================================================
console.log('\n=== 应急码逻辑测试 ===\n');

// 10. emgId 上报只生效一次
console.log('测试：emgId 上报只生效一次（模拟）');
{
  // 模拟 emg 状态机
  let emgStatus = 'issued';
  let usedAt = null;
  let usedBy = null;

  // 第一次上报
  const now = Math.floor(Date.now() / 1000);
  if (emgStatus === 'issued') {
    emgStatus = 'used';
    usedAt = now;
    usedBy = 'FP1';
  }
  assertEq(emgStatus, 'used', '首次上报后状态变 used');
  assertEq(usedBy, 'FP1', '首次上报记录 usedBy');

  // 第二次上报（应该被忽略）
  const prevStatus = emgStatus;
  if (emgStatus === 'issued') {
    emgStatus = 'used';
    usedAt = now + 100;
    usedBy = 'FP2';
  }
  assertEq(emgStatus, prevStatus, '第二次上报不改变状态');
  assertEq(usedBy, 'FP1', '第二次上报不改变 usedBy');
}

// ============================================================================
console.log('\n=== 激活决策测试（planActivate）===\n');

{
  const NOW = 1793000000;
  const YEAR = 365 * 86400;

  // A. 首次绑定：额度一分不动
  console.log('测试：首次绑定不消耗换绑额度');
  {
    const code = { code: 'KTX9VWQPR4JS', kind: 'year', status: 'issued',
                   days: 365, bound_fp: null, rebinds_used: 0 };
    const p = planActivate(null, code, 'AAAA1111', NOW);
    assertEq(p.action, 'bind', '全新设备 → bind');
    assertEq(p.rebindsUsed, 0, '首次绑定后 rebindsUsed 仍是 0（这就是之前的 bug）');
    assertEq(p.expiresAt, NOW + YEAR, '年码从激活时刻起算');
    assertEq(p.dropFp, null, '首次绑定没有旧机器要收');
  }

  // B. 设备以前有过别的码，新码第一次用：仍然不算换绑
  console.log('\n测试：换新码不吞额度');
  {
    const code = { code: 'NEWCODEAAAAA', kind: 'year', status: 'issued',
                   days: 365, bound_fp: null, rebinds_used: 0 };
    const device = { fp: 'AAAA1111', code: 'OLDCODEBBBBB', expires_at: NOW - 1 };
    const p = planActivate(device, code, 'AAAA1111', NOW);
    assertEq(p.action, 'bind', '设备换新码 → bind');
    assertEq(p.rebindsUsed, 0, '新码的换绑额度原封不动');
  }

  // C. 同码同机：幂等，绝不重置到期
  console.log('\n测试：同一台机器重复贴同一张码');
  {
    const code = { code: 'KTX9VWQPR4JS', kind: 'year', status: 'active',
                   days: 365, bound_fp: 'AAAA1111', rebinds_used: 1 };
    const device = { fp: 'AAAA1111', code: 'KTX9VWQPR4JS', expires_at: NOW + 100 };
    const p = planActivate(device, code, 'AAAA1111', NOW);
    assertEq(p.action, 'noop', '重复贴 → noop');
    assertEq(p.expiresAt, NOW + 100, '到期时间原样返回（否则天天重贴就免费续期）');
    assertEq(p.rebindsUsed, 1, '不消耗额度');
  }

  // D. 换机器：自助换绑，旧机器要被收回
  console.log('\n测试：换机器（自助换绑）');
  {
    const code = { code: 'KTX9VWQPR4JS', kind: 'year', status: 'active',
                   days: 365, bound_fp: 'OLDDEVICE00000', rebinds_used: 0 };
    const p = planActivate(null, code, 'NEWDEVICE00000', NOW);
    assertEq(p.action, 'rebind', '码在别人手上 → rebind');
    assertEq(p.rebindsUsed, 1, '消耗 1 次');
    assertEq(p.dropFp, 'OLDDEVICE00000', '旧机器要立刻收回');
  }

  // E. 额度用完
  console.log('\n测试：换绑额度用完');
  {
    const code = { code: 'KTX9VWQPR4JS', kind: 'year', status: 'active',
                   days: 365, bound_fp: 'OLDDEVICE00000', rebinds_used: REBIND_MAX };
    const p = planActivate(null, code, 'NEWDEVICE00000', NOW);
    assertEq(p.ok, false, '超过上限要拒绝');
    assertEq(p.err, 'REBIND_LIMIT', '错误码 REBIND_LIMIT');
    assertEq(REBIND_MAX, 2, '自助上限就是 2 次');
  }

  // F. 码绑在本机但设备行丢了绑定（用户清了数据）
  console.log('\n测试：设备丢了绑定但码还绑着它');
  {
    const code = { code: 'KTX9VWQPR4JS', kind: 'perm', status: 'active',
                   days: null, bound_fp: 'AAAA1111', rebinds_used: 0 };
    const p = planActivate(null, code, 'AAAA1111', NOW);
    assertEq(p.action, 'bind', '补绑定 → bind');
    assertEq(p.expiresAt, 0, '永久码 expiresAt=0');
    assertEq(p.rebindsUsed, 0, '自己的机器不算换绑');
  }

  // G. 撤销码永远进不来
  console.log('\n测试：撤销的码');
  {
    const code = { code: 'KTX9VWQPR4JS', kind: 'year', status: 'revoked',
                   days: 365, bound_fp: null, rebinds_used: 0 };
    const p = planActivate(null, code, 'AAAA1111', NOW);
    assertEq(p.ok, false, '撤销码拒绝');
    assertEq(p.err, 'CODE_REVOKED', '错误码 CODE_REVOKED');
  }

  // H. 码不存在
  console.log('\n测试：码不存在');
  {
    const p = planActivate(null, null, 'AAAA1111', NOW);
    assertEq(p.ok, false, '查不到码拒绝');
    assertEq(p.err, 'INVALID_CODE', '错误码 INVALID_CODE');
  }

  // I. 不传 rebinds_used（老数据是 NULL）
  console.log('\n测试：rebinds_used 为 NULL 的老数据');
  {
    const code = { code: 'KTX9VWQPR4JS', kind: 'year', status: 'active',
                   days: 365, bound_fp: 'OLDDEVICE00000', rebinds_used: null };
    const p = planActivate(null, code, 'NEWDEVICE00000', NOW);
    assertEq(p.action, 'rebind', 'NULL 当 0 处理，仍可换绑');
    assertEq(p.rebindsUsed, 1, '计数从 0 走到 1');
  }
}


// ============================================================================
console.log('\n=== 档位与停用测试 ===\n');

// 12. 档位时长（与端侧 LicenseState.durationSec 必须一致）
console.log('测试：档位时长');
{
  assertEq(KINDS, ['trial', 'week', 'month', 'year', 'perm'], '档位列表固定');
  assertEq(daysFor('trial'), 3, '试用 3 天');
  assertEq(daysFor('week'), 7, '七天卡 7 天');
  assertEq(daysFor('month'), 30, '月卡 30 天');
  assertEq(daysFor('year'), 365, '年卡 365 天');
  assertEq(daysFor('perm'), null, '永久没有天数（不下发到期时间）');
  assertEq(daysFor('乱写'), null, '未知档位返回 null，不会悄悄变成 365 天');
}

// 13. 月卡/七天卡激活后的到期时间按档位算
console.log('测试：新档位的激活到期时间');
{
  const NOW = 1793000000;
  const week = { code: 'AAAA22223333', kind: 'week', status: 'issued', days: 7, bound_fp: null, rebinds_used: 0 };
  const p1 = planActivate(null, week, 'FP1', NOW);
  assertEq(p1.expiresAt, NOW + 7 * 86400, '七天卡 = now + 7d');

  const month = { code: 'BBBB22223333', kind: 'month', status: 'issued', days: 30, bound_fp: null, rebinds_used: 0 };
  const p2 = planActivate(null, month, 'FP1', NOW);
  assertEq(p2.expiresAt, NOW + 30 * 86400, '月卡 = now + 30d');

  // days 缺省时按档位兜底（历史数据或直接授权生成的码）
  const noDays = { code: 'CCCC22223333', kind: 'week', status: 'issued', days: null, bound_fp: null, rebinds_used: 0 };
  assertEq(planActivate(null, noDays, 'FP1', NOW).expiresAt, NOW + 7 * 86400,
    'days 为空时按档位兜底，不会退化成 365 天');
}

// 14. 停用是「可恢复的否决」，且压过应急窗口的语义由端侧处理
console.log('测试：停用（paused）裁决');
{
  const now = 1793000000;
  const paused = { status: 'paused', expires_at: now + 86400 * 100 };
  assertEq(adjudicate(paused, null, now, false).verdict, 'paused', '停用的设备裁决为 paused');
  assertEq(adjudicate(paused, null, now, false).remaining, 0, '停用时 remaining=0');

  const expiredButPaused = { status: 'paused', expires_at: now - 10 };
  assertEq(adjudicate(expiredButPaused, null, now, false).verdict, 'paused',
    '停用压过到期（作者手动停的，比自动到期更该被看见）');

  const pausedAndRevoked = { status: 'paused', expires_at: now + 100 };
  assertEq(adjudicate(pausedAndRevoked, { status: 'revoked' }, now, false).verdict, 'revoked',
    '撤销压过停用（不可恢复的优先）');

  const active = { status: 'active', expires_at: now + 100 };
  assertEq(adjudicate(active, null, now, false).verdict, 'active', 'status=active 正常放行');
}

// ============================================================================
console.log('\n=== 请求体解析测试（readBody）===\n');

// 16. 坏 JSON 必须报 BAD_JSON，不能再伪装成「参数没传」
console.log('测试：坏 JSON 明确报错');
{
  const post = (text) => new Request('http://x/api/activate', { method: 'POST', body: text });

  const okRes = await readBody(post('{"fp":"FP1","code":"AAAA22223333"}'));
  assertEq(okRes.body.fp, 'FP1', '合法 JSON 正常解析出字段');
  assertEq(okRes.err, undefined, '合法 JSON 不返回错误');

  // 2026-10-27 事故的真实形状：} 后面又拼了 ,"code":…
  const broken = await readBody(post('{"fp":"FP1"},"code":"AAAA22223333"}'));
  assert(broken.err !== undefined, '事故形状（对象提前闭合）会被拒掉');
  const brokenErr = broken.err ? await broken.err.clone().json() : {};
  assertEq(brokenErr.err, 'BAD_JSON', '报 BAD_JSON，不是 MISSING_PARAMS');
  assert(brokenErr.msg.includes('不是合法 JSON'), '提示直指格式问题');

  const empty = await readBody(post(''));
  assertEq(empty.err, undefined, '空请求体不当成坏 JSON');
  assertEq(empty.body, {}, '空请求体是 {}，交给参数校验回 MISSING_*');

  const arr = await readBody(post('[1,2]'));
  assert(arr.err !== undefined, '数组不是对象，拒掉');
  const arrErr = arr.err ? await arr.err.clone().json() : {};
  assertEq(arrErr.err, 'BAD_JSON', '数组请求体同样报 BAD_JSON');

  const nul = await readBody(post('null'));
  assert(nul.err !== undefined, '字面量 null 拒掉，不会变成 undefined 往下走');
}

// ============================================================================
console.log('\n=== Base32 码生成测试 ===\n');

// 11. 码字母表正确
console.log('测试：码字母表正确');
{
  const BASE32_ALPHABET = '23456789ABCDEFGHJKMNPQRSTVWXYZ';
  assert(!BASE32_ALPHABET.includes('0'), '字母表不含 0');
  assert(!BASE32_ALPHABET.includes('1'), '字母表不含 1');
  assert(!BASE32_ALPHABET.includes('I'), '字母表不含 I');
  assert(!BASE32_ALPHABET.includes('L'), '字母表不含 L');
  assert(!BASE32_ALPHABET.includes('O'), '字母表不含 O');
  assert(!BASE32_ALPHABET.includes('U'), '字母表不含 U');
  assertEq(BASE32_ALPHABET.length, 30, '字母表长度 30（契约指定，非标准 Base32）');
}

// ============================================================================
// 总结
// ============================================================================

console.log('\n' + '='.repeat(50));
console.log(`断言总数: ${passCount + failCount}`);
console.log(`通过: ${passCount}`);
console.log(`失败: ${failCount}`);
console.log('='.repeat(50));

if (failCount > 0) {
  console.error('\n❌ 测试失败！');
  process.exit(1);
} else {
  console.log('\n✅ 全部通过！');
  process.exit(0);
}

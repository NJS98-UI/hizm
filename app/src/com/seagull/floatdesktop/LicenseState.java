package com.seagull.floatdesktop;

/**
 * 批次 E2：授权策略的**纯计算部分**（无 Android 依赖，JVM 自检覆盖）。
 *
 * 设计红线（详见 docs/LICENSE-PLAN.md）：
 *   · 在线验证为主，服务端裁决是唯一真相；离线时按「本地缓存 + 宽限期」放行，
 *     宽限用完只做**软降级**（锁画中画/卡片区），永远不锁桌面；
 *   · 撤销与拉黑是**强否决**：一旦见过 revoked/blacklist，离线永远洗不白；
 *   · 时钟回拨（用户改系统时间续命）离线不放行，在线以服务端时间为准。
 *
 * 本类只做算术与判定，不碰网络、不碰存储 —— 所有边界都要能在 selfcheck 里钉死。
 */
public final class LicenseState {

    /* ---------- 授权类型 ---------- */
    public static final String KIND_NONE = "none";
    public static final String KIND_TRIAL = "trial";
    public static final String KIND_WEEK = "week";
    public static final String KIND_MONTH = "month";
    public static final String KIND_YEAR = "year";
    public static final String KIND_PERM = "perm";

    /* ---------- 联系方式（唯一一份，提醒/设置/激活失败共用） ---------- */
    public static final String CONTACT_GROUP = "95155696";
    public static final String CONTACT_AUTHOR = "37886842";
    public static final String CONTACT_TEXT =
            "联系 QQ 群 " + CONTACT_GROUP + "\n联系作者 QQ " + CONTACT_AUTHOR;

    /* ---------- 裁决 ---------- */
    public static final String V_ACTIVE = "active";
    public static final String V_EXPIRED = "expired";
    public static final String V_REVOKED = "revoked";   // 含拉黑：端侧不再区分原因
    public static final String V_PAUSED = "paused";     // 作者「停用」：可恢复，但离线也不放行
    public static final String V_NONE = "none";         // 从没激活过

    public static final long MINUTE = 60L;
    public static final long HOUR = 3600L;
    public static final long DAY = 86400L;

    /** 试用天数（已与用户确认：3 天，绑指纹，重装不补）。 */
    public static final long TRIAL_DAYS = 3;
    /** 一码几机：自助换绑上限。 */
    public static final int REBIND_MAX = 2;
    /** 判「时钟被往回拨」的容差：一天。NTP 校时、时区切换都远小于这个量级。 */
    public static final long ROLLBACK_TOLERANCE = DAY;
    /**
     * 心跳：桌面活着时每 10 分钟静默验一次。
     *
     * 验证周期按档位是 1~30 天，光靠它，作者那边的「撤销 / 停用 / 直接授权」要等一个周期才生效。
     * 原始要求是「撤销了当时联网当时就失效」，一小时太慢；一分钟又太费流量 —— 10 分钟是一台
     * 机器一天 144 次请求、约 40 KB，正好卡在「作者点完撤销，肉眼几乎等不出来」这一侧。
     * 触发点在桌面的 30 秒 tick 里（见 {@link #pingDue}），不设后台定时器 —— 车机桌面
     * 可以连续几小时停在同一页，只靠 onResume 验一次的话这条心跳永远不会发生。
     */
    public static final long HEARTBEAT_SEC = 10 * MINUTE;
    /** 提醒弹窗每天最多一次（本地天计数，换天重置）。 */
    public static final long REMIND_GAP_SEC = DAY;
    /** 在线码字母表：剔除 0/1/I/L/O/U，电话里报读不会混。 */
    public static final String CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTVWXYZ";
    public static final int CODE_LEN = 12;

    /**
     * 是否真的执行软降级。
     *
     * 批次 E2 先关着（服务端还没上线，锁上等于把所有人的画中画当场删掉）；
     * 批次 E4 打开 —— 前提已经满足：Worker 上线 /health 有响应、trial/activate/verify
     * 全部实测、管理端能发码撤码、激活语义（首次绑定不吞额度、自助换绑 2 次、
     * 同码重贴不续期）逐条验过。
     *
     * 改这一行是**唯一**的启用开关，别在任何调用处再加分支。
     * 回滚 = 改回 false 重新出包（降级是本地立即生效的，服务端救不了已经降级的机器）。
     */
    public static final boolean ENFORCED = true;

    private LicenseState() { }

    /* ==================== 策略表 ==================== */

    /**
     * 授权时长（秒）。永久返回 0（= 不下发到期时间）。
     * 试用 3 天、七天卡、月卡 30 天、年卡 365 天 —— 与作者约定的售卖档位一一对应。
     */
    public static long durationSec(String kind) {
        switch (kind(kind)) {
            case KIND_TRIAL: return TRIAL_DAYS * DAY;
            case KIND_WEEK:  return 7 * DAY;
            case KIND_MONTH: return 30 * DAY;
            case KIND_YEAR:  return 365 * DAY;
            case KIND_PERM:  return 0L;
            default:         return 0L;
        }
    }

    /**
     * 多久必须成功在线验证一次（决定「多久催一次」和心跳节奏的上限）。
     * 试用与七天卡一天一验；月卡/年卡七天；永久三十天。
     */
    public static long intervalSec(String kind) {
        switch (kind(kind)) {
            case KIND_TRIAL: return DAY;
            case KIND_WEEK:  return DAY;
            case KIND_MONTH: return 7 * DAY;
            case KIND_YEAR:  return 7 * DAY;
            case KIND_PERM:  return 30 * DAY;
            default:         return DAY;
        }
    }

    /**
     * 到期后还允许用多久（**从到期时刻起算**，不是从最后一次验证起算）。
     *
     * 这么定是因为作者的原话是「到期还不验证，宽限 3 天」——用户能自己算清，
     * 端侧也不必依赖「上次验证发生在哪天」这个内部状态。
     * 代价是长期离线的机器也能顶满宽限，但离线机器本来就拦不住，
     * 撤销/停用仍然在下一次联网时一票否决。
     */
    public static long graceSec(String kind) {
        switch (kind(kind)) {
            case KIND_TRIAL: return 3 * DAY;
            case KIND_WEEK:  return 3 * DAY;
            case KIND_MONTH: return 7 * DAY;
            case KIND_YEAR:  return 30 * DAY;
            case KIND_PERM:  return 30 * DAY;
            default:         return 0L;
        }
    }

    /** 实际失效时刻 = 到期 + 宽限；永久或没激活过返回 0（表示「不存在这个时刻」）。 */
    public static long cutoff(long expiresAt, String kind) {
        if (expiresAt == 0) return 0L;
        return expiresAt + graceSec(kind);
    }

    /** 是否已经超过「到期 + 宽限」。永久恒为 false。 */
    public static boolean passedCutoff(long expiresAt, String kind, long now) {
        long c = cutoff(expiresAt, kind);
        return c != 0 && now >= c;
    }

    /** 宽限还剩多少秒（已过到期时刻才算；未到期或永久返回 0）。 */
    public static long graceLeft(long expiresAt, String kind, long now) {
        long c = cutoff(expiresAt, kind);
        if (c == 0 || now < expiresAt) return 0L;
        long left = c - now;
        return left > 0 ? left : 0L;
    }

    public static String kind(String raw) {
        if (KIND_TRIAL.equals(raw) || KIND_WEEK.equals(raw) || KIND_MONTH.equals(raw)
                || KIND_YEAR.equals(raw) || KIND_PERM.equals(raw)) return raw;
        return KIND_NONE;
    }

    /** 试用起点 → 到期秒。 */
    public static long trialExpire(long startedAt) {
        return startedAt + TRIAL_DAYS * DAY;
    }

    /** expiresAt == 0 表示永久，永不因本地时间到期。 */
    public static boolean isExpired(long expiresAt, long now) {
        return expiresAt != 0 && now >= expiresAt;
    }

    /** 剩余秒；永久返回 -1（UI 侧按「永久」渲染，不参与算术）。 */
    public static long remaining(long expiresAt, long now) {
        if (expiresAt == 0) return -1L;
        long r = expiresAt - now;
        return r > 0 ? r : 0L;
    }

    /**
     * 是否到了该联网验证的时候。lastOkAt &lt;= 0（从没成功过）永远算「到」。
     */
    public static boolean due(long now, long lastOkAt, String kind) {
        if (lastOkAt <= 0) return true;
        long gap = now - lastOkAt;
        if (gap < 0) gap = -gap;          // 回拨也当作该验了
        return gap >= intervalSec(kind);
    }

    /** 时间是否被往回拨过（现在比上次观测还早一天以上）。 */
    public static boolean clockRollback(long now, long lastTickAt) {
        return lastTickAt > 0 && now < lastTickAt - ROLLBACK_TOLERANCE;
    }

    /**
     * 前台心跳该打网络了吗。
     *
     * 看的是「上次**真发起过**请求」的时刻，不是「上次成功」：断网时按成功时间判定的话，
     * lastOkAt 永远不变，30 秒一次的 tick 就会变成每小时以外的重试风暴。
     * 这条函数的作用是把尝试频率钉死成「最多一个心跳一次」（{@link #HEARTBEAT_SEC}），成功失败都一样。
     *
     * @param lastPingAt 上次发起网络请求的秒级时间戳，0 = 从没打过
     */
    public static boolean pingDue(long now, long lastPingAt) {
        if (lastPingAt <= 0) return true;
        if (now < lastPingAt) return false;   // 回拨不在这里惩罚，判定见 clockRollback
        return now - lastPingAt >= HEARTBEAT_SEC;
    }

    /* ==================== 裁决 ==================== */

    /**
     * 服务端裁决词归一（**失败关闭**）。
     *
     * 认识的词原样收，不认识的一律按 revoked 处理：服务端哪天多吐一个词、
     * 或者被人塞了个怪东西回来，端侧绝不能把它当"未知 = 放行"。
     * 服务端的 blacklisted 也归到这里，端侧不再区分原因（对用户都是一句话）。
     */
    public static String serverVerdict(String raw) {
        if (raw == null) return null;
        if (V_ACTIVE.equals(raw) || V_EXPIRED.equals(raw) || V_NONE.equals(raw)
                || V_PAUSED.equals(raw)) return raw;
        return V_REVOKED;
    }

    /**
     * 端侧最终裁决（兼容旧调用：无缓存裁决、无时钟回拨）。
     *
     * @param serverVerdict 服务端裁决（active/expired/revoked/paused/none），联网失败传 null
     */
    public static String decide(String serverVerdict, String kind, long expiresAt,
                                long lastOkAt, long emgUntil, long now) {
        return decide(serverVerdict, null, kind, expiresAt, lastOkAt, emgUntil, now, false);
    }

    /**
     * 端侧最终裁决。
     *
     * @param serverVerdict 本次在线裁决；离线传 null
     * @param cachedVerdict 本地缓存的裁决；离线时 revoked/paused 必须继续否决（否则断网即复活）
     * @param kind          本地缓存的授权类型
     * @param expiresAt     服务端下发的绝对到期秒（0 = 永久）
     * @param lastOkAt      最后一次成功在线验证秒（0 = 从没成功）
     * @param emgUntil      应急码生效到的秒（0 = 无）
     * @param now           当前秒（在线时用服务端校时后的时间）
     * @param rolledBack    是否已确认时钟被往回拨
     */
    public static String decide(String serverVerdict, String cachedVerdict, String kind,
                                long expiresAt, long lastOkAt, long emgUntil, long now,
                                boolean rolledBack) {
        // 强否决：撤销/拉黑、作者停用，见过一次就一直有效，应急码也救不了
        String sv = serverVerdict(serverVerdict);
        if (V_REVOKED.equals(sv)) return V_REVOKED;
        if (V_PAUSED.equals(sv)) return V_PAUSED;
        if (sv != null) {
            // 在线：服务端说了算（到期/无记录时才允许应急窗口顶上）
            if (V_ACTIVE.equals(sv)) return V_ACTIVE;
            return emgUntil > now ? V_ACTIVE : sv;
        }

        // 离线：先看缓存里有没有不可恢复的否决
        String cv = serverVerdict(cachedVerdict);
        if (V_REVOKED.equals(cv)) return V_REVOKED;
        if (V_PAUSED.equals(cv)) return V_PAUSED;

        if (emgUntil > now) return V_ACTIVE;
        if (rolledBack) return V_EXPIRED;
        if (lastOkAt <= 0) return V_NONE;
        // 宽限从**到期时刻**起算：到期后还能用 graceSec(kind)，过了就降级
        if (passedCutoff(expiresAt, kind, now)) return V_EXPIRED;
        return V_ACTIVE;
    }

    /* ==================== 失败原因（纯映射，可自检） ==================== */

    /** 把异常分成几类失败，端侧与自检都用这几个字面量，不许散着写字符串。 */
    public static final String FAIL_CONNECT = "connect";
    public static final String FAIL_TIMEOUT = "timeout";
    public static final String FAIL_HTML = "html";
    public static final String FAIL_EMPTY = "empty";
    public static final String FAIL_OTHER = "other";

    /**
     * 归错因。只认 JDK 标准异常类型和 {@link #post} 自己抛的那两句 message，
     * 不依赖 android.net —— 这样在 JVM 上就能自检（见 LicenseCheck.failReason）。
     */
    public static String classifyFail(Throwable t) {
        if (t == null) return FAIL_OTHER;
        String cn = t.getClass().getName();
        if (cn.contains("SocketTimeout")) return FAIL_TIMEOUT;
        if (cn.contains("UnknownHost") || cn.contains("ConnectException")
                || cn.contains("NoRouteToHost") || cn.contains("SSL")) return FAIL_CONNECT;
        String m = String.valueOf(t.getMessage()).toLowerCase(java.util.Locale.US);
        if (m.contains("not json")) return FAIL_HTML;
        if (m.contains("empty body")) return FAIL_EMPTY;
        if (m.contains("no endpoint")) return FAIL_CONNECT;
        return FAIL_OTHER;
    }

    /**
     * 给车主/作者看的一句话。**只说事实，不吓人**：一次验证没成功不代表授权没了，
     * 判定早就按缓存裁决与宽限算好了（见 {@link #decide}）。
     */
    public static String failReason(String kind) {
        if (kind == null) kind = FAIL_OTHER;
        switch (kind) {
            case FAIL_CONNECT: return "连不上验证服务器（车机没网，或域名被拦）";
            case FAIL_TIMEOUT: return "验证服务器响应超时";
            case FAIL_HTML: return "服务器返回的不是数据（域名可能被网页质询挡住了）";
            case FAIL_EMPTY: return "服务器返回了空响应";
            default: return "验证没成功";
        }
    }

    /* ==================== 文案 ==================== */

    public static String label(String kind) {
        switch (kind(kind)) {
            case KIND_TRIAL: return "试用";
            case KIND_WEEK:  return "七天授权";
            case KIND_MONTH: return "月度授权";
            case KIND_YEAR:  return "年度授权";
            case KIND_PERM:  return "永久授权";
            default:         return "未激活";
        }
    }

    /** 秒 → 人话（"2 天 5 小时" / "3 小时 12 分" / "不足 1 分钟"）。 */
    public static String human(long sec) {
        if (sec < 0) return "永久";
        if (sec < MINUTE) return sec <= 0 ? "已到期" : "不足 1 分钟";
        long d = sec / DAY;
        long h = sec % DAY / HOUR;
        long m = sec % HOUR / MINUTE;
        if (d > 0) return d + " 天 " + h + " 小时";
        if (h > 0) return h + " 小时 " + m + " 分";
        return m + " 分钟";
    }

    /**
     * 状态栏一行话（设置页 / 横幅共用）。
     *
     * @param offline 本次判定是离线判的（需要催联网，但别吓唬人）
     */
    public static String statusLine(String verdict, String kind, long expiresAt,
                                    long now, long lastOkAt, boolean offline) {
        switch (verdict) {
            case V_REVOKED:
                return "授权已被撤销 · 画中画与右上卡片区已停用，请联系作者";
            case V_PAUSED:
                return "授权已被作者暂停 · 画中画与右上卡片区已停用，恢复后自动可用";
            case V_EXPIRED: {
                String k = kind(kind);
                if (KIND_TRIAL.equals(k)) return "试用期已结束 · 输入激活码后恢复";
                if (KIND_NONE.equals(k)) return "未激活 · 画中画与右上卡片区已停用";
                return label(k) + "已到期 · 续费后恢复";
            }
            case V_NONE:
                return "未激活 · 联网后自动开始 3 天试用";
            default: {
                long r = remaining(expiresAt, now);
                String left = r < 0 ? "永久" : "剩 " + human(r);
                if (offline) {
                    long g = graceLeft(expiresAt, kind, now);
                    if (g > 0) {
                        return label(kind) + " · 已到期 · 宽限剩 " + human(g) + "，请联网验证";
                    }
                    return label(kind) + " · " + left + " · 离线";
                }
                return label(kind) + " · " + left;
            }
        }
    }

    /**
     * 提醒文案（一天只弹一次，调用方负责节流）。不需要提醒返回 null。
     *
     * 两种情况要提醒：① 到了验证周期但没验上；② 已过到期时刻，正在宽限期里。
     */
    public static String nudge(long now, long lastOkAt, String kind, long expiresAt, boolean offline) {
        if (!offline || lastOkAt <= 0) return null;
        long g = graceLeft(expiresAt, kind, now);
        if (g > 0) {
            return label(kind) + "已到期，宽限还剩 " + human(g) + "；联网验证后即可继续使用。";
        }
        if (passedCutoff(expiresAt, kind, now)) return null;   // 已降级，由状态行说
        long gap = now - lastOkAt;
        if (gap < 0) gap = -gap;
        if (gap < intervalSec(kind)) return null;              // 还没到验证周期
        return "已经 " + human(gap) + " 没能联网验证，请尽快连接网络。";
    }

    /* ==================== 请求体 ==================== */

    /** JSON 字符串转义（只做字符串内部，不加引号）。 */
    public static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(java.util.Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 公共请求体：`{"fp":…,"app":…,"api":…,"hw":…}` + 可选 code / emgId。
     *
     * 单独成函数是因为**这里出过一次事故**：旧实现把 `}` 写死在 base() 里，
     * 调用方再往后拼 `,"code":"…"`，拼出来的是 `{…},"code":"…"` —— 不是合法 JSON。
     * Worker 的 `request.json()` 解析失败后按空对象处理，于是所有带码的请求
     * （激活、带码验证）都被判成「缺少设备指纹或激活码」，而首启试用恰好不带码，
     * 所以试用一直正常、激活从来没通过。拼装集中到一处并由自检钉死形状。
     */
    public static String deviceJson(String fp, String app, String api, String hw,
                                    String code, String emgId) {
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"fp\":\"").append(esc(fp))
                .append("\",\"app\":\"").append(esc(app))
                .append("\",\"api\":\"").append(esc(api))
                .append("\",\"hw\":\"").append(esc(hw)).append('"');
        if (code != null && !code.isEmpty()) {
            sb.append(",\"code\":\"").append(esc(code)).append('"');
        }
        if (emgId != null && !emgId.isEmpty()) {
            sb.append(",\"emgId\":\"").append(esc(emgId)).append('"');
        }
        return sb.append('}').toString();
    }

    /* ==================== 激活码清洗 ==================== */

    /**
     * 用户输入 → 规范码。大写、去掉空格与连字符；出现字母表外的字符或长度不对返回 null。
     * 故意不做「0→O」这类纠错：字母表已经剔掉了会混的字符，再纠错只会把 typo 洗成合法码。
     */
    public static String normalizeCode(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder(CODE_LEN);
        String s = raw.toUpperCase(java.util.Locale.US);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '-' || c == '_' || c == '\t' || c == '\r' || c == '\n') continue;
            if (CODE_ALPHABET.indexOf(c) < 0) return null;
            sb.append(c);
        }
        return sb.length() == CODE_LEN ? sb.toString() : null;
    }

    public static boolean validCode(String code) {
        return code != null && code.length() == CODE_LEN && normalizeCode(code) != null;
    }

    /** 展示用分组：ABCDEFGHIJKLMNOP → ABCD-EFGH-IJKL-... 每 4 位一组。 */
    public static String grouped(String code) {
        String c = normalizeCode(code);
        if (c == null) return code == null ? "" : code;
        StringBuilder sb = new StringBuilder(c.length() + 4);
        for (int i = 0; i < c.length(); i++) {
            if (i > 0 && i % 4 == 0) sb.append('-');
            sb.append(c.charAt(i));
        }
        return sb.toString();
    }

    /* ==================== Base32（RFC 4648，无填充） ==================== */

    private static final String B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    public static String base32(byte[] in) {
        if (in == null || in.length == 0) return "";
        StringBuilder sb = new StringBuilder((in.length * 8 + 4) / 5);
        int buf = 0, bits = 0;
        for (byte b : in) {
            buf = (buf << 8) | (b & 0xFF);
            bits += 8;
            while (bits >= 5) {
                sb.append(B32.charAt((buf >>> (bits - 5)) & 0x1F));
                bits -= 5;
            }
        }
        if (bits > 0) sb.append(B32.charAt((buf << (5 - bits)) & 0x1F));
        return sb.toString();
    }

    /** 宽容解码：忽略大小写/连字符/空白/= 。遇到表外字符返回 null。 */
    public static byte[] base32Decode(String s) {
        if (s == null) return null;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int buf = 0, bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toUpperCase(s.charAt(i));
            if (c == '=' || c == '-' || c == ' ' || c == '\t' || c == '\n' || c == '\r') continue;
            int v = B32.indexOf(c);
            if (v < 0) return null;
            buf = (buf << 5) | v;
            bits += 5;
            if (bits >= 8) {
                out.write((buf >>> (bits - 8)) & 0xFF);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }
}

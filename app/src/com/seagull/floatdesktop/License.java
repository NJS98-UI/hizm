package com.seagull.floatdesktop;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 批次 E2：授权端侧（在线验证为主 + 本地缓存 + 离线宽限 + 应急长码）。
 *
 * 契约见 docs/LICENSE-PLAN.md，判定算术全部在 {@link LicenseState} / {@link Emg}
 * （那两个类能在 JVM 自检里跑，本类不能）。
 *
 * 三条不可妥协的纪律：
 *   1. **同步接口只读缓存，绝不打网络**。降级判定发生在布屏路径上
 *      （PipBoard/PipCardDeck），那里阻塞一下就是黑屏级事故；
 *   2. **网络只影响"要不要催"，不影响"能不能用桌面"**。失败一律吞掉并保留上次裁决，
 *      最坏情况是宽限期走完 → 软降级，桌面照常；
 *   3. 服务器地址与公钥是常量，用户只能在调试里覆盖地址，**私钥永不进 APK**。
 */
public final class License {

    /** 服务端基址：自有域名（主）。 */
    public static final String DEFAULT_SERVER = "https://lic.caogenfunan.me";

    /**
     * 备用基址（workers.dev 直连）。主域被 Cloudflare 质询或 DNS 抖动时自动顶上；
     * 两个都失败就算「本次离线」，走本地宽限期，绝不因为网络问题锁桌面。
     */
    public static final String FALLBACK_SERVER = "https://seagull-license.caogenfunan.workers.dev";

    /**
     * 应急码验签公钥。**唯一来源是 {@link Emg#PUBLIC_KEY_SPKI}** —— 放那边是为了让
     * 自检能在 JVM 上直接读它（这个类带 android 依赖，自检跑不起来）。
     */
    public static final String EMG_PUBLIC_KEY = Emg.PUBLIC_KEY_SPKI;

    /**
     * 联系方式：**唯一一份**。提醒弹窗、设置→授权、激活失败提示都引用它，
     * 改了号码不会出现「哪里有、哪里还是旧号」。
     */
    public static final String CONTACT_GROUP = LicenseState.CONTACT_GROUP;
    public static final String CONTACT_AUTHOR = LicenseState.CONTACT_AUTHOR;
    public static final String CONTACT_TEXT = LicenseState.CONTACT_TEXT;

    /** 版本号上送，服务端 events 里能看到是哪一版在报错。 */
    private static final String API = "v1";

    /**
     * 授权与隐私条款全文。**唯一一份**：首启弹窗与设置页都引用这里，
     * 改了文案两边一起改，不会出现「设置里说的和弹窗里说的不一样」这种事故。
     */
    public static final String TERMS =
            "桌面本体不限功能；画中画、右上卡片区、行车增强按设备授权。\n\n"
            + "· 首次联网自动开始 3 天试用（按设备指纹，重装不补）；\n"
            + "· 授权分七天、一个月、一年、永久，一码一机，可自助换绑 2 次；\n"
            + "· 联网自动验证：试用与七天每天、月卡与年卡每 7 天、永久每 30 天，"
            + "桌面运行期间另加每 10 分钟一次的心跳核对（撤销与直接授权靠它及时生效）；\n"
            + "· 到期后仍可继续用一段时间（试用与七天 3 天、月卡 7 天、年卡与永久 30 天），"
            + "期间会提醒联网；过了这段才停用；\n"
            + "· 超出宽限只停用上面三项增强，桌面照常可用，不会变砖；\n"
            + "· 指纹只取机型与系统标识（ANDROID_ID + Build 字段），不采集位置、"
            + "电话、通讯录、应用列表；\n"
            + "· 验证时上送：指纹、版本号、机型、激活码。不上传任何图片、音频、行程数据。\n\n"
            + "不想联网可申请离线应急码（同样按指纹签发、可撤销）。\n"
            + "随时可在「设置 → 授权」查看状态、输入激活码。";

    private static final String PREFS = "seagull_lic";
    private static final String K_CODE = "code";
    private static final String K_KIND = "kind";
    private static final String K_EXPIRES = "expiresAt";
    private static final String K_LAST_OK = "lastOkAt";
    private static final String K_LAST_TICK = "lastTickAt";
    private static final String K_VERDICT = "verdict";
    private static final String K_OFFLINE = "offline";
    private static final String K_EMG_UNTIL = "emgUntil";
    private static final String K_EMG_ID = "emgId";
    /** 当前"有效"是靠应急窗口顶着的（用于状态文案，不改变降级判定）。 */
    private static final String K_EMG_BACKED = "emgBacked";
    private static final String K_SERVER = "serverOverride";
    private static final String K_FP = "fp";
    private static final String K_OFFSET = "serverOffset";
    private static final String K_TERMS = "termsShown";
    /** 上次弹「该联网验证了」提醒的时刻（每天最多一次）。 */
    private static final String K_LAST_REMIND = "lastRemindAt";
    /** 上次**真发起**网络验证请求的时刻（成功失败都算）—— 心跳的重试上限靠它，不是 lastOkAt。 */
    private static final String K_LAST_PING = "lastPingAt";

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int CONNECT_MS = 6000;
    private static final int READ_MS = 8000;

    private static ExecutorService io;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private License() { }

    /** 异步结果回调（主线程）。{@code msg} 是给用户看的一句话，可能为 null。 */
    public interface Cb { void onDone(String verdict, String msg); }

    /* ==================== 读态（同步，只读缓存） ==================== */

    public static String fingerprint(Context c) {
        SharedPreferences p = sp(c);
        String fp = p.getString(K_FP, null);
        if (!TextUtils.isEmpty(fp)) return fp;
        fp = computeFingerprint(c);
        p.edit().putString(K_FP, fp).apply();
        return fp;
    }

    public static String code(Context c) { return sp(c).getString(K_CODE, ""); }
    public static String kind(Context c) { return LicenseState.kind(sp(c).getString(K_KIND, "")); }
    public static long expiresAt(Context c) { return sp(c).getLong(K_EXPIRES, 0L); }
    public static long lastOkAt(Context c) { return sp(c).getLong(K_LAST_OK, 0L); }
    public static String verdict(Context c) { return sp(c).getString(K_VERDICT, LicenseState.V_NONE); }
    public static boolean wasOffline(Context c) { return sp(c).getBoolean(K_OFFLINE, false); }

    /**
     * 是否处于软降级（画中画/卡片区/OBD 停用）。桌面永远不受这里影响。
     *
     * {@link LicenseState#ENFORCED} 是唯一开关（批次 E4 起为 true）。
     * 非 active 一律降级：画中画不建屏、卡片区收起、OBD 停刷新。
     */
    public static boolean degraded(Context c) {
        if (!LicenseState.ENFORCED) return false;
        String v = verdict(c);
        return !LicenseState.V_ACTIVE.equals(v);
    }

    /** 给 UI 看的诚实话：算出来了但还没生效时别装作已经锁了。 */
    public static boolean enforced() {
        return LicenseState.ENFORCED;
    }

    /** 一行人话，设置页与横幅共用。 */
    public static String status(Context c) {
        if (emgBacked(c)) {
            return "应急授权生效中 · 可用 " + LicenseState.human(emgUntil(c) - now(c))
                    + " · 请尽快联网转回正式验证";
        }
        return LicenseState.statusLine(verdict(c), kind(c), expiresAt(c),
                now(c), lastOkAt(c), wasOffline(c));
    }

    /** 设置首页摘要用的一行短态（别把长句子塞进副标题）。 */
    public static String shortStatus(Context c) {
        if (emgBacked(c)) return "应急授权 " + LicenseState.human(emgUntil(c) - now(c));
        String v = verdict(c);
        if (LicenseState.V_ACTIVE.equals(v)) {
            long r = LicenseState.remaining(expiresAt(c), now(c));
            return r < 0 ? "永久授权" : LicenseState.label(kind(c)) + " 剩 " + LicenseState.human(r);
        }
        if (LicenseState.V_REVOKED.equals(v)) return "授权已撤销 · 点此处理";
        if (LicenseState.V_PAUSED.equals(v)) return "授权已暂停 · 点此查看";
        return "未激活 · 点此激活";
    }

    /** 需要催用户联网时给一句话，不需要催返回 null。 */
    public static String nudge(Context c) {
        return LicenseState.nudge(now(c), lastOkAt(c), kind(c), expiresAt(c), wasOffline(c));
    }

    /**
     * 启动时要不要弹一次提醒（每天最多一次，本地记日）。
     *
     * 返回要弹的正文，null 表示今天不弹。节流放在这里而不是 UI：
     * 断网时 `applyLicenseGate` 每次回桌面都会走到，没节流就是弹窗刷屏。
     */
    public static String startupReminder(Context c) {
        String msg = nudge(c);
        if (msg == null) return null;
        msg = msg + "\n\n" + CONTACT_TEXT;
        long n = now(c);
        long last = sp(c).getLong(K_LAST_REMIND, 0L);
        if (last > 0 && n - last < LicenseState.REMIND_GAP_SEC) return null;
        sp(c).edit().putLong(K_LAST_REMIND, n).apply();
        return msg;
    }

    /** 是否到了该联网验证的时候（含小时级心跳）。 */
    public static boolean due(Context c) {
        if (TextUtils.isEmpty(code(c)) && lastOkAt(c) <= 0) return true;   // 还没拿到试用
        if (LicenseState.due(now(c), lastOkAt(c), kind(c))) return true;
        return heartbeatDue(c);
    }

    /** 心跳：距上次成功验证超过一个心跳周期。撤销/停用/直接授权靠它落地。 */
    public static boolean heartbeatDue(Context c) {
        long last = lastOkAt(c);
        if (last <= 0) return false;
        long n = now(c);
        long gap = n - last;
        if (gap < 0) gap = -gap;
        return gap >= LicenseState.HEARTBEAT_SEC;
    }

    /** 上次真发起验证请求的时刻（0 = 从没打过）。 */
    public static long lastPingAt(Context c) { return sp(c).getLong(K_LAST_PING, 0L); }

    /**
     * 前台心跳该打网络了（桌面的 30 秒 tick 每轮问一次这个）。
     *
     * 判定按「上次发起」而不是「上次成功」，所以断网最多也只是每 10 分钟一次尝试，
     * 不会被 30 秒的 tick 变成重试风暴。
     */
    public static boolean pingDue(Context c) {
        return LicenseState.pingDue(now(c), lastPingAt(c));
    }

    /* ==================== 写态 ==================== */

    /** 启动/回前台调用：到点才真打网络，回调可能在 8s 后来。 */
    public static void refresh(Context ctx, Cb cb) {
        refresh(ctx, cb, false);
    }

    /** 用户点「立即验证」：不管到没到点都打一次网络。 */
    public static void verifyNow(Context ctx, Cb cb) {
        refresh(ctx, cb, true);
    }

    private static void refresh(Context ctx, Cb cb, boolean force) {
        final Context app = ctx.getApplicationContext();
        if (!force && !due(app)) {
            post(cb, verdict(app), null);
            return;
        }
        markPing(app);
        run(new Job() {
            @Override public String run() throws Exception {
                boolean hasCode = !TextUtils.isEmpty(code(app));
                return post(app, hasCode || lastOkAt(app) > 0 ? "/api/verify" : "/api/trial",
                        body(app, hasCode ? code(app) : "", emgId(app)));
            }
        }, app, cb);
    }

    /** 用户点「激活」：把输入洗成规范码再上去。 */
    public static void activate(Context ctx, String rawCode, Cb cb) {
        final Context app = ctx.getApplicationContext();
        final String cleaned = LicenseState.normalizeCode(rawCode);
        if (cleaned == null) {
            post(cb, verdict(app), "激活码格式不对：应为 12 位字母数字（不含 0/1/I/L/O/U）");
            return;
        }
        markPing(app);
        run(new Job() {
            @Override public String run() throws Exception {
                return post(app, "/api/activate",
                        body(app, cleaned, ""));
            }
        }, app, new Cb() {
            @Override public void onDone(String v, String msg) {
                if (LicenseState.V_ACTIVE.equals(v)) {
                    sp(app).edit().putString(K_CODE, cleaned).apply();
                }
                post(cb, v, msg);
            }
        });
    }

    /**
     * 贴一条应急长码。验签在调用线程之外做不了多少事（就一次 ECDSA），
     * 所以同步判定后立刻落盘，再异步上报记账。
     *
     * @return 给用户看的一句话结论（同时已把裁决写进缓存，调用方只需刷新 UI）
     */
    public static String redeemEmergency(Context ctx, String text) {
        Context app = ctx.getApplicationContext();
        Emg.Ticket t = Emg.parse(text);
        if (t == null) return "应急码格式不对，请整段粘贴（以 EMG1. 开头）";
        if (!Emg.hasPublicKey()) return "本机版本没有内置应急公钥，请用在线激活码";
        if (!Emg.verify(t, EMG_PUBLIC_KEY)) return "应急码签名校验失败：不是这张图发出的码";
        String fp = fingerprint(app);
        if (!Emg.granted(t, fp, now(app))) {
            return t.fp != null && !t.fp.equalsIgnoreCase(fp)
                    ? "这条应急码是给别的设备签的（绑定指纹不一致）"
                    : "这条应急码已过期";
        }
        long until = Math.min(t.until(), System.currentTimeMillis() / 1000L + Emg.PERM_SENTINEL / 2);
        // 应急码不覆盖正式授权的时间线，只另存一个生效窗口 + 记账 id
        sp(app).edit().putLong(K_EMG_UNTIL, until).putString(K_EMG_ID, t.emgId).apply();
        // 撤销过再挂应急也没用，所以这里先问一次服务器（能问到就信服务器）
        refresh(app, null);
        return "应急授权已生效 · 可用 " + LicenseState.human(until - now(app))
                + "（联网后会自动记账）";
    }

    /** 授权条款只在第一次弹（点「同意」才算接受，拒绝也照样能试用）。 */
    public static boolean termsPending(Context c) { return !sp(c).getBoolean(K_TERMS, false); }
    public static void acceptTerms(Context c) { sp(c).edit().putBoolean(K_TERMS, true).apply(); }

    /** 调试用：改服务端基址（null/空 = 回到内置常量）。 */
    public static void setServer(Context c, String url) {
        SharedPreferences.Editor e = sp(c).edit();
        if (url == null || url.trim().isEmpty()) e.remove(K_SERVER);
        else e.putString(K_SERVER, url.trim());
        e.apply();
    }

    public static String server(Context c) {
        String o = sp(c).getString(K_SERVER, null);
        return TextUtils.isEmpty(o) ? DEFAULT_SERVER : o;
    }

    /** 调试用：清空本地授权态（不动服务端指纹）。 */
    public static void resetLocal(Context c) {
        sp(c).edit().clear().apply();
    }

    /* ==================== 内部 ==================== */

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static long emgUntil(Context c) { return sp(c).getLong(K_EMG_UNTIL, 0L); }
    private static String emgId(Context c) { return sp(c).getString(K_EMG_ID, ""); }
    /** 当前"能用"是不是靠应急窗口顶着的。 */
    private static boolean emgBacked(Context c) { return sp(c).getBoolean(K_EMG_BACKED, false); }

    /**
     * 本地秒 + 服务器偏移。偏移来自最后一次成功响应，所以改系统时间要么被服务器纠正，
     * 要么被 {@link LicenseState#clockRollback} 抓住。
     */
    private static long now(Context c) {
        SharedPreferences p = sp(c);
        long local = System.currentTimeMillis() / 1000L;
        long tick = p.getLong(K_LAST_TICK, 0L);
        // 每次读时钟都推进 lastTick，回拨检测才有依据
        if (local > tick) p.edit().putLong(K_LAST_TICK, local).apply();
        return local + p.getLong(K_OFFSET, 0L);
    }

    private interface Job { String run() throws Exception; }

    /**
     * 记下「这一次真的打过网络」。**失败也要记** —— 心跳的节流靠的是发起时间，
     * 用成功时间做节流的话，断网的桌面会被 30 秒一次的 tick 打成重试风暴。
     */
    private static void markPing(Context c) {
        sp(c).edit().putLong(K_LAST_PING, now(c)).apply();
    }

    private static void run(final Job job, final Context app, final Cb cb) {
        io().execute(new Runnable() {
            @Override public void run() {
                String text;
                try {
                    text = job.run();
                } catch (Throwable t) {
                    // 网络失败：保留上次裁决，只标「本次是离线判的」，
                    // 并把「为什么没成功」原样带给调用方（设置页要能告诉用户原因）
                    offlineVerdict(app);
                    post(cb, verdict(app),
                            LicenseState.failReason(LicenseState.classifyFail(t)));
                    return;
                }
                applyJson(app, text);
                post(cb, verdict(app), msgOf(text));
            }
        });
    }

    private static String msgOf(String json) {
        try {
            JSONObject o = new JSONObject(json);
            String m = o.optString("msg", "");
            return m.isEmpty() ? null : m;
        } catch (Exception e) { return null; }
    }

    private static ExecutorService io() {
        if (io == null) {
            io = Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "seagull-license");
                    t.setDaemon(true);
                    t.setPriority(Thread.MIN_PRIORITY);
                    return t;
                }
            });
        }
        return io;
    }

    private static void post(Cb cb, String v, String msg) {
        if (cb == null) return;
        final String vv = v;
        final String mm = msg;
        MAIN.post(new Runnable() {
            @Override public void run() { cb.onDone(vv, mm); }
        });
    }

    /** 设备指纹：只含匿名机型字段，不含位置/电话/应用列表（见 LICENSE-PLAN §1）。 */
    private static String computeFingerprint(Context c) {
        String aid = "";
        try {
            aid = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Throwable ignored) { }
        if (aid == null) aid = "";
        String raw = TextUtils.join("|", new Object[]{
                aid, android.os.Build.MANUFACTURER, android.os.Build.MODEL,
                android.os.Build.BRAND, android.os.Build.DEVICE,
                android.os.Build.PRODUCT, android.os.Build.VERSION.RELEASE});
        String hex = sha256Hex(raw);
        if (hex.length() < 16) return hex.toUpperCase(java.util.Locale.US);
        return hex.substring(0, 16).toUpperCase(java.util.Locale.US);
    }

    private static String sha256Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(UTF8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                String h = Integer.toHexString(b & 0xFF);
                if (h.length() == 1) sb.append('0');
                sb.append(h);
            }
            return sb.toString();
        } catch (Throwable t) {
            // 没有 SHA-256 的机器不配跑授权：退回一个稳定但弱一些的量度，别让桌面崩
            return Integer.toHexString(s.hashCode()) + "-" + s.length();
        }
    }

    /** 请求体：设备身份 + 可选 code / emgId。拼装在 LicenseState 里，自检钉形状。 */
    private static String body(Context c, String code, String emgId) {
        String ver = "";
        try {
            ver = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Throwable ignored) { }
        String hw = slug(android.os.Build.MANUFACTURER) + "-" + slug(android.os.Build.MODEL);
        return LicenseState.deviceJson(fingerprint(c), ver, API, hw, code, emgId);
    }

    private static String slug(String s) {
        if (s == null) return "unknown";
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(UTF8)) {
            char c = (char) (b & 0xFF);
            sb.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' ? c : '_');
        }
        return sb.length() > 40 ? sb.substring(0, 40) : sb.toString();
    }

    private static String post(Context c, String path, String jsonBody) throws Exception {
        // 主域优先；主域被质询/不可达时退到 workers.dev（两者同一份 Worker 代码）
        String primary = server(c);
        Exception last = null;
        String[] bases = FALLBACK_SERVER.equals(primary)
                ? new String[]{primary}
                : new String[]{primary, FALLBACK_SERVER};
        for (String baseUrl : bases) {
            try {
                String body = postOnce(baseUrl + path, jsonBody);
                if (looksJson(body)) return body;
                last = new java.io.IOException("not json from " + baseUrl);
            } catch (Exception e) {
                last = e;
            }
        }
        throw last != null ? last : new java.io.IOException("no endpoint");
    }

    /** 质询页/网关错误页都是 HTML，拿到 HTML 就当作这次没成功，交给备用基址。 */
    private static boolean looksJson(String body) {
        if (body == null) return false;
        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (ch == '{') return true;
            if (ch != ' ' && ch != '\n' && ch != '\r' && ch != '\t' && ch != '\uFEFF') return false;
        }
        return false;
    }

    private static String postOnce(String url, String jsonBody) throws Exception {
        URL u = new URL(url);
        HttpURLConnection h = (HttpURLConnection) u.openConnection();
        try {
            h.setConnectTimeout(CONNECT_MS);
            h.setReadTimeout(READ_MS);
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            h.setRequestProperty("Accept", "application/json");
            byte[] out = jsonBody.getBytes(UTF8);
            h.setFixedLengthStreamingMode(out.length);
            OutputStream os = h.getOutputStream();
            os.write(out);
            os.flush();
            os.close();
            int code = h.getResponseCode();
            InputStream is = code >= 400 ? h.getErrorStream() : h.getInputStream();
            String body = read(is);
            h.disconnect();
            if (TextUtils.isEmpty(body)) throw new java.io.IOException("empty body " + code);
            return body;
        } finally {
            try { h.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static String read(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return bo.toString("UTF-8");
    }

    /** 离线：把上次裁决继续用下去，但打上 offline 标记（状态行会催，宽限走完就降级）。 */
    private static void offlineVerdict(Context c) {
        SharedPreferences p = sp(c);
        long n = now(c);
        String kind = LicenseState.kind(p.getString(K_KIND, ""));
        long expiresAt = p.getLong(K_EXPIRES, 0L);
        long lastOk = p.getLong(K_LAST_OK, 0L);
        long emgUntil = p.getLong(K_EMG_UNTIL, 0L);
        // 缓存里的 revoked/paused 是强否决，必须一起传进去：
        // 早期实现离线只算「到期/宽限」，撤销过的机器断一下网就被判回 active。
        String v = LicenseState.decide(null, p.getString(K_VERDICT, ""), kind, expiresAt,
                lastOk, emgUntil, n,
                LicenseState.clockRollback(n, p.getLong(K_LAST_TICK, 0L)));
        // 应急窗口是离线判定里唯一能"无中生有"的放行理由，文案要区分开
        boolean backed = LicenseState.V_ACTIVE.equals(v) && emgUntil > n
                && (lastOk <= 0 || LicenseState.passedCutoff(expiresAt, kind, n)
                    || LicenseState.isExpired(expiresAt, n));
        p.edit().putString(K_VERDICT, v).putBoolean(K_OFFLINE, true)
                .putBoolean(K_EMG_BACKED, backed).apply();
    }

    /** 服务端裁决词 → 端侧裁决词；空串表示"这次没给裁决"，不改判。 */
    static String mapVerdict(String server) {
        return TextUtils.isEmpty(server) ? null : LicenseState.serverVerdict(server);
    }

    /** 服务端响应 → 落盘。这是端侧唯一被允许改写授权缓存的地方。 */
    private static void applyJson(Context c, String text) {
        SharedPreferences p = sp(c);
        long local = System.currentTimeMillis() / 1000L;
        try {
            JSONObject o = new JSONObject(text);
            boolean ok = o.optBoolean("ok", false);
            JSONObject d = o.optJSONObject("data");
            if (!ok || d == null) {
                // 明确拒绝（撤销/拉黑/换绑超限）按服务端给的裁决落盘；
                // 其它错误（码写错、限流）不动已有授权，别让用户输错一次就没得用
                String err = o.optString("err", "");
                String v = d != null ? mapVerdict(d.optString("verdict", "")) : "";
                if (LicenseState.V_REVOKED.equals(v) || "BLACKLIST".equals(err)
                        || "REVOKED".equals(err)) {
                    p.edit().putString(K_VERDICT, LicenseState.V_REVOKED)
                            .putBoolean(K_OFFLINE, false).putBoolean(K_EMG_BACKED, false)
                            .remove(K_EMG_UNTIL).remove(K_EMG_ID).remove(K_CODE).apply();
                } else if ("REBIND_LIMIT".equals(err)) {
                    p.edit().putString(K_VERDICT, LicenseState.V_EXPIRED)
                            .putBoolean(K_OFFLINE, false).apply();
                }
                return;
            }
            // 应急码被服务端撤销：清掉本地窗口。没有这一步，应急码就是撤不掉的后门。
            String emgStatus = d.optString("emgStatus", "");
            if ("revoked".equals(emgStatus) || "unknown".equals(emgStatus)) {
                p.edit().remove(K_EMG_UNTIL).remove(K_EMG_ID).apply();
            }
            long serverTs = d.optLong("serverTs", 0L);
            long offset = serverTs > 0 ? serverTs - local : p.getLong(K_OFFSET, 0L);
            String v = mapVerdict(d.optString("verdict", LicenseState.V_NONE));
            String k = LicenseState.kind(d.optString("kind", ""));
            long exp = d.optLong("expiresAt", 0L);
            SharedPreferences.Editor e = p.edit();
            if (serverTs > 0) e.putLong(K_OFFSET, offset);
            e.putString(K_VERDICT, v)
             .putString(K_KIND, k)
             .putLong(K_EXPIRES, exp)
             .putBoolean(K_OFFLINE, false);
            // 只要服务器答了，宽限计时器就从这一刻重新起算（包括"确实到期"这种坏消息），
            // 否则一个长期离线的机器可以拿旧 lastOkAt 一直装作刚验过。
            e.putLong(K_LAST_OK, local + offset);
            // 心跳节流跟着服务器纠正后的时钟重算一次，否则设备校时后可能白等一个心跳周期
            e.putLong(K_LAST_PING, local + offset);
            if (v.equals(LicenseState.V_REVOKED)) {
                e.remove(K_EMG_UNTIL).remove(K_EMG_ID);
                // 撤销是终态：本地码留着只会让用户以为再输一次就好
                e.remove(K_CODE);
            }
            e.apply();
            // 服务器说"到期/无记录"但本地应急窗口还没走完 → 靠应急码继续可用（这正是
            // 应急码存在的意义）。注意不改 offline 标记：服务器明明答了，就不能装离线。
            long n = local + offset;
            boolean emgAlive = p.getLong(K_EMG_UNTIL, 0L) > n;
            boolean backed = !LicenseState.V_ACTIVE.equals(v)
                    && !LicenseState.V_REVOKED.equals(v) && emgAlive;
            p.edit().putBoolean(K_EMG_BACKED, backed)
                    .putString(K_VERDICT, backed ? LicenseState.V_ACTIVE : v).apply();
        } catch (Exception ignored) {
            // 响应坏了 ≠ 授权坏了：保留旧态，走离线判定
            offlineVerdict(c);
        }
    }
}

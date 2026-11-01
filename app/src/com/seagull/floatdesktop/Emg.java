package com.seagull.floatdesktop;

import java.nio.charset.Charset;

/**
 * 批次 E2：离线应急长码（纯解析 + 验签，JVM 自检覆盖解析/绑定判定）。
 *
 * 用途：车机在没有外网的山沟里、或者服务器域名挂了、或者用户不想联网时，
 * 由作者线下签发一条「贴进来就能用」的码，作为唯一允许绕过在线验证的通道。
 *
 * 纪律：
 *   · 载荷原文参与签名，端侧**先验签再信字段** —— 格式对但验签不过的串一律拒绝；
 *   · 应急码不改变授权类型（不延长年卡），只提供一个生效窗口 {@code emgUntil}；
 *   · 撤销是强否决：服务端一旦返回 revoked，应急窗口也救不回来（见
 *     {@link LicenseState#decide}）；
 *   · 首次生效时端侧会上报 emgId 记账，所以它不是失控后门（见 {@code License}）。
 *
 * 长度约 190 字符 —— 它是**粘贴**用的，不要求手打，所以不做分组美化。
 */
public final class Emg {

    /** 载荷魔数 + 版本，改格式必须同时改服务端 mint 脚本。 */
    public static final String MAGIC = "SEAGULL-EMG.v1";
    /** 整条码前缀（大小写不敏感）。 */
    public static final String PREFIX = "EMG1.";

    public static final String K_UNBOUND = "unbound72";   // 不绑机，按载荷 exp 到期
    public static final String K_BOUND_TEMP = "boundTemp";// 绑机，按载荷 exp 到期
    public static final String K_BOUND_PERM = "boundPerm";// 绑机，长期有效

    /** 应急「永久」在端侧落成一个远大于使用寿命的窗口：真实语义靠服务器记账与撤销。 */
    public static final long PERM_SENTINEL = Long.MAX_VALUE / 4;

    /**
     * 生产应急公钥（X.509 SubjectPublicKeyInfo 的 base64，单行）。
     * 由作者本机 `license/tools/gen-keys.sh` 生成，私钥永不出那台机器。
     * 换钥匙 = 换这一行 + 重新出包，旧码全部作废。
     *
     * 指纹（SHA-256 of DER，核对用）：
     *   16d6474ae6ddce6fe06b374d8662ceb7810f7120da7ca94ccb74c4c1e221ebf8
     */
    public static final String PUBLIC_KEY_SPKI =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEYZ4ZdN2e+6GneR+5iQuRvvFCA6UUjUUvTsu0EiVh0g9w"
          + "GAapXEuZBunkJ3eghkbBZh8z7WklnqgfEg45MUuoBQ==";

    /** 内置公钥是否可用：空串或解不开都算「没有」（应急通道关闭，在线验证不受影响）。 */
    public static boolean hasPublicKey() {
        if (PUBLIC_KEY_SPKI == null || PUBLIC_KEY_SPKI.trim().isEmpty()) return false;
        try {
            return keyOf(PUBLIC_KEY_SPKI) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** base64 SPKI → JCA 公钥；格式不对返回 null（调用方一律当验签失败处理）。 */
    static java.security.PublicKey keyOf(String spkiBase64) {
        try {
            byte[] der = java.util.Base64.getMimeDecoder().decode(spkiBase64);
            return java.security.KeyFactory.getInstance("EC")
                    .generatePublic(new java.security.spec.X509EncodedKeySpec(der));
        } catch (Throwable t) {
            return null;
        }
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final char SEP = '|';

    private Emg() { }

    /** 解析结果。任一字段不可信时 {@link #verify} 会返回 false，由调用方拒绝。 */
    public static final class Ticket {
        public final String emgId;
        public final String kind;
        /** 绑定指纹（大写 hex 16 位），不绑机为 null。 */
        public final String fp;
        /** 生效到的 Unix 秒；{@code boundPerm} 且未指定 exp 时用 {@link #PERM_SENTINEL}。 */
        public final long exp;
        /** 参与签名的载荷原文。 */
        public final String payload;
        /** DER 签名原始字节。 */
        public final byte[] sig;

        Ticket(String emgId, String kind, String fp, long exp, String payload, byte[] sig) {
            this.emgId = emgId;
            this.kind = kind;
            this.fp = fp;
            this.exp = exp;
            this.payload = payload;
            this.sig = sig;
        }

        /** 这条码能撑到什么时候（Unix 秒）。 */
        public long until() {
            return K_BOUND_PERM.equals(kind) && exp <= 0 ? PERM_SENTINEL : exp;
        }
    }

    /** 签发用：拼载荷原文（mint / verify 脚本与本类必须逐字节一致）。 */
    public static String payload(String emgId, String kind, String fp, long exp) {
        return MAGIC + SEP + emgId + SEP + kind + SEP
                + (fp == null || fp.isEmpty() ? "-" : fp) + SEP + exp;
    }

    /** 签发用：载荷 + 签名 → 整条码串（Python 侧 mint.py 生成的是同一形态）。 */
    public static String build(String payload, byte[] sig) {
        return PREFIX + LicenseState.base32(payload.getBytes(UTF8))
                + "." + LicenseState.base32(sig);
    }

    /**
     * 拆一条码。任何一步不合法（前缀/段数/魔数/字段数/base32/字符集/长度）都返回 null，
     * 不抛异常 —— 调用方是设置页，用户会贴进微信消息、剪贴板富文本、带换行的怪东西。
     */
    public static Ticket parse(String text) {
        if (text == null) return null;
        String s = text.trim().replaceAll("\\s+", "");
        if (s.isEmpty()) return null;
        s = s.toUpperCase(java.util.Locale.US);
        if (!s.startsWith(PREFIX)) return null;
        String body = s.substring(PREFIX.length());
        // 签名段一定在最后：载荷 base32 里不含 '.'，所以按最后一个点切最稳
        int sep = body.lastIndexOf('.');
        if (sep < 0) return null;
        String pB32 = body.substring(0, sep);
        String sB32 = body.substring(sep + 1);
        if (pB32.isEmpty() || sB32.isEmpty()) return null;
        byte[] pb = LicenseState.base32Decode(pB32);
        byte[] sb = LicenseState.base32Decode(sB32);
        if (pb == null || sb == null || pb.length == 0 || sb.length == 0) return null;
        Ticket t = parsePayload(new String(pb, UTF8), sb);
        return t;
    }

    /** 载荷原文 → Ticket（不含签名）。独立出来给自检与服务端脚本对拍用。 */
    public static Ticket parsePayload(String payload, byte[] sig) {
        if (payload == null) return null;
        String[] f = payload.split("\\|", -1);
        if (f.length != 5 || !MAGIC.equals(f[0])) return null;
        String emgId = f[1];
        String kind = f[2];
        if (emgId.isEmpty() || emgId.length() > 32) return null;
        if (!K_UNBOUND.equals(kind) && !K_BOUND_TEMP.equals(kind) && !K_BOUND_PERM.equals(kind))
            return null;
        String fp = "-".equals(f[3]) ? null : f[3];
        if (fp != null && (fp.length() != 16 || !isHex(fp))) return null;
        if (sig == null || sig.length == 0) return null;
        long exp;
        try {
            exp = Long.parseLong(f[4]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (exp < 0) return null;
        if (!K_BOUND_PERM.equals(kind) && exp <= 0) return null;   // 非永久必须带到期
        return new Ticket(emgId, kind, fp, exp, payload, sig);
    }

    /** 绑定与期限判定（验签之后才算数）。 */
    public static boolean granted(Ticket t, String deviceFp, long now) {
        if (t == null) return false;
        if (t.fp != null && !t.fp.equalsIgnoreCase(deviceFp)) return false;
        return t.until() > now;
    }

    /**
     * 验签：ECDSA P-256 / SHA256withECDSA，公钥是 base64 的 X.509 SubjectPublicKeyInfo
     * （{@code tools/gen-keys.sh} 产出的 {@code emg-spki.b64} 那一行）。
     *
     * 用 {@code java.util.Base64}（API 26+，本项目 minSdk 29）而不是 android.util ——
     * 同一份代码要在 JVM 自检里真跑一遍签名逻辑，桩类做不到。
     * 任何异常（缺公钥、平台没这个算法、DER 坏了）都归一为 false：授权路径上
     * 「不确定就拒」，但绝不能因为抛异常让桌面崩掉。
     */
    public static boolean verify(Ticket t, String spkiBase64) {
        if (t == null || spkiBase64 == null || spkiBase64.trim().isEmpty()) return false;
        try {
            java.security.PublicKey pub = keyOf(spkiBase64);
            if (pub == null) return false;
            java.security.Signature sig = java.security.Signature.getInstance("SHA256withECDSA");
            sig.initVerify(pub);
            sig.update(t.payload.getBytes(UTF8));
            return sig.verify(t.sig);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isHex(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f')))
                return false;
        }
        return true;
    }
}

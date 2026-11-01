package com.seagull.licadmin;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 管理端与 Worker 的唯一出口。
 *
 * 三条纪律（与 docs/LICENSE-PLAN §8 对齐）：
 *  1. 这里只有「服务器地址 + 管理员密码」，**没有任何 Cloudflare 令牌/R2 凭证**；
 *  2. 主域被 Cloudflare 质询或 DNS 抖动时自动退到 workers.dev，两个都不通才算失败；
 *  3. 网络调用一律在后台线程，UI 线程只做渲染。
 */
final class Api {

    static final String DEFAULT_SERVER = "https://lic.caogenfunan.me";
    static final String FALLBACK_SERVER = "https://seagull-license.caogenfunan.workers.dev";

    private static final String PREFS = "licadmin";
    private static final String K_SERVER = "server";
    private static final String K_PW = "pw";
    private static final int CONNECT_MS = 8000;
    private static final int READ_MS = 12000;

    static final class Fail extends Exception {
        final String code;
        Fail(String code, String msg) { super(msg); this.code = code; }
    }

    private Api() { }

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String server(Context c) {
        String s = sp(c).getString(K_SERVER, "");
        return s == null || s.isEmpty() ? DEFAULT_SERVER : s;
    }

    static void setServer(Context c, String s) {
        sp(c).edit().putString(K_SERVER, Fmt.server(s)).apply();
    }

    static String pw(Context c) {
        String p = sp(c).getString(K_PW, "");
        return p == null ? "" : p;
    }

    static void setPw(Context c, String p) { sp(c).edit().putString(K_PW, p).apply(); }

    static void logout(Context c) { sp(c).edit().remove(K_PW).apply(); }

    /** 管理动作，返回 data 对象（stats/issue/revoke/... 都是对象）。 */
    static JSONObject admin(Context c, String action, JSONObject body) throws Exception {
        JSONObject env = envelope(c, action, body);
        JSONObject d = env.optJSONObject("data");
        return d == null ? new JSONObject() : d;
    }

    /** list.devices / list.codes 的 data 是数组。 */
    static JSONArray adminList(Context c, String action, JSONObject body) throws Exception {
        JSONObject env = envelope(c, action, body);
        JSONArray a = env.optJSONArray("data");
        return a == null ? new JSONArray() : a;
    }

    /** export 返回的是裸 CSV，不走信封。 */
    static String exportCsv(Context c) throws Exception {
        JSONObject body = new JSONObject();
        body.put("pw", pw(c));
        Exception last = null;
        for (String base : bases(c)) {
            try {
                String text = post(base + "/api/admin/export", body.toString());
                if (text != null && !text.isEmpty() && text.indexOf('<') != 0) return text;
                last = new Fail("NOT_JSON", "服务器返回的不是 CSV");
            } catch (Exception e) {
                last = e;
            }
        }
        throw last != null ? last : new Fail("NO_ENDPOINT", "没有可用服务器");
    }

    private static JSONObject envelope(Context c, String action, JSONObject body) throws Exception {
        JSONObject b = body == null ? new JSONObject() : body;
        b.put("pw", pw(c));
        Exception last = null;
        for (String base : bases(c)) {
            try {
                String text = post(base + "/api/admin/" + action, b.toString());
                JSONObject env = new JSONObject(text);
                if (env.optBoolean("ok", false)) return env;
                throw new Fail(env.optString("err", "ERROR"),
                        env.optString("msg", env.optString("err", "出错了")));
            } catch (Fail e) {
                // 服务器明确拒绝（密码错/参数错）就别再换地址重试了
                throw e;
            } catch (Exception e) {
                last = e;
            }
        }
        throw last != null ? last : new Fail("NO_ENDPOINT", "没有可用服务器");
    }

    private static String[] bases(Context c) {
        String primary = server(c);
        if (FALLBACK_SERVER.equals(primary)) return new String[]{primary};
        return new String[]{primary, FALLBACK_SERVER};
    }

    private static String post(String url, String json) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setConnectTimeout(CONNECT_MS);
            h.setReadTimeout(READ_MS);
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            h.setRequestProperty("Accept", "application/json, text/csv");
            byte[] out = json.getBytes("UTF-8");
            h.setFixedLengthStreamingMode(out.length);
            OutputStream os = h.getOutputStream();
            os.write(out);
            os.flush();
            os.close();
            int code = h.getResponseCode();
            InputStream is = code >= 400 ? h.getErrorStream() : h.getInputStream();
            String body = read(is);
            if (body == null || body.isEmpty())
                throw new java.io.IOException("服务器没返回内容（HTTP " + code + "）");
            // Cloudflare 质询页是 HTML：用 IOException 抛出，才能让上层换备用地址。
            // （改用 Fail 会被 envelope 当成「服务器已明确拒绝」直接终止，进退两难。）
            if (body.trim().charAt(0) == '<')
                throw new java.io.IOException("被拦截页挡下（HTTP " + code + "）");
            return body;
        } finally {
            try { h.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static String read(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return bo.toString("UTF-8");
    }
}

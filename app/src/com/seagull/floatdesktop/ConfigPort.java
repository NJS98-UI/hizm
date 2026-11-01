package com.seagull.floatdesktop;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * O3 配置导出/导入。配置存档 = SharedPreferences(HomeActivity.PREFS) 全键
 * （现值只有 String/Boolean，JSON round-trip 原样保真；StringSet 走标记对象，
 * 其他类型跳过并记日志——前向保护，未来新类型落档时这里补写回分支）。
 * 纯逻辑（buildExportJson/parseImport/detachBinary）抽静态供 JVM 自检（ConfigCheck）。
 *
 * 批次 C10：用户上传的车辆图（filesDir/veh_custom.png，见 VehicleArt.customFile）不在 prefs 里，光导 JSON
 * 会「配置都在、车没了」——所以导出时以 base64 挂在 keys 的一个保留键上；导入时
 * 第一步就把它从 keys 摘干净（二进制绝不进 SharedPreferences：那是 2MB 字符串常驻
 * 内存 + 每次 save() 重抄一遍的代价），prefs 写完后它才落回文件。
 */
public final class ConfigPort {
    static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final String TAG = "ConfigPort";
    private static final String SET_MARK = "__set";
    private static final int KEEP = 5;

    /** keys 里的保留键：车辆图原文的 base64。摘出来落文件，不进 prefs。 */
    static final String VEH_IMG_KEY = "__veh_custom_png";
    /**
     * 图片原文上限 2MB：base64 膨胀 4/3 倍 ≈ 2.7MB，加上其余配置仍要在 5MB 读入
     * 上限内。导入侧已经缩到长边 1600，正常 PNG 远到不了这个数。
     */
    private static final int MAX_IMG_BYTES = 2 * 1024 * 1024;

    private ConfigPort() { }

    /* ==================== 纯函数（ConfigCheck 覆盖） ==================== */

    /** keys JSON 包 meta 壳（ts/v/commit）。 */
    public static String buildExportJson(JSONObject keys, String commit) throws Exception {
        JSONObject meta = new JSONObject();
        meta.put("ts", System.currentTimeMillis());
        meta.put("v", 2);
        meta.put("commit", commit == null ? "" : commit);
        JSONObject root = new JSONObject();
        root.put("meta", meta);
        root.put("keys", keys);
        return root.toString(2);
    }

    /** 校验并拆壳返回 keys；非法抛 IllegalArgumentException（文案用户可读）。 */
    public static JSONObject parseImport(String raw) throws Exception {
        if (raw == null) throw new IllegalArgumentException("文件是空的");
        String s = raw.trim();
        if (s.isEmpty()) throw new IllegalArgumentException("文件是空的");
        if (s.length() > MAX_BYTES) throw new IllegalArgumentException("文件超过 5MB，不像配置文件");
        JSONObject root;
        try {
            root = new JSONObject(s);
        } catch (org.json.JSONException e) {
            throw new IllegalArgumentException("文件内容不是合法的 JSON");
        }
        JSONObject meta = root.optJSONObject("meta");
        if (meta == null) throw new IllegalArgumentException("缺少 meta 段（不是海鸥桌面的配置文件？）");
        if (!meta.has("v")) throw new IllegalArgumentException("缺少版本号（不是海鸥桌面的配置文件？）");
        JSONObject keys = root.optJSONObject("keys");
        if (keys == null) throw new IllegalArgumentException("缺少 keys 段（文件内容不完整）");
        return keys;
    }

    /**
     * 把 keys 里的二进制附件摘出来（就地从 keys 删掉），返回摘下的那些。
     * 纯函数：导入侧靠它保证「附件永远到不了 SharedPreferences.Editor」。
     * 摘不下也要删干净 —— put 只在键名为 null 时抛，这里的键名是常量，兜 catch
     * 只为把 android.jar 那个 checked 签名挡在 restoreKeys 门外，不吞正常数据。
     */
    static JSONObject detachBinary(JSONObject keys) {
        JSONObject bin = new JSONObject();
        if (keys == null) return bin;
        for (String k : new String[]{VEH_IMG_KEY}) {
            Object v = keys.opt(k);
            keys.remove(k);
            if (!(v instanceof String)) continue;
            try {
                bin.put(k, (String) v);
            } catch (org.json.JSONException e) {
                return bin;
            }
        }
        return bin;
    }

    /* ==================== Android 侧 ==================== */

    /** prefs 全键打包（String/Boolean 直存，StringSet 打标记，其余跳过记日志）。 */
    public static JSONObject collectKeys(Context c) throws Exception {
        SharedPreferences sp = c.getSharedPreferences(HomeActivity.PREFS, Context.MODE_PRIVATE);
        Map<String, ?> all = sp.getAll();
        JSONObject keys = new JSONObject();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            Object v = e.getValue();
            if (v instanceof String || v instanceof Boolean || v instanceof Number) {
                keys.put(e.getKey(), v);
            } else if (v instanceof java.util.Set) {
                JSONObject m = new JSONObject();
                m.put(SET_MARK, new JSONArray((java.util.Set<?>) v));
                keys.put(e.getKey(), m);
            } else {
                RootLog.w(TAG, "导出跳过不支持的类型 key=" + e.getKey()
                        + " " + (v == null ? "null" : v.getClass().getName()), null);
            }
        }
        return keys;
    }

    /** 逐键批量写回（单次 apply，中途异常不留半档）；返回写入键数。 */
    public static int restoreKeys(Context c, JSONObject keys) {
        // 批次 C10：附件在这个唯一入口摘出来。放在最前面，保证二进制字符串
        // 不可能走到下面的 ed.putString —— 那是 2MB 常驻内存 + 每次 save() 重抄一遍。
        JSONObject bin = detachBinary(keys);
        SharedPreferences sp = c.getSharedPreferences(HomeActivity.PREFS, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        int n = 0;
        java.util.Iterator<String> it = keys.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = keys.opt(k);
            try {
                if (v instanceof String) {
                    ed.putString(k, (String) v);
                    n++;
                } else if (v instanceof Boolean) {
                    ed.putBoolean(k, (Boolean) v);
                    n++;
                } else if (v instanceof JSONObject) {
                    JSONObject m = (JSONObject) v;
                    JSONArray arr = m.optJSONArray(SET_MARK);
                    if (arr != null) {
                        java.util.Set<String> set = new java.util.HashSet<>();
                        for (int i = 0; i < arr.length(); i++) {
                            String s = arr.optString(i, null);
                            if (s != null) set.add(s);
                        }
                        ed.putStringSet(k, set);
                        n++;
                    }
                }
            } catch (Throwable t) {
                RootLog.w(TAG, "还原跳过 key=" + k, t);
            }
        }
        ed.apply();
        restoreVehImage(c, bin);
        return n;
    }

    /* ==================== 批次 C10：车辆图随档走 ==================== */

    /**
     * 导出侧：把 files/veh_custom.png 以 base64 挂到 keys 的保留键上（就地改 keys）。
     * 没图 / 太大 / 读不动都只记一行日志然后跳过 —— 配置照样能导，不该因为一张图
     * 失败就把整个导出掐掉。
     *
     * 以「文件在不在」为准，不看 vehCustomPath：恢复出厂只清配置不清文件（壁纸同款口径），
     * 那时路径空了、图还在，档里带上比丢掉好——换机后还能重新选它。
     */
    static void attachVehImage(Context c, JSONObject keys) {
        File f = VehicleArt.customFile(c);
        if (!f.isFile()) return;
        long len = f.length();
        if (len <= 0 || len > MAX_IMG_BYTES) {
            RootLog.w(TAG, "车图不随档走（" + len + " 字节，上限 " + MAX_IMG_BYTES + "）", null);
            return;
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) len);
            byte[] buf = new byte[8192];
            try (InputStream in = new FileInputStream(f)) {
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            }
            byte[] raw = bos.toByteArray();
            // 读的过程中文件被换大（重新上传）也要守住上限，别让 JSON 冲破 MAX_BYTES
            if (raw.length == 0 || raw.length > MAX_IMG_BYTES) {
                RootLog.w(TAG, "车图不随档走（读到 " + raw.length + " 字节）", null);
                return;
            }
            keys.put(VEH_IMG_KEY, Base64.encodeToString(raw, Base64.NO_WRAP));
        } catch (Throwable t) {
            RootLog.w(TAG, "车图读出失败，跳过", t);
        }
    }

    /**
     * 导入侧：保留键里的 base64 落回车图文件。档里没有这个键就什么都不做
     * （不清空现有图——导入一份没带图的旧档，车还应该在）。
     */
    static void restoreVehImage(Context c, JSONObject bin) {
        String b64 = bin == null ? null : bin.optString(VEH_IMG_KEY, null);
        if (b64 == null || b64.isEmpty()) return;
        try {
            byte[] raw = Base64.decode(b64, Base64.NO_WRAP);
            if (raw == null || raw.length == 0 || raw.length > MAX_IMG_BYTES) {
                RootLog.w(TAG, "档内车图尺寸不对，保持原图", null);
                return;
            }
            // 先验解得开：坏图直接落盘会盖掉原车图，回退链还蒙在鼓里，不如不写
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) {
                RootLog.w(TAG, "档内车图解不开，保持原图", null);
                return;
            }
            // 原地换图 = 覆盖，用 RootLog 轮转那套 tmp→delete→rename，
            // 半途崩了也不会留下截断的 PNG
            File f = VehicleArt.customFile(c);
            File tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(raw);
            }
            if (!f.delete() || !tmp.renameTo(f)) {
                tmp.delete();
                RootLog.w(TAG, "车图落盘失败，保持原图", null);
                return;
            }
            VehicleArt.forget();
            RootLog.i(TAG, "车图已还原 " + o.outWidth + "×" + o.outHeight);
        } catch (Throwable t) {
            RootLog.w(TAG, "车图还原失败，保持原图", t);
        }
    }

    /** 导出：写 files/export/（保留 KEEP 份轮转），返回文件或 null。 */
    public static File exportTo(Context c, String commit) throws Exception {
        File dir = new File(c.getFilesDir(), "export");
        if (!dir.isDirectory() && !dir.mkdirs()) return null;
        File f = new File(dir, "seagull-config-"
                + android.text.format.DateFormat.format("yyyyMMdd-HHmmss", System.currentTimeMillis())
                + ".json");
        JSONObject keys = collectKeys(c);
        attachVehImage(c, keys);   // 批次 C10：车图跟着档走
        String json = buildExportJson(keys, commit);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        rotate(dir);
        return f;
    }

    private static void rotate(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null || fs.length <= KEEP) return;
        java.util.Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int over = fs.length - KEEP;
        for (int i = 0; i < fs.length && over > 0; i++) {
            if (fs[i].isFile() && fs[i].delete()) over--;
        }
    }

    /**
     * 导入：读流（≤5MB）→ 校验拆壳 → 批写回（含车图落盘）→ bumpCfg。
     * 返回错误文案，null=成功。批次 C10 起档里可能带几 MB 的 base64，
     * 调用方必须在后台线程跑（设置页 cfg-import 线程），别在主线程读盘。
     */
    public static String importFrom(Context c, android.net.Uri uri) {
        try {
            // 批次 XN8 修 P1：原实现 8KB 分块逐块 new String(UTF_8)——中文（3 字节）
            // 恰落块边界必被拦腰截断，前块尾 + 后块头各产生一个 U+FFFD，JSON 仍合法
            // 但昵称/目录名/lrc 路径静默变乱码。改为字节读全再一次解码。
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            try (InputStream in = c.getContentResolver().openInputStream(uri)) {
                if (in == null) return "文件读不出来";
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_BYTES) return "文件超过 5MB，不像配置文件";
                    all.write(buf, 0, n);
                }
            }
            String json = new String(all.toByteArray(), StandardCharsets.UTF_8);
            JSONObject keys = parseImport(json);
            int n = restoreKeys(c, keys);
            LauncherModel.bumpCfg();
            // 批次 X：备份里的 mirror_pkgN 是直写盘的 —— PipBoard 的槽位缓存
            // 得刷新，否则「重启桌面」（同进程 CLEAR_TASK）读到的还是旧绑定
            PipBoard.refreshPkgCache(c);
            RootLog.i(TAG, "导入完成 keys=" + n);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        } catch (Throwable t) {
            RootLog.w(TAG, "导入失败", t);
            return "导入失败：" + t.getMessage();
        }
    }

    /** 分享导出文件（content:// + FLAG_GRANT_READ，APK 更新同款链路）。 */
    public static void share(Context c, File f) {
        android.net.Uri u = SeagullFileProvider.uriFor(c, f);
        if (u == null) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_STREAM, u);
        i.putExtra(Intent.EXTRA_SUBJECT, "海鸥桌面配置");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        c.startActivity(Intent.createChooser(i, "导出配置"));
    }
}

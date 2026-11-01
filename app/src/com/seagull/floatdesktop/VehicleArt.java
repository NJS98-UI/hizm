package com.seagull.floatdesktop;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 批次 C4：车辆图的取数与导入 —— 「三级回退」在 Android 侧的唯一入口。
 *
 * 回退链本身（CUSTOM → PRESET → DRAW）是纯逻辑，住在 {@link CarHomeCfg#resolve}，
 * 由 CarHomeCheck 钉死；本类只做三件必须碰框架的事：
 *   1. 探针：预设图到底在不在（APK 内 assets/veh ∪ 用户可投图的 filesDir/veh）；
 *   2. 解码：按目标长边采样，单条缓存（键含 mtime，原地换图立刻生效）；
 *   3. 导入：SAF 选来的图校验 + 等比缩到合理尺寸，落到 app 私有目录。
 *
 * 为什么预设要留一个「用户可投图」的目录：车机装好之后不再重新打包是常态，
 * filesDir/veh/&lt;id&gt;.png 让车主能覆盖同名预设、也能不改代码就加车（用户目录优先于 assets）。
 *
 * 线程：load() 在绘制路径上调用，靠采样 + 缓存把成本压到和壁纸同量级；
 * importImage() 是全量读写，调用方必须丢后台线程（对齐审计 M1 的壁纸导入）。
 */
final class VehicleArt {

    private VehicleArt() { }

    private static final String TAG = "SeagullVeh";

    /** 内置预设目录（assets/veh/<id>.png|webp）。 */
    static final String ASSET_DIR = "veh";
    /** 用户上传图的落盘文件名（vehCustomPath 指到这里）。 */
    static final String CUSTOM_FILE = "veh_custom.png";

    /** 导入下限：短边小于它就是缩略图，放大到车上只会糊成一团。 */
    static final int MIN_SIDE = 200;
    /** 导入上限：长边超过就等比缩，座舱屏最宽也就这个量级，原图留着白占内存。 */
    static final int MAX_SIDE = 1600;

    /** assets 里的图不是文件路径，引用串用它做前缀分流。 */
    private static final String ASSET = "asset:";

    private static final String[] EXTS = {"png", "webp"};

    static File userPresetDir(Context c) {
        return new File(c.getFilesDir(), ASSET_DIR);
    }

    static File customFile(Context c) {
        return new File(c.getFilesDir(), CUSTOM_FILE);
    }

    /** id → 设置页上给人看的名字（素材按可读 id 命名即可，没选过就是「未选」）。 */
    static String label(String id) {
        if (id == null || id.isEmpty()) return "未选";
        return id.replace('_', ' ').replace('-', ' ');
    }

    /** 预设探针：用户目录 ∪ assets。回退链只认这一个组合。 */
    static CarHomeCfg.Has presets(final Context c) {
        return CarHomeCfg.any(CarHomeCfg.inDir(userPresetDir(c)), id -> assetIds(c).contains(id));
    }

    /** 可选预设 id（用户目录 ∪ assets，去重、已白名单化）。设置页车库用它。 */
    static List<String> ids(Context c) {
        Set<String> all = new LinkedHashSet<>(assetIds(c));
        String[] f = userPresetDir(c).list();
        if (f != null) {
            for (String n : f) {
                String id = stripExt(n);
                if (id != null && CarHomeCfg.safeName(id) != null) all.add(id);
            }
        }
        return new ArrayList<>(all);
    }

    /* ==================== 解码 ==================== */

    private static String cacheKey;
    private static Bitmap cacheBmp;

    /**
     * 取当前配置对应的车辆位图。返回 null = 走自绘剪影（DRAW 那一档，或图临时坏了）。
     * px = 长边目标像素，按 2 倍留量采样：既不让 4K 原图进内存，放大时也不糊。
     *
     * 这条路径是 onDraw 每帧都要走的，所以「该用哪张图」这个结论必须缓存（见 Probe）。
     */
    static Bitmap load(Context c, LauncherModel m, int px) {
        if (px <= 0) return null;
        Probe p = probe;
        if (p == null || !p.matches(m, px)) {
            p = look(c, m, px);
            probe = p;
        }
        if (p.key == null) return null;      // DRAW，或探针说有、真取却没了：落自绘，绝不抛
        synchronized (VehicleArt.class) {
            if (p.key.equals(cacheKey) && cacheBmp != null && !cacheBmp.isRecycled()) return cacheBmp;
        }
        int[] wh = measure(c, p.ref, null);
        if (wh[0] <= 0 || wh[1] <= 0) return null;
        Bitmap b = decode(c, p.ref, null, sampleFor(Math.max(wh[0], wh[1]), px));
        if (b == null) return null;
        b = postProcess(c, b, m);
        synchronized (VehicleArt.class) {
            cacheKey = p.key;
            cacheBmp = b;
        }
        return b;
    }

    /**
     * 上一帧的取数结论（批次 C 第 4 轮复盘补）。
     *
     * 为什么非缓存不可：驻车页每帧都会走到 load()，而「这台车现在该用哪张图」只由
     * 六个配置值决定；逐帧重算就是逐帧付 — File.canRead 若干次（stat 系统调用）
     * + assets 清单整份复制成一个新 Set + 三个探针 lambda + 一次长字符串拼接。
     * 翻页动画、借面 invalidate 都在这儿插花，帧预算就是这么没的。
     * 命中时整块复用，六项里任何一项变了（含 px 随视图尺寸变）才重新 look()。
     * 代价：拿 adb 直接换掉 filesDir/veh 里的同名图不会被立刻发现（以前每帧 stat 才碰巧兜住），
     * 换图走设置页/导入就正常，纯开发动作重启桌面即可。
     */
    private static final class Probe {
        final boolean custom, trim, keyWhite, featherOn;
        final String path, preset;
        final int keyTh, featherDp, px;
        final CarHomeCfg.VehSrc src;
        final String ref;
        final String key;              // null = 这一帧该自绘，别再问第二遍

        Probe(LauncherModel m, int px, CarHomeCfg.VehSrc src, String ref, String key) {
            this.custom = m.vehImageMode == LauncherModel.VehImageMode.CUSTOM;
            this.path = m.vehCustomPath == null ? "" : m.vehCustomPath;
            this.preset = m.vehPreset == null ? "" : m.vehPreset;
            this.trim = m.vehTrimAlpha;
            this.keyWhite = m.vehKeyWhite;
            this.keyTh = m.vehKeyTh;
            this.featherOn = m.vehFeatherOn;
            this.featherDp = m.vehFeatherDp;
            this.px = px;
            this.src = src;
            this.ref = ref;
            this.key = key;
        }

        boolean matches(LauncherModel m, int wantPx) {
            return wantPx == px
                    && (m.vehImageMode == LauncherModel.VehImageMode.CUSTOM) == custom
                    && path.equals(m.vehCustomPath == null ? "" : m.vehCustomPath)
                    && preset.equals(m.vehPreset == null ? "" : m.vehPreset)
                    && trim == m.vehTrimAlpha && keyWhite == m.vehKeyWhite && keyTh == m.vehKeyTh
                    && featherOn == m.vehFeatherOn && featherDp == m.vehFeatherDp;
        }
    }

    private static volatile Probe probe;

    /** 真的问一遍：该用哪张图、图在不在、有没有被换过。每帧只在该付这一次的时候付。 */
    private static Probe look(Context c, LauncherModel m, int px) {
        CarHomeCfg.VehSrc src = CarHomeCfg.resolve(
                m.vehImageMode == LauncherModel.VehImageMode.CUSTOM,
                m.vehCustomPath, m.vehPreset, presets(c));
        if (src == CarHomeCfg.VehSrc.DRAW) return new Probe(m, px, src, null, null);
        String ref = src == CarHomeCfg.VehSrc.CUSTOM ? m.vehCustomPath : presetRef(c, m.vehPreset);
        if (ref == null) return new Probe(m, px, src, null, null);
        long mtime = ref.startsWith(ASSET) ? 0L : new File(ref).lastModified();
        return new Probe(m, px, src, ref, src + "|" + ref + "|" + px + "|" + mtime + postKey(m));
    }

    /** 后处理开关也进缓存键：调完滑杆不必记得 forget，下一帧就会重算。 */
    private static String postKey(LauncherModel m) {
        return "|" + (m.vehTrimAlpha ? "T" : "")
                + (m.vehKeyWhite ? "K" + m.vehKeyTh : "")
                + (m.vehFeatherOn ? "F" + m.vehFeatherDp : "");
    }

    /**
     * 换图 / 清图后强制丢缓存：连「该用哪张图」的每帧结论一起作废，下一帧才会重新 look()。
     *
     * 只丢引用、不 recycle —— 与 Wallpaper 的缓存同一口径（"同一位图实例只读共享，
     * 调用方不做 recycle"）。本方法会从后台线程调进来（SAF 导入、批次 C10 的配置
     * 导入都在 worker 线程），而 onDraw 可能正拿着这一张画；回收别人正在画的位图
     * 就是 "Canvas: trying to use a recycled bitmap" 崩桌面。旧张交给 GC。
     */
    static void forget() {
        probe = null;      // 先废掉「该用哪张图」的结论，再丢位图：反了会让下一帧拿旧图路径配新位图
        synchronized (VehicleArt.class) {
            cacheKey = null;
            cacheBmp = null;
        }
    }

    /** 逐像素加工的内存护栏：4M 像素以上只解码不加工（导入侧已缩到 1600，正常到不了）。 */
    private static final long MAX_POST_PIXELS = 4_000_000L;

    /**
     * 按配置加工位图（批次 C5）：白底转透明 → 裁透明边 → 边缘羽化。
     *
     * 顺序不能换：先抠白才有真正的包围盒可裁（否则白底本身就是内容，裁了等于没裁）；
     * 裁完再羽化，羽化才作用在车的外沿上（作用在原画布边上等于白做）。
     * 三个开关全关时原图直接返回，一次像素搬运都不做。
     */
    private static Bitmap postProcess(Context c, Bitmap src, LauncherModel m) {
        int fe = m.vehFeatherOn
                ? Math.round(m.vehFeatherDp * c.getResources().getDisplayMetrics().density) : 0;
        if (!m.vehTrimAlpha && !m.vehKeyWhite && fe <= 0) return src;
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0 || (long) w * h > MAX_POST_PIXELS) {
            Log.w(TAG, "车辆图太大或尺寸异常，跳过后处理: " + w + "x" + h);
            return src;
        }
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        if (m.vehKeyWhite) VehImage.keyWhite(px, m.vehKeyTh);
        VehImage.Box bx = m.vehTrimAlpha ? VehImage.alphaBox(px, w, h) : null;
        int[] out = bx == null ? px : VehImage.crop(px, w, bx);
        int ow = bx == null ? w : bx.w, oh = bx == null ? h : bx.h;
        if (fe > 0) VehImage.feather(out, ow, oh, fe);
        Bitmap r;
        try {
            r = Bitmap.createBitmap(out, 0, ow, ow, oh, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            Log.w(TAG, "加工后的位图建不出来，用原图", t);
            return src;
        }
        src.recycle();          // 解码图已经搬进 int[]，不留两份
        return r;
    }

    /** 预设图的实际引用：用户目录优先，其次 assets；都没有返回 null。 */
    private static String presetRef(Context c, String id) {
        String safe = CarHomeCfg.safeName(id);
        if (safe == null) return null;
        File dir = userPresetDir(c);
        for (String ext : EXTS) {
            File f = new File(dir, safe + "." + ext);
            if (f.isFile() && f.length() > 0) return f.getAbsolutePath();
        }
        for (String ext : EXTS) {
            String n = safe + "." + ext;
            if (assetFiles(c).contains(n)) return ASSET + ASSET_DIR + "/" + n;
        }
        return null;
    }

    /** inSampleSize 只能是 2 的整数倍：留 2 倍余量，既省内存又经得起 vehScale 放大。 */
    private static int sampleFor(int longSide, int px) {
        int sample = 1;
        while (longSide / sample > px * 2) sample *= 2;
        return sample;
    }

    /* ==================== 导入 ==================== */

    /**
     * 把 SAF 选来的图校验 + 等比缩到 {@link #MAX_SIDE} 以内，落到 filesDir/veh_custom.png。
     * 返回 null = 成功；否则是给用户看的中文原因（调用方 toast，成功后才写 model 路径）。
     *
     * 校验只拦「一定会翻车」的三条：读不出、太小、比例离谱。亮不亮、像不像车是主观判断，
     * 交给预览页自己看 —— 自动误判一台车比让用户重选一次更烦（批次 C 的取舍）。
     */
    static String importImage(Context c, Uri uri) {
        if (uri == null) return "没选中图片";
        int[] wh = measure(c, null, uri);
        if (wh[0] <= 0 || wh[1] <= 0) return "这张图打不开，换一张试试";
        int w = wh[0], h = wh[1];
        if (Math.min(w, h) < MIN_SIDE) return "图太小了（" + w + "×" + h + "），换一张清晰的车辆侧面图";
        float ar = w / (float) h;
        if (ar > 8f || ar < 0.125f) return "图片比例太偏（" + w + "×" + h + "），要一张车辆的侧面图";

        Bitmap raw = decode(c, null, uri, sampleFor(Math.max(w, h), MAX_SIDE));
        if (raw == null) return "这张图解不开，换一张试试";
        try {
            // inSampleSize 只有 2 的整数倍，长边可能还超一点，再精确等比缩一次
            float k = Math.min(1f, MAX_SIDE / (float) Math.max(raw.getWidth(), raw.getHeight()));
            Bitmap img = k < 1f ? Bitmap.createScaledBitmap(raw,
                    Math.round(raw.getWidth() * k), Math.round(raw.getHeight() * k), true) : raw;
            try {
                File f = customFile(c);
                try (FileOutputStream out = new FileOutputStream(f)) {
                    if (!img.compress(Bitmap.CompressFormat.PNG, 95, out)) {
                        f.delete();
                        return "保存失败，存储空间可能不够";
                    }
                } catch (Throwable t) {
                    f.delete();
                    return "保存失败：" + t.getMessage();
                }
            } finally {
                if (img != raw) img.recycle();
            }
            forget();
            return null;
        } finally {
            if (!raw.isRecycled()) raw.recycle();
        }
    }

    /* ==================== 三种来源共用一条解码通道 ==================== */

    /**
     * 打开图：ref 为 "asset:…" 走 assets，普通 ref 走文件，uri 走 ContentResolver。
     * ref 与 uri 恰好给一个；读不到返回 null，不抛。
     */
    private static InputStream open(Context c, String ref, Uri uri) {
        try {
            if (uri != null) return c.getContentResolver().openInputStream(uri);
            if (ref.startsWith(ASSET)) return c.getAssets().open(ref.substring(ASSET.length()));
            return new FileInputStream(ref);
        } catch (Throwable t) {
            Log.w(TAG, "车辆图打不开: " + (uri != null ? uri : ref), t);
            return null;
        }
    }

    /** 只量尺寸（不解图）：{宽, 高}，读不到返回 {0,0}。 */
    private static int[] measure(Context c, String ref, Uri uri) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = open(c, ref, uri)) {
            if (in != null) BitmapFactory.decodeStream(in, null, o);
        } catch (Throwable t) {
            Log.w(TAG, "车辆图量尺寸失败", t);
        }
        return new int[]{Math.max(0, o.outWidth), Math.max(0, o.outHeight)};
    }

    /** 按 sample 解一张位图；失败返回 null。 */
    private static Bitmap decode(Context c, String ref, Uri uri, int sample) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        try (InputStream in = open(c, ref, uri)) {
            return in == null ? null : BitmapFactory.decodeStream(in, null, o);
        } catch (Throwable t) {
            Log.w(TAG, "车辆图解码失败", t);
            return null;
        }
    }

    /* ==================== assets 清单 ==================== */

    /** APK 内容运行期不变，所以目录只列一次（原始文件名，扩展名留给 presetRef 判）。 */
    private static volatile Set<String> assetFiles;

    private static Set<String> assetFiles(Context c) {
        Set<String> s = assetFiles;
        if (s != null) return s;
        s = new LinkedHashSet<>();
        try {
            String[] names = c.getAssets().list(ASSET_DIR);
            if (names != null) {
                for (String n : names) if (n != null) s.add(n);
            }
        } catch (Throwable t) {
            Log.w(TAG, "列 " + ASSET_DIR + " 目录失败", t);
        }
        assetFiles = s;
        return s;
    }

    /** assets 里有哪些预设 id（去扩展名、丢掉 .gitkeep 这类杂项）。 */
    private static Set<String> assetIds(Context c) {
        Set<String> out = new LinkedHashSet<>();
        for (String n : assetFiles(c)) {
            String id = stripExt(n);
            if (id != null) out.add(id);
        }
        return out;
    }

    /** a.webp / a.png → a；隐藏文件和别的扩展名不收（.gitkeep 不算一台车）。 */
    private static String stripExt(String name) {
        if (name == null || name.isEmpty() || name.charAt(0) == '.') return null;
        int d = name.lastIndexOf('.');
        if (d <= 0 || d == name.length() - 1) return null;
        String ext = name.substring(d + 1).toLowerCase(Locale.ROOT);
        for (String e : EXTS) if (e.equals(ext)) return name.substring(0, d);
        return null;
    }
}

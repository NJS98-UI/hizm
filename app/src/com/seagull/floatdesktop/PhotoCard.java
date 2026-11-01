package com.seagull.floatdesktop;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * 批次 D2：右上卡片区「相册」卡。
 *
 * 图片来源只有一处：app 私有目录 files/photos（导入走系统 ACTION_OPEN_DOCUMENT，
 * 和壁纸同一套路径 —— 不碰 MANAGE_EXTERNAL_STORAGE，真机上零权限弹窗）。
 * 轮播：可见时 5 秒一张，点击立即下一张，长按弹卡片区菜单（导入/清空）。
 *
 * 内存纪律：同一时刻只持有一张位图（解码按目标宽度 2 的幂次降采样），换图先
 * 换引用再回收旧的；卡片不可见即停轮播、不留 Handler 定时器。
 */
public final class PhotoCard extends FrameLayout {

    /** 导入图片的 Activity 结果码（HomeActivity.onActivityResult 转发给卡片区）。 */
    public static final int REQ_PICK = 0x5E92;
    private static final long STEP_MS = 5000L;
    /** 卡片高度（navHost 会更高，但相册按 4:3 取一屏最舒服的一块）。 */
    private static final int HEIGHT_DP = 118;

    private final ImageView img;
    private final TextView empty;
    private final TextView count;
    private final Handler ui = new Handler();
    private final Runnable step = this::advance;

    private File[] files = new File[0];
    private int idx;
    private boolean active;
    private Bitmap cur;

    public PhotoCard(Activity act) {
        super(act);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6101418);
        bg.setCornerRadius(dp(act, 12));
        setBackground(bg);

        img = new ImageView(act);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        addView(img, new LayoutParams(-1, dp(act, HEIGHT_DP)));

        empty = new TextView(act);
        empty.setText("相册为空\n长按卡片导入图片");
        empty.setTextColor(0x99FFFFFF);
        empty.setTextSize(12);
        empty.setGravity(Gravity.CENTER);
        addView(empty, new LayoutParams(-1, dp(act, HEIGHT_DP)));

        count = new TextView(act);
        count.setTextColor(0xCCFFFFFF);
        count.setTextSize(11);
        count.setPadding(dp(act, 6), dp(act, 2), dp(act, 6), dp(act, 2));
        GradientDrawable cb = new GradientDrawable();
        cb.setColor(0x66000000);
        cb.setCornerRadius(dp(act, 6));
        count.setBackground(cb);
        LayoutParams clp = new LayoutParams(-2, -2,
                Gravity.BOTTOM | Gravity.RIGHT);
        clp.setMargins(0, 0, dp(act, 8), dp(act, 8));
        addView(count, clp);

        setOnClickListener(v -> advance());
        reload(false);   // 构造只清点，不解码（卡片没显示时不占内存）
    }

    /** 相册目录（导入/清理/读取共用一处口径）。 */
    public static File dir(Context c) {
        File d = new File(c.getFilesDir(), "photos");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 卡片区显示本卡时为真：起停 5 秒轮播。 */
    public void setActive(boolean on) {
        if (active == on) return;
        active = on;
        if (on) {
            reload(true);
            schedule();
        } else {
            ui.removeCallbacks(step);
        }
    }

    /** 系统选图回调：拷进私有目录后立刻显示新图。 */
    public boolean onActivityResult(int req, int res, Intent data) {
        if (req != REQ_PICK) return false;
        if (res != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        boolean ok = importFrom(data.getData());
        android.widget.Toast.makeText(getContext(),
                ok ? "已导入相册卡片" : "导入失败", android.widget.Toast.LENGTH_SHORT).show();
        reload(true);
        if (ok && files.length > 0) showIndex(files.length - 1);
        return true;
    }

    /** 导入：流式拷贝到 files/photos（半截文件不留盘）。 */
    public boolean importFrom(Uri uri) {
        return importTo(getContext(), uri);
    }

    /** 导入本体（设置页也走这一处，口径只此一份）。 */
    public static boolean importTo(Context c, Uri uri) {
        if (c == null || uri == null) return false;
        File f = new File(dir(c), System.currentTimeMillis() + ".jpg");
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) return false;
            try (FileOutputStream out = new FileOutputStream(f)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        } catch (Throwable t) {
            f.delete();
            return false;
        }
        return true;
    }

    /** 已导入张数（设置页文案用）。 */
    public static int countOf(Context c) {
        File[] all = dir(c).listFiles();
        if (all == null) return 0;
        int n = 0;
        for (File f : all) if (f.isFile() && f.length() > 0 && image(f)) n++;
        return n;
    }

    /** 卡片正在显示时重读目录（设置页导入完回来立刻看到新图）。 */
    public void refreshIfActive() {
        if (!active) return;
        reload(true);
        schedule();
    }

    /** 清空相册（文件全删，位图回收）。 */
    public void clearAll() {
        ui.removeCallbacks(step);
        File[] all = dir(getContext()).listFiles();
        if (all != null) for (File f : all) f.delete();
        files = new File[0];
        showIndex(0);
        if (active) schedule();
    }

    public int count() {
        return files.length;
    }

    /* ------------------------- 轮播 ------------------------- */

    private void schedule() {
        ui.removeCallbacks(step);
        if (active && files.length > 1) ui.postDelayed(step, STEP_MS);
    }

    private void advance() {
        if (files.length == 0) return;
        showIndex(idx + 1);
        schedule();
    }

    /** 重读目录（导入/删除后调）。文件名是毫秒时间戳，字典序即时间序。 */
    private void reload(boolean render) {
        File[] all = dir(getContext()).listFiles();
        List<File> keep = new ArrayList<>();
        if (all != null) {
            Arrays.sort(all, Comparator.comparing(File::getName));
            for (File f : all) {
                if (f.isFile() && f.length() > 0 && image(f)) keep.add(f);
            }
        }
        files = keep.toArray(new File[0]);
        if (render) {
            showIndex(Math.min(idx, Math.max(0, files.length - 1)));
        } else if (files.length == 0) {
            empty.setVisibility(VISIBLE);
            count.setVisibility(GONE);
        } else {
            empty.setVisibility(GONE);
            count.setText("1/" + files.length);
            count.setVisibility(VISIBLE);
        }
    }

    private static boolean image(File f) {
        String n = f.getName().toLowerCase(java.util.Locale.US);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".webp") || n.endsWith(".bmp");
    }

    private void showIndex(int i) {
        if (files.length == 0) {
            img.setImageDrawable(null);
            Bitmap old = cur;
            cur = null;
            if (old != null) old.recycle();
            empty.setVisibility(VISIBLE);
            count.setVisibility(GONE);
            return;
        }
        idx = ((i % files.length) + files.length) % files.length;
        Bitmap b = decode(files[idx], dp(getContext(), 640));
        if (b != null) {
            Bitmap old = cur;
            cur = b;
            img.setImageBitmap(b);
            if (old != null && old != b && !old.isRecycled()) old.recycle();
        }
        empty.setVisibility(GONE);
        count.setText((idx + 1) + "/" + files.length);
        count.setVisibility(VISIBLE);
    }

    /** 按目标宽度降采样解码（CENTER_CROP 由 ImageView 裁，不解全图）。 */
    private static Bitmap decode(File f, int targetPx) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= targetPx) sample *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), d);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }
}

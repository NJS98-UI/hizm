package com.seagull.floatdesktop;

/**
 * 自检：批次 C12 抽出来的摆位算法 BlockPlace（壁纸页七块 + 驻车页四块共用）。
 *
 * 为什么值得钉：这套式子在批次 CI 之前抄过一遍（每块一份 placeXxx/nudgeXxx/saveXxxPos），
 * 抄出来的差别肉眼看不出来、真机上看得出来 —— 「重启后块跑出屏幕」「换字号往上跳」
 * 全是这类式子里少一个 Math.max 或多一个取整造成的。现在两个页面共用一份，
 * 那就把这份的边界一次钉死：夹取、非法入参、取整、往返一致。
 *
 * 跑法（纯 JVM）：
 *   mkdir -p /tmp/bpc && javac -encoding UTF-8 -d /tmp/bpc \
 *     app/src/com/seagull/carlauncher/BlockPlace.java app/selfcheck/BlockPlaceCheck.java
 *   java -ea -cp /tmp/bpc com.seagull.floatdesktop.BlockPlaceCheck
 */
public class BlockPlaceCheck {

    private static int n = 0;

    private static final int PW = 1000, PH = 600, CW = 200, CH = 100, INSET = 8;

    public static void main(String[] args) {
        /* ---- 1. place：x = 中点比例，y = 顶边比例 ---- */
        int[] c = BlockPlace.place(PW, PH, CW, CH, 0.5f, 0.5f, INSET);
        eq("正中：left = 500 - 100", c[0], 400);
        eq("正中：top = 600 x 0.5", c[1], 300);

        c = BlockPlace.place(PW, PH, CW, CH, 0f, 0f, INSET);
        eq("左上角越界 → 夹到 inset", c[0] + "," + c[1], INSET + "," + INSET);

        c = BlockPlace.place(PW, PH, CW, CH, 1f, 1f, INSET);
        eq("右下角越界 → 夹到右下 inset",
                c[0] + "," + c[1], (PW - CW - INSET) + "," + (PH - CH - INSET));

        c = BlockPlace.place(PW, PH, CW, CH, -3f, 9f, INSET);
        eq("脏比例（负 / 大于 1）不抛，照样夹住",
                c[0] + "," + c[1], INSET + "," + (PH - CH - INSET));

        c = BlockPlace.place(PW, PH, CW, CH, 0.25f, 0.25f, 0);
        eq("inset=0 时允许贴边", c[0] + "," + c[1], 150 + "," + 150);

        /* ---- 2. place：子块比父容器大（小屏 + 特大字号）---- */
        c = BlockPlace.place(100, 100, 500, 500, 0.5f, 0.5f, INSET);
        eq("子比父大：横向退化成贴 inset", c[0], INSET);
        eq("子比父大：纵向退化成贴 inset", c[1], INSET);
        c = BlockPlace.place(100, 100, 500, 500, 0f, 1f, INSET);
        eq("子比父大：任何比例都只剩一个落点", c[0] + "," + c[1], INSET + "," + INSET);

        /* ---- 3. place：非法父尺寸 ---- */
        eq("父宽 0（还没测量）→ null", BlockPlace.place(0, PH, CW, CH, .5f, .5f, INSET), null);
        eq("父高负 → null", BlockPlace.place(PW, -1, CW, CH, .5f, .5f, INSET), null);
        c = BlockPlace.place(PW, PH, -1, -1, 0.5f, 0.5f, INSET);
        eq("子尺寸未测量（-1）按 0 算，不抛", c[0] + "," + c[1], 500 + "," + 300);

        /* ---- 4. nudge：增量与夹取 ---- */
        c = BlockPlace.nudge(PW, PH, CW, CH, 400, 300, 12.4f, -30.6f, INSET);
        eq("拖动：dx 取整", c[0], 412);
        eq("拖动：dy 取整（-30.6 → -31）", c[1], 269);
        c = BlockPlace.nudge(PW, PH, CW, CH, 400, 300, 99999f, -99999f, INSET);
        eq("往右猛拖 → 夹在右边，不飞出去", c[0], PW - CW - INSET);
        eq("往上猛拖 → 夹在上边", c[1], INSET);
        c = BlockPlace.nudge(0, 0, CW, CH, 400, 300, 50f, 50f, INSET);
        eq("父尺寸非法：原值返回，不写负坐标", c[0] + "," + c[1], 400 + "," + 300);
        c = BlockPlace.nudge(100, 100, 500, 500, 400, 300, 10f, 10f, INSET);
        eq("子比父大时拖动也钉死在 inset", c[0] + "," + c[1], INSET + "," + INSET);

        /* ---- 5. save：往返一致 ---- */
        float[] r = BlockPlace.save(PW, PH, CW, CH, 400, 300);
        eq("往返：x = (400 + 100) / 1000", r[0], 0.5f);
        eq("往返：y = 300 / 600", r[1], 0.5f);
        r = BlockPlace.save(PW, PH, CW, CH, INSET, PH - CH - INSET);
        check(Math.abs(r[0] - (INSET + CW / 2f) / PW) < 1e-6f, "往返：贴左 → x = (inset+半宽)/页宽");
        check(Math.abs(r[1] - (float) (PH - CH - INSET) / PH) < 1e-6f, "往返：贴右下 → y 顶边比例");
        eq("父宽 0 → null（不写脏比例）", BlockPlace.save(0, PH, CW, CH, 400, 300), null);
        eq("父高 0 → null", BlockPlace.save(PW, 0, CW, CH, 400, 300), null);

        int[] p1 = BlockPlace.place(PW, PH, CW, CH, 0.33f, 0.41f, INSET);
        float[] back = BlockPlace.save(PW, PH, CW, CH, p1[0], p1[1]);
        check(Math.abs(back[0] - 0.33f) < 0.002f, "place→save 往返误差 < 0.2%");
        check(Math.abs(back[1] - 0.41f) < 0.002f, "place→save 纵向往返误差 < 0.2%");

        /* ---- 6. 单调性与幂等：摆位不许自己抖 ---- */
        int prev = -1;
        boolean mono = true;
        for (int i = 0; i <= 100; i++) {
            int[] q = BlockPlace.place(PW, PH, CW, CH, i / 100f, 0.5f, INSET);
            if (q[0] < prev) mono = false;
            prev = q[0];
        }
        check(mono, "x 比例递增 → left 必须单调不减");
        int[] a1 = BlockPlace.place(PW, PH, CW, CH, 0.7f, 0.2f, INSET);
        int[] a2 = BlockPlace.place(PW, PH, CW, CH, 0.7f, 0.2f, INSET);
        eq("同一比例摆两次必须同一个落点（幂等，否则每秒 tick 都在 requestLayout）",
                a1[0] + "," + a1[1], a2[0] + "," + a2[1]);
        int[] a3 = BlockPlace.nudge(PW, PH, CW, CH, a1[0], a1[1], 0f, 0f, INSET);
        eq("零位移拖动不改位置", a3[0] + "," + a3[1], a1[0] + "," + a1[1]);

        /* ---- 7. 车机常见分辨率：整屏跑一遍不越界 ---- */
        int[][] screens = {{1920, 1080}, {1280, 720}, {2560, 1440}, {800, 480}};
        boolean inside = true;
        for (int[] sc : screens) {
            for (int i = 0; i <= 20; i++) {
                for (int j = 0; j <= 20; j++) {
                    int[] q = BlockPlace.place(sc[0], sc[1], 300, 120, i / 20f, j / 20f, 8);
                    if (q[0] < 8 || q[1] < 8
                            || q[0] + 300 > sc[0] - 8 || q[1] + 120 > sc[1] - 8) inside = false;
                }
            }
        }
        check(inside, "四档车机分辨率 x 441 个摆位点全部留在页内（含 8dp 边距）");

        System.out.println("BlockPlaceCheck OK (" + n + " 项)");
    }

    private static void eq(String label, Object got, Object want) {
        n++;
        if (!String.valueOf(got).equals(String.valueOf(want))) {
            throw new AssertionError("BlockPlaceCheck 失败: " + label + " → " + got + " != " + want);
        }
    }

    private static void check(boolean ok, String what) {
        n++;
        if (!ok) throw new AssertionError("BlockPlaceCheck 失败: " + what);
    }
}

package com.seagull.floatdesktop;

import java.io.File;
import java.io.FileWriter;

/**
 * 自检：批次 C 驻车首页配置层 —— CarHomeCfg 的钳制表 + 车辆图回退链 + preset id 白名单
 * + 右侧内容区三态 + 底栏该不该藏 + 地图预览几何与全息玻璃（批次 C11）
 * + 拖动/捏合的比例与倍率钳制（批次 C12）。
 *
 * 回退链是这一批最要命的地方：用户上传的车图被清理、被移走、或者压根没放 preset 图，
 * 页面必须安静地落到自绘剪影上，而不是空白或崩溃。这条链只能靠用例钉住。
 * C11 那组同样只能钉：fitInside 只要退回「夹单边」，用户就会再看到一次
 * 「只读了画中画右上角一块」；fogAlpha 的单调性和钳制决定这块玻璃会不会糊成一团黑。
 *
 * 跑法（纯 JVM，不落任何 Android 类）：
 *   mkdir -p /tmp/carc && javac -d /tmp/carc \
 *     app/src/com/seagull/carlauncher/CarHomeCfg.java app/selfcheck/CarHomeCheck.java
 *   java -ea -cp /tmp/carc com.seagull.floatdesktop.CarHomeCheck
 */
public class CarHomeCheck {

    private static int n = 0;

    public static void main(String[] args) throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "seagull-carcheck");
        File presetDir = new File(dir, "presets");
        presetDir.mkdirs();
        File custom = new File(dir, "vehicle_custom.png");
        write(custom);
        File zero = new File(dir, "zero.png");
        zero.createNewFile();                       // 0 字节 = 不可读（解码必败）
        File su7 = new File(presetDir, "su7_ultra.png");
        write(su7);
        File webp = new File(presetDir, "seal.webp");
        write(webp);
        CarHomeCfg.Has presets = CarHomeCfg.inDir(presetDir);

        /* ---- 钳制表 ---- */
        eq("ratio 正常", CarHomeCfg.ratio(0.27f, 0.5f), 0.27f);
        eq("ratio 0 回落", CarHomeCfg.ratio(0f, 0.5f), 0.5f);
        eq("ratio 1 回落", CarHomeCfg.ratio(1f, 0.5f), 0.5f);
        eq("ratio 负回落", CarHomeCfg.ratio(-0.3f, 0.5f), 0.5f);
        eq("ratio NaN 回落", CarHomeCfg.ratio(Float.NaN, 0.5f), 0.5f);
        eq("scale 下界", CarHomeCfg.scale(0.4f, 1f), 0.4f);
        eq("scale 上界", CarHomeCfg.scale(2.5f, 1f), 2.5f);
        eq("scale 0 回落", CarHomeCfg.scale(0f, 1f), 1f);
        eq("scale 越界回落", CarHomeCfg.scale(9f, 1f), 1f);
        eq("pct 0 合法", CarHomeCfg.pct(0, 45), 0);
        eq("pct 100 合法", CarHomeCfg.pct(100, 45), 100);
        eq("pct 101 回落", CarHomeCfg.pct(101, 45), 45);
        eq("pct 负回落", CarHomeCfg.pct(-5, 45), 45);
        eq("dp 0 合法（=关掉）", CarHomeCfg.dp(0, 32, 96), 0);
        eq("dp 越上限回落", CarHomeCfg.dp(5000, 32, 96), 32);
        eq("hideMs 0 合法（=不自动收起）", CarHomeCfg.hideMs(0), 0);
        eq("hideMs 负回落 5s", CarHomeCfg.hideMs(-1), 5000);
        eq("slot 1", CarHomeCfg.slot(1), 1);
        eq("slot 2", CarHomeCfg.slot(2), 2);
        eq("slot 0 落 2", CarHomeCfg.slot(0), 2);
        eq("slot 7 落 2", CarHomeCfg.slot(7), 2);
        eq("slot 负落 2", CarHomeCfg.slot(-3), 2);
        eq("keyTh 正常", CarHomeCfg.keyTh(60), 60);
        eq("keyTh 0 回落 24", CarHomeCfg.keyTh(0), 24);
        eq("keyTh 81 回落 24", CarHomeCfg.keyTh(81), 24);

        /* ---- preset id 白名单（存档里用户可改，会拼进文件路径） ---- */
        eq("id 合法", CarHomeCfg.safeName("su7_ultra"), "su7_ultra");
        eq("id 带点合法", CarHomeCfg.safeName("model.y3"), "model.y3");
        eq("id 穿越拒绝", CarHomeCfg.safeName("../../etc/passwd"), null);
        eq("id 含 .. 拒绝", CarHomeCfg.safeName("a..b"), null);
        eq("id 以点开头拒绝", CarHomeCfg.safeName(".hidden"), null);
        eq("id 带斜杠拒绝", CarHomeCfg.safeName("a/b"), null);
        eq("id 带空格拒绝", CarHomeCfg.safeName("a b"), null);
        eq("id 空拒绝", CarHomeCfg.safeName(""), null);
        eq("id null 拒绝", CarHomeCfg.safeName(null), null);
        StringBuilder longId = new StringBuilder();
        for (int i = 0; i < 41; i++) longId.append('a');
        eq("id 超长拒绝", CarHomeCfg.safeName(longId.toString()), null);

        /* ---- 回退链决策表 ---- */
        eq("CUSTOM 且文件在 → CUSTOM",
                CarHomeCfg.resolve(true, custom.getPath(), "su7_ultra", presets),
                CarHomeCfg.VehSrc.CUSTOM);
        eq("CUSTOM 但文件被删 → PRESET",
                CarHomeCfg.resolve(true, "/nope/gone.png", "su7_ultra", presets),
                CarHomeCfg.VehSrc.PRESET);
        eq("CUSTOM 但路径空 → PRESET",
                CarHomeCfg.resolve(true, "", "su7_ultra", presets),
                CarHomeCfg.VehSrc.PRESET);
        eq("CUSTOM 但 0 字节 → PRESET",
                CarHomeCfg.resolve(true, zero.getPath(), "su7_ultra", presets),
                CarHomeCfg.VehSrc.PRESET);
        eq("DEFAULT + preset 在 → PRESET",
                CarHomeCfg.resolve(false, null, "su7_ultra", presets),
                CarHomeCfg.VehSrc.PRESET);
        eq("DEFAULT + preset 只有 webp → PRESET",
                CarHomeCfg.resolve(false, null, "seal", presets),
                CarHomeCfg.VehSrc.PRESET);
        eq("DEFAULT + preset 缺 → DRAW",
                CarHomeCfg.resolve(false, null, "not_exist", presets),
                CarHomeCfg.VehSrc.DRAW);
        eq("DEFAULT + 目录 null → DRAW",
                CarHomeCfg.resolve(false, null, "su7_ultra", null),
                CarHomeCfg.VehSrc.DRAW);
        eq("preset id 非法 → DRAW（不拼路径）",
                CarHomeCfg.resolve(false, null, "../evil", presets),
                CarHomeCfg.VehSrc.DRAW);
        eq("preset id 空 → DRAW",
                CarHomeCfg.resolve(false, null, "", presets),
                CarHomeCfg.VehSrc.DRAW);
        eq("CUSTOM 文件在但 preset 目录没了 → CUSTOM",
                CarHomeCfg.resolve(true, custom.getPath(), "x",
                        CarHomeCfg.inDir(new File(dir, "no-such"))),
                CarHomeCfg.VehSrc.CUSTOM);
        eq("全缺 → DRAW（地板永远在）",
                CarHomeCfg.resolve(false, null, null, null),
                CarHomeCfg.VehSrc.DRAW);
        /* ---- 探针组合：assets ∪ 用户目录 ---- */
        CarHomeCfg.Has none = id -> false;                       // 相当于 APK 里没打包预设
        CarHomeCfg.Has fake = id -> "model_y3".equals(id);       // 相当于 assets/veh/model_y3.png
        eq("单探针有 → PRESET", CarHomeCfg.resolve(false, null, "su7_ultra", presets),
                CarHomeCfg.VehSrc.PRESET);
        eq("并集命中 assets → PRESET",
                CarHomeCfg.resolve(false, null, "model_y3", CarHomeCfg.any(none, fake)),
                CarHomeCfg.VehSrc.PRESET);
        eq("并集命中目录 → PRESET",
                CarHomeCfg.resolve(false, null, "su7_ultra", CarHomeCfg.any(none, presets)),
                CarHomeCfg.VehSrc.PRESET);
        eq("并集两边都没有 → DRAW",
                CarHomeCfg.resolve(false, null, "nope", CarHomeCfg.any(none, fake)),
                CarHomeCfg.VehSrc.DRAW);
        eq("any 里含 null 探针不炸",
                CarHomeCfg.resolve(false, null, "su7_ultra", CarHomeCfg.any(null, presets)),
                CarHomeCfg.VehSrc.PRESET);
        eq("非法 id 连 assets 也不问",
                CarHomeCfg.resolve(false, null, "../veh/x", CarHomeCfg.any(fake, presets)),
                CarHomeCfg.VehSrc.DRAW);

        /* ---- 信息层文本（批次 C6）：日期 / 问候 / 天气·位置 ---- */
        eq("日期行带星期", CarHomeCfg.dateLine(10, 26, 2, true), "10月26日 周一");
        // 与 Calendar.DAY_OF_WEEK 口径对一遍真日期：2026-10-26 确实周一，
        // 哪天有人把 WEEK_CN 表挪一位，这条会先炸
        java.util.Calendar anchor = java.util.Calendar.getInstance();
        anchor.set(2026, java.util.Calendar.OCTOBER, 26);
        eq("口径对齐 Calendar（1=周日）",
                CarHomeCfg.dateLine(10, 26, anchor.get(java.util.Calendar.DAY_OF_WEEK), true),
                "10月26日 周一");
        eq("关星期只留日期", CarHomeCfg.dateLine(10, 26, 2, false), "10月26日");
        eq("周日口径 1=日", CarHomeCfg.dateLine(1, 1, 1, true), "1月1日 周日");
        eq("周六口径 7=六", CarHomeCfg.dateLine(12, 31, 7, true), "12月31日 周六");
        eq("脏星期不丢日期", CarHomeCfg.dateLine(10, 26, 9, true), "10月26日");
        eq("脏月份整行不要", CarHomeCfg.dateLine(13, 1, 2, true), "");
        eq("0 号是脏值", CarHomeCfg.dateLine(10, 0, 2, true), "");
        // 2月31日这种月长越界照原样过：唯一调用方是 Calendar，这里不重复实现历法
        eq("月长不校验（Calendar 不会给出来）", CarHomeCfg.dateLine(2, 31, 3, false), "2月31日");

        eq("问候关 → 空串", CarHomeCfg.greeting(false, "你好", 9), "");
        eq("问候开但文本空 → 时段", CarHomeCfg.greeting(true, "", 9), "早上好，今天也交给我。");
        eq("文本全空白 → 时段", CarHomeCfg.greeting(true, "  \t\n ", 14), "下午好，路况平稳。");
        eq("null 文本 → 时段", CarHomeCfg.greeting(true, null, 20), "晚上好，回家路上小心。");
        eq("换行压成一行", CarHomeCfg.greeting(true, "路上\n\t平安", 12), "路上 平安");
        eq("首尾空白去掉", CarHomeCfg.greeting(true, "  你好  ", 12), "你好");
        eq("凌晨 0 点 → 夜深", CarHomeCfg.timed(0), "夜深了，注意休息。");
        eq("边界 5 点 → 早上", CarHomeCfg.timed(5), "早上好，今天也交给我。");
        eq("边界 11 点 → 中午", CarHomeCfg.timed(11), "中午好，记得吃饭。");
        eq("边界 13 点 → 下午", CarHomeCfg.timed(13), "下午好，路况平稳。");
        eq("边界 18 点 → 晚上", CarHomeCfg.timed(18), "晚上好，回家路上小心。");
        eq("边界 23 点 → 夜深", CarHomeCfg.timed(23), "夜深了，注意休息。");
        eq("脏小时按正午", CarHomeCfg.timed(-3), "中午好，记得吃饭。");
        eq("脏小时 99 也按正午", CarHomeCfg.timed(99), "中午好，记得吃饭。");
        StringBuilder longGreet = new StringBuilder();
        for (int i = 0; i < 60; i++) longGreet.append('啊');
        String cut = CarHomeCfg.greeting(true, longGreet.toString(), 12);
        eq("超长问候截到 40 字", cut.length(), 41);            // 40 字 + 省略号
        eq("截断处补省略号", cut.endsWith("…"), true);
        String emoji = CarHomeCfg.greeting(true, surrogateSample(), 12);
        eq("代理对不切半：截到整 emoji 再补省略号", emoji.length(), 42);   // 39a + 1 emoji + …
        eq("省略号前一个是代理对的下半", Character.isLowSurrogate(emoji.charAt(emoji.length() - 2)), true);

        eq("天气+城市", CarHomeCfg.metaLine("晴 26°", "深圳"), "晴 26° · 深圳");
        eq("只有城市", CarHomeCfg.metaLine("", "深圳"), "深圳");
        eq("只有天气", CarHomeCfg.metaLine("晴 26°", null), "晴 26°");
        eq("两个都缺 → 空串（整行隐藏）", CarHomeCfg.metaLine(null, ""), "");
        eq("天气里带换行也压一行", CarHomeCfg.metaLine("晴\n26°", " 深圳 "), "晴 26° · 深圳");

        /* ---- 右侧内容区三态（批次 C7 建，C15 改口径）：
                PIP 只为真画面存在 —— 借不到就整列不出场（NONE），不再留占位卡片；
                CARD 只剩一个来源：用户明确选了「氛围卡片」。 ---- */
        eq("关掉了就是空列（不再问能不能借）",
                CarHomeCfg.sidePlan(true, true, true), CarHomeCfg.SidePlan.NONE);
        eq("关掉 + 借不到 → NONE",
                CarHomeCfg.sidePlan(true, false, false), CarHomeCfg.SidePlan.NONE);
        eq("要画中画 + 借得到 → 真画面",
                CarHomeCfg.sidePlan(false, true, true), CarHomeCfg.SidePlan.LIVE);
        eq("要画中画 + 没屏可借 → 整列不出场（C15：不许留占位卡片）",
                CarHomeCfg.sidePlan(false, true, false), CarHomeCfg.SidePlan.NONE);
        eq("只要卡片 + 其实借得到 → 仍是卡片（用户说了算）",
                CarHomeCfg.sidePlan(false, false, true), CarHomeCfg.SidePlan.CARD);
        eq("只要卡片 + 借不到 → 卡片",
                CarHomeCfg.sidePlan(false, false, false), CarHomeCfg.SidePlan.CARD);
        // 三态必须枚举完全，且计数对得上（独立判据，不重抄实现式子）：
        // NONE 占 off=true 的 4 个 + 「要画中画但借不到」那 1 个；CARD 是「不要画中画」那 2 个；LIVE 只 1 个
        int cntNone = 0, cntCard = 0, cntLive = 0;
        for (int i = 0; i < 8; i++) {
            CarHomeCfg.SidePlan p = CarHomeCfg.sidePlan((i & 4) != 0, (i & 2) != 0, (i & 1) != 0);
            if (p == CarHomeCfg.SidePlan.NONE) cntNone++;
            else if (p == CarHomeCfg.SidePlan.CARD) cntCard++;
            else if (p == CarHomeCfg.SidePlan.LIVE) cntLive++;
            else throw new AssertionError("CarHomeCheck 失败: sidePlan 跑出第三种类型之外的值 " + p);
        }
        eq("八组合里 NONE 五个", cntNone, 5);
        eq("八组合里 CARD 两个（只剩用户明确选的）", cntCard, 2);
        eq("八组合里 LIVE 只有一个", cntLive, 1);

        /* ---- 组件文字颜色（批次 C15）：0 = 跟随主题，alpha 为 0 的色值是脏值 ---- */
        eq("0 = 跟随主题", CarHomeCfg.textColor(0), 0);
        eq("alpha 0 的色值回落跟随主题（那是「字没了」，不是设置）",
                CarHomeCfg.textColor(0x00FFFFFF), 0);
        eq("纯黑保留（浅壁纸上的常规选择）", CarHomeCfg.textColor(0xFF000000), 0xFF000000);
        eq("预设色原样通过", CarHomeCfg.textColor(0xFFFFD479), 0xFFFFD479);
        eq("dimOf 0 仍回 0（调用侧走主题 text_dim）", CarHomeCfg.dimOf(0, 68), 0);
        int gold = CarHomeCfg.dimOf(0xFFFFD479, 68);
        eq("弱化行保留同一支色的 RGB（红）", (gold >> 16) & 0xFF, 0xFF);
        eq("弱化行保留同一支色的 RGB（绿）", (gold >> 8) & 0xFF, 0xD4);
        eq("弱化行保留同一支色的 RGB（蓝）", gold & 0xFF, 0x79);
        eq("弱化行 alpha 约 68%（173）", (gold >>> 24) & 0xFF, 173);
        eq("alpha 百分比越界按脏值回落 68%（不会整行透明，也不会满实）",
                (CarHomeCfg.dimOf(0xFF000000, 500) >>> 24) & 0xFF, 173);

        /* ---- 悬浮页底栏该不该藏（批次 C8 建、C14 扩到驻车页）：
                整栏收起 || (悬浮页 && 默认收起 && 没点出来)。
                「悬浮页」= 纯壁纸页与驻车页这两张把底栏让给画面的页 ---- */
        eq("整栏收起优先于一切（BB 那条路本来就藏到底）",
                CarHomeCfg.dockHidden(true, false, false, true), true);
        eq("悬浮页 + 默认收起 → 藏",
                CarHomeCfg.dockHidden(false, true, true, false), true);
        eq("点出来了就不藏",
                CarHomeCfg.dockHidden(false, true, true, true), false);
        eq("没设默认收起 → 常驻",
                CarHomeCfg.dockHidden(false, true, false, false), false);
        eq("不是悬浮页（主界面/应用页）→ 一律常驻",
                CarHomeCfg.dockHidden(false, false, true, false), false);
        eq("非悬浮页 + 点出来标志残留 → 也不藏（换页会清，双保险）",
                CarHomeCfg.dockHidden(false, false, true, true), false);
        // 穷举用独立判据：整栏收起那 8 个必藏；不收起时只剩「悬浮页 + 默认收起 +
        // 没点出来」这一个 —— 合计 9 个该藏，其余 7 个常驻（与实现写法无关）。
        // 驻车页进来之后这条式子一个字没改：两页吃的是同一个入参，不是各写一遍
        int hide = 0;
        boolean colAlways = true;
        for (int i = 0; i < 16; i++) {
            boolean col = (i & 8) != 0, wp = (i & 4) != 0, hd = (i & 2) != 0, pk = (i & 1) != 0;
            boolean got = CarHomeCfg.dockHidden(col, wp, hd, pk);
            if (got) hide++;
            if (col && !got) colAlways = false;
        }
        eq("十六组合里恰好九个该藏", hide, 9);
        eq("整栏收起时另外三个参数怎么都不影响「藏」", colAlways, true);

        /* ---- 地图预览几何与全息玻璃（批次 C11） ---- */
        // 画布 510x360 px（340x240dp @ density 1.5 量级），源屏各种比例
        int[] f169 = CarHomeCfg.fitInside(1280, 720, 510, 360);
        eq("横屏源：宽吃满", f169[0], 510);
        eq("横屏源：高等原比例", f169[1], 287);
        int[] fPort = CarHomeCfg.fitInside(720, 1280, 510, 360);
        eq("竖屏源：高吃满", fPort[1], 360);
        eq("竖屏源：宽跟着缩（这就是不再裁右上角的那一步）", fPort[0], 203);
        int[] fSq = CarHomeCfg.fitInside(1000, 1000, 510, 360);
        eq("方屏源：按高度定宽", fSq[0], 360);
        eq("方屏源：高吃满", fSq[1], 360);
        int[] fWide = CarHomeCfg.fitInside(4000, 200, 510, 360);
        eq("超宽源：高跟着压扁", fWide[1], 26);
        eq("超宽源：宽仍吃满", fWide[0], 510);
        eq("极窄源：高不落到 0", CarHomeCfg.fitInside(4000, 1, 510, 360)[1], 1);
        eq("源宽 0 → null", CarHomeCfg.fitInside(0, 720, 510, 360), null);
        eq("源高 0 → null", CarHomeCfg.fitInside(1280, 0, 510, 360), null);
        eq("画布宽 0 → null", CarHomeCfg.fitInside(1280, 720, 0, 360), null);
        eq("画布高负 → null", CarHomeCfg.fitInside(1280, 720, 510, -1), null);
        int[][] srcs = {{1280, 720}, {720, 1280}, {1080, 1920}, {2560, 1440}, {900, 900},
                {480, 800}, {1, 1}, {4096, 200}};
        boolean fits = true, keeps = true;
        for (int[] s : srcs) {
            int[] r = CarHomeCfg.fitInside(s[0], s[1], 510, 360);
            if (r == null || r[0] > 510 || r[1] > 360 || r[0] < 1 || r[1] < 1) fits = false;
            else {
                double want = (double) s[0] / s[1], got = (double) r[0] / r[1];
                if (Math.abs(got - want) / want > 0.02) keeps = false;
            }
        }
        eq("八种源屏都塞得进画布且不小于 1px", fits, true);
        eq("摆出来的比例与原比例误差都在 2% 内（不等比就是没修完）", keeps, true);

        /* ---- 预览画面怎么进框：批次 C13 建的那个等比缩放矩阵，批次 C14 撤了 ----
         * AOSP 源码（libs/hwui/Layer.cpp::Layer::draw）坐实 TextureView 自己就会把整块
         * 缓冲拉伸到视图边界：textureMatrix = 「缓冲像素 ⇄ 层尺寸」那一映射，我们
         * setTransform 的矩阵是压在这层拉伸**之上**的 —— 于是「屏缩进框」那个 0.34 倍
         * 矩阵就成了双缩，画面小一号还留一圈空。撤掉矩阵之后仍然要成立的前提是两条，
         * 第一条跑在设备上（钉缓冲：CarSideView.pinBuffer），自检管不到；第二条是可算的，
         * 上面那组 fitInside 已经钉死，这里再补一刀最矮的那一档：
         * 预览窗被页高夹住时照样不许改比例 —— 比例在，拉伸就等于「整块、等比、填满」。 */
        int[] tall = CarHomeCfg.fitInside(1280, 720, 510, 120);
        eq("矮画布里高吃满", tall[1], 120);
        check(Math.abs((double) tall[0] / tall[1] - 1280.0 / 720.0) < 0.02,
                "矮画布里仍然等比（框 " + tall[0] + "x" + tall[1] + "）：这时不该再叠任何矩阵");

        eq("消散带：短边的 25%", CarHomeCfg.fadeBand(400, 200, 25), 50);
        eq("消散带：0% = 均匀雾", CarHomeCfg.fadeBand(400, 200, 0), 0);
        eq("消散带：脏值回落默认 25%", CarHomeCfg.fadeBand(400, 200, -5), 50);
        eq("消散带：>100 的脏值也回落", CarHomeCfg.fadeBand(400, 200, 120), 50);
        eq("消散带：夹在半个短边（60% → 50%）", CarHomeCfg.fadeBand(400, 200, 60), 100);
        eq("消散带：一格宽的图不带", CarHomeCfg.fadeBand(1, 500, 25), 0);
        eq("外沿就是外沿", CarHomeCfg.edgeIn(0, 3, 100, 100, 10), 0f);
        eq("带正中是半程", CarHomeCfg.edgeIn(5, 5, 100, 100, 10), 0.5f);
        eq("出界按最外圈", CarHomeCfg.edgeIn(200, 200, 100, 100, 10), 0f);
        eq("没有带就没有渐隐（全图按中心）", CarHomeCfg.edgeIn(9, 9, 10, 10, 0), 1f);
        eq("带外一律算带内（不越 1）", CarHomeCfg.edgeIn(50, 50, 100, 100, 10), 1f);
        eq("玻璃 alpha：中心（清晰度 70 → 只压 30% 雾）", CarHomeCfg.fogAlpha(1f, 70, 35), 76);
        eq("玻璃 alpha：最外沿全实（地图的边在这里彻底散掉）", CarHomeCfg.fogAlpha(0f, 70, 35), 255);
        eq("玻璃 alpha：半程", CarHomeCfg.fogAlpha(0.5f, 70, 35), 133);
        eq("玻璃 alpha：全清 + 零雾 → 中途仍有过渡", CarHomeCfg.fogAlpha(0.5f, 100, 0), 64);
        eq("玻璃 alpha：全清时中心完全透明", CarHomeCfg.fogAlpha(1f, 100, 35), 0);
        eq("玻璃 alpha：零清晰度 = 全实（不溢出成黑）", CarHomeCfg.fogAlpha(1f, 0, 100), 255);
        eq("玻璃 alpha：脏清晰度回落 70", CarHomeCfg.fogAlpha(1f, -20, 35), 76);
        eq("玻璃 alpha：脏雾化回落 35", CarHomeCfg.fogAlpha(0f, 70, 200), 255);
        eq("玻璃 alpha：inner 越界钳住", CarHomeCfg.fogAlpha(9f, 70, 35), 76);
        eq("玻璃 alpha：inner 负值钳住 = 最外沿", CarHomeCfg.fogAlpha(-9f, 70, 35), 255);
        eq("玻璃 alpha：雾化 0 = 雾只贴外沿一小条", CarHomeCfg.fogAlpha(0.5f, 70, 0), 121);
        eq("玻璃 alpha：雾化 100 = 从中部就线性糊过去", CarHomeCfg.fogAlpha(0.5f, 70, 100), 166);
        check(CarHomeCfg.fogAlpha(0f, 70, 35) > CarHomeCfg.fogAlpha(0.5f, 70, 35)
                        && CarHomeCfg.fogAlpha(0.5f, 70, 35) > CarHomeCfg.fogAlpha(1f, 70, 35),
                "雾必须从外沿到中心单调变淡");
        check(CarHomeCfg.fogAlpha(0.5f, 70, 100) > CarHomeCfg.fogAlpha(0.5f, 70, 0),
                "「边缘雾化」调大必须更糊，方向不能反");
        eq("浓度：默认 55%", CarHomeCfg.opacityF(55), 0.55f);
        eq("浓度：0 落地板 5%", CarHomeCfg.opacityF(0), 0.05f);
        eq("浓度：负数落地板", CarHomeCfg.opacityF(-30), 0.05f);
        eq("浓度：越界封顶 1", CarHomeCfg.opacityF(200), 1f);

        /* ---- 拖动钳制（批次 C12）---- */
        eq("拖比例：区间内原样", CarHomeCfg.dragRatio(0.42f), 0.42f);
        eq("拖比例：负数夹上地板 0.02", CarHomeCfg.dragRatio(-0.5f), 0.02f);
        eq("拖比例：0 也夹到 0.02（贴边=半块在屏外）", CarHomeCfg.dragRatio(0f), 0.02f);
        eq("拖比例：1.7 夹到 0.98，绝不回默认", CarHomeCfg.dragRatio(1.7f), 0.98f);
        check(CarHomeCfg.dragRatio(1.7f) != 0.80f, "拖比例必须夹边界，不能像 ratio() 那样回落默认");
        eq("拖倍率：区间内原样", CarHomeCfg.dragScale(1.3f), 1.3f);
        eq("拖倍率：0.1 夹到 0.4（缩没=事故）", CarHomeCfg.dragScale(0.1f), 0.4f);
        eq("拖倍率：9 夹到 2.5", CarHomeCfg.dragScale(9f), 2.5f);
        eq("读档倍率：同样 9 是脏值 → 回落默认 1", CarHomeCfg.scale(9f, 1f), 1f);
        eq("读档比例：1.7 是脏值 → 回落默认", CarHomeCfg.ratio(1.7f, 0.3f), 0.3f);

        /* ---- 摆位与倍率的联动：捏到最小仍要装得下整块画面 ---- */
        int[] tiny = CarHomeCfg.fitInside(720, 1280, Math.round(340 * 0.4f), Math.round(300 * 0.4f));
        check(tiny[0] > 0 && tiny[1] > 0, "倍率 0.4 时画布仍然是正数尺寸");
        // 相对误差而不是绝对差：尺寸小到 68x120 时，半像素取整就是 0.7% 的差
        double err = Math.abs((double) tiny[0] / tiny[1] - 720d / 1280d) / (720d / 1280d);
        check(err < 0.02, "倍率 0.4 时依旧等比（不因缩放变成裁切），误差 " + (int) (err * 1000) / 10d + "%");

        /* ---- 清理 ---- */
        delete(dir);
        System.out.println("CarHomeCheck OK (" + n + " 项)");
    }

    /**
     * 42 码点 / 45 char 的样本：截到 40 码点正好停在第二个 emoji 之前，
     * 而按 char 截 40 就会留下半个 😀（高代理裸奔，下游一拼就乱码）。
     */
    private static String surrogateSample() {
        char[] a = new char[39];
        java.util.Arrays.fill(a, 'a');
        return new String(a) + "😀😁😂";
    }

    private static void write(File f) throws Exception {
        try (FileWriter w = new FileWriter(f)) { w.write("PNGSTUB"); }
    }

    private static void delete(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) delete(k);
        f.delete();
    }

    private static void eq(String label, Object got, Object want) {
        n++;
        if (got == null ? want != null : !got.equals(want)) {
            throw new AssertionError("CarHomeCheck 失败: " + label
                    + " → 得到 " + got + "，期望 " + want);
        }
    }

    private static void check(boolean ok, String what) {
        n++;
        if (!ok) throw new AssertionError("CarHomeCheck 失败: " + what);
    }
}

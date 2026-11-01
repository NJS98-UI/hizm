package com.seagull.licadmin;

/**
 * Fmt 的 JVM 自检（不需要 Android SDK）：
 *   bash admin/selfcheck/run.sh
 *
 * 只测纯文本规整。界面与网络在真机上验，见 docs/LICENSE-PLAN §9 的 E3 验收清单。
 */
public final class AdminCheck {

    private static int n = 0;

    private static void ok(boolean cond, String what) {
        n++;
        if (!cond) throw new AssertionError("失败：" + what);
    }

    private static void eq(String want, String got, String what) {
        ok(want == null ? got == null : want.equals(got), what + " → 期望「" + want + "」实际「" + got + "」");
    }

    public static void main(String[] a) {
        server();
        left();
        ago();
        offline();
        kindStatus();
        codeAndFp();
        rows();
        misc();
        System.out.println("AdminCheck: " + n + " 项全绿");
    }

    private static void server() {
        eq("", Fmt.server(null), "null 服务器");
        eq("", Fmt.server("   "), "空白服务器");
        eq("https://lic.caogenfunan.me", Fmt.server("lic.caogenfunan.me"), "补 https");
        eq("https://lic.caogenfunan.me", Fmt.server("https://lic.caogenfunan.me/"), "去尾斜杠");
        eq("https://lic.caogenfunan.me", Fmt.server("  https://lic.caogenfunan.me//  "), "去空白与多重斜杠");
        eq("http://127.0.0.1:8787", Fmt.server("http://127.0.0.1:8787/api/verify"), "去误粘路径");
        eq("https://a.b", Fmt.server("HTTPS://a.b"), "大写协议不重复加前缀");
        eq("https://seagull-license.caogenfunan.workers.dev",
                Fmt.server("seagull-license.caogenfunan.workers.dev"), "workers.dev 备用地址");
    }

    private static void left() {
        long now = 1793000000L;
        eq("永久", Fmt.left(0, now), "expiresAt=0 是永久");
        eq("已过期", Fmt.left(now - 1, now), "过期一秒");
        eq("已过期", Fmt.left(now, now), "此刻到期算过期");
        eq("剩 1 天", Fmt.left(now + 1, now), "剩 1 秒也算 1 天（向上取整）");
        eq("剩 3 天", Fmt.left(now + 3 * Fmt.DAY, now), "整整 3 天");
        eq("剩 1 天", Fmt.left(now + Fmt.DAY, now), "整整 1 天");
        eq("剩 366 天", Fmt.left(now + 366 * Fmt.DAY, now), "跨年天数照算");
    }

    private static void ago() {
        long now = 1793000000L;
        eq("从未上线", Fmt.ago(0, now), "lastSeen=0");
        eq("刚刚", Fmt.ago(now - 5, now), "5 秒前");
        eq("2 分钟前", Fmt.ago(now - 120, now), "2 分钟前");
        eq("59 分钟前", Fmt.ago(now - 3599, now), "3599 秒");
        eq("1 小时前", Fmt.ago(now - 3600, now), "刚好 1 小时");
        eq("23 小时前", Fmt.ago(now - 23 * 3600, now), "23 小时");
        eq("3 天前", Fmt.ago(now - 3 * Fmt.DAY, now), "3 天前");
        eq("刚刚", Fmt.ago(now + 100, now), "时钟偏差不显示负数");
    }

    private static void offline() {
        long now = 1793000000L;
        eq("从未上线", Fmt.offline(0, now), "没上线过");
        eq("今天在线", Fmt.offline(now - 3600, now), "一小时前算今天");
        eq("离线 1 天", Fmt.offline(now - Fmt.DAY, now), "离线 1 天");
        eq("离线 9 天", Fmt.offline(now - 9 * Fmt.DAY, now), "离线 9 天");
    }

    private static void kindStatus() {
        eq("试用", Fmt.kind("trial"), "kind trial");
        eq("年卡", Fmt.kind("year"), "kind year");
        eq("永久", Fmt.kind("perm"), "kind perm");
        eq("未激活", Fmt.kind(null), "kind 空");
        eq("活跃", Fmt.status("active"), "status active");
        eq("已过期", Fmt.status("expired"), "status expired");
        eq("已撤销", Fmt.status("revoked"), "status revoked");
        eq("未使用", Fmt.status("issued"), "status issued");
        eq("已使用", Fmt.status("used"), "status used");
        eq("已解绑", Fmt.status("unbound"), "status unbound");
        eq("已停用", Fmt.status("paused"), "status paused（停用是可恢复的）");
        eq("七天", Fmt.kind("week"), "kind week");
        eq("月卡", Fmt.kind("month"), "kind month");
        eq("七天（7 天）", Fmt.grantLabel("week"), "授权档位文案 week");
        eq("一个月（30 天）", Fmt.grantLabel("month"), "授权档位文案 month");
        eq("一年（365 天）", Fmt.grantLabel("year"), "授权档位文案 year");
        eq("永久", Fmt.grantLabel("perm"), "授权档位文案 perm");
        eq("未激活", Fmt.grantLabel("乱写"), "未知档位不冒充永久");
        eq("", Fmt.status(null), "status 空");
    }

    private static void codeAndFp() {
        eq("KTX9-VWQP-R4JS", Fmt.code("KTX9VWQPR4JS"), "裸码分组");
        eq("KTX9-VWQP-R4JS", Fmt.code("ktx9-vwqp-r4js"), "小写带连字符");
        eq("KTX9-VWQP-R4JS", Fmt.code("  KTX9 - VWQP - R4JS "), "带空格的分组");
        eq("", Fmt.code(null), "空码");
        eq("A1B2C3D4E5F60718", Fmt.fp(" a1b2c3d4e5f60718 "), "指纹规整");
        eq("", Fmt.fp(null), "空指纹");
    }

    private static void rows() {
        long now = 1793000000L;
        String dev = Fmt.deviceRow("A1B2C3D4E5F60718", "year", "active",
                now + 30 * Fmt.DAY, now - 7200, "BYD-Seal", "KTX9VWQPR4JS", "闲鱼 10-01", now);
        ok(dev.startsWith("A1B2C3D4E5F60718\n"), "设备行首行是指纹");
        ok(dev.contains("年卡 · 活跃 · 剩 30 天 · 2 小时前"), "设备行状态串");
        ok(dev.contains("BYD-Seal"), "设备行含硬件");
        ok(dev.contains("#KTX9VWQPR4JS"), "设备行含绑定码");
        ok(dev.contains("闲鱼 10-01"), "设备行含备注");

        String bare = Fmt.deviceRow("A1B2C3D4E5F60718", null, "expired", now - 100, 0, "", "", "", now);
        ok(bare.contains("未激活 · 已过期 · 已过期"), "没绑码的设备不显示多余分隔符");
        ok(bare.indexOf("\n\n") < 0, "空尾巴不留空行");

        String c = Fmt.codeRow("KTX9VWQPR4JS", "perm", "active", "A1B2C3D4E5F60718", 2, "老客户");
        ok(c.startsWith("KTX9-VWQP-R4JS\n"), "码行首行");
        ok(c.contains("永久 · 活跃 · 绑 A1B2C3D4E5F60718 · 换绑 2 次"), "码行绑定与换绑");
        ok(c.contains("老客户"), "码行备注");

        String unbound = Fmt.codeRow("KTX9VWQPR4JS", "year", "issued", "", 0, null);
        ok(unbound.contains("年卡 · 未使用 · 未绑定"), "未绑定码");
    }

    private static void misc() {
        eq("设备 9 · 活跃 5 · 试用 2 · 过期 1 · 撤销 1", Fmt.stats(9, 5, 2, 1, 1), "统计行");
        eq("a · b", Fmt.join("a", null, "", "b"), "join 跳过空段");
        eq("", Fmt.join(null, null), "join 全空");
        eq("a", Fmt.join("a"), "join 单段");
    }
}

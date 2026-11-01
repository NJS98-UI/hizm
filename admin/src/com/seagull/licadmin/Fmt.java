package com.seagull.licadmin;

/**
 * 纯文本规整与格式化。**不含任何 android 依赖**，所以能在 JVM 上跑自检
 * （admin/selfcheck 下的 AdminCheck）。
 *
 * 这一层存在的理由：管理端的列表全是几十行文本，一旦「剩 0 天」和「已过期」
 * 说法不一致、或者把永久码显示成「剩 -1 天」，作者在车机上根本看不出来哪台机器该续费。
 */
final class Fmt {

    static final long DAY = 86400L;

    private Fmt() { }

    /** 服务器地址：补协议、去尾斜杠、去误粘的路径。空串表示「用内置默认」。 */
    static String server(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        String lower = s.toLowerCase(java.util.Locale.US);
        String scheme = "https://";
        if (lower.startsWith("http://")) {
            scheme = "http://";
            s = s.substring(7);
        } else if (lower.startsWith("https://")) {
            s = s.substring(8);
        }
        int pathAt = s.indexOf('/');
        if (pathAt >= 0) s = s.substring(0, pathAt);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s.isEmpty() ? "" : scheme + s;
    }

    /** 到期显示：0 = 永久（端侧契约：expiresAt==0 是永久，不是「立刻过期」）。 */
    static String left(long expiresAt, long now) {
        if (expiresAt <= 0) return "永久";
        long d = expiresAt - now;
        if (d <= 0) return "已过期";
        long days = (d + DAY - 1) / DAY;
        return "剩 " + days + " 天";
    }

    /** 最近在线：管理端最常看的一列（谁跑了、谁掉线了）。 */
    static String ago(long lastSeen, long now) {
        if (lastSeen <= 0) return "从未上线";
        long d = now - lastSeen;
        if (d < 0) d = 0;
        if (d < 60) return "刚刚";
        if (d < 3600) return (d / 60) + " 分钟前";
        if (d < DAY) return (d / 3600) + " 小时前";
        return (d / DAY) + " 天前";
    }

    /** 离线天数：超过 7 天基本可以判断车机卸载/没开机。 */
    static String offline(long lastSeen, long now) {
        if (lastSeen <= 0) return "从未上线";
        long d = Math.max(0, now - lastSeen);
        long days = d / DAY;
        return days == 0 ? "今天在线" : "离线 " + days + " 天";
    }

    static String kind(String k) {
        if ("trial".equals(k)) return "试用";
        if ("week".equals(k)) return "七天";
        if ("month".equals(k)) return "月卡";
        if ("year".equals(k)) return "年卡";
        if ("perm".equals(k)) return "永久";
        return "未激活";
    }

    static String status(String s) {
        if ("active".equals(s)) return "活跃";
        if ("expired".equals(s)) return "已过期";
        if ("revoked".equals(s)) return "已撤销";
        if ("paused".equals(s)) return "已停用";
        if ("issued".equals(s)) return "未使用";
        if ("used".equals(s)) return "已使用";
        if ("unbound".equals(s)) return "已解绑";
        if (s == null) return "";
        return s;
    }

    /** 12 位码排成 4-4-4，跟设置页输入框的显示一致，方便念/抄。 */
    static String code(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("[^0-9A-Za-z]", "").toUpperCase(java.util.Locale.US);
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && i % 4 == 0) sb.append('-');
            sb.append(s.charAt(i));
        }
        return sb.toString();
    }

    static String fp(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(java.util.Locale.US);
    }

    /** 设备行：三行，指纹 / 状态 / 硬件与备注。ListView 用的是 simple_list_item_1，换行照样显示。 */
    static String deviceRow(String fp, String kind, String status,
                            long expiresAt, long lastSeen, String hw, String code, String notes,
                            long now) {
        StringBuilder sb = new StringBuilder();
        sb.append(fp == null ? "" : fp).append('\n');
        sb.append(kind(kind)).append(" · ").append(status(status))
          .append(" · ").append(left(expiresAt, now))
          .append(" · ").append(ago(lastSeen, now));
        String tail = join(hw, code == null || code.isEmpty() ? "" : "#" + code, notes);
        if (!tail.isEmpty()) sb.append('\n').append(tail);
        return sb.toString();
    }

    /** 码行：码 / 类型状态绑定 / 备注。 */
    static String codeRow(String code, String kind, String status, String boundFp,
                          int rebindsUsed, String note) {
        StringBuilder sb = new StringBuilder();
        sb.append(code(code)).append('\n');
        sb.append(kind(kind)).append(" · ").append(status(status));
        if (boundFp != null && !boundFp.isEmpty()) {
            sb.append(" · 绑 ").append(boundFp);
            if (rebindsUsed > 0) sb.append(" · 换绑 ").append(rebindsUsed).append(" 次");
        } else {
            sb.append(" · 未绑定");
        }
        if (note != null && !note.isEmpty()) sb.append('\n').append(note);
        return sb.toString();
    }

    /** 表头统计行。 */
    static String stats(int devices, int active, int trials, int expired, int revoked) {
        return "设备 " + devices + " · 活跃 " + active + " · 试用 " + trials
                + " · 过期 " + expired + " · 撤销 " + revoked;
    }

    /** 直接授权菜单上的档位名（code = 服务端 kind）。 */
    static String grantLabel(String kind) {
        if ("week".equals(kind)) return "七天（7 天）";
        if ("month".equals(kind)) return "一个月（30 天）";
        if ("year".equals(kind)) return "一年（365 天）";
        if ("perm".equals(kind)) return "永久";
        return "未激活";
    }

    static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(p);
        }
        return sb.toString();
    }
}

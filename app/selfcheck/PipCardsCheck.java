package com.seagull.floatdesktop;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 自检：PipCards 右上卡片区纯逻辑（批次 D2）。
 *
 * 钉三件事：
 *   · 归一 —— 老存档没有 pipCard 键、写坏的 id、大小写不对都要回落到 nav，
 *     不能出现「选了卡但打开后一片空白」；
 *   · 列表 —— DEFAULTS 无重复、all() 与 DEFAULTS 一致、首项是 nav（默认卡）；
 *   · 标签 —— 每张卡都有中文名且互不相同（选择框里不能出现两个同名项）。
 */
public class PipCardsCheck {

    private static int n = 0;

    public static void main(String[] args) {
        check(PipCards.normalize(null).equals(PipCards.NAV), "null → nav");
        check(PipCards.normalize("").equals(PipCards.NAV), "空串 → nav");
        check(PipCards.normalize("hack").equals(PipCards.NAV), "未知 id → nav");
        check(PipCards.normalize("NAV").equals(PipCards.NAV), "大小写不对 → nav");
        check(PipCards.normalize("photo").equals(PipCards.PHOTO), "合法 id 原样");

        check(PipCards.DEFAULTS.length == 4, "卡片数 4");
        check(PipCards.DEFAULTS[0].equals(PipCards.NAV), "首项是默认卡 nav");

        Set<String> ids = new HashSet<>();
        Set<String> labels = new HashSet<>();
        for (String id : PipCards.DEFAULTS) {
            check(PipCards.valid(id), "DEFAULTS 项合法: " + id);
            check(ids.add(id), "DEFAULTS 无重复: " + id);
            String label = PipCards.label(id);
            check(label != null && !label.isEmpty(), "标签非空: " + id);
            check(labels.add(label), "标签不重复: " + label);
        }

        List<String> all = PipCards.all();
        check(all.size() == PipCards.DEFAULTS.length, "all() 长度");
        for (int i = 0; i < PipCards.DEFAULTS.length; i++) {
            check(all.get(i).equals(PipCards.DEFAULTS[i]), "all() 与 DEFAULTS 同序: " + i);
        }

        check(!PipCards.valid(null) && !PipCards.valid("") && !PipCards.valid("nav "),
                "非法 id 判定");

        System.out.println("PipCardsCheck: " + n + " 项全绿");
    }

    private static void check(boolean ok, String what) {
        n++;
        if (!ok) throw new AssertionError("第 " + n + " 项失败: " + what);
    }
}

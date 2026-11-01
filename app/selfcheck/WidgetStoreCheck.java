package com.seagull.floatdesktop;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 自检：驻车页小组件存档编解码（批次 C16，清单 C.20 的落地件）。
 *
 * 为什么值得单独钉：这份 JSON 是「重启之后组件还在原位」的**唯一**依据。
 * 它一旦在脏数据上抛异常，整页构造就挂了（桌面直接白屏）；一旦把坏条目当成
 * 合法 id 塞回去，用户会看到一块永远不亮的空视图。所以容错口径全部写成断言：
 *   · 空表 / null / 坏串 → 空表，不抛；
 *   · id <= 0 丢弃；重复 id 后者覆盖；
 *   · x/y 缺失回落默认位（不夹持 —— 夹持是 BlockPlace 的事）；
 *   · s 缺失或 <= 0 → 1。
 *
 * 跑法（纯 JVM）：
 *   javac -d /tmp/wsc -cp /tmp/tc/orgjson.jar \
 *     app/src/com/seagull/carlauncher/WidgetStore.java app/selfcheck/WidgetStoreCheck.java
 *   java -ea -cp /tmp/wsc:/tmp/tc/orgjson.jar com.seagull.floatdesktop.WidgetStoreCheck
 */
public class WidgetStoreCheck {

    private static int n = 0;

    public static void main(String[] args) {
        /* ---- 1. 空表与坏串 ---- */
        eq("null → 空表", WidgetStore.decode(null).size(), 0);
        eq("空串 → 空表（不抛）", WidgetStore.decode("").size(), 0);
        eq("垃圾串 → 空表（不抛）", WidgetStore.decode("not json at all").size(), 0);
        eq("对象不是数组 → 空表", WidgetStore.decode("{\"id\":3}").size(), 0);
        eq("空 map 编码成 []", WidgetStore.encode(new LinkedHashMap<>()), "[]");
        eq("null map 编码成 []", WidgetStore.encode(null), "[]");

        /* ---- 2. 往返一致 ---- */
        Map<Integer, float[]> src = new LinkedHashMap<>();
        src.put(17, new float[]{0.25f, 0.6f, 1.5f});
        src.put(42, new float[]{0.5f, 0.42f, 1f});
        Map<Integer, float[]> back = WidgetStore.decode(WidgetStore.encode(src));
        eq("往返：条数", back.size(), 2);
        eq("往返：顺序 = 写入顺序", back.keySet().toString(), "[17, 42]");
        eq("往返：x", back.get(17)[0], 0.25f);
        eq("往返：y", back.get(17)[1], 0.6f);
        eq("往返：s", back.get(17)[2], 1.5f);

        /* ---- 3. 坏条目 ---- */
        eq("id 0 丢弃", WidgetStore.decode("[{\"id\":0,\"x\":0.3}]").size(), 0);
        eq("id 负丢弃", WidgetStore.decode("[{\"id\":-9}]").size(), 0);
        eq("没有 id 丢弃", WidgetStore.decode("[{\"x\":0.3,\"y\":0.2}]").size(), 0);
        Map<Integer, float[]> miss = WidgetStore.decode("[{\"id\":5}]");
        eq("缺 x/y → 默认位 x", miss.get(5)[0], WidgetStore.DEF_X);
        eq("缺 x/y → 默认位 y", miss.get(5)[1], WidgetStore.DEF_Y);
        eq("缺 s → 1", miss.get(5)[2], 1f);
        eq("s=0 → 1", WidgetStore.decode("[{\"id\":6,\"s\":0}]").get(6)[2], 1f);
        eq("s 负数 → 1", WidgetStore.decode("[{\"id\":6,\"s\":-2}]").get(6)[2], 1f);

        /* ---- 4. 重复 id：后者覆盖，不叠两条 ---- */
        Map<Integer, float[]> dup = WidgetStore.decode(
                "[{\"id\":7,\"x\":0.1,\"y\":0.1},{\"id\":7,\"x\":0.9,\"y\":0.9}]");
        eq("重复 id 只留一条", dup.size(), 1);
        eq("重复 id 取后者", dup.get(7)[0], 0.9f);

        /* ---- 5. 越界比例原样保留（夹持交给 BlockPlace） ---- */
        Map<Integer, float[]> edge = WidgetStore.decode("[{\"id\":8,\"x\":1.4,\"y\":-0.2}]");
        eq("x 超 1 不夹（存档层不替用户改值）", edge.get(8)[0], 1.4f);
        eq("y 为负不夹", edge.get(8)[1], -0.2f);

        /* ---- 6. 数组里混进非对象元素 ---- */
        eq("混进 null 元素只跳过这一条",
                WidgetStore.decode("[null,{\"id\":9,\"x\":0.3}]").size(), 1);

        System.out.println("WidgetStoreCheck OK (" + n + " 项)");
    }

    private static void eq(String label, Object got, Object want) {
        n++;
        if (!String.valueOf(got).equals(String.valueOf(want))) {
            throw new AssertionError("WidgetStoreCheck 失败: " + label + " → " + got + " != " + want);
        }
    }
}

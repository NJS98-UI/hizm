package com.seagull.floatdesktop;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 桌面小组件摆位存档的编解码（批次 C16，随驻车页挂第三方 AppWidget 一起出现）。
 *
 * 格式与壁纸页 {@code wallWidgetsJson} 完全一致（那边是内联写的，这里抽出来是因为
 * 驻车页要拿它做自检 —— 纯函数比"在真机上拖一遍"便宜太多）：
 *
 *   [{"id":17,"x":0.5,"y":0.42,"s":1.0}, …]
 *
 *   x = 组件中点在页宽里的比例，y = 顶边在页高里的比例，s = 缩放倍率。
 *
 * 容错口径（写进自检，别再各处理解一遍）：
 *   · id <= 0 的条目整条丢弃（AppWidget id 是系统分配的正数，0 只可能是坏记录）；
 *   · x/y 缺失或非数 → 用默认位（0.5 / 0.42，与壁纸页一致），不做 0~1 夹持 ——
 *     夹持是 BlockPlace 摆位时的事，存档层改了值会让"用户摆到边上"被悄悄改写；
 *   · s 缺失 / <= 0 → 1.0；重复 id 后者覆盖前者（HashMap 语义，一条 id 只能有一份摆位）；
 *   · 整个串坏掉 → 空表，绝不抛（存档坏不该让桌面起不来）。
 */
final class WidgetStore {

    /** 默认摆位：页面中上（与壁纸页"新加的组件先落在这儿"同一个数）。 */
    static final float DEF_X = 0.5f;
    static final float DEF_Y = 0.42f;

    private WidgetStore() {}

    /** 摆位表 → JSON 串。空表也要给出 "[]"（不是空串），便于存档字段恒为合法 JSON。 */
    static String encode(Map<Integer, float[]> pos) {
        JSONArray arr = new JSONArray();
        if (pos != null) {
            for (Map.Entry<Integer, float[]> e : pos.entrySet()) {
                if (e == null || e.getKey() == null || e.getKey() <= 0) continue;
                float[] v = e.getValue();
                try {
                    JSONObject o = new JSONObject();
                    o.put("id", e.getKey().intValue());
                    o.put("x", v == null ? DEF_X : v[0]);
                    o.put("y", v == null ? DEF_Y : v.length > 1 ? v[1] : DEF_Y);
                    o.put("s", v != null && v.length > 2 && v[2] > 0 ? v[2] : 1f);
                    arr.put(o);
                } catch (Throwable ignore) {
                    // 单条坏掉不连坐整表
                }
            }
        }
        return arr.toString();
    }

    /** JSON 串 → 摆位表（LinkedHashMap：恢复顺序 = 记录顺序，自检可断言）。 */
    static Map<Integer, float[]> decode(String json) {
        Map<Integer, float[]> out = new LinkedHashMap<>();
        if (json == null) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                int id = o.optInt("id", 0);
                if (id <= 0) continue;
                float s = (float) o.optDouble("s", 1.0);
                out.put(id, new float[]{
                        (float) o.optDouble("x", DEF_X),
                        (float) o.optDouble("y", DEF_Y),
                        s > 0 ? s : 1f});
            }
        } catch (Throwable ignore) {
            out.clear();     // 整串坏掉 = 没有小组件，不是崩
        }
        return out;
    }
}

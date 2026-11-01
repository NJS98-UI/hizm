package org.json;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;

/** 自检垫片：数组（Collection 构造 + 下标读 + 迭代）。 */
public class JSONArray implements Iterable<Object> {

    final ArrayList<Object> list = new ArrayList<>();

    public JSONArray() { }

    public JSONArray(Collection<?> c) {
        if (c != null) list.addAll(c);
    }

    /**
     * 批次 C16 补：从 JSON 文本建数组。
     * 垫片只做「包一层对象再拆出来」——复用 JSONObject 的递归下降，不另写一套解析
     *（另写一套就会和 value() 的容错口径跑偏，垫片最怕两份实现）。
     */
    public JSONArray(String json) {
        JSONObject wrap = new JSONObject("{\"v\":" + (json == null ? "[]" : json.trim()) + "}");
        Object v = wrap.opt("v");
        if (v instanceof JSONArray) list.addAll(((JSONArray) v).list);
    }

    public JSONArray put(Object value) {
        list.add(value);
        return this;
    }

    public int length() { return list.size(); }

    public Object get(int i) { return list.get(i); }

    public String optString(int i, String fallback) {
        Object v = i >= 0 && i < list.size() ? list.get(i) : null;
        return v instanceof String ? (String) v : fallback;
    }

    public JSONObject optJSONObject(int i) {
        Object v = i >= 0 && i < list.size() ? list.get(i) : null;
        return v instanceof JSONObject ? (JSONObject) v : null;
    }

    public Iterator<Object> iterator() { return list.iterator(); }

    @Override public String toString() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(JSONObject.val(list.get(i)));
        }
        return sb.append(']').toString();
    }
}

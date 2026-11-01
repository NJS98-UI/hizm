package com.seagull.floatdesktop;

import java.util.ArrayList;
import java.util.List;

/**
 * 批次 D2：画中画板右上「卡片区」可选卡片（纯逻辑，JVM 自检覆盖）。
 *
 * 卡片区原来只有导航卡（navHost 里唯一一个 View）。D2 起同一个位置可以在
 * 导航 / 车速、车况、本次行程、相册之间切换 —— 选中项落盘在 model.pipCard。
 *
 * 纪律：
 *   · 导航态优先：高德在导航时无论用户选了哪张，都强制显示 nav（导航信息
 *     比相册重要），导航结束后回到用户选的那张；
 *   · 未知/空 id 一律回落 nav —— 老存档没有这个键，必须无需迁移就正确；
 *   · 列表只在本类声明，UI 只按 all() 出选项，新增卡片改这里 + 一个视图类。
 */
public final class PipCards {

    /** 导航 / 车速（高德导航中显示引导，空闲显示车速）。 */
    public static final String NAV = "nav";
    /** 车况仪表（OBD 转速/水温/电压/油量）。 */
    public static final String STATUS = "status";
    /** 本次行程（里程/时长/均速/油量）。 */
    public static final String TRIP = "trip";
    /** 相册（app 私有目录里的图片轮播）。 */
    public static final String PHOTO = "photo";

    /** 声明序即选择框顺序；首项是默认卡。 */
    public static final String[] DEFAULTS = {NAV, STATUS, TRIP, PHOTO};

    private PipCards() { }

    public static boolean valid(String id) {
        if (id == null) return false;
        for (String d : DEFAULTS) {
            if (d.equals(id)) return true;
        }
        return false;
    }

    /** 洗净：合法 id 原样返回，其余（null/空/未知）回落导航卡。 */
    public static String normalize(String id) {
        return valid(id) ? id : NAV;
    }

    public static List<String> all() {
        List<String> out = new ArrayList<>();
        for (String d : DEFAULTS) out.add(d);
        return out;
    }

    /** 选择框里的中文名（唯一性由自检钉住）。 */
    public static String label(String id) {
        switch (normalize(id)) {
            case STATUS: return "车况仪表";
            case TRIP: return "本次行程";
            case PHOTO: return "相册";
            default: return "导航 / 车速";
        }
    }
}

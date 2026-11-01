package com.seagull.floatdesktop;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;

/**
 * 自检：授权体系端侧纯逻辑（批次 E2）。
 *
 * 钉六组事：
 *   · 策略表 —— 试用 3 天 / 一天一验 / 48h 宽限，年卡 7d/14d，永久 30d/60d，
 *     数字改了就是改商业承诺，必须有人拦住；
 *   · 裁决 —— 在线以服务端为准、撤销是强否决（应急码也救不了）、离线走宽限、
 *     时钟回拨离线不放行；
 *   · 激活码清洗 —— 分组/连字符能收，非法字符与长度必须拒；
 *   · Base32 —— 必须与 Python base64.b32encode 去填充逐字节一致（应急码是两边对拍的）；
 *   · 应急码 —— 载荷原文格式、解析、绑定与到期判定；
 *   · 验签 —— 运行时生成一把临时 P-256 密钥做「签发→整条码→解析→验签」全回路，
 *     并确认篡改与错公钥都会被拒。临时密钥随进程结束消失，**不是生产私钥**。
 */
public class LicenseCheck {

    private static int n = 0;

    private static final long T0 = 1_700_000_000L;      // 2023-11-14 固定基准，不用 now 保证可重复
    private static final String FP = "0123ABCD5678EF90";

    public static void main(String[] args) throws Exception {
        policy();
        expiry();
        verdict();
        codeWash();
        base32Vectors();
        emergency();
        signature();
        productionKey();
        bodyJson();
        failReason();

        System.out.println("LicenseCheck: " + n + " 项全绿");
    }

    /* ==================== 策略表 ==================== */

    private static void policy() {
        check(LicenseState.TRIAL_DAYS == 3, "试用 3 天");
        check(LicenseState.REBIND_MAX == 2, "自助换绑 2 次");
        check(LicenseState.trialExpire(T0) == T0 + 3 * LicenseState.DAY, "试用到期 = 起点 +3d");

        // 档位时长：7 天 / 30 天 / 365 天 / 永久（0 = 不下发到期时间）
        check(LicenseState.durationSec(LicenseState.KIND_WEEK) == 7 * LicenseState.DAY, "七天卡 = 7d");
        check(LicenseState.durationSec(LicenseState.KIND_MONTH) == 30 * LicenseState.DAY, "月卡 = 30d");
        check(LicenseState.durationSec(LicenseState.KIND_YEAR) == 365 * LicenseState.DAY, "年卡 = 365d");
        check(LicenseState.durationSec(LicenseState.KIND_PERM) == 0, "永久 = 0（哨兵）");

        // 验证节奏（作者口径：试用/七天一天一验，月卡年卡七天，永久三十天）
        check(LicenseState.intervalSec(LicenseState.KIND_TRIAL) == LicenseState.DAY, "试用一天一验");
        check(LicenseState.intervalSec(LicenseState.KIND_WEEK) == LicenseState.DAY, "七天卡一天一验");
        check(LicenseState.intervalSec(LicenseState.KIND_MONTH) == 7 * LicenseState.DAY, "月卡 7 天一验");
        check(LicenseState.intervalSec(LicenseState.KIND_YEAR) == 7 * LicenseState.DAY, "年卡 7 天一验");
        check(LicenseState.intervalSec(LicenseState.KIND_PERM) == 30 * LicenseState.DAY, "永久 30 天一验");

        // 宽限（**从到期时刻起算**）：试用/七天 3d、月卡 7d、年卡 30d、永久 30d
        check(LicenseState.graceSec(LicenseState.KIND_TRIAL) == 3 * LicenseState.DAY, "试用宽限 3d");
        check(LicenseState.graceSec(LicenseState.KIND_WEEK) == 3 * LicenseState.DAY, "七天卡宽限 3d");
        check(LicenseState.graceSec(LicenseState.KIND_MONTH) == 7 * LicenseState.DAY, "月卡宽限 7d");
        check(LicenseState.graceSec(LicenseState.KIND_YEAR) == 30 * LicenseState.DAY, "年卡宽限 30d");
        check(LicenseState.graceSec(LicenseState.KIND_PERM) == 30 * LicenseState.DAY, "永久宽限 30d");
        check(LicenseState.graceSec(LicenseState.KIND_NONE) == 0, "未激活无宽限");

        // 失效时刻 = 到期 + 宽限；永久没有失效时刻
        check(LicenseState.cutoff(0, LicenseState.KIND_PERM) == 0, "永久没有失效时刻");
        check(LicenseState.cutoff(T0, LicenseState.KIND_YEAR) == T0 + 30 * LicenseState.DAY,
                "年卡失效时刻 = 到期 + 30d");
        check(!LicenseState.passedCutoff(T0, LicenseState.KIND_YEAR, T0 + 29 * LicenseState.DAY),
                "年卡到期后第 29 天还能用");
        check(LicenseState.passedCutoff(T0, LicenseState.KIND_YEAR, T0 + 30 * LicenseState.DAY),
                "年卡到期后第 30 天正好失效（闭区间）");
        check(LicenseState.graceLeft(T0 + 2 * LicenseState.DAY, LicenseState.KIND_YEAR, T0) == 0,
                "还没到期，没有「宽限剩多少」这回事");

        check(LicenseState.kind("year").equals(LicenseState.KIND_YEAR), "kind 原样");
        check(LicenseState.kind("week").equals(LicenseState.KIND_WEEK), "week 认");
        check(LicenseState.kind("month").equals(LicenseState.KIND_MONTH), "month 认");
        check(LicenseState.kind("HACK").equals(LicenseState.KIND_NONE), "坏 kind → none");
        check(LicenseState.kind(null).equals(LicenseState.KIND_NONE), "null kind → none");

        check(LicenseState.label(LicenseState.KIND_TRIAL).contains("试用"), "试用有中文名");
        check(LicenseState.label(LicenseState.KIND_WEEK).contains("七天"), "七天卡有中文名");
        check(LicenseState.label(LicenseState.KIND_MONTH).contains("月度"), "月卡有中文名");
        check(!LicenseState.label(null).isEmpty(), "未激活也有文案");

        // 联系方式：作者改号只改一处；自检挡住"少一位"这种手滑
        check(LicenseState.CONTACT_GROUP.matches("\\d{5,12}"), "QQ 群号是纯数字");
        check(LicenseState.CONTACT_AUTHOR.matches("\\d{5,12}"), "作者 QQ 是纯数字");
        check(LicenseState.CONTACT_TEXT.contains(LicenseState.CONTACT_GROUP)
                && LicenseState.CONTACT_TEXT.contains(LicenseState.CONTACT_AUTHOR),
                "联系文案里同时出现两个号");

        // 心跳与提醒节流是「撤销能及时落地」的唯一保障，改了就是改承诺
        check(LicenseState.HEARTBEAT_SEC == 10 * LicenseState.MINUTE, "心跳 10 分钟");
        check(LicenseState.REMIND_GAP_SEC == LicenseState.DAY, "提醒一天最多一次");

        // 前台心跳的节流闸（批次 E8）：桌面 30 秒一次的 tick 每轮问它，
        // 判据必须是「上次发起」而不是「上次成功」，否则断网就是重试风暴。
        check(LicenseState.pingDue(T0, 0), "从没打过 → 该打");
        check(!LicenseState.pingDue(T0, T0), "刚打过 → 不打");
        check(!LicenseState.pingDue(T0, T0 - 9 * LicenseState.MINUTE), "9 分钟前打过 → 还不打");
        check(LicenseState.pingDue(T0, T0 - LicenseState.HOUR), "1 小时前打过 → 打（远超周期）");
        check(LicenseState.pingDue(T0, T0 - 10 * LicenseState.MINUTE), "整 10 分钟 → 打（闭区间）");
        check(LicenseState.pingDue(T0, T0 - 3 * LicenseState.DAY), "三天没打 → 打");
        check(!LicenseState.pingDue(T0, T0 + LicenseState.DAY),
                "时钟回拨（发起时间在未来）→ 不打，回拨惩罚另有 clockRollback 负责");
        // 回拨不能同时把心跳也变成「该打」，否则改时间能刷出频繁请求
        check(LicenseState.due(T0, T0 + 2 * LicenseState.DAY, LicenseState.KIND_TRIAL),
                "due() 对回拨取绝对值 → 判该验（与 pingDue 的保守方向相反，各有分工）");
        check(!LicenseState.due(T0, T0 + LicenseState.MINUTE, LicenseState.KIND_MONTH),
                "月卡刚验过一分钟 → 不到点，不验");
    }

    /* ==================== 到期与节奏 ==================== */

    private static void expiry() {
        check(!LicenseState.isExpired(0, T0), "expiresAt=0 是永久，永不过期");
        check(LicenseState.isExpired(T0, T0), "到期那一刻就算过期（闭区间）");
        check(!LicenseState.isExpired(T0 + 1, T0), "差一秒还没到");
        check(LicenseState.remaining(0, T0) == -1, "永久剩余 = -1 哨兵");
        check(LicenseState.remaining(T0 + 100, T0) == 100, "剩余按秒算");
        check(LicenseState.remaining(T0 - 1, T0) == 0, "过期后剩余夹到 0，不给负数");

        check(LicenseState.due(T0, 0, LicenseState.KIND_YEAR), "从没验证过 = 随时该验");
        check(!LicenseState.due(T0, T0 - 6 * LicenseState.DAY, LicenseState.KIND_YEAR), "年卡第 6 天不用验");
        check(LicenseState.due(T0, T0 - 7 * LicenseState.DAY, LicenseState.KIND_YEAR), "年卡第 7 天要验");
        check(LicenseState.due(T0, T0 + 30 * LicenseState.DAY, LicenseState.KIND_TRIAL),
                "时间被往前跳也判该验，别拿未来蒙人");

        check(!LicenseState.clockRollback(T0, T0 - 10), "正常推进不算回拨");
        check(!LicenseState.clockRollback(T0, T0 - LicenseState.ROLLBACK_TOLERANCE), "容差边界不算回拨");
        check(LicenseState.clockRollback(T0 - LicenseState.ROLLBACK_TOLERANCE - 1, T0),
                "往回拨一天以上 = 可疑");
        check(!LicenseState.clockRollback(T0, 0), "没记录过不报回拨（首次启动）");
    }

    /* ==================== 裁决 ==================== */

    private static void verdict() {
        // 在线：服务端说了算
        check(LicenseState.decide("active", LicenseState.KIND_YEAR, T0 + LicenseState.DAY,
                T0 - 10, 0, T0).equals(LicenseState.V_ACTIVE), "在线 active → active");
        check(LicenseState.decide("expired", LicenseState.KIND_YEAR, T0 - 1,
                T0 - LicenseState.DAY, 0, T0).equals(LicenseState.V_EXPIRED), "在线 expired → expired");
        check(LicenseState.decide("none", LicenseState.KIND_NONE, 0, 0, 0, T0)
                .equals(LicenseState.V_NONE), "在线 none → none");
        check(LicenseState.decide("revoked", LicenseState.KIND_PERM, 0, T0 - 10, 0, T0)
                .equals(LicenseState.V_REVOKED), "在线 revoked → revoked");
        check(LicenseState.decide("paused", LicenseState.KIND_PERM, 0, T0 - 10, 0, T0)
                .equals(LicenseState.V_PAUSED), "在线 paused → paused（作者停用）");

        // 强否决：撤销压过应急窗口（否则应急码就是撤不掉的后门）；停用同理
        check(LicenseState.decide("revoked", LicenseState.KIND_PERM, 0, T0 - 10,
                T0 + 10 * LicenseState.DAY, T0).equals(LicenseState.V_REVOKED),
                "应急窗口救不了撤销");
        check(LicenseState.decide("paused", LicenseState.KIND_PERM, 0, T0 - 10,
                T0 + 10 * LicenseState.DAY, T0).equals(LicenseState.V_PAUSED),
                "应急窗口也救不了停用");
        check(LicenseState.decide("blacklisted", LicenseState.KIND_PERM, 0, T0 - 10,
                T0 + 10 * LicenseState.DAY, T0).equals(LicenseState.V_REVOKED),
                "拉黑词映射成 revoked");

        // 缓存里的否决离线也生效（断网不能把撤销/停用洗白）
        check(LicenseState.decide(null, "revoked", LicenseState.KIND_PERM, 0, T0 - 10, 0, T0, false)
                .equals(LicenseState.V_REVOKED), "离线 + 缓存 revoked → 仍 revoked");
        check(LicenseState.decide(null, "paused", LicenseState.KIND_PERM, 0, T0 - 10, 0, T0, false)
                .equals(LicenseState.V_PAUSED), "离线 + 缓存 paused → 仍 paused");
        check(LicenseState.decide(null, "revoked", LicenseState.KIND_PERM, 0, T0 - 10,
                T0 + LicenseState.DAY, T0, false).equals(LicenseState.V_REVOKED),
                "缓存 revoked 连应急码都不放行");

        // 应急码可以在「在线但已到期」时顶住
        check(LicenseState.decide("expired", LicenseState.KIND_YEAR, T0 - 1, T0 - 10,
                T0 + LicenseState.DAY, T0).equals(LicenseState.V_ACTIVE),
                "在线到期 + 应急有效 → active");

        // 离线：宽限从**到期时刻**起算
        check(LicenseState.decide(null, LicenseState.KIND_YEAR, T0 + 100 * LicenseState.DAY,
                T0 - LicenseState.DAY, 0, T0).equals(LicenseState.V_ACTIVE), "离线 1 天（年卡）→ active");
        check(LicenseState.decide(null, LicenseState.KIND_YEAR, T0 - 29 * LicenseState.DAY,
                T0 - 200 * LicenseState.DAY, 0, T0).equals(LicenseState.V_ACTIVE),
                "年卡到期后 29 天仍可用（宽限 30d，与多久没联网无关）");
        check(LicenseState.decide(null, LicenseState.KIND_YEAR, T0 - 30 * LicenseState.DAY,
                T0 - 200 * LicenseState.DAY, 0, T0).equals(LicenseState.V_EXPIRED),
                "年卡到期后 30 天失效（闭区间）");
        check(LicenseState.decide(null, LicenseState.KIND_TRIAL, T0 - 2 * LicenseState.DAY,
                T0 - 10 * LicenseState.DAY, 0, T0).equals(LicenseState.V_ACTIVE),
                "试用到期后 2 天还在宽限里");
        check(LicenseState.decide(null, LicenseState.KIND_TRIAL, T0 - 3 * LicenseState.DAY,
                T0 - 10 * LicenseState.DAY, 0, T0).equals(LicenseState.V_EXPIRED),
                "试用到期后 3 天失效");
        check(LicenseState.decide(null, LicenseState.KIND_WEEK, T0 - 3 * LicenseState.DAY,
                T0 - 10 * LicenseState.DAY, 0, T0).equals(LicenseState.V_EXPIRED),
                "七天卡到期后 3 天失效");
        check(LicenseState.decide(null, LicenseState.KIND_MONTH, T0 - 6 * LicenseState.DAY,
                T0 - 10 * LicenseState.DAY, 0, T0).equals(LicenseState.V_ACTIVE),
                "月卡到期后 6 天仍可用");
        check(LicenseState.decide(null, LicenseState.KIND_MONTH, T0 - 7 * LicenseState.DAY,
                T0 - 10 * LicenseState.DAY, 0, T0).equals(LicenseState.V_EXPIRED),
                "月卡到期后 7 天失效");
        check(LicenseState.decide(null, LicenseState.KIND_PERM, 0, T0 - 3650 * LicenseState.DAY,
                0, T0).equals(LicenseState.V_ACTIVE), "永久授权离线十年也 active");
        check(LicenseState.decide(null, LicenseState.KIND_NONE, 0, 0, 0, T0)
                .equals(LicenseState.V_NONE), "从没验证过又离线 → none（不是 expired）");

        // 离线 + 时钟回拨：不放行；但应急码仍可用（应急码就是为这种情况准备的）
        check(LicenseState.decide(null, null, LicenseState.KIND_PERM, 0, T0 - LicenseState.DAY,
                0, T0, true).equals(LicenseState.V_EXPIRED), "回拨 + 离线 → 不放行");
        check(LicenseState.decide(null, null, LicenseState.KIND_PERM, 0, T0 - LicenseState.DAY,
                T0 + LicenseState.DAY, T0, true).equals(LicenseState.V_ACTIVE),
                "回拨时有应急码 → 可用");

        // 服务端裁决词归一：失败关闭，别把"没听过"当成"放行"
        check(LicenseState.V_REVOKED.equals(LicenseState.serverVerdict("blacklisted")),
                "blacklisted → revoked");
        check(LicenseState.V_REVOKED.equals(LicenseState.serverVerdict("revoked")), "revoked 收编");
        check(LicenseState.V_REVOKED.equals(LicenseState.serverVerdict("啥也不是")),
                "未知词 → revoked（失败关闭）");
        check(LicenseState.V_ACTIVE.equals(LicenseState.serverVerdict("active")), "active 原样");
        check(LicenseState.V_EXPIRED.equals(LicenseState.serverVerdict("expired")), "expired 原样");
        check(LicenseState.V_NONE.equals(LicenseState.serverVerdict("none")), "none 原样");
        check(LicenseState.V_PAUSED.equals(LicenseState.serverVerdict("paused")), "paused 原样");
        check(LicenseState.serverVerdict(null) == null, "null 仍是 null（离线，不是坏消息）");

        // 文案：不能出现空串，且各状态要说人话
        String[] verdicts = {LicenseState.V_ACTIVE, LicenseState.V_EXPIRED,
                LicenseState.V_REVOKED, LicenseState.V_PAUSED, LicenseState.V_NONE};
        for (String v : verdicts) {
            check(!LicenseState.statusLine(v, LicenseState.KIND_TRIAL, T0 + 2 * LicenseState.DAY,
                    T0, T0 - LicenseState.HOUR, false).isEmpty(), "状态行非空: " + v);
            check(!LicenseState.statusLine(v, LicenseState.KIND_NONE, 0, T0, 0, true).isEmpty(),
                    "离线状态行非空: " + v);
        }
        check(LicenseState.statusLine(LicenseState.V_ACTIVE, LicenseState.KIND_PERM, 0, T0, T0, false)
                .contains("永久"), "永久授权状态行写「永久」");
        check(LicenseState.statusLine(LicenseState.V_ACTIVE, LicenseState.KIND_YEAR,
                T0 + 3 * LicenseState.DAY, T0, T0, true).contains("离线"), "离线要写清是离线判的");
        check(LicenseState.statusLine(LicenseState.V_ACTIVE, LicenseState.KIND_YEAR,
                T0 - 2 * LicenseState.DAY, T0, T0 - LicenseState.DAY, true).contains("宽限"),
                "过期后的离线状态行写「宽限」");
        check(LicenseState.statusLine(LicenseState.V_REVOKED, LicenseState.KIND_YEAR,
                T0 + 3 * LicenseState.DAY, T0, T0, false).contains("撤销"), "撤销文案点名撤销");
        check(LicenseState.statusLine(LicenseState.V_PAUSED, LicenseState.KIND_YEAR,
                T0 + 3 * LicenseState.DAY, T0, T0, false).contains("暂停"), "停用文案点名暂停");

        // 提醒：没到验证周期不催；宽限期内要报剩余；已降级不催；在线不催
        check(LicenseState.nudge(T0, T0 - LicenseState.HOUR, LicenseState.KIND_YEAR,
                T0 + 100 * LicenseState.DAY, true) == null, "年卡离线 1 小时不催");
        check(LicenseState.nudge(T0, T0 - 8 * LicenseState.DAY, LicenseState.KIND_YEAR,
                T0 + 100 * LicenseState.DAY, true) != null, "年卡超 7 天要催");
        check(LicenseState.nudge(T0, T0 - 8 * LicenseState.DAY, LicenseState.KIND_YEAR,
                T0 - 2 * LicenseState.DAY, true).contains("宽限"), "到期后提醒写「宽限还剩」");
        check(LicenseState.nudge(T0, T0 - 8 * LicenseState.DAY, LicenseState.KIND_YEAR,
                T0 - 40 * LicenseState.DAY, true) == null, "宽限已过不再催（已降级）");
        check(LicenseState.nudge(T0, T0 - 8 * LicenseState.DAY, LicenseState.KIND_YEAR,
                T0 + 100 * LicenseState.DAY, false) == null, "在线不催");
        check(LicenseState.nudge(T0, 0, LicenseState.KIND_TRIAL, 0, true) == null,
                "从没验证过不催（那时还没试用）");
    }

    /* ==================== 激活码清洗 ==================== */

    private static void codeWash() {
        // 12 位、全部取自码表的可样例
        final String OK = "KTX9VWQPR4JS";
        check(OK.length() == LicenseState.CODE_LEN, "样例码长度合规则");
        check(OK.equals(LicenseState.normalizeCode("ktx9vwqpr4js")), "小写收编");
        check(OK.equals(LicenseState.normalizeCode("ktx9-vwqp-r4js")), "连字符收编");
        check(OK.equals(LicenseState.normalizeCode(" KTX9 VWQP R4JS \n")), "空格换行收编");
        check(LicenseState.normalizeCode(OK + "2") == null, "13 位拒");
        check(LicenseState.normalizeCode(OK.substring(0, 11)) == null, "11 位拒");
        check(LicenseState.normalizeCode(null) == null, "null 拒");
        check(LicenseState.normalizeCode("") == null, "空串拒");
        check(LicenseState.normalizeCode("KTX9!WQPR4JS") == null, "标点拒");
        check(LicenseState.normalizeCode("KTX0VWQPR4JS") == null, "数字 0 拒");
        check(LicenseState.normalizeCode("KTX1VWQPR4JS") == null, "数字 1 拒");
        check(LicenseState.normalizeCode("KTXIVWQPR4JS") == null, "字母 I 拒");
        check(LicenseState.normalizeCode("KTXLVWQPR4JS") == null, "字母 L 拒");
        check(LicenseState.normalizeCode("KTXOVWQPR4JS") == null, "字母 O 拒");
        check(LicenseState.normalizeCode("KTXUVWQPR4JS") == null, "字母 U 拒");
        check(LicenseState.validCode(OK), "合法码判定");
        check(!LicenseState.validCode("ABC"), "短码判定");
        check(!LicenseState.validCode(null), "null 码判定");
        check(LicenseState.CODE_ALPHABET.length() == 30, "码字母表 30 字符（非标准 base32）");
        // 表内字符都要能用：头 12 个与尾 12 个各验一次
        String ab = LicenseState.CODE_ALPHABET;
        check(LicenseState.normalizeCode(ab.substring(0, 12)).equals(ab.substring(0, 12)),
                "表内前 12 个字符可组码");
        check(LicenseState.normalizeCode(ab.substring(ab.length() - 12)).equals(
                ab.substring(ab.length() - 12)), "表内后 12 个字符可组码");
        check(LicenseState.grouped(OK).equals("KTX9-VWQP-R4JS"), "展示分组");
        check(LicenseState.grouped(null).isEmpty(), "null 分组不炸");
        check(LicenseState.grouped("junk").equals("junk"), "坏码原样回显，不静默改写");
    }

    /* ==================== Base32 跨语言对拍 ==================== */

    private static void base32Vectors() throws Exception {
        // RFC 4648 官方向量，同时是 Python base64.b32encode(...).rstrip('=') 的结果
        check(LicenseState.base32(new byte[0]).isEmpty(), "空串 → 空");
        check(LicenseState.base32(b("f")).equals("MY"), "f → MY");
        check(LicenseState.base32(b("fo")).equals("MZXQ"), "fo → MZXQ");
        check(LicenseState.base32(b("foo")).equals("MZXW6"), "foo → MZXW6");
        check(LicenseState.base32(b("foob")).equals("MZXW6YQ"), "foob → MZXW6YQ");
        check(LicenseState.base32(b("fooba")).equals("MZXW6YTB"), "fooba → MZXW6YTB");
        check(LicenseState.base32(b("foobar")).equals("MZXW6YTBOI"), "foobar → MZXW6YTBOI");
        // 应急码载荷必须与 tools/emg.py 逐字节一致，这条是跨语言契约的钉子
        String payload = Emg.payload("ABCDEFGH", Emg.K_UNBOUND, null, 1700000000L);
        check(payload.equals("SEAGULL-EMG.v1|ABCDEFGH|unbound72|-|1700000000"), "载荷原文格式");
        check(LicenseState.base32(b(payload)).equals(
                "KNCUCR2VJRGC2RKNI4XHMML4IFBEGRCFIZDUQ7DVNZRG65LOMQ3TE7BNPQYTOMBQGAYDAMBQGA"),
                "载荷 base32 与 Python 一致");
        for (String s : new String[]{"f", "fo", "foo", "foob", "fooba", "foobar", payload}) {
            byte[] back = LicenseState.base32Decode(LicenseState.base32(b(s)));
            check(back != null && new String(back, "UTF-8").equals(s), "编解往返: " + s);
        }
        check(new String(LicenseState.base32Decode("mzxw6ytboi"), "UTF-8").equals("foobar"),
                "解码大小写宽容");
        check(new String(LicenseState.base32Decode("MZXW-6YT=B OI"), "UTF-8").equals("foobar"),
                "解码忽略连字符/填充/空格");
        check(LicenseState.base32Decode("0FFF") == null, "解码拒绝表外字符");
        check(LicenseState.base32Decode(null) == null, "解码 null");
        check(LicenseState.base32(null).isEmpty(), "编码 null");
    }

    /* ==================== 应急码解析 ==================== */

    private static void emergency() throws Exception {
        String payload = Emg.payload("ABCDEFGH", Emg.K_UNBOUND, null, T0 + 72 * LicenseState.HOUR);
        Emg.Ticket t = Emg.parsePayload(payload, b("sig"));
        check(t != null, "不绑机载荷可解析");
        check(t != null && t.fp == null, "不绑机 fp=null");
        check(t != null && "ABCDEFGH".equals(t.emgId), "emgId 解析");
        check(Emg.granted(t, FP, T0), "不绑机码任何设备可用");
        check(t != null && !Emg.granted(t, FP, t.exp + 1), "过期后不放行");

        String p2 = Emg.payload("ABCDEFGH", Emg.K_BOUND_TEMP, FP, T0 + LicenseState.DAY);
        Emg.Ticket t2 = Emg.parsePayload(p2, b("sig"));
        check(t2 != null && FP.equals(t2.fp), "绑机码带 fp");
        check(Emg.granted(t2, FP, T0), "指纹一致放行");
        check(!Emg.granted(t2, "FFFFFFFFFFFFFFFF", T0), "指纹不一致拒绝");
        check(Emg.granted(t2, "0123abcd5678ef90", T0), "指纹比较不分大小写");

        String p3 = Emg.payload("ABCDEFGH", Emg.K_BOUND_PERM, FP, 0);
        Emg.Ticket t3 = Emg.parsePayload(p3, b("sig"));
        check(t3 != null && t3.exp == 0, "永久应急码 exp=0 合法");
        check(t3 != null && t3.until() > T0 + 365 * LicenseState.DAY, "永久用哨兵值");
        check(Emg.granted(t3, FP, T0), "永久应急码放行");

        // 坏载荷一律解析失败，不抛异常
        String[] bad = {
                null,
                "",
                "SEAGULL-EMG.v2|ABCDEFGH|unbound72|-|" + T0,     // 版本不对
                "SEAGULL-EMG.v1||unbound72|-|" + T0,              // 空 emgId
                "SEAGULL-EMG.v1|ID|hackkind|-|" + T0,             // 未知 kind
                "SEAGULL-EMG.v1|ID|unbound72|ZZZZZZZZZZZZZZZZ|" + T0,  // fp 非 hex
                "SEAGULL-EMG.v1|ID|unbound72|ABC|" + T0,          // fp 太短
                "SEAGULL-EMG.v1|ID|unbound72|-|abc",              // exp 非数字
                "SEAGULL-EMG.v1|ID|unbound72|-|-5",               // exp 负数
                "SEAGULL-EMG.v1|ID|unbound72|-|0",                // 非永久却没到期时间
                "SEAGULL-EMG.v1|ID|boundTemp|-|0",                // 同上，显式 0
                "SEAGULL-EMG.v1|" + "A".repeat(40) + "|unbound72|-|" + T0,  // emgId 超长
                "A|B|C|D|E",                                      // 魔数不对
                "SEAGULL-EMG.v1|ID|unbound72|-",                  // 段数不足
                "SEAGULL-EMG.v1|ID|unbound72|-|" + T0 + "|x",     // 段数过多
        };
        for (String s : bad) {
            check(Emg.parsePayload(s, b("sig")) == null, "坏载荷拒绝: " + s);
        }
        check(Emg.parsePayload(payload, null) == null, "没签名的不算数");

        String[] badText = {null, "", "   ", "hello", "EMG1.", "EMG1.AAAA",
                "EMG1.AAAA.", "XXXX.AAAA.BBBB", "EMG1.####.AAAA"};
        for (String s : badText) {
            check(Emg.parse(s) == null, "坏条码拒绝: " + s);
        }

        // 真码：前缀 + 载荷段 + 签名段，且解析结果与签发一致
        String whole = Emg.build(payload, b("\u0001\u0002sig"));
        check(whole.startsWith("EMG1."), "整条码带前缀");
        Emg.Ticket back = Emg.parse(whole);
        check(back != null && back.payload.equals(payload), "整条码解出原文载荷");
        check(back != null && new String(back.sig, "UTF-8").equals("\u0001\u0002sig"), "整条码解出签名");
        Emg.Ticket back2 = Emg.parse("  " + whole.toLowerCase(java.util.Locale.US)
                .replace(".", ".") + "\n");
        check(back2 != null && back2.payload.equals(payload), "大小写/空白宽容");
    }

    /* ==================== 验签全回路 ==================== */

    private static void signature() throws Exception {
        // 临时密钥：只为验证「签发→编码→解码→验签」这条链，跟生产私钥无关
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        String spki = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());

        String payload = Emg.payload("ABCDEFGHIJ", Emg.K_UNBOUND, null, T0 + 72 * LicenseState.HOUR);
        byte[] sig = sign(kp, payload);
        Emg.Ticket t = Emg.parse(Emg.build(payload, sig));
        check(t != null, "真签名的码能解析");
        check(t != null && Emg.verify(t, spki), "同公钥验签通过");
        check(t != null && Emg.verify(t, Base64.getEncoder().encodeToString(
                g.generateKeyPair().getPublic().getEncoded())) == false, "错公钥验签必须失败");
        check(!Emg.verify(t, ""), "空公钥不放行");
        check(!Emg.verify(t, "not-base64-@@@"), "坏公钥不放行");
        check(!Emg.verify(t, Base64.getEncoder().encodeToString("junk".getBytes("UTF-8"))),
                "坏 DER 不放行");

        // 篡改载荷一个字符 → 签名失效（改 emgId，保持 kind 合法，才测得到验签而不是解析）
        String tampered = payload.replace("ABCDEFGHIJ", "ABCDEFGHIK");
        Emg.Ticket t2 = Emg.parse(Emg.build(tampered, sig));
        check(t2 != null && !Emg.verify(t2, spki), "篡改载荷验签失败");
        // 篡改 kind 成表外值：解析层就该拦下来，走不到验签
        check(Emg.parse(Emg.build(payload.replace("unbound72", "unbound73"), sig)) == null,
                "坏 kind 解析不出来");
        // 换掉签名段 → 直接解析不出可信码
        String cut = "EMG1." + LicenseState.base32(b(payload)) + "."
                + LicenseState.base32(b("deadbeef"));
        Emg.Ticket t3 = Emg.parse(cut);
        check(t3 != null && !Emg.verify(t3, spki), "伪造签名验不过");
    }

    /**
     * 生产公钥的落地检查：E3 之后 APK 里嵌的是作者本机生成的 P-256 公钥。
     * 这里只证明「它是一把结构合法、长度正确的 EC 公钥」，以及「用它验别人的签名必失败」——
     * 私钥不在沙箱里，也不该在。
     */
    private static void productionKey() throws Exception {
        check(Emg.hasPublicKey(), "内置应急公钥可解析（否则应急码全被拒）");
        byte[] der = Base64.getMimeDecoder().decode(Emg.PUBLIC_KEY_SPKI);
        check(der.length == 91, "P-256 SPKI 长度必须是 91 字节，实际 " + der.length);
        check(der[0] == 0x30 && der[1] == 0x59, "SPKI 以 SEQUENCE(0x30 0x59) 开头");
        check(der[2] == 0x30 && der[3] == 0x13, "AlgorithmIdentifier 长度 0x13");
        check(der[4] == 0x06 && der[5] == 0x07 && der[6] == 0x2a && der[7] == (byte) 0x86,
                "id-ecPublicKey OID 段正确");
        check(der[13] == 0x06 && der[14] == 0x08 && der[15] == 0x2a,
                "prime256v1 OID 段正确");
        String sha = sha256Hex(der);
        check("16d6474ae6ddce6fe06b374d8662ceb7810f7120da7ca94ccb74c4c1e221ebf8".equals(sha),
                "公钥指纹与放行时核对的一致，实际 " + sha);
        check(Emg.keyOf(Emg.PUBLIC_KEY_SPKI) != null, "keyOf 能构造出 PublicKey");
        check(Emg.keyOf("") == null, "空串构造不出公钥");
        check(!Emg.hasPublicKey() == false, "hasPublicKey 与常量一致");

        // 别人（临时密钥）签的码，用生产公钥必须验不过 —— 这是应急码不可伪造的那一步
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair other = g.generateKeyPair();
        String payload = Emg.payload("ABCDEFGHIJ", Emg.K_UNBOUND, null, T0 + 72 * LicenseState.HOUR);
        Emg.Ticket t = Emg.parse(Emg.build(payload, sign(other, payload)));
        check(t != null && !Emg.verify(t, Emg.PUBLIC_KEY_SPKI), "临时密钥签的应急码不能通过生产公钥");
    }

    /* ==================== 失败原因（批次 E9） ==================== */

    /**
     * 「为什么这次没验证成功」必须能翻译成人话，而且不能顺带吓唬用户改判。
     * 分类只看 JDK 标准异常类型与 post() 自己抛的那两句 message。
     */
    private static void failReason() {
        check(LicenseState.FAIL_TIMEOUT.equals(
                        LicenseState.classifyFail(new java.net.SocketTimeoutException("read timed out"))),
                "读超时 → timeout");
        check(LicenseState.FAIL_CONNECT.equals(
                        LicenseState.classifyFail(new java.net.UnknownHostException("lic.x"))),
                "域名解析不了 → connect");
        check(LicenseState.FAIL_CONNECT.equals(
                        LicenseState.classifyFail(new java.net.ConnectException("refused"))),
                "连不上 → connect");
        check(LicenseState.FAIL_CONNECT.equals(
                        LicenseState.classifyFail(new javax.net.ssl.SSLException("handshake"))),
                "TLS 握手坏了 → connect");
        check(LicenseState.FAIL_HTML.equals(LicenseState.classifyFail(
                        new java.io.IOException("not json from https://lic.caogenfunan.me"))),
                "返回的是网页 → html（主域被质询就长这样）");
        check(LicenseState.FAIL_EMPTY.equals(
                        LicenseState.classifyFail(new java.io.IOException("empty body 500"))),
                "空响应 → empty");
        check(LicenseState.FAIL_OTHER.equals(LicenseState.classifyFail(new Exception("???"))),
                "认不出的 → other，不瞎猜");
        check(LicenseState.FAIL_OTHER.equals(LicenseState.classifyFail(null)),
                "null → other，不抛 NPE");

        check(!LicenseState.failReason(LicenseState.FAIL_HTML).isEmpty(), "html 有话");
        check(LicenseState.failReason(null).equals("验证没成功"), "null 也给一句稳妥话");
        check(LicenseState.failReason("乱写").equals("验证没成功"), "没登记的分类不编原因");
        // 失败文案里不许出现「撤销/过期/失效」这类判定词：验证没成功 ≠ 授权没了
        String[] words = {"撤销", "过期", "失效", "停用"};
        String[] kinds = {LicenseState.FAIL_CONNECT, LicenseState.FAIL_TIMEOUT,
                LicenseState.FAIL_HTML, LicenseState.FAIL_EMPTY, LicenseState.FAIL_OTHER};
        for (String k : kinds) {
            String msg = LicenseState.failReason(k);
            for (String w : words) {
                check(!msg.contains(w), "失败文案不含判定词：" + k + " 不含「" + w + "」");
            }
        }
    }

    /* ==================== 请求体形状（事故回归） ==================== */

    /**
     * 2026-10-27 现场事故：设备上激活一律回「缺少设备指纹或激活码」。
     * 原因是 base() 把 `}` 写死，调用方再往后拼 `,"code":"…"`，
     * 拼出 `{…},"code":"…"` —— Worker 解析失败当空对象，于是带码的请求全废，
     * 不带码的首启试用反而一直正常。这里逐字钉死请求体。
     */
    private static void bodyJson() {
        check("{\"fp\":\"F\",\"app\":\"1.0\",\"api\":\"v1\",\"hw\":\"M\"}".equals(
                LicenseState.deviceJson("F", "1.0", "v1", "M", null, null)), "无码请求体逐字正确");
        check("{\"fp\":\"F\",\"app\":\"1.0\",\"api\":\"v1\",\"hw\":\"M\",\"code\":\"ABCD\"}".equals(
                LicenseState.deviceJson("F", "1.0", "v1", "M", "ABCD", null)), "带码请求体逐字正确");
        check(LicenseState.deviceJson("F", "1.0", "v1", "M", "", "").endsWith("\"hw\":\"M\"}"),
                "空 code / emgId 不写入键");
        check(LicenseState.deviceJson("F", "1.0", "v1", "M", "A", "E")
                .endsWith(",\"code\":\"A\",\"emgId\":\"E\"}"), "code 与 emgId 都在末尾且只收一次 }");

        // 形状不变量：最后一个字符必须是 }，且不允许出现 `},`（正是事故形态）
        String[] shapes = {
                LicenseState.deviceJson("F", "1.0", "v1", "M", null, null),
                LicenseState.deviceJson("F", "1.0", "v1", "M", "ABCD", null),
                LicenseState.deviceJson("F", "1.0", "v1", "M", "ABCD", "EMG1.X"),
        };
        boolean tailOk = true, noStrayClose = true;
        for (String s : shapes) {
            if (!s.endsWith("}")) tailOk = false;
            if (s.contains("},")) noStrayClose = false;
        }
        check(tailOk, "请求体都以 } 结尾");
        check(noStrayClose, "请求体里不出现 `},`（对象提前闭合的事故形态）");

        // 转义：引号与反斜杠必须先转义再进字符串，否则同样解析失败
        check(LicenseState.deviceJson("F", "a\"b", "v1", "M\\N", null, null)
                .contains("\"app\":\"a\\\"b\""), "双引号转义");
        check(LicenseState.deviceJson("F", "a", "v1", "M\\N", null, null)
                .contains("\"hw\":\"M\\\\N\""), "反斜杠转义");
        check(LicenseState.esc(null).isEmpty() && LicenseState.esc("").isEmpty(), "null / 空串转义为空");
        check("\\u0007".equals(LicenseState.esc("\u0007")), "控制字符转成 \\uXXXX");
    }

    private static String sha256Hex(byte[] data) throws Exception {        byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte x : d) {
            String h = Integer.toHexString(x & 0xFF);
            if (h.length() == 1) sb.append('0');
            sb.append(h);
        }
        return sb.toString();
    }

    private static byte[] sign(KeyPair kp, String payload) throws Exception {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(kp.getPrivate());
        s.update(payload.getBytes("UTF-8"));
        return s.sign();
    }

    /* ==================== 辅助 ==================== */

    private static byte[] b(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void check(boolean ok, String what) {
        n++;
        if (!ok) throw new AssertionError("第 " + n + " 项失败: " + what);
    }
}

package com.seagull.floatdesktop;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 高德导航信息客户端（批次 AN，K4）。
 *
 * 数据来源是高德官方开放的车联服务（com.autonavi.minimap.service.NAVIGATION_SERVICE，
 * 高德地图开放平台"车机/车联 Link SDK"定义的接口）：bind 上去、注册一个回调 Binder，
 * 导航状态以 JSON 推过来。只读数据，不碰高德进程 —— 画中画/桌面完全不受影响。
 *
 * 协议要点（互操作所必需的接口事实）：
 *   · 控制端 ILinkSdkControl：1=authenticate（返回 JSON，status=success 视为通过），
 *     3=registerListener、4=unregisterListener（传回调 Binder，返回 boolean）；
 *   · 回调端 ILinkSdkCallback：1=onEvent(payload)，2=onEvent(payload, fd)（大包走 fd）；
 *   · payload 可选加密：{encrypted:true, content:base64}，content 解出
 *     [aadLen|aad|keyLen|key|12B nonce|密文]，AES/GCM/NoPadding tag 128；
 *   · 明文 JSON：datas[].type==4 是导航状态，data 里的字段见 {@link NavState}。
 *
 * 数据保鲜（清单 R3）：8s 无更新判过期清空；断连/绑死/空绑定三路全清。
 */
public final class AmapNavClient {

    private static final String TAG = "SeagullNav";
    /** 导航状态在 datas[] 里的 type 值（高德 LinkSDK 协议）。 */
    private static final int TYPE_NAV_STATE = 4;
    /** 8s 无更新 = 导航已结束或播报停了，状态作废。 */
    private static final long STALE_MS = 8_000L;

    /** 一次导航快照（清单 R2 只取这 8 个字段）。state==null 表示"当前没有导航"。 */
    public static final class NavState {
        public final int eventType;            // 播报事件类型（高德枚举，原样透传）
        public final int maneuverId;           // 转向动作 id
        public final int segmentRemainM;       // 本路段剩余距离（米）
        public final int speedKph;             // 当前速度
        public final int routeRemainS;         // 全程剩余时间（秒）
        public final int routeRemainM;         // 全程剩余距离（米）
        public final String roadName;          // 当前路名
        public final String nextRoadName;      // 下一条路名

        NavState(int eventType, int maneuverId, int segmentRemainM, int speedKph,
                 int routeRemainS, int routeRemainM, String roadName, String nextRoadName) {
            this.eventType = eventType;
            this.maneuverId = maneuverId;
            this.segmentRemainM = segmentRemainM;
            this.speedKph = speedKph;
            this.routeRemainS = routeRemainS;
            this.routeRemainM = routeRemainM;
            this.roadName = roadName;
            this.nextRoadName = nextRoadName;
        }
    }

    public interface Listener { void onNavState(NavState state); }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CallbackBinder cb = new CallbackBinder();
    /** 8s 保鲜定时器：到点说明高德不再推状态（导航结束），清空。 */
    private final Runnable stale = () -> post(null);
    private Control control;
    private boolean bound;
    private boolean closed;
    /** 批次 XN2：最近一次成功 start 的包名（断线重绑用）。 */
    private volatile String lastPkg;
    /** 批次 XN2：断线重绑看门狗已挂标志（防重复 postDelayed）。 */
    private boolean rebindArmed;

    /** 单例：桌面全进程一份（HomeActivity 起，设置页读状态）。 */
    private static volatile AmapNavClient sInstance;

    public static AmapNavClient get(Context c) {
        if (sInstance == null) {
            synchronized (AmapNavClient.class) {
                if (sInstance == null) sInstance = new AmapNavClient(c);
            }
        }
        return sInstance;
    }

    private AmapNavClient(Context c) {
        this.ctx = c.getApplicationContext();
    }

    /* ---------------- 订阅者（NavCard 等多个 UI 可同时听） ---------------- */

    private final java.util.concurrent.CopyOnWriteArrayList<Listener> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile NavState last;

    public void addListener(Listener l) { if (l != null) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }
    /** 最近一次状态（可能为 null）：卡片恢复显隐用。 */
    public NavState last() { return last; }
    /** 服务是否绑上了（设置页状态行用）。 */
    public boolean connected() { return control != null; }

    private void deliver(NavState s) {
        last = s;
        for (Listener l : listeners) {
            try { l.onNavState(s); } catch (Throwable t) { Log.w(TAG, "listener 异常", t); }
        }
    }

    /* ---------------- 绑定生命周期 ---------------- */

    /** 绑定（幂等）。包名由调用方给：手机版 com.autonavi.minimap / 车机版实测后可换。 */
    public synchronized void start(String pkg) {
        if (closed || bound || pkg == null || pkg.isEmpty()) return;
        lastPkg = pkg;   // 批次 XN2：断线重绑用
        Intent i = new Intent("com.autonavi.minimap.service.NAVIGATION_SERVICE");
        i.setPackage(pkg);
        try {
            bound = ctx.bindService(i, conn, Context.BIND_AUTO_CREATE);
            if (!bound) Log.i(TAG, pkg + " 未提供导航服务（未装或版本不开放）");
        } catch (Throwable t) {
            bound = false;
            Log.w(TAG, "bind 失败: " + t.getClass().getSimpleName());
        }
    }

    public synchronized void stop() {
        closed = false;
        unschedPoll();
        disarmRebind();   // 批次 XN2：主动停时看门狗也停
        main.removeCallbacks(stale);
        if (control != null) {
            try { control.unregister(cb); } catch (Throwable ignore) {}
            control = null;
        }
        if (bound) {
            try { ctx.unbindService(conn); } catch (Throwable ignore) {}
            bound = false;
        }
        // 批次 XN8 修 P1-1：stop 可从后台线程调（NavSource.apply ← ConfigPort
        // 导入线程/CrashGuard）。deliver 会进 NavCard.showQuick → setVisibility，
        // 后台线程直接操作视图 = CalledFromWrongThreadException。回主线程发。
        main.post(() -> { if (!closed) deliver(null); });
    }

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            if (closed) return;
            disarmRebind();   // 批次 XN2：连上了拆看门狗
            control = new Control(service);
            try {
                String auth = control.authenticate();
                boolean ok = control.register(cb);
                Log.i(TAG, "导航服务已连接 registered=" + ok + " authOk=" + authOk(auth));
                if (!ok) post(null);
            } catch (Throwable t) {
                Log.w(TAG, "注册回调失败: " + t.getClass().getSimpleName());
                post(null);
            }
            // 批次 XN2：高德不是纯推送——参考实现（用户材料「开源说明及系统架构」
            // §2.1 第 4 步）要求周期 cmd=5 查询结构化导航信息 + cmd=7 触发关键
            // 数据刷新，只有「普通导航快照和部分事件」由高德主动推。此前只注册
            // 不拉，主快照可能永远不来（真机症状：连接/认证/注册全绿、导航中、
            // 卡片零数据零错误日志）。这里起 5s 轮询，onDestroy 停。
            schedPoll();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            Log.w(TAG, "服务断连（高德进程被杀），10s 后自动重绑");   // 批次 XN2：断连不再静默
            control = null;
            bound = false;   // 系统侧已解绑，本地标志同步复位（否则 start 永远短路，看门狗白叫）
            unschedPoll();
            armRebind();     // 批次 XN2：MIUI 杀高德是常态，断线必须自愈，否则卡片到下次回桌面都哑
            post(null);   // 强杀高德：清干净，不残留旧状态（验收 R3）
        }

        @Override public void onBindingDied(ComponentName name) {
            Log.w(TAG, "binding died，解绑后看门狗重绑");   // 批次 XN2
            control = null;
            bound = false;
            try { ctx.unbindService(conn); } catch (Throwable ignore) {}   // died 状态必须先解绑才能重绑
            unschedPoll();
            armRebind();
            post(null);
        }

        @Override public void onNullBinding(ComponentName name) {
            Log.w(TAG, "onNullBinding，看门狗重绑");   // 批次 XN2
            control = null;
            bound = false;
            unschedPoll();
            armRebind();
            post(null);
        }
    };

    /* ---------------- 批次 XN2：周期拉取（cmd=5 / cmd=7） ----------------
     * 高德 LinkSDK 的结构化导航信息不全是主动推：官方参考实现要求周期
     * cmd=5 查询 + cmd=7 触发关键数据刷新。轮询只走主线程 handler，异常
     * 静默（bind 已死时下一次 stop/重连会收拾）；收到载荷即证明拉取路通。 */

    private static final long POLL_MS = 5_000L;
    private boolean polling;

    private void schedPoll() {
        if (polling || closed) return;
        polling = true;
        main.postDelayed(pollTask, POLL_MS);
    }

    private void unschedPoll() {
        polling = false;
        main.removeCallbacks(pollTask);
    }

    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            polling = false;
            Control c = control;
            if (closed || c == null) return;
            try {
                c.kick(5);   // 查询结构化导航信息
                c.kick(7);   // 触发关键数据刷新
                Log.i(TAG, "poll cmd5/7 已发");   // 批次 XN2 诊断
            } catch (Throwable t) {
                Log.w(TAG, "cmd 拉取失败: " + t.getClass().getSimpleName());
            }
            schedPoll();     // control 断开时下一轮进来直接 return，重连后 onServiceConnected 再挂
        }
    };

    /* ---------------- 批次 XN2：断线自动重绑看门狗 ----------------
     * 真机实证：MIUI 会杀手机高德后台（pid 8389→26792 换代），AmapLinkService
     * 断连后原实现停在 control=null 永久哑火——onResume 才有机会重绑，车机上
     * 桌面常驻根本不回 onResume。看门狗：断连 10s 后若仍未连上则原包名重绑
     * （start 幂等：bound=true 短路，但断连后 bound 已为 false，会真 bind）。
     * 挂在重绑自身：每次尝试后重新武装，连上（onServiceConnected）即拆。 */

    private static final long REBIND_MS = 10_000L;

    private void armRebind() {
        if (rebindArmed || closed) return;
        rebindArmed = true;
        main.postDelayed(rebindTask, REBIND_MS);
    }

    private void disarmRebind() {
        rebindArmed = false;
        main.removeCallbacks(rebindTask);
    }

    private final Runnable rebindTask = new Runnable() {
        @Override public void run() {
            rebindArmed = false;
            if (closed || control != null) return;   // 连上了就不用管
            String pkg = lastPkg;
            Log.w(TAG, "重绑看门狗触发 pkg=" + pkg);
            if (pkg != null && !pkg.isEmpty()) start(pkg);   // start 幂等，bound 已在断连时复位
            armRebind();     // 没连上就 10s 后再来；连上后 onServiceConnected 拆
        }
    };

    private static boolean authOk(String auth) {        if (auth == null || auth.isEmpty()) return false;
        try { return "success".equals(new JSONObject(auth).optString("status")); }
        catch (Throwable t) { return false; }
    }

    /* ---------------- 载荷：解包 → 找 type=4 → 交订阅者 ---------------- */

    private void onPayload(String payload) {
        if (closed || payload == null || payload.isEmpty()) return;
        // 批次 XN2 诊断期：无条件打（定修后降为 VERBOSE）
        Log.d(TAG, "onPayload len=" + payload.length()
                + " head=" + payload.substring(0, Math.min(120, payload.length())));
        try {
            JSONObject root = new PayloadCodec(payload).decode();
            // 批次 XN2 真根因修复：实测协议里 datas 是**字符串化的 JSON 数组**
            // （双重序列化，"datas":"[{\"type\":4,...}]"，带 bizType 分组），不是
            // 文档 §2.1 写的裸数组——optJSONArray 恒 null，type=4 快照自批次 AN
            // 起一直在这行被静默丢弃。双形态兼容：数组直接用，字符串再解一层。
            JSONArray datas = datasArray(root);
            if (datas == null) return;   // 心跳/鉴权回执（keys=transferId/dataLength/timestamp）
            for (int i = 0; i < datas.length(); i++) {
                JSONObject entry = datas.optJSONObject(i);
                if (entry == null || entry.optInt("type", -1) != TYPE_NAV_STATE) continue;
                JSONObject d = objOrParsed(entry.opt("data"));
                if (d == null) continue;
                // 批次 XN7 复盘：帧级 Log.i（每秒 1 条）+ AmapProto 每帧 600 字符
                // 协议日志，会把 256KB 主缓冲里其他组件的日志冲掉——降 Log.d。
                Log.d(TAG, "导航快照 evt=" + d.optInt("eventType", 0)
                        + " 剩余=" + d.optInt("routeRemainDist", 0) + "m"
                        + " 路=" + clean(d.optString("curRouteName", "")));
                post(new NavState(
                        d.optInt("eventType", 0),
                        d.optInt("curManeuverID", 0),
                        Math.max(0, d.optInt("segmentRemainDist", 0)),
                        Math.max(0, (int) Math.round(d.optDouble("speed", 0d))),
                        Math.max(0, d.optInt("routeRemainTime", 0)),
                        Math.max(0, d.optInt("routeRemainDist", 0)),
                        clean(d.optString("curRouteName", "")),
                        clean(d.optString("nextRouteName", ""))));
            }
        } catch (Throwable t) {
            Log.w(TAG, "载荷解析失败: " + t.getClass().getSimpleName());
        }
    }

    /** 批次 XN2：datas 兼容裸数组（文档口径）与字符串化数组（实测协议）。 */
    private static JSONArray datasArray(JSONObject root) {
        Object raw = root.opt("datas");
        if (raw instanceof JSONArray) return (JSONArray) raw;
        if (raw instanceof String) {
            try { return new JSONArray((String) raw); } catch (Throwable ignore) {}
        }
        return null;
    }

    /** 批次 XN2：data 兼容对象与字符串化对象（实测 type=16/23 的 data 就是字符串）。 */
    private static JSONObject objOrParsed(Object raw) {
        if (raw instanceof JSONObject) return (JSONObject) raw;
        if (raw instanceof String) {
            try { return new JSONObject((String) raw); } catch (Throwable ignore) {}
        }
        return null;
    }

    /** 送到主线程 + 重挂保鲜定时器。null 状态（过期/断连）不挂定时器。 */
    private void post(NavState s) {
        main.removeCallbacks(stale);
        main.post(() -> {
            if (closed) return;
            deliver(s);
            if (s != null) main.postDelayed(stale, STALE_MS);
        });
    }

    private static String clean(String v) {
        String s = v == null ? "" : v.trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    /* ---------------- 回调 Binder（高德把事件 transact 进来） ---------------- */

    private final class CallbackBinder extends Binder implements IInterface {
        private static final String DESCRIPTOR = "com.amap.linksdk.aidldefine.ILinkSdkCallback";

        CallbackBinder() { attachInterface(this, DESCRIPTOR); }

        @Override public IBinder asBinder() { return this; }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(DESCRIPTOR);
                return true;
            }
            // 1=纯字符串载荷；2=字符串 + 大包 fd（读干 fd 里的 JSON 再解析一次）
            if (code != 1 && code != 2) {
                Log.i(TAG, "cb 未处理事务码 " + code);   // 批次 XN2 诊断：回调信封对不对的裁决性证据
                return super.onTransact(code, data, reply, flags);
            }
            data.enforceInterface(DESCRIPTOR);
            String payload = data.readString();
            ParcelFileDescriptor fd = null;
            if (code == 2 && data.readInt() != 0) {
                fd = ParcelFileDescriptor.CREATOR.createFromParcel(data);
            }
            onPayload(payload);
            if (fd != null) {
                try (ParcelFileDescriptor.AutoCloseInputStream in =
                             new ParcelFileDescriptor.AutoCloseInputStream(fd);
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    onPayload(out.toString(StandardCharsets.UTF_8.name()));
                } catch (Throwable t) {
                    Log.w(TAG, "fd 载荷读取失败: " + t.getClass().getSimpleName());
                }
            }
            if (reply != null) reply.writeNoException();
            return true;
        }
    }

    /* ---------------- 控制端（向高德 transact） ---------------- */

    private static final class Control {
        private static final String DESCRIPTOR = "com.amap.linksdk.aidldefine.ILinkSdkControl";
        private final IBinder b;

        Control(IBinder b) { this.b = b; }

        String authenticate() throws RemoteException { return call(1, null); }

        boolean register(IInterface cb) throws RemoteException { return call(3, cb) != null; }

        boolean unregister(IInterface cb) throws RemoteException { return call(4, cb) != null; }

        /** 批次 XN2：cmd=5 查询结构化导航信息 / cmd=7 触发关键数据刷新。
         *  参考实现经同一 ILinkSdkControl 通道发 cmd；返回值（若有）忽略——
         *  数据统一从已注册回调回来。 */
        void kick(int cmd) throws RemoteException {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeInt(cmd);
                b.transact(2, data, reply, 0);   // 事务号 2 = query（与 1=auth/3=register/4=unregister 并列）
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        /** 1/4 返回 String，3 返回 int —— 统一跑一趟，按事务号取对应返回值。 */
        private String call(int code, IInterface cb) throws RemoteException {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                if (cb != null) data.writeStrongBinder(cb.asBinder());
                b.transact(code, data, reply, 0);
                reply.readException();
                return code == 3 ? (reply.readInt() != 0 ? "1" : null) : reply.readString();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }
    }

    /* ---------------- 载荷编解码（明文 / AES-GCM 信封两种） ---------------- */

    private static final class PayloadCodec {
        private final String raw;

        PayloadCodec(String raw) { this.raw = raw; }

        JSONObject decode() throws Exception {
            JSONObject env = new JSONObject(raw);
            if (!env.optBoolean("encrypted", false)) return env;
            byte[] blob = Base64.decode(env.getString("content"), Base64.DEFAULT);
            ByteBuffer buf = ByteBuffer.wrap(blob);
            int aadLen = buf.getInt();
            if (aadLen < 0 || aadLen > 1024 || buf.remaining() < aadLen + 4) {
                throw new IllegalArgumentException("aad 长度非法");
            }
            byte[] aad = new byte[aadLen];
            buf.get(aad);
            int keyLen = buf.getInt();
            if ((keyLen != 16 && keyLen != 24 && keyLen != 32)
                    || buf.remaining() < keyLen + 28) {
                throw new IllegalArgumentException("key 长度非法");
            }
            byte[] key = new byte[keyLen];
            buf.get(key);
            byte[] nonce = new byte[12];
            buf.get(nonce);
            byte[] cipherText = new byte[buf.remaining()];
            buf.get(cipherText);

            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, nonce));
            c.updateAAD(aad);
            return new JSONObject(new String(c.doFinal(cipherText), StandardCharsets.UTF_8));
        }
    }
}

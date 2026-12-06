package cn.b4qaq.simplefetchdroid.eclipse;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.sf.SfBridge;
import cn.b4qaq.simplefetchdroid.ui.MainActivity;

/**
 * Eclipse 快应用（moe.mcns.Eclipse）interconnect 协议客户端。
 *
 * 协议要点（见 interconnect-api.md）：
 *  - 纯文本握手：手机发送字符串 "start"（非 JSON）→ 手表回 {"type":"ready"}。
 *  - 信封：{type, status?, data?}；status 缺省或 "OK" 表示成功。
 *  - GET_ 读请求回执去掉 GET_ 前缀（GET_SETTINGS → SETTINGS）；
 *    PUT_/DEL_/MOV_ 写请求回执 <原类型>_DONE（PUT_SETTINGS → PUT_SETTINGS_DONE）。
 *
 * 实现：每台设备一个实例（按 MAC 静态注册），请求严格串行——同一时刻只有一个
 * 在途请求，按「期望回执类型」匹配响应，超时自动失败并继续下一个。
 * 设备侧消息由 MainActivity.onInterconnectMessageFor 路由到 {@link #dispatch}。
 */
public final class EclipseClient {

    public static final String TAG = "EclipseClient";
    /** 手表端 Eclipse 快应用包名。 */
    public static final String PKG = "moe.mcns.Eclipse";

    /** 连接状态：未连接 / 桥接连接中（SF 握手）/ 协议就绪（start 握手完成）。 */
    public static final int STATE_IDLE = 0;
    public static final int STATE_CONNECTING = 1;
    public static final int STATE_READY = 2;

    /** 单请求回执回调：ok=false 时 status 为错误文本或 "timeout"；data 可能是 JSONObject 或 JSONArray。 */
    public interface Callback {
        void onResult(boolean ok, String status, Object data);
    }

    /** 状态变化监听（主线程回调）。 */
    public interface StateListener {
        void onStateChanged(int state);
    }

    /** 诊断日志回调（MainActivity 注入 → 主界面日志区，便于真机排查协议问题）。 */
    public interface DebugSink {
        void onDebug(String line);
    }

    private static volatile DebugSink sDebug;

    /** 注入诊断日志出口（任意线程回调，实现方自行切线程）。 */
    public static void setDebugSink(DebugSink s) {
        sDebug = s;
    }

    private void debug(String line) {
        Log.i(TAG, "[" + mac + "] " + line);
        DebugSink s = sDebug;
        if (s != null) {
            try {
                s.onDebug(line);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 一个在途请求。 */
    private static final class Pending {
        final String reqType;      // 发出的请求类型（纯文本握手为 null）
        final JSONObject data;     // 请求 data（可为 null）
        final String expectType;   // 期望回执的 type
        final long timeoutMs;
        final Callback cb;
        boolean done = false;
        int retries = 1;           // 超时自动重发次数（手表端偶发不回执时自愈）

        Pending(String reqType, JSONObject data, String expectType, long timeoutMs, Callback cb) {
            this.reqType = reqType;
            this.data = data;
            this.expectType = expectType;
            this.timeoutMs = timeoutMs;
            this.cb = cb;
        }

        String label() {
            return reqType == null ? "start" : reqType;
        }
    }

    /** 按 MAC 的实例注册表（BLE 回调线程读，UI 线程写 → 用同步 Map）。 */
    private static final Map<String, EclipseClient> sClients =
            java.util.Collections.synchronizedMap(new LinkedHashMap<String, EclipseClient>());

    private final String mac;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final ArrayDeque<Pending> queue = new ArrayDeque<>();
    private Pending current;

    private volatile int state = STATE_IDLE;
    private volatile StateListener listener;
    /** 用户仍希望保持连接（用于桥接闪断后自动恢复握手）。 */
    private volatile boolean wantConnect = false;
    /** 握手进行中（握手不走请求队列，避免与业务请求互相堵塞）。 */
    private boolean handshaking = false;
    /** 握手剩余尝试次数。 */
    private int handshakeAttempts = 0;
    /** 已收到协议层 ready，但 SF 桥接层尚未 CONNECTED（低版本安卓上 ready 可能提前 2 秒到达）。 */
    private boolean protocolReadyPending = false;
    /** SF 桥接层是否已 CONNECTED：只有它和协议 ready 都满足才真正进入 READY 发业务请求。 */
    private boolean bridgeConnected = false;

    // ==================== 数据缓存（页面退出后保留，重进页面直接渲染） ====================
    // 由 EclipseSyncActivity 在各刷新成功回调写入；Activity 重建时从这里读取渲染，
    // 只有手动点「刷新」才重新向手表请求。
    private org.json.JSONArray cacheSessions;
    private JSONObject cacheProviders;
    private org.json.JSONArray cachePrompts;
    private org.json.JSONArray cacheFiles;
    private String cacheOverview;
    private String cacheFilesView;

    /** 是否有任何缓存数据。 */
    public boolean hasCache() {
        return cacheOverview != null || cacheFiles != null || cacheSessions != null
                || cacheProviders != null || cachePrompts != null;
    }

    public void putCacheSessions(org.json.JSONArray v) { cacheSessions = v; }
    public void putCacheProviders(JSONObject v) { cacheProviders = v; }
    public void putCachePrompts(org.json.JSONArray v) { cachePrompts = v; }
    public void putCacheFiles(org.json.JSONArray v) { cacheFiles = v; }
    public void putCacheOverview(String v) { cacheOverview = v; }
    public void putCacheFilesView(String v) { cacheFilesView = v; }
    public org.json.JSONArray getCacheSessions() { return cacheSessions; }
    public JSONObject getCacheProviders() { return cacheProviders; }
    public org.json.JSONArray getCachePrompts() { return cachePrompts; }
    public org.json.JSONArray getCacheFiles() { return cacheFiles; }
    public String getCacheOverview() { return cacheOverview; }
    public String getCacheFilesView() { return cacheFilesView; }

    /** 清空全部缓存（切换目标设备时调用）。 */
    public void clearCache() {
        cacheSessions = null;
        cacheProviders = null;
        cachePrompts = null;
        cacheFiles = null;
        cacheOverview = null;
        cacheFilesView = null;
    }

    private EclipseClient(String mac) {
        this.mac = mac;
    }

    /** 取指定设备的客户端实例（懒创建）。 */
    public static EclipseClient forDevice(String mac) {
        if (mac == null || mac.isEmpty()) return null;
        synchronized (sClients) {
            EclipseClient c = sClients.get(mac);
            if (c == null) {
                c = new EclipseClient(mac);
                sClients.put(mac, c);
            }
            return c;
        }
    }

    /** MainActivity 路由入口：设备侧消息（任意线程）。 */
    public static void dispatch(String mac, String text) {
        EclipseClient c = forDevice(mac);
        if (c != null) c.onDeviceMessage(text);
    }

    /** MainActivity 桥接状态通知：可能来自 BLE 回调线程，统一切主线程后处理。 */
    public static void onBridgeStatus(String mac, SfBridge.Status status) {
        EclipseClient c = sClients.get(mac);
        if (c == null) return;
        c.main.post(() -> c.handleBridgeStatus(status));
    }

    /** 主线程：桥接状态处理。 */
    private void handleBridgeStatus(SfBridge.Status status) {
        if (status == SfBridge.Status.CONNECTED) {
            bridgeConnected = true;
            if (!wantConnect) return;
            if (protocolReadyPending) {
                // 协议 ready 已提前到达（低版本安卓常见）：桥接此刻才真正就绪，
                // 现在才完成握手进入 READY，避免过早 READY 被后续桥接波动打回导致队列被清空
                protocolReadyPending = false;
                debug("SF 桥接就绪（协议 ready 曾提前到达），完成握手");
                finishHandshake(true);
            } else if (state == STATE_CONNECTING && !handshaking) {
                // 正常顺序：桥接先就绪 → 发送协议握手
                startHandshake();
            }
        } else if (status == SfBridge.Status.DISCONNECTED || status == SfBridge.Status.FAILED) {
            bridgeConnected = false;
            onLinkDown();
        }
    }

    // ==================== 对外 API ====================

    public String getMac() {
        return mac;
    }

    public int getState() {
        return state;
    }

    public void setStateListener(StateListener l) {
        listener = l;
        if (l != null) l.onStateChanged(state);
    }

    /**
     * 连接 Eclipse：先重新拉起手表端 Eclipse 应用（刷新其 interconnect 消息处理器，
     * 避免应用后台过久导致的「不回执」），桥接 CONNECTED 后发送纯文本 "start"
     * 完成协议握手，成功后进入 STATE_READY。
     */
    public void connect() {
        DeviceSession s = MainActivity.getStaticSessionFor(mac);
        SfBridge b = MainActivity.getStaticBridgeFor(mac);
        if (s == null || !s.isAuthed() || b == null) {
            setState(STATE_IDLE);
            return;
        }
        // 清空残留的在途请求/队列，避免握手被卡住
        failAll("reset");
        wantConnect = true;
        protocolReadyPending = false;
        bridgeConnected = false;
        setState(STATE_CONNECTING);
        // 始终重新拉起应用，让 SF 桥接走真实握手：低版本安卓上协议 ready 可能
        // 比桥接 CONNECTED 早 2 秒，绝不能凭残留的 CONNECTED 状态提前进 READY。
        b.connectApp(PKG);
        debug("连接 Eclipse：重新拉起应用，等待 SF 桥接就绪后握手");
        // 兜底：3 秒内既无 CONNECTED 回调、也无提前到达的 ready → 直接发 start
        //（兼容桥接状态不同步；若 ready 已暂存则等桥接回调，避免重复握手）
        main.postDelayed(() -> {
            if (wantConnect && state == STATE_CONNECTING && !handshaking
                    && !protocolReadyPending && !bridgeConnected) {
                debug("未收到桥接就绪回调，直接发送握手");
                startHandshake();
            }
        }, 3000);
    }

    /** 断开：清空队列，桥接状态复位由 SfBridge 管理（这里仅复位本层状态）。 */
    public void shutdown() {
        wantConnect = false;
        handshaking = false;
        protocolReadyPending = false;
        bridgeConnected = false;
        failAll("disconnected");
        state = STATE_IDLE;
        notifyState();
    }

    /** 发送一条协议请求并排队等待回执（串行执行）。 */
    public void request(String reqType, JSONObject data, String expectType,
                        long timeoutMs, Callback cb) {
        queue.add(new Pending(reqType, data, expectType, timeoutMs, cb));
        pump();
    }

    // ==================== 内部实现 ====================

    /**
     * 开始协议握手：纯文本 "start" → 等待 {"type":"ready"}。
     * 握手独立于请求队列（重试由专用定时器驱动），避免与业务请求互相堵塞。
     */
    private void startHandshake() {
        if (handshaking) return; // 已在进行中（重试定时器会自动重发）
        handshaking = true;
        handshakeAttempts = 3;
        sendStartAttempt();
    }

    /** 发送一次 start 并挂 8 秒超时定时器（超时自动重发，共 3 次尝试）。 */
    private void sendStartAttempt() {
        DeviceSession s = MainActivity.getStaticSessionFor(mac);
        if (s == null || !s.isAuthed()) {
            finishHandshake(false);
            return;
        }
        try {
            s.sendInterconnect(PKG, "start");
            debug("→ start（协议握手，剩余尝试 " + handshakeAttempts + "）");
        } catch (Exception e) {
            debug("✗ start 发送失败: " + e.getMessage());
            finishHandshake(false);
            return;
        }
        handshakeAttempts--;
        main.postDelayed(() -> {
            if (!handshaking) return; // 已收到 ready，定时器作废
            if (handshakeAttempts > 0) {
                debug("⏱ start 超时，自动重试");
                sendStartAttempt();
            } else {
                debug("✗ 握手超时（3 次尝试均无 ready）");
                finishHandshake(false);
            }
        }, 8000);
    }

    /** 握手终结：成功进入就绪；失败清空积压请求并复位（绝不留下「永远读取中」）。 */
    private void finishHandshake(boolean ok) {
        handshaking = false;
        if (ok) {
            wantConnect = true;
            protocolReadyPending = false;
            completeReady();
        } else {
            wantConnect = false;
            protocolReadyPending = false;
            failAll("握手失败");
            setState(STATE_IDLE);
        }
    }

    /** 取下一个排队请求发送（主线程）：仅协议就绪后才开始业务请求。 */
    private void pump() {
        if (state != STATE_READY) return; // 未就绪时请求留在队列，就绪后由 completeReady 触发
        if (current != null) return;
        Pending p = queue.poll();
        if (p == null) return;
        pumpWith(p, () -> {
            DeviceSession s = MainActivity.getStaticSessionFor(mac);
            if (s == null || !s.isAuthed()) {
                complete(p, false, "device offline", null);
                return;
            }
            try {
                JSONObject msg = new JSONObject();
                msg.put("type", p.reqType);
                if (p.data != null) msg.put("data", p.data);
                s.sendInterconnect(PKG, msg.toString());
                debug("→ " + p.reqType + (p.data == null ? "" : " " + brief(p.data)));
            } catch (Exception e) {
                debug("✗ " + p.label() + " 发送失败: " + e.getMessage());
                complete(p, false, "send failed", null);
            }
        });
    }

    /**
     * 泛化执行：切主线程 → 执行 sender → 挂超时定时器。
     * 串行保护：若此刻已有在途请求（理论上不会发生），把请求塞回队首。
     * 超时后自动重发（最多 Pending.retries 次），用于对端偶发不回执时的自愈。
     */
    private void pumpWith(final Pending p, final Runnable sender) {
        main.post(() -> {
            if (current != null) {
                queue.addFirst(p);
                return;
            }
            current = p;
            armTimeout(p, sender);
        });
    }

    /** 发送（或重发）在途请求并挂超时定时器。 */
    private void armTimeout(final Pending p, final Runnable sender) {
        if (sender != null) sender.run();
        main.postDelayed(() -> {
            if (current != p || p.done) return;
            if (p.retries > 0) {
                p.retries--;
                debug("⏱ " + p.label() + " 超时，自动重试（剩余 " + p.retries + " 次）");
                armTimeout(p, sender);
            } else {
                debug("✗ " + p.label() + " 超时无回执（重试已用尽）");
                complete(p, false, "timeout", null);
            }
        }, p.timeoutMs);
    }

    /** 请求 data 摘要（诊断日志用）。 */
    private static String brief(JSONObject d) {
        String s = d.toString();
        return s.length() > 100 ? s.substring(0, 100) + "…" : s;
    }

    /** 设备侧消息入口（任意线程）：切主线程后按期望类型匹配。 */
    private void onDeviceMessage(String text) {
        main.post(() -> handleDeviceMessage(text));
    }

    private void handleDeviceMessage(String text) {
        JSONObject msg;
        try {
            msg = new JSONObject(text);
        } catch (Exception e) {
            debug("← 非 JSON 消息: " + (text == null ? "" : text.length() > 80
                    ? text.substring(0, 80) : text));
            return;
        }
        String type = msg.optString("type", "");
        String status = msg.optString("status", "OK");
        boolean statusOk = status.isEmpty() || "OK".equals(status);
        // data 可能是对象（SESSION/PROVIDERS/SETTINGS…）或数组（SESSION_LIST/PROMPTS/MESSAGES…）
        Object data = msg.opt("data");

        // 握手回执：握手进行中或连接流程中收到 ready
        // 关键：低版本安卓上 ready 可能比 SfBridge 层 CONNECTED 早约 2 秒到达。
        // 若桥接尚未 CONNECTED 就进 READY，随后桥接状态波动会把 state 打回并清空队列，
        // 导致业务请求永远发不出（日志只有 ready、无任何 GET）。此处先暂存，
        // 等桥接真正 CONNECTED 时（handleBridgeStatus）再统一完成握手。
        if ("ready".equals(type)) {
            if (handshaking || state == STATE_CONNECTING) {
                if (bridgeConnected) {
                    debug("← ready（OK）");
                    finishHandshake(true);
                } else {
                    protocolReadyPending = true;
                    debug("← ready（OK，桥接未就绪，暂存待桥接 CONNECTED 后完成握手）");
                }
            } else {
                debug("← ready（未在握手，忽略）");
            }
            return;
        }

        Pending p = current;
        if (p == null || p.done) {
            if (!type.startsWith("SF_")) debug("← " + type + "（当前无在途请求，忽略）");
            return;
        }
        if (!p.expectType.equals(type)) {
            if (!type.startsWith("SF_")) debug("← " + type + "（期望 " + p.expectType + "，忽略）");
            return; // 非期望回执，忽略（SF_PING 等由 SfBridge 处理）
        }
        debug(statusOk ? "← " + type + "（OK）" : "← " + type + "（失败: " + status + "）");
        complete(p, statusOk, status, data);
    }

    /** 握手完成：进入就绪并延迟 500ms 再开始业务请求（给手表端留初始化时间）。 */
    private void completeReady() {
        setState(STATE_READY);
        debug("✓ Eclipse 协议就绪，稍候开始请求");
        main.postDelayed(() -> {
            if (state == STATE_READY) pump();
        }, 500);
    }

    /** 完成当前请求并继续下一个。 */
    private void complete(Pending p, boolean ok, String status, Object data) {
        p.done = true;
        if (current == p) current = null;
        if (p.cb != null) {
            try {
                p.cb.onResult(ok, ok ? "OK" : status, data);
            } catch (Throwable ignored) {
            }
        }
        pump();
    }

    /** 链路断开：失败所有在途请求；仍在连接流程时保留 CONNECTING 等待桥接恢复。 */
    private void onLinkDown() {
        handshaking = false;
        protocolReadyPending = false;
        failAll("link down");
        if (!wantConnect) {
            state = STATE_IDLE;
            notifyState();
        } else if (state == STATE_READY) {
            // 之前已就绪、链路闪断：复位为连接中，桥接恢复后自动重新握手
            state = STATE_CONNECTING;
            notifyState();
        }
    }

    private void failAll(String why) {
        main.post(() -> {
            Pending cur = current;
            if (cur != null && !cur.done) {
                cur.done = true;
                current = null;
                if (cur.cb != null) {
                    try {
                        cur.cb.onResult(false, why, null);
                    } catch (Throwable ignored) {
                    }
                }
            }
            Pending q;
            while ((q = queue.poll()) != null) {
                if (q.cb != null) {
                    try {
                        q.cb.onResult(false, why, null);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private void setState(int s) {
        state = s;
        notifyState();
    }

    private void notifyState() {
        StateListener l = listener;
        if (l != null) main.post(() -> {
            StateListener l2 = listener;
            if (l2 != null) l2.onStateChanged(state);
        });
    }

    // ==================== 协议便捷方法（回执类型映射） ====================

    public void getApiKey(long timeout, Callback cb) {
        request("GET_APIKEY", null, "APIKEY", timeout, cb);
    }

    public void getSettings(long timeout, Callback cb) {
        request("GET_SETTINGS", null, "SETTINGS", timeout, cb);
    }

    public void getDeviceInfo(long timeout, Callback cb) {
        request("GET_DEVICEINFO", null, "DEVICEINFO", timeout, cb);
    }

    public void getFetchAva(long timeout, Callback cb) {
        request("GET_FETCHAVA", null, "FETCHAVA", timeout, cb);
    }

    public void getSessionList(long timeout, Callback cb) {
        request("GET_SESSION_LIST", null, "SESSION_LIST", timeout, cb);
    }

    public void getSession(JSONObject data, long timeout, Callback cb) {
        request("GET_SESSION", data, "SESSION", timeout, cb);
    }

    public void getMessages(JSONObject data, long timeout, Callback cb) {
        request("GET_MESSAGES", data, "MESSAGES", timeout, cb);
    }

    public void putSessionCreate(JSONObject data, long timeout, Callback cb) {
        request("PUT_SESSION_CREATE", data, "PUT_SESSION_CREATE_DONE", timeout, cb);
    }

    public void putSessionUpdate(JSONObject data, long timeout, Callback cb) {
        request("PUT_SESSION_UPDATE", data, "PUT_SESSION_UPDATE_DONE", timeout, cb);
    }

    public void delSession(JSONObject data, long timeout, Callback cb) {
        request("DEL_SESSION", data, "DEL_SESSION_DONE", timeout, cb);
    }

    public void putMessages(JSONObject data, long timeout, Callback cb) {
        request("PUT_MESSAGES", data, "PUT_MESSAGES_DONE", timeout, cb);
    }

    public void getProviders(long timeout, Callback cb) {
        request("GET_PROVIDERS", null, "PROVIDERS", timeout, cb);
    }

    public void putProviderActive(JSONObject data, long timeout, Callback cb) {
        request("PUT_PROVIDER_ACTIVE", data, "PUT_PROVIDER_ACTIVE_DONE", timeout, cb);
    }

    public void putProvider(JSONObject data, long timeout, Callback cb) {
        request("PUT_PROVIDER", data, "PUT_PROVIDER_DONE", timeout, cb);
    }

    public void delProvider(JSONObject data, long timeout, Callback cb) {
        request("DEL_PROVIDER", data, "DEL_PROVIDER_DONE", timeout, cb);
    }

    /** 更新官方中转的模型缓存与当前模型：{models, activeModel?}。 */
    public void putOfficialModels(JSONObject data, long timeout, Callback cb) {
        request("PUT_OFFICIAL_MODELS", data, "PUT_OFFICIAL_MODELS_DONE", timeout, cb);
    }

    public void getPrompts(long timeout, Callback cb) {
        request("GET_PROMPTS", null, "PROMPTS", timeout, cb);
    }

    public void putPrompt(JSONObject data, long timeout, Callback cb) {
        request("PUT_PROMPT", data, "PUT_PROMPT_DONE", timeout, cb);
    }

    public void delPrompt(JSONObject data, long timeout, Callback cb) {
        request("DEL_PROMPT", data, "DEL_PROMPT_DONE", timeout, cb);
    }

    public void getSessionFiles(JSONObject data, long timeout, Callback cb) {
        request("GET_SESSION_FILES", data, "SESSION_FILES", timeout, cb);
    }

    /** 读取单个文件内容：{id, name, base64?} → SESSION_FILE {name, base64, data}。 */
    public void getSessionFile(JSONObject data, long timeout, Callback cb) {
        request("GET_SESSION_FILE", data, "SESSION_FILE", timeout, cb);
    }

    public void getFilesGrouped(long timeout, Callback cb) {
        request("GET_FILES_GROUPED", null, "FILES_GROUPED", timeout, cb);
    }

    public void putSettings(JSONObject data, long timeout, Callback cb) {
        request("PUT_SETTINGS", data, "PUT_SETTINGS_DONE", timeout, cb);
    }
}

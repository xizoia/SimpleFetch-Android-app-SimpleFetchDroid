package cn.b4qaq.simplefetchdroid.eclipse;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.sf.SfBridge;
import cn.b4qaq.simplefetchdroid.ui.MainActivity;

/**
 * Eternal 快应用（moe.mcns.Eternal，永昼天气同步器）interconnect 协议客户端。
 *
 * 协议要点（见 EternalAstroboxPlugins/INTERCONNECT_API.md）：
 *  - 无 start/ready 协议握手：SF 桥接 CONNECTED 后即可直接发 JSON 请求。
 *  - 信封：{type, status?, data?}；status 缺省或 "OK" 表示成功。
 *  - GET_ 读请求回执去掉 GET_ 前缀（GET_CITYLIST → CITYLIST；GET_BG_INFO → GET_BG_INFO_DONE）；
 *    PUT_/DEL_/ORDER_/UPLOAD_/REFRESH_ 写请求回执 <原类型>_DONE。
 *
 * 实现：每台设备一个实例（按 MAC 静态注册），请求严格串行——同一时刻只有一个
 * 在途请求，按「期望回执类型」匹配响应，超时自动失败并继续下一个。
 * 设备侧消息由 MainActivity.onInterconnectMessageFor 路由到 {@link #dispatch}。
 */
public final class EternalClient {

    public static final String TAG = "EternalClient";
    /** 手表端 Eternal 快应用包名。 */
    public static final String PKG = "moe.mcns.Eternal";

    /** 连接状态：未连接 / 桥接连接中 / 协议就绪（SF 桥接 CONNECTED）。 */
    public static final int STATE_IDLE = 0;
    public static final int STATE_CONNECTING = 1;
    public static final int STATE_READY = 2;

    /** 单请求回执回调：ok=false 时 status 为错误文本或 "timeout"；data 可能是 JSONObject 或 JSONArray 或 String。 */
    public interface Callback {
        void onResult(boolean ok, String status, Object data);
    }

    /** 状态变化监听（主线程回调）。 */
    public interface StateListener {
        void onStateChanged(int state);
    }

    /** 诊断日志回调（MainActivity 注入 → 主界面日志区）。 */
    public interface DebugSink {
        void onDebug(String line);
    }

    private static volatile DebugSink sDebug;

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
        final String reqType;
        final JSONObject data;
        final String expectType;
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
            return reqType;
        }
    }

    /** 按 MAC 的实例注册表（BLE 回调线程读，UI 线程写 → 用同步 Map）。 */
    private static final Map<String, EternalClient> sClients =
            java.util.Collections.synchronizedMap(new LinkedHashMap<String, EternalClient>());

    private final String mac;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final ArrayDeque<Pending> queue = new ArrayDeque<>();
    private Pending current;

    private volatile int state = STATE_IDLE;
    private volatile StateListener listener;
    /** 用户仍希望保持连接（用于桥接闪断后自动恢复）。 */
    private volatile boolean wantConnect = false;
    /** SF 桥接层是否已 CONNECTED：只有它就绪才进入 READY 发业务请求。 */
    private boolean bridgeConnected = false;

    // ==================== 数据缓存（页面退出后保留，重进页面直接渲染） ====================
    private String cacheOverview;
    private org.json.JSONArray cacheCities;
    private org.json.JSONArray cacheWeather;
    private org.json.JSONArray cacheWarn;
    private JSONObject cacheBgInfo;
    private String cacheCitiesView;

    public boolean hasCache() {
        return cacheOverview != null || cacheCities != null || cacheWeather != null
                || cacheWarn != null || cacheBgInfo != null;
    }

    public void putCacheOverview(String v) { cacheOverview = v; }
    public void putCacheCities(org.json.JSONArray v) { cacheCities = v; }
    public void putCacheWeather(org.json.JSONArray v) { cacheWeather = v; }
    public void putCacheWarn(org.json.JSONArray v) { cacheWarn = v; }
    public void putCacheBgInfo(JSONObject v) { cacheBgInfo = v; }
    public void putCacheCitiesView(String v) { cacheCitiesView = v; }
    public String getCacheOverview() { return cacheOverview; }
    public org.json.JSONArray getCacheCities() { return cacheCities; }
    public org.json.JSONArray getCacheWeather() { return cacheWeather; }
    public org.json.JSONArray getCacheWarn() { return cacheWarn; }
    public JSONObject getCacheBgInfo() { return cacheBgInfo; }
    public String getCacheCitiesView() { return cacheCitiesView; }

    /** 清空全部缓存（切换目标设备时调用）。 */
    public void clearCache() {
        cacheOverview = null;
        cacheCities = null;
        cacheWeather = null;
        cacheWarn = null;
        cacheBgInfo = null;
        cacheCitiesView = null;
    }

    private EternalClient(String mac) {
        this.mac = mac;
    }

    /** 取指定设备的客户端实例（懒创建）。 */
    public static EternalClient forDevice(String mac) {
        if (mac == null || mac.isEmpty()) return null;
        synchronized (sClients) {
            EternalClient c = sClients.get(mac);
            if (c == null) {
                c = new EternalClient(mac);
                sClients.put(mac, c);
            }
            return c;
        }
    }

    /** MainActivity 路由入口：设备侧消息（任意线程）。 */
    public static void dispatch(String mac, String text) {
        EternalClient c = forDevice(mac);
        if (c != null) c.onDeviceMessage(text);
    }

    /** MainActivity 桥接状态通知：可能来自 BLE 回调线程，统一切主线程后处理。 */
    public static void onBridgeStatus(String mac, SfBridge.Status status) {
        EternalClient c = sClients.get(mac);
        if (c == null) return;
        c.main.post(() -> c.handleBridgeStatus(status));
    }

    /** 主线程：桥接状态处理。Eternal 无协议握手，桥接 CONNECTED 即就绪。 */
    private void handleBridgeStatus(SfBridge.Status status) {
        if (status == SfBridge.Status.CONNECTED) {
            bridgeConnected = true;
            if (!wantConnect) return;
            if (state == STATE_CONNECTING) {
                debug("SF 桥接就绪（Eternal 无需协议握手），进入就绪");
                completeReady();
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
     * 连接 Eternal：重新拉起手表端 Eternal 应用（刷新其 interconnect 消息处理器），
     * SF 桥接 CONNECTED 后直接进入 STATE_READY（Eternal 无 start/ready 协议握手）。
     */
    public void connect() {
        DeviceSession s = MainActivity.getStaticSessionFor(mac);
        SfBridge b = MainActivity.getStaticBridgeFor(mac);
        if (s == null || !s.isAuthed() || b == null) {
            setState(STATE_IDLE);
            return;
        }
        failAll("reset");
        wantConnect = true;
        bridgeConnected = false;
        setState(STATE_CONNECTING);
        b.connectApp(PKG);
        debug("连接 Eternal：重新拉起应用，等待 SF 桥接就绪");
        // 兜底：3 秒内无 CONNECTED 回调也进入就绪（桥接已在线但状态未同步的情况）
        main.postDelayed(() -> {
            if (wantConnect && state == STATE_CONNECTING && !bridgeConnected) {
                debug("未收到桥接就绪回调，直接进入就绪");
                completeReady();
            }
        }, 3000);
    }

    /**
     * 补齐就绪：设备 SF 桥接已 CONNECTED 但本层仍是 IDLE（页面重建/切设备后新建实例、
     * 或用户未点连接按钮）时，直接进入 READY。解决「设备已连接却提示请先连接同步器」。
     */
    public void ensureReadyFromBridge() {
        if (state == STATE_READY) return;
        DeviceSession s = MainActivity.getStaticSessionFor(mac);
        SfBridge b = MainActivity.getStaticBridgeFor(mac);
        if (s == null || !s.isAuthed() || b == null) return;
        if (b.getStatus(PKG) == SfBridge.Status.CONNECTED) {
            debug("设备桥接已连接，补齐 Eternal 就绪状态（原状态 " + state + "）");
            wantConnect = true;
            bridgeConnected = true;
            // 关键修复：即使本层卡在 CONNECTING（点过连接但回调未到），只要桥接实际已
            // CONNECTED 就补齐就绪，避免「已连接天气同步器却提示请先连接」。
            completeReady();
        }
    }

    /** 断开：清空队列，桥接状态复位由 SfBridge 管理（这里仅复位本层状态）。 */
    public void shutdown() {
        wantConnect = false;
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

    /** 取下一个排队请求发送（主线程）：仅就绪后才开始业务请求。 */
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

    /** 泛化执行：切主线程 → 执行 sender → 挂超时定时器（超时自动重发）。 */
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
        Object data = msg.opt("data");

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

    /** 就绪并延迟 500ms 再开始业务请求（给手表端留初始化时间）。 */
    private void completeReady() {
        setState(STATE_READY);
        debug("✓ Eternal 协议就绪，稍候开始请求");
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
        failAll("link down");
        if (!wantConnect) {
            state = STATE_IDLE;
            notifyState();
        } else if (state == STATE_READY) {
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

    // ==================== 协议便捷方法（回执类型映射，见 INTERCONNECT_API.md + 源码实证） ====================

    /** GET_APIKEY → APIKEY（data 为字符串）。 */
    public void getApiKey(long timeout, Callback cb) {
        request("GET_APIKEY", null, "APIKEY", timeout, cb);
    }

    /** GET_DEVICEINFO → DEVICEINFO。 */
    public void getDeviceInfo(long timeout, Callback cb) {
        request("GET_DEVICEINFO", null, "DEVICEINFO", timeout, cb);
    }

    /** GET_SETTINGS → SETTINGS（协议文档列出，部分版本手表端支持，容错使用）。 */
    public void getSettings(long timeout, Callback cb) {
        request("GET_SETTINGS", null, "SETTINGS", timeout, cb);
    }

    /** GET_CITYLIST → CITYLIST（data 为 City[]）。 */
    public void getCityList(long timeout, Callback cb) {
        request("GET_CITYLIST", null, "CITYLIST", timeout, cb);
    }

    /** GET_WEATHERDATA {cityindex} → WEATHERDATA {cityindex, result}。 */
    public void getWeatherData(JSONObject data, long timeout, Callback cb) {
        request("GET_WEATHERDATA", data, "WEATHERDATA", timeout, cb);
    }

    /** GET_WARNDATA {cityindex} → WARNDATA {cityindex, result}。 */
    public void getWarnData(JSONObject data, long timeout, Callback cb) {
        request("GET_WARNDATA", data, "WARNDATA", timeout, cb);
    }

    /** GET_ALLCITIESDATA → ALLCITIESDATA。 */
    public void getAllCitiesData(long timeout, Callback cb) {
        request("GET_ALLCITIESDATA", null, "ALLCITIESDATA", timeout, cb);
    }

    /** GET_BG_INFO → GET_BG_INFO_DONE（注意回执带 _DONE 后缀）。 */
    public void getBgInfo(long timeout, Callback cb) {
        request("GET_BG_INFO", null, "GET_BG_INFO_DONE", timeout, cb);
    }

    /** PUT_SETTINGS {APIKey} → PUT_SETTINGS_DONE。 */
    public void putSettings(JSONObject data, long timeout, Callback cb) {
        request("PUT_SETTINGS", data, "PUT_SETTINGS_DONE", timeout, cb);
    }

    /** PUT_WEATHERDATA {cityindex, result} → PUT_WEATHERDATA_DONE。 */
    public void putWeatherData(JSONObject data, long timeout, Callback cb) {
        request("PUT_WEATHERDATA", data, "PUT_WEATHERDATA_DONE", timeout, cb);
    }

    /** PUT_WARNDATA {cityindex, result} → PUT_WARNDATA_DONE。 */
    public void putWarnData(JSONObject data, long timeout, Callback cb) {
        request("PUT_WARNDATA", data, "PUT_WARNDATA_DONE", timeout, cb);
    }

    /** PUT_CITY {result:{name,lat,lon,adm1,adm2,country}} → PUT_CITY_DONE。 */
    public void putCity(JSONObject data, long timeout, Callback cb) {
        request("PUT_CITY", data, "PUT_CITY_DONE", timeout, cb);
    }

    /** DEL_CITY {cityindex} → DEL_CITY_DONE。 */
    public void delCity(JSONObject data, long timeout, Callback cb) {
        request("DEL_CITY", data, "DEL_CITY_DONE", timeout, cb);
    }

    /** ORDER_CITY {cityindex, offset} → ORDER_CITY_DONE。 */
    public void orderCity(JSONObject data, long timeout, Callback cb) {
        request("ORDER_CITY", data, "ORDER_CITY_DONE", timeout, cb);
    }

    /** UPLOAD_FILE {uri, data(base64), append?, position?} → UPLOAD_FILE_DONE。 */
    public void uploadFile(JSONObject data, long timeout, Callback cb) {
        request("UPLOAD_FILE", data, "UPLOAD_FILE_DONE", timeout, cb);
    }

    /** DEL_FILE {uri} → DEL_FILE_DONE。 */
    public void delFile(JSONObject data, long timeout, Callback cb) {
        request("DEL_FILE", data, "DEL_FILE_DONE", timeout, cb);
    }

    /** REFRESH_BG（无参）→ REFRESH_BG_DONE。 */
    public void refreshBg(long timeout, Callback cb) {
        request("REFRESH_BG", null, "REFRESH_BG_DONE", timeout, cb);
    }

    // ==================== 天气应用打开时自动同步（后台，不依赖 Activity） ====================

    private static volatile long sLastAutoSyncAt = 0;

    /**
     * 检测到天气应用（Eternal 快应用）打开时触发：自动连接同步器并按「上一次同步设置」同步天气。
     * 由 MainActivity 在 SfBridge CONNECTED 回调中调用；运行在独立后台线程，全程按 MAC 实例操作。
     *
     * @param ctx App Context（用于读取 Prefs 的上次同步设置）
     */
    public static void autoSyncOnAppOpened(final android.content.Context ctx, final String mac) {
        if (ctx == null || mac == null || mac.isEmpty()) return;
        final cn.b4qaq.simplefetchdroid.store.Prefs prefs =
                new cn.b4qaq.simplefetchdroid.store.Prefs(ctx.getApplicationContext());
        if (!prefs.isEternalAutoSyncOnAppOpen()) return;
        // 防抖：8 秒内不重复触发（快应用打开期间会多次握手/心跳）
        long now = System.currentTimeMillis();
        if (now - sLastAutoSyncAt < 8000) return;
        sLastAutoSyncAt = now;

        final EternalClient c = forDevice(mac);
        if (c == null) return;
        new Thread(() -> c.runAutoSync(prefs), "eternal-auto-sync-" + mac).start();
    }

    /** 后台执行：读上次设置 → 确保就绪 → 拉 APIKey/城市 → 逐城同步天气。 */
    private void runAutoSync(final cn.b4qaq.simplefetchdroid.store.Prefs prefs) {
        final String citiesCsv = prefs.getEternalLastSyncCities();
        final int days = prefs.getEternalLastSyncDays();
        android.util.Log.i(TAG, "[" + mac + "] 自动同步启动：cities=" + citiesCsv + " days=" + days);
        java.util.List<Integer> idxs = new java.util.ArrayList<>();
        if (!citiesCsv.isEmpty()) {
            for (String s : citiesCsv.split(",")) {
                try {
                    int v = Integer.parseInt(s.trim());
                    if (v >= 0) idxs.add(v);
                } catch (Exception ignored) {
                }
            }
        }
        if (idxs.isEmpty()) {
            debug("自动同步：未保存上次城市设置，跳过");
            return;
        }
        // 等待就绪（最多 6 秒）：若桥接已 CONNECTED 则补齐，否则等 connect 回调
        long t0 = System.currentTimeMillis();
        while (getState() != STATE_READY && System.currentTimeMillis() - t0 < 6000) {
            ensureReadyFromBridge();
            if (getState() != STATE_READY) {
                try { Thread.sleep(300); } catch (InterruptedException e) { return; }
            }
        }
        if (getState() != STATE_READY) {
            debug("自动同步：同步器未就绪，跳过");
            return;
        }
        final String apiKey = syncGetString("GET_APIKEY", "APIKEY");
        if (apiKey == null || apiKey.isEmpty()) {
            debug("自动同步：APIKey 读取失败，跳过");
            return;
        }
        final JSONArray cities = syncGetArray("GET_CITYLIST", "CITYLIST");
        if (cities == null || cities.length() == 0) {
            debug("自动同步：城市列表读取失败，跳过");
            return;
        }
        for (Integer idx : idxs) {
            if (idx >= cities.length()) continue;
            JSONObject city = cities.optJSONObject(idx);
            if (city == null) continue;
            autoSyncOneCity(apiKey, city, idx, days);
        }
        debug("自动同步：全部完成");
    }

    /** 对单个城市：拉天气 → 分 14 天块倒序 PUT_WEATHERDATA。失败静默继续下一城。 */
    private void autoSyncOneCity(String apiKey, JSONObject city, int idx, int days) {
        try {
            JSONObject body = new JSONObject();
            body.put("Key", apiKey);
            body.put("longitude", city.optString("lon", ""));
            body.put("latitude", city.optString("lat", ""));
            body.put("days", days);
            java.util.Map<String, String> headers = new java.util.HashMap<>();
            headers.put("Content-Type", "application/json; charset=utf-8");
            cn.b4qaq.simplefetchdroid.sf.HttpAgent.Response resp =
                    cn.b4qaq.simplefetchdroid.sf.HttpAgent.execute("POST",
                            "https://api.b4qaq.cn/api/v2/weather/getWeather/Eternal", headers,
                            body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), 20000);
            JSONObject json = new JSONObject(new String(resp.body, java.nio.charset.StandardCharsets.UTF_8));
            JSONArray daily = json.optJSONArray("result");
            if (daily == null || daily.length() == 0) {
                debug("自动同步：城市 " + idx + " 无天气数据");
                return;
            }
            final int chunk = 14;
            final int total = (daily.length() + chunk - 1) / chunk;
            for (int ci = total - 1; ci >= 0; ci--) {
                JSONArray part = new JSONArray();
                for (int j = ci * chunk; j < Math.min((ci + 1) * chunk, daily.length()); j++) {
                    part.put(daily.opt(j));
                }
                JSONObject resultObj = new JSONObject();
                java.util.Iterator<String> kit = json.keys();
                while (kit.hasNext()) {
                    String k = kit.next();
                    resultObj.put(k, json.opt(k));
                }
                resultObj.put("result", part);
                JSONObject req = new JSONObject();
                req.put("cityindex", idx);
                req.put("result", resultObj);
                Object r = syncRequest("PUT_WEATHERDATA", req, "PUT_WEATHERDATA_DONE", 25000);
                if (r == null) {
                    debug("自动同步：城市 " + idx + " 第 " + (total - ci) + " 块失败");
                    return;
                }
            }
            debug("自动同步：城市 " + idx + " 天气完成");
        } catch (Exception e) {
            debug("自动同步：城市 " + idx + " 异常 " + e.getMessage());
        }
    }

    /** 同步执行一条请求并等待回执：返回 data（失败返回 null）。 */
    private Object syncRequest(String reqType, JSONObject data, String expectType, long timeout) {
        final Object[] out = {null};
        final boolean[] done = {false};
        request(reqType, data, expectType, timeout, (ok, st, d) -> {
            synchronized (out) {
                done[0] = true;
                if (ok) out[0] = d;
                out.notifyAll();
            }
        });
        synchronized (out) {
            long deadline = System.currentTimeMillis() + timeout + 3000;
            while (!done[0] && System.currentTimeMillis() < deadline) {
                try { out.wait(200); } catch (InterruptedException e) { return null; }
            }
        }
        return out[0];
    }

    /** 同步读取字符串型回执（APIKey）。 */
    private String syncGetString(String reqType, String expectType) {
        Object o = syncRequest(reqType, null, expectType, 15000);
        if (o instanceof String) return (String) o;
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            return j.optString("APIKey", j.optString("apiKey", j.optString("key", "")));
        }
        return null;
    }

    /** 同步读取数组型回执（城市列表）。 */
    private JSONArray syncGetArray(String reqType, String expectType) {
        Object o = syncRequest(reqType, null, expectType, 25000);
        if (o instanceof JSONArray) return (JSONArray) o;
        if (o instanceof JSONObject) {
            Object d = ((JSONObject) o).opt("data");
            if (d instanceof JSONArray) return (JSONArray) d;
        }
        return null;
    }

    /** 供 UI 层读取：当前实例是否已就绪（自动同步触发条件判断用）。 */
    public boolean isReady() {
        return getState() == STATE_READY;
    }
}

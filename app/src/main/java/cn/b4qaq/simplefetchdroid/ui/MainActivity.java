package cn.b4qaq.simplefetchdroid.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ImageView;
import android.widget.ProgressBar;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import android.content.ClipboardManager;
import android.content.ClipData;
import android.content.Context;
import java.util.Set;

import cn.b4qaq.simplefetchdroid.BuildConfig;
import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.theme.ThemeManager;
import cn.b4qaq.simplefetchdroid.ble.BleClient;
import cn.b4qaq.simplefetchdroid.ble.SppClient;
import cn.b4qaq.simplefetchdroid.ble.Transport;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.proto.Wear;
import cn.b4qaq.simplefetchdroid.sf.SfBridge;
import cn.b4qaq.simplefetchdroid.store.Prefs;
import cn.b4qaq.simplefetchdroid.util.BandLogger;
import cn.b4qaq.simplefetchdroid.util.CrashReporter;

/**
 * SimpleFetchDroid 主界面：扫描 → 连接（AuthKey）→ 快应用列表 → SF 桥接管理。
 */
public class MainActivity extends BaseActivity implements
        BleClient.Listener, DeviceSession.Listener, SfBridge.Listener {

    private static final int REQ_PERMS = 1;

    /** 启动 AuthKey 教程 / 提取器页，用于接收其回传的剪贴板 AuthKey。 */
    private static final int REQ_WEB = 3001;
    /** 本机发起连接后应用启动会上报 basic_info（≈「上线」），此窗口内忽略该信号，避免断开-重连死循环。 */
    private static final long APP_ONLINE_COOLDOWN_MS = 8000;

    // ==================== 跨 UI 生命周期的会话对象（static 复用） ====================
    // UI（Activity）销毁后这些对象继续存活，由前台服务保活——后台持续处理快应用请求；
    // 用户重新打开 App 时恢复绑定与界面状态。
    private static BleClient sBle;
    private static DeviceSession sSession;
    private static SfBridge sBridge;
    private static String sConnectedMac = "";
    private static String sConnectedName = "";
    private static long sSessionStart = 0;
    /** 最近一次读取到的设备信息，跨 UI 重建保留（后台重开 App 时直接展示）。 */

    // ==================== 多设备注册表（v1.5.151） ====================
    // 每个已连接/连接中的设备一套独立的 BleClient + DeviceSession + SfBridge。
    // 底层三个类本就是「一设备一实例」设计，故按 MAC 建条目即可真并发；
    // sBle 仅作为扫描器（listener=MainActivity），设备连接用 entry.ble（listener=本设备 session）。
    private static final java.util.Map<String, DeviceEntry> sDevices =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<String, DeviceEntry>());
    /** 当前活动设备的 MAC：所有单槽位别名（session/bridge/apps…）都指向它。 */
    private static String sActiveMac = "";
    /** 真并发开关（默认开）：关闭时同一时刻只保留一个已认证连接，切设备先断旧连新。 */
    private static boolean sConcurrent = true;

    private BleClient ble;

    /** 从 AuthKey 提取器回传时的目标设备（供「是否连接」确认框使用）。 */
    private BluetoothDevice pendingAuthKeyDevice;
    private String pendingAuthKeyName = "";
    private DeviceSession session;
    private SfBridge bridge;
    private Prefs prefs;

    private TextView statusText;
    private TextView statsText;
    /** 「请求&日志」Tab 内嵌页内的请求列表容器（常驻，不再随弹窗销毁）。 */
    private LinearLayout requestsList;
    private TextView requestsCount;
    private TextView requestsEmpty;
    /** 条数徽标与「任务正在处理」标签（现位于 Tab 页标题旁）。 */
    private TextView reqEntryCount;
    private TextView reqProcessing;
    /** 状态筛选按钮：全部 / 成功 / 失败（常驻）。 */
    private Button[] reqFilterBtns;
    /** 当前请求列表筛选：0=全部 1=成功 2=失败。 */
    private int reqFilter = 0;
    /** 旧底部弹窗字段：入口已改为 Tab 页，保留字段使旧方法不产生连锁改动。 */
    private Dialog requestsSheet;
    private Button clearReqBtn;
    private LinearLayout appList;
    private android.widget.EditText searchApps;
    /** 应用搜索关键字（小写，空串 = 不筛选）。 */
    private String appQuery = "";
    /** 「请求&日志」Tab 内嵌页的日志文本 / 滚动容器（常驻，日志实时刷新）。 */
    private TextView logText;
    private ScrollView logScroll;
    private Dialog logSheet;
    /** 日志标题旁的开发者专属按钮：仅在开发者模式开启后可见。 */
    private Button btnDeviceInfoCmd;
    /** 全屏日志查看层：覆盖整个内容区（盖住底栏），文本可选中复制。 */
    private View logFullscreen;
    private TextView logFullscreenText;
    private ScrollView logFullscreenScroll;
    private Button btnLogFullscreen;
    private Button btnLogCopyAll;
    private Button btnLogFullscreenClose;
    /** 全屏日志底部的开发者专属指令输入栏（仅开发者模式开启后可见）。 */
    private View logCmdBar;
    private EditText logCmdInput;
    private Button btnLogCmdSend;
    /** 全屏日志开发者栏：任意文件上传入口（Eternal UPLOAD_FILE 协议）。 */
    private Button btnLogDevUpload;
    /** 快速绑定到 MingChengAPI 账号：流程状态与读取结果缓存。 */
    private boolean bindFlowActive;
    private boolean bindResultShown;
    private String bindProduct, bindDeviceId, bindSerial, bindApiKey;
    private Runnable bindSecondTask;
    private int bindDialogRetry;
    private final Runnable bindTimeoutTask = this::finishBindFlow;
    /** 准备 / 进度弹窗：点「已准备，开始」后不关闭，实时显示进度条与当前操作。 */
    private Dialog bindProgressDialog;
    /** 退出绑定页后的「绑定是否已完成」确认弹窗。 */
    private Dialog bindDoneDialog;
    /** 准备 / 进度弹窗内的进度区与开始按钮区。 */
    private View bindProgressArea, bindButtonBar;
    private ProgressBar bindProgressBar;
    private TextView bindProgressText, bindProgressCount, bindSourceText;
    private Button bindCancelBtn;
    /** 信息来源描述「应用名（包名）」；设备回复到达后更新为实际回复来源。 */
    private String bindSourceDesc;
    /** 当前绑定流程加载的网页地址与是否一键绑定；「尚未完成」时据此回到绑定页继续。 */
    private String bindFlowUrl;
    private boolean bindFlowOneKey;

    /** 由设置页返回时指定要切换到的 Tab 下标。 */
    public static final String EXTRA_TAB = "tab_index";
    /** 底部多选项 Tab 栏与四个内嵌页面（首页 / 请求&日志 / 账号 / 设置）。 */
    private BottomTabBar bottomTabBar;
    private View homePage;
    private View requestsLogsPage;
    /** 四个 Tab 页的 View，索引与 BottomTabBar.TAB_* 一致；全部位于 tab_content_host 内。 */
    private final View[] pages = new View[BottomTabBar.TAB_COUNT];
    /** 账号 / 设置内嵌页控制器（WebView 常驻，切 Tab 不销毁）。 */
    private AccountPage accountPage;
    private SettingsPage settingsPage;
    /** 用户中心设备绑定页：结果弹窗「前往 用户中心进行绑定」打开的全屏覆盖层。 */
    private BindWebPage bindWebPage;
    private View bindWebLayer;
    private int currentTab = 0;
    /** 开屏遮罩进程内只展示一次：主题切换 / 「应用」重建 Activity 时不再重复播放。 */
    private static boolean splashShownOnce = false;
    /** 从设置页点 Tab 返回时记录目标 Tab，在 onResume 里带动画切换（避免被无动画重置打断）。 */
    private int pendingTabAnim = -1;

    private Button refreshAppsBtn;
    /** 切换设备查看应用：多设备时点此选择要查看的设备。 */
    private Button btnSwitchDevice;
    private LinearLayout tipsCard;
    private LinearLayout recentList;
    private TextView labelRecent;
    private TextView labelApps;
    private LinearLayout deviceInfoCard;
    private TextView infoNameText;
    private TextView infoBatteryText;
    private Button refreshInfoBtn;

    private TextView infoTitle;

    /** 当前是否为「暗色玻璃」UI 风格（影响行内复用的列表/徽标配色）。 */
    private boolean obliqueUi;

    // 图1 Hero 连接卡片
    private LinearLayout heroCard;
    private TextView heroPill;
    private TextView heroTitle;
    private TextView heroSubtitle;
    private LinearLayout heroDisconnected;
    private Button heroScanBtn;
    /** 长条扫描按钮下方的「手动输入 MAC」小字入口。 */
    private TextView heroManualMacHint;
    /** 「从小米账号同步 AuthKey」小字入口与同步弹窗助手（弹窗存活期间保留回传上下文）。 */
    private TextView heroMiSyncHint;
    private MiSyncHelper miSyncHelper;
    private Button heroDisconnectBtn;
    private LinearLayout heroContinue;
    private TextView heroContinueText;
    private LinearLayout heroConnecting;
    private Button heroCancelBtn;

    // 图2 设备选择面板（全屏覆盖）
    private LinearLayout devicePanel;
    private android.widget.ImageButton panelBackBtn;
    /** 应用桥接全屏页（点主页「应用桥接」卡片进入） */
    private LinearLayout appsPanel;

    private LinearLayout panelPairedList;
    private LinearLayout panelNearbyList;
    private LinearLayout panelRescanBtn;
    /** 面板右上角「扫描全部设备」开关：关闭时扫描结果仅显示名称含 Xiaomi / REDMI 的设备。 */
    private android.widget.Switch panelScanAllSwitch;
    private TextView panelScanAllLabel;
    private boolean scanAllDevices = false;
    /** 12 秒自动停止扫描的任务（重新扫描 / 切换开关时先移除，避免多个定时任务叠加）。 */
    private Runnable scanStopTask;
    /** 面板是否处于打开态（含进出场动画期间），用于返回键拦截。 */
    private boolean panelOpen = false;

    // 顶部红色异常横幅（「应用列表为空 + 电量不可读」时显示）
    private TextView alertBanner;

    private final Map<String, BluetoothDevice> foundDevices = new LinkedHashMap<>();
    private final Map<String, TextView> scanRows = new LinkedHashMap<>();
    /** 设备面板每行的连接状态标签（连接中 / 已连接 / 未连接）。 */
    private final Map<String, TextView> rowStatusTags = new LinkedHashMap<>();
    /** 设备面板每行的连接按钮，按注册表状态更新文字。 */
    private final Map<String, Button> rowConnectBtns = new LinkedHashMap<>();
    /** 设备面板每行的「忘记 / 切换」操作项，按是否已连接与是否当前设备更新。 */
    private final Map<String, TextView> rowSwitchBtns = new LinkedHashMap<>();
    private final Map<String, Wear.AppItem> apps = new LinkedHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> logBuffer = new ArrayDeque<>();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());

    private String connectedMac = "";
    private String connectedName = "";
    private long sessionStart = 0;
    private long lastStatsPersist = 0;
    /** 已成功桥接、需要「再次上线时自动重握手」的快应用包名集合（手动断开时移出）。 */
    private final Set<String> autoBridgePkgs = new HashSet<>();
    /** 本机最近一次发起连接的时间（按包名），用于「快应用上线」信号的冷却去重。 */
    private final Map<String, Long> lastConnectAt = new HashMap<>();
    /** 连接健康度：应用列表数量与电量读取结果（两者皆不可读才弹异常横幅）。 */
    private int appListCount = 0;
    private int batteryValue = -1; // -1=未读取，0=设备未提供（视为不可读）
    /** 两项读取是否已完成（避免先返回的一项单独触发横幅而「闪现」）。 */
    private boolean appListResolved = false;
    private boolean batteryResolved = false;
    /** 认证成功后调度一次健康度检测，等待电量/应用列表读取完成。 */
    private static final long HEALTH_CHECK_DELAY_MS = 5000;
    /** 应用上线后重连重握手的间隔（v1.5.15 由 3 秒改为 1.5 秒）。 */
    private static final long REBRIDGE_DELAY_MS = 1500;

    /** 自动重连：设备意外断开后重连的延迟与次数上限在设置页可自定义（Prefs）。 */
    private int autoReconnectTries = 0;
    /**
     * 已认证连接意外断开后是否应自动重连。每次成功认证后置位；
     * 用户主动断开或重连次数耗尽后清除。
     */
    private boolean autoReconnectArmed = false;
    /** 重连循环进行中（跨「断开→重连→失败」周期保持，用于继续发起下一次尝试）。 */
    private boolean autoReconnectActive = false;
    /** 重连周期代号：每次进入自动重连循环自增，使上一次循环中尚未触发的延时任务作废。 */
    private int reconnectGen = 0;
    /** 本次断开是否为用户主动操作（主动断开不触发自动重连）。 */
    private boolean userDisconnecting = false;

    /** 供保活服务自检：会话是否仍存活。 */
    public static DeviceSession getStaticSession() {
        return sSession;
    }

    /** 供保活服务读取请求统计与连接设备名，刷新通知栏。 */
    public static SfBridge getStaticBridge() {
        return sBridge;
    }

    public static String getStaticName() {
        return sConnectedName;
    }

    /** 当前连接设备的 MAC 地址（设备信息页展示用）。 */
    public static String getStaticMac() {
        return sConnectedMac == null ? "" : sConnectedMac;
    }

    // ========== 多设备静态访问（v1.5.151）==========
    /** 按 MAC 取会话（安装/指令路由用）；传空则返回当前活动设备会话。 */
    public static DeviceSession getStaticSessionFor(String mac) {
        if (mac == null || mac.isEmpty()) return sSession;
        DeviceEntry e = sDevices.get(mac);
        return e != null ? e.session : null;
    }

    public static SfBridge getStaticBridgeFor(String mac) {
        if (mac == null || mac.isEmpty()) return sBridge;
        DeviceEntry e = sDevices.get(mac);
        return e != null ? e.bridge : null;
    }

    public static String getStaticNameFor(String mac) {
        if (mac == null || mac.isEmpty()) return sConnectedName;
        DeviceEntry e = sDevices.get(mac);
        return e != null ? e.name : null;
    }

    /** 已连接（认证成功）设备的快照，供安装/切换/指令选择目标。 */
    public static java.util.List<DeviceEntry> getConnectedEntries() {
        java.util.List<DeviceEntry> out = new java.util.ArrayList<>();
        synchronized (sDevices) {
            for (DeviceEntry e : sDevices.values()) {
                if (e.session != null && e.session.isAuthed()) out.add(e);
            }
        }
        return out;
    }

    public static boolean isConcurrent() { return sConcurrent; }
    public static void setConcurrent(boolean v) { sConcurrent = v; }

    /** UI 销毁后的空监听器：吸收回调，避免操作已销毁的视图。 */
    private static final class DetachedListener
            implements BleClient.Listener, DeviceSession.Listener, SfBridge.Listener {
        @Override public void onScanResult(BluetoothDevice d, String n, int r) { }
        @Override public void onConnected(String deviceName) { }
        @Override public void onDisconnected() { }
        @Override public void onMtu(int mtu) { }
        @Override public void onData(int channel, int opcode, byte[] payload) { }
        @Override public void onSessionConfig(int opcode) { }
        @Override public void onError(String stage, String message) { }
        @Override public void onStateChanged(DeviceSession.State state) { }
        @Override public void onAuthResult(boolean ok, String message) { }
        @Override public void onAppList(java.util.List<Wear.AppItem> items) { }
        @Override public void onAppOnline(String pkgName) { }
        @Override public void onInterconnectMessage(String pkgName, String text) { }
        @Override public void onLog(String line) { }
        @Override public void onStatusChanged(String pkg, SfBridge.Status status) { }
        @Override public void onStatsChanged() { }
        @Override public void onRequestsChanged() { }
    }

    /** 一台设备的完整会话条目：BLE/SPP 传输 + 会话 + 桥接 + 独立缓存与状态。 */
    public static final class DeviceEntry {
        public final String mac;
        final Transport ble;                 // 该设备专属传输实例，listener 直连 session
        String transportKind = "BLE";        // 本次连接实际使用的传输方式
        boolean sppFallbackTried = false;    // 本轮是否已尝试 BLE→SPP 回退，防循环
        public final DeviceSession session;
        public final SfBridge bridge;
        public String name;
        volatile boolean connecting;         // 行级「连接中」
        final Map<String, Wear.AppItem> apps = new LinkedHashMap<>();
        int appListCount = 0;
        int batteryValue = -1;
        boolean appListResolved = false;
        boolean batteryResolved = false;
        boolean infoQueryBusy = false; // 防止并发查询设备状态互相覆盖请求闩
        int infoQueryGen = 0;          // 查询代次，丢弃旧连接/旧查询的迟到回包
        // 自动重连等原全局单份字段按设备化
        int autoReconnectTries = 0;
        boolean autoReconnectArmed = false;
        boolean autoReconnectActive = false;
        int reconnectGen = 0;
        boolean userDisconnecting = false;

        DeviceEntry(String mac, Transport ble, DeviceSession session, SfBridge bridge, String name) {
            this.mac = mac;
            this.ble = ble;
            this.transportKind = ble == null ? "BLE" : ble.kind();
            this.session = session;
            this.bridge = bridge;
            this.name = name;
        }
    }

    /** 带 MAC 的 DeviceSession 回调包装：把事件路由到 MainActivity.onXxxFor(mac, ...)。 */
    private static final class TaggedSessionListener implements DeviceSession.Listener {
        final String mac;
        final java.lang.ref.WeakReference<MainActivity> ui;
        TaggedSessionListener(String mac, MainActivity a) {
            this.mac = mac;
            this.ui = new java.lang.ref.WeakReference<>(a);
        }
        private MainActivity a() { return ui.get(); }
        @Override public void onStateChanged(DeviceSession.State s) { MainActivity x=a(); if(x!=null) x.onStateChangedFor(mac,s); }
        @Override public void onAuthResult(boolean ok, String m) { MainActivity x=a(); if(x!=null) x.onAuthResultFor(mac,ok,m); }
        @Override public void onAppList(java.util.List<Wear.AppItem> l) { MainActivity x=a(); if(x!=null) x.onAppListFor(mac,l); }
        @Override public void onAppOnline(String p) { MainActivity x=a(); if(x!=null) x.onAppOnlineFor(mac,p); }
        @Override public void onInterconnectMessage(String p, String t) { MainActivity x=a(); if(x!=null) x.onInterconnectMessageFor(mac,p,t); }
        @Override public void onLog(String l) { MainActivity x=a(); if(x!=null) x.onLogFor(mac,l); }
        @Override public void onDisconnected() { MainActivity x=a(); if(x!=null) x.onDisconnectedFor(mac); }
    }

    /** 带 MAC 的 SfBridge 回调包装。 */
    private static final class TaggedBridgeListener implements SfBridge.Listener {
        final String mac;
        final java.lang.ref.WeakReference<MainActivity> ui;
        TaggedBridgeListener(String mac, MainActivity a) {
            this.mac = mac;
            this.ui = new java.lang.ref.WeakReference<>(a);
        }
        private MainActivity a() { return ui.get(); }
        @Override public void onStatusChanged(String p, SfBridge.Status s) { MainActivity x=a(); if(x!=null) x.onStatusChangedFor(mac,p,s); }
        @Override public void onStatsChanged() { MainActivity x=a(); if(x!=null) x.onStatsChangedFor(mac); }
        @Override public void onLog(String l) { MainActivity x=a(); if(x!=null) x.onLogFor(mac,l); }
        @Override public void onRequestsChanged() { MainActivity x=a(); if(x!=null) x.onRequestsChangedFor(mac); }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 全局崩溃捕获：任何线程崩溃都写入本机文件，供「日志」页读取
        CrashReporter.install(this);

        // 主题选择须在 setContentView 之前
        prefs = new Prefs(this);
        setTheme(R.style.AppTheme);
        // 黑屏快亮：首帧起窗口背景设为纯黑，避免默认浅色底闪一下；splash 淡出后恢复主题背景。
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF000000));

        // Eclipse 同步器协议诊断日志 → 主日志区（便于真机排查握手/回执问题）
        cn.b4qaq.simplefetchdroid.eclipse.EclipseClient.setDebugSink(line ->
                runOnUiThread(() -> log("〔Eclipse〕" + line)));
        // Eternal 天气同步器协议诊断日志 → 主日志区
        cn.b4qaq.simplefetchdroid.eclipse.EternalClient.setDebugSink(line ->
                runOnUiThread(() -> log("〔Eternal〕" + line)));

        setContentView(R.layout.activity_main);

        // 四个 Tab 全部内嵌：账号页 / 设置页 inflate 进 tab_content_host。
        // 底栏是 activity_main.xml 里全局唯一的一份，内嵌布局不再 include，避免重复与选中态错乱。
        ViewGroup tabHost = findViewById(R.id.tab_content_host);
        View accountView = getLayoutInflater().inflate(R.layout.activity_account, tabHost, false);
        View settingsView = getLayoutInflater().inflate(R.layout.activity_settings, tabHost, false);
        accountView.setVisibility(View.GONE);
        settingsView.setVisibility(View.GONE);
        tabHost.addView(accountView);
        tabHost.addView(settingsView);
        pages[BottomTabBar.TAB_ACCOUNT] = accountView;
        pages[BottomTabBar.TAB_SETTINGS] = settingsView;
        // 账号页 WebView 常驻：左上角按钮返回网页首页 /user/overview；
        // 顶栏「我已完成」在绑定流程中显示，点击后走完成确认流程；
        // 顶栏「隐藏底栏」开关变化时由 syncBottomBarVisibility() 统一同步全局底栏显隐
        accountPage = new AccountPage(this, accountView, prefs,
                this::showBindDoneDialog, this::syncBottomBarVisibility);
        settingsPage = new SettingsPage(this, settingsView, prefs, () -> {
            // 切换 UI 风格需重建 Activity（强制夜间配置）；重建后仍停留在设置 Tab
            getIntent().putExtra(EXTRA_TAB, BottomTabBar.TAB_SETTINGS);
            recreate();
        }, this::updateDeveloperUi, this::startBindFromSettings, () -> {
            // 「应用」：重建 Activity 重载主页等所有页面，保持当前 Tab
            if (bottomTabBar != null) {
                getIntent().putExtra(EXTRA_TAB, bottomTabBar.getCurrent());
            }
            toast(getString(R.string.set_apply_toast));
            recreate();
        });

        statusText = findViewById(R.id.status);
        statsText = findViewById(R.id.stats);
        appList = findViewById(R.id.app_list);
        searchApps = findViewById(R.id.edit_search_apps);
        searchApps.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                String q = s.toString().trim().toLowerCase(Locale.getDefault());
                if (!q.equals(appQuery)) {
                    appQuery = q;
                    renderApps();
                }
            }
        });
        // ===== 底部 Tab 栏与「请求&日志」内嵌页 =====
        homePage = findViewById(R.id.main_scroll);
        requestsLogsPage = findViewById(R.id.tab_requests_logs);
        pages[BottomTabBar.TAB_HOME] = homePage;
        pages[BottomTabBar.TAB_REQUESTS_LOGS] = requestsLogsPage;
        bottomTabBar = new BottomTabBar(this);
        bottomTabBar.setOnTabSelected(this::onBottomTabSelected);

        // 请求列表 / 日志视图常驻绑定（原首页两个弹窗入口已移除）
        reqEntryCount = findViewById(R.id.req_entry_count);
        reqProcessing = findViewById(R.id.req_processing);
        requestsList = findViewById(R.id.requests_list);
        requestsCount = findViewById(R.id.requests_count);
        requestsEmpty = findViewById(R.id.requests_empty);
        clearReqBtn = findViewById(R.id.btn_clear_requests);
        clearReqBtn.setOnClickListener(v -> {
            synchronized (sDevices) {
                for (DeviceEntry e : sDevices.values()) {
                    if (e.bridge != null) e.bridge.clearRequests();
                }
            }
            if (bridge != null && sDevices.isEmpty()) bridge.clearRequests();
            renderRequests();
        });
        reqFilterBtns = new Button[] {
                findViewById(R.id.filter_all),
                findViewById(R.id.filter_success),
                findViewById(R.id.filter_failure)
        };
        for (int i = 0; i < reqFilterBtns.length; i++) {
            final int idx = i;
            reqFilterBtns[i].setOnClickListener(v -> {
                if (reqFilter == idx) return;
                reqFilter = idx;
                renderRequests();
            });
        }
        logText = findViewById(R.id.log);
        logScroll = findViewById(R.id.log_scroll);
        StringBuilder sb = new StringBuilder();
        for (String l : logBuffer) sb.append(l).append('\n');
        logText.setText(sb.toString());
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));

        btnDeviceInfoCmd = findViewById(R.id.btn_deviceinfo);
        btnDeviceInfoCmd.setOnClickListener(v -> sendGetDeviceInfo());

        // 全屏日志查看：统一黑屏、铺满页面、可选中复制、一键复制全部
        logFullscreen = findViewById(R.id.log_fullscreen);
        logFullscreenText = findViewById(R.id.log_fullscreen_text);
        logFullscreenScroll = findViewById(R.id.log_fullscreen_scroll);
        btnLogFullscreen = findViewById(R.id.btn_log_fullscreen);
        btnLogCopyAll = findViewById(R.id.btn_log_copy_all);
        btnLogFullscreenClose = findViewById(R.id.btn_log_fullscreen_close);
        btnLogFullscreen.setOnClickListener(v -> openLogFullscreen());
        btnLogCopyAll.setOnClickListener(v -> copyAllLogs());
        btnLogFullscreenClose.setOnClickListener(v -> closeLogFullscreen());

        // 用户中心设备绑定页：结果弹窗「前往 用户中心进行绑定」打开的全屏覆盖层，
        // 内含 WebView 与底部可展开/收起的信息浮窗（点击信息填入网页当前输入框）。
        bindWebLayer = findViewById(R.id.bind_web_layer);
        // 顶栏关闭按钮与「我已完成」都走同一套完成确认流程（隐藏页面 → 弹「绑定是否已完成」）
        bindWebPage = new BindWebPage(this, bindWebLayer, this::closeBindWeb, this::closeBindWeb);

        // 全屏日志内开发者专属指令输入栏：点击「发送」或输入法「发送」键均可提交
        logCmdBar = findViewById(R.id.log_cmd_bar);
        logCmdInput = findViewById(R.id.log_cmd_input);
        btnLogCmdSend = findViewById(R.id.btn_log_cmd_send);
        btnLogCmdSend.setOnClickListener(v -> sendCustomCommand());
        // 开发者模式：任意文件上传（Eternal UPLOAD_FILE 协议）
        btnLogDevUpload = findViewById(R.id.btn_log_dev_upload);
        btnLogDevUpload.setOnClickListener(v -> {
            if (prefs == null || !prefs.isDeveloperModeEnabled()) {
                toast(getString(R.string.dev_cmd_need_mode));
                return;
            }
            startActivity(new Intent(this, DevUploadActivity.class));
        });
        logCmdInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    || (event != null
                    && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER
                    && event.getAction() == android.view.KeyEvent.ACTION_DOWN)) {
                sendCustomCommand();
                return true;
            }
            return false;
        });
        // 两处按钮/输入栏的可见性统一由开发者模式开关决定
        updateDeveloperUi();

        refreshAppsBtn = findViewById(R.id.btn_refresh_apps);
        btnSwitchDevice = findViewById(R.id.btn_switch_device);
        tipsCard = findViewById(R.id.tips_card);
        recentList = findViewById(R.id.recent_list);
        labelRecent = findViewById(R.id.label_recent);
        labelApps = findViewById(R.id.label_apps);
        deviceInfoCard = findViewById(R.id.device_info_card);
        infoNameText = findViewById(R.id.info_name);
        infoBatteryText = findViewById(R.id.info_battery);
        refreshInfoBtn = findViewById(R.id.btn_refresh_device_info);
        infoTitle = findViewById(R.id.info_title);
        alertBanner = findViewById(R.id.alert_banner);

        // 图1 Hero 卡片
        heroCard = findViewById(R.id.hero_card);
        heroPill = findViewById(R.id.hero_pill);
        heroTitle = findViewById(R.id.hero_title);
        heroSubtitle = findViewById(R.id.hero_subtitle);
        heroDisconnected = findViewById(R.id.hero_disconnected);
        heroScanBtn = findViewById(R.id.hero_scan_btn);
        heroManualMacHint = findViewById(R.id.hero_manual_mac_hint);
        heroMiSyncHint = findViewById(R.id.hero_mi_sync_hint);
        heroDisconnectBtn = findViewById(R.id.hero_disconnect_btn);
        heroContinue = findViewById(R.id.hero_continue);
        heroContinueText = findViewById(R.id.hero_continue_text);
        heroConnecting = findViewById(R.id.hero_connecting);
        heroCancelBtn = findViewById(R.id.hero_cancel_btn);

        // 图2 设备选择面板
        devicePanel = findViewById(R.id.device_panel);
        panelBackBtn = findViewById(R.id.panel_back_btn);
        appsPanel = findViewById(R.id.apps_panel);
        panelPairedList = findViewById(R.id.panel_paired_list);
        panelNearbyList = findViewById(R.id.panel_nearby_list);
        panelRescanBtn = findViewById(R.id.panel_rescan_btn);
        panelScanAllSwitch = findViewById(R.id.panel_scan_all_switch);
        panelScanAllLabel = findViewById(R.id.panel_scan_all_label);

        // 日志在 ScrollView 内滑动：不设置 ScrollingMovementMethod（会拦截触摸，导致外层无法滚动）

        // 复用跨 UI 生命周期的会话对象（后台保活中重开 App 时恢复连接与状态）
        // v1.5.151：sBle 现在仅作扫描器（listener=MainActivity，只处理 onScanResult）；
        //           各设备连接用 sDevices 里独立的 entry.ble（listener=本设备 session）。
        if (sBle == null) {
            ble = new BleClient(getApplicationContext(), this);
            sBle = ble;
        } else {
            ble = sBle;
            ble.setListener(this);
        }
        // 升级兼容：旧版可能只有 sBle/sSession/sBridge 单槽位而无注册表，迁移成一个 entry
        if (sDevices.isEmpty() && sSession != null && sConnectedMac != null && !sConnectedMac.isEmpty()) {
            DeviceSession oldSession = sSession;
            SfBridge oldBridge = sBridge;
            BleClient oldBle = sBle;
            // 旧槽位里的 ble 就是连接实例（旧版扫描与连接共用）；把它作为该设备的 entry.ble
            // 扫描器另起一个实例，避免连接中的 GATT 被扫描 stopScan 干扰
            DeviceEntry mig = new DeviceEntry(sConnectedMac, oldBle, oldSession, oldBridge, sConnectedName);
            sDevices.put(sConnectedMac, mig);
            ble = new BleClient(getApplicationContext(), this);
            sBle = ble; // 新扫描器
        }
        // 重绑所有设备的 listener 为带 MAC 的包装；确定活动设备
        for (DeviceEntry e : sDevices.values()) {
            if (e.session != null) e.session.setListener(new TaggedSessionListener(e.mac, this));
            if (e.bridge != null) {
                e.bridge.setListener(new TaggedBridgeListener(e.mac, this));
                e.bridge.setDeviceLabel(e.name); // 请求记录标注来源设备（旧桥接补注入）
            }
            // 设备连接的 BLE 回调直连其 session（迁移进来的旧实例 listener 仍指向 MainActivity）
            if (e.ble != null && e.session != null) e.ble.setListener(e.session);
        }
        String active = sActiveMac;
        if (active == null || active.isEmpty() || !sDevices.containsKey(active)) {
            // 优先选一个已认证的作为活动设备
            for (DeviceEntry e : sDevices.values()) {
                if (e.session != null && e.session.isAuthed()) { active = e.mac; break; }
            }
            if (active == null || active.isEmpty()) {
                active = sDevices.isEmpty() ? "" : sDevices.keySet().iterator().next();
            }
        }
        applyActiveAliases(active); // 重设 sSession/sBridge/connectedMac 等别名（不触发 UI 刷新）

        heroScanBtn.setOnClickListener(v -> openDevicePanel());
        heroManualMacHint.setOnClickListener(v -> showManualMacDialog());
        // 「从小米账号同步 AuthKey」：登录小米账号拉取绑定设备的 AuthKey 并按 MAC 写入
        heroMiSyncHint.setOnClickListener(v -> {
            miSyncHelper = new MiSyncHelper(this);
            miSyncHelper.show();
        });
        // 主页「快速绑定到 MingChengAPI 账号」入口：先弹准备确认框，确认后才开始读取。
        // 用户此前在「绑定是否已完成」选了「隐藏该选项」时不再显示，仍可从设置页再次绑定。
        View bindEntryCard = findViewById(R.id.bind_card);
        bindEntryCard.setOnClickListener(v -> showBindReadyDialog());
        if (prefs.isBindEntryHidden()) bindEntryCard.setVisibility(View.GONE);
        heroDisconnectBtn.setOnClickListener(v -> {
            log("用户主动断开连接: " + connectedName);
            disconnectDevice(sActiveMac, true);
            setStatus("已断开");
        });
        heroContinue.setOnClickListener(v -> continueLastDevice());
        heroCancelBtn.setOnClickListener(v -> cancelConnection());
        panelBackBtn.setOnClickListener(v -> closeDevicePanel());
        panelRescanBtn.setOnClickListener(v -> startPanelScan());
        panelScanAllSwitch.setOnCheckedChangeListener((btn, checked) -> {
            scanAllDevices = checked;
            log(checked ? "扫描全部设备：已开启，显示所有 BLE 设备"
                    : "扫描全部设备：已关闭，仅显示名称含 Xiaomi / REDMI 的设备");
            // 切换过滤规则后两个区域都立即刷新：已配对设备重新渲染、附近设备重启扫描
            // （stopScan 会清空底层节流状态，保证新规则下设备重新上报）
            if (panelOpen && devicePanel != null && devicePanel.getVisibility() == View.VISIBLE) {
                ble.stopScan();
                renderPairedDevices();
                startPanelScan();
            }
        });

        refreshAppsBtn.setOnClickListener(v -> {
            if (session != null && session.isAuthed()) {
                session.requestAppList();
                log("已请求刷新应用列表");
            } else {
                toast("设备未连接");
            }
        });
        // 设备卡片上的「切换设备」：打开扫描页，连接或切换其他设备（可连续连接多台）
        btnSwitchDevice.setOnClickListener(v -> openDevicePanel());
        findViewById(R.id.btn_logs).setOnClickListener(v ->
                startActivity(new Intent(this, LogsActivity.class)));
        // ===== 主页功能区：功能卡片 =====
        // 卡片：安装快应用 / 表盘（从顶栏迁入，位于设备信息上方）
        findViewById(R.id.card_install).setOnClickListener(v ->
                startActivity(new Intent(this, InstallActivity.class)));
        // 卡片1 应用桥接：打开全屏应用列表页
        findViewById(R.id.card_app_bridge).setOnClickListener(v -> openAppsPanel());
        // 全屏应用列表页返回
        findViewById(R.id.btn_apps_back).setOnClickListener(v -> closeAppsPanel());
        // 卡片2 设备上应用同步器：弹出底部 sheet 选择同步器
        findViewById(R.id.card_device_syncer).setOnClickListener(v -> showSyncerPickerSheet());
        // 卡片3 设备信息：进入设备信息页（名称/型号/序列号/AuthKey）
        findViewById(R.id.card_device_info).setOnClickListener(v ->
                startActivity(new Intent(this, DeviceInfoActivity.class)));
        findViewById(R.id.card_dev_manage).setOnClickListener(v ->
                startActivity(new Intent(this, DeviceManageActivity.class)));
        // 卡片：通知同步（总开关 / 通知使用权 / 应用白名单）
        findViewById(R.id.card_notif_sync).setOnClickListener(v ->
                startActivity(new Intent(this, NotificationSyncActivity.class)));

        refreshInfoBtn.setOnClickListener(v -> {
            if (session != null && session.isAuthed()) {
                requestDeviceInfo();
            } else {
                toast("设备未连接");
            }
        });

        log("SimpleFetchDroid v1.5 已启动");
        log("流程：首页「扫描」进入设备选择页 → 已配对/附近设备 → 输入 AuthKey → 连接 → 管理快应用桥接");
        log("AuthKey 获取：小米运动健康 → 设备详情 → 开发者选项 → AuthKey");

        renderRecent();
        renderDeviceInfo();
        updateHeroStatus(session != null && session.isAuthed());

        if (session != null && session.isAuthed()) {
            // 恢复已连接会话的界面（后台保活中重新打开 App）
            log("检测到存活的会话，已恢复连接状态");
            setStatus("已连接 · 认证成功");
            tipsCard.setVisibility(View.GONE);
            refreshAppsBtn.setVisibility(View.VISIBLE);
            if (btnSwitchDevice != null) btnSwitchDevice.setVisibility(View.VISIBLE);
            deviceInfoCard.setVisibility(View.VISIBLE);
            refreshInfoBtn.setVisibility(View.VISIBLE);
            session.requestAppList();
            requestDeviceInfo();
            renderRecent(); // 恢复后台会话后刷新「最近应用」，绑定点击重连监听
            scheduleHealthCheck(); // 恢复会话后也做一次健康度检测
        } else if (session != null && session.getState() != DeviceSession.State.DISCONNECTED) {
            setStatus("连接恢复中…");
            showConnectingState(connectedName);
        } else if (!hasPermissions()) {
            requestPermissions();
        }
        // 未连接时显示使用提示卡，已连接（含上文分支）则已在上面隐藏
        if (session == null || !session.isAuthed()) {
            tipsCard.setVisibility(View.VISIBLE);
        }

        // Hero 卡片入场动效：轻微上移 + 淡入，提升首页质感
        heroCard.setAlpha(0f);
        heroCard.setTranslationY(dp(18));
        heroCard.animate().alpha(1f).translationY(0f)
                .setDuration(360).setInterpolator(new DecelerateInterpolator()).start();

        applySkin();
        // 初始 Tab：由设置页返回时按传入下标切换，否则默认首页
        int tab = getIntent() == null ? BottomTabBar.TAB_HOME
                : getIntent().getIntExtra(EXTRA_TAB, BottomTabBar.TAB_HOME);
        switchTab(tab, false);

        // 启动开屏遮罩：盖住首帧，配色随主题，短暂后淡出移除
        setupSplash();

        // 上次运行若异常退出，弹出闪退提醒（界面就绪后延迟，避免遮挡首帧）
        checkLastCrashAndReport();
    }

    /** 启动黑屏快亮：进入应用为纯黑屏，短暂停留后快速淡出露出主界面；进程内只展示一次。 */
    private void setupSplash() {
        View splash = findViewById(R.id.splash_root);
        if (splash == null) return;
        if (splashShownOnce) {
            splash.setVisibility(View.GONE);
            getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            getResources().getColor(R.color.md_surface)));
            return;
        }
        splashShownOnce = true;

        // 纯黑遮罩已不含任何文字/图标/转圈；首帧黑屏由主题的 windowBackground 保证。
        // 短暂停留后快速淡出 = 黑屏→快亮。
        splash.postDelayed(() -> {
            if (isFinishing() || splash.getParent() == null) return;
            splash.animate().alpha(0f).setDuration(260)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        splash.setVisibility(View.GONE);
                        // 恢复主题窗口背景，避免内容间隙透出黑底
                        getWindow().setBackgroundDrawable(
                                new android.graphics.drawable.ColorDrawable(
                                        getResources().getColor(R.color.md_surface)));
                    })
                    .start();
        }, 90);
    }

    // ==================== 底部 Tab 切换 ====================

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.hasExtra(EXTRA_TAB)) {
            // 记录目标 Tab，交由 onResume 带动画切换（onNewIntent 早于 onResume）
            pendingTabAnim = intent.getIntExtra(EXTRA_TAB, BottomTabBar.TAB_HOME);
        }
    }

    private void onBottomTabSelected(int idx) {
        // 四个 Tab 都是内嵌页，统一走同一套 View 动画，不再启动独立 Activity。
        // 这样底栏固定不动、只有内容区水平滑动，且不受 ROM 窗口转场 / 强制夜间重建影响。
        switchTab(idx, true);
    }

    /**
     * 统一同步全局底部 Tab 栏显隐：仅当停留在「账号」Tab 且该页「隐藏底栏」开关开启时隐藏。
     * 切到其它 Tab 一律恢复，避免用户在无底栏的页面失去 Tab 导航；扫描面板等全屏覆盖层
     * 关闭时也调用本方法，不会把底栏错误地恢复成与开关相反的状态。
     */
    private void syncBottomBarVisibility() {
        if (bottomTabBar == null) return;
        boolean hidden = currentTab == BottomTabBar.TAB_ACCOUNT
                && accountPage != null && accountPage.isBottomBarHidden();
        bottomTabBar.setVisible(!hidden);
    }

    /**
     * 在四个内嵌页面（首页 / 请求&日志 / 账号 / 设置）间切换。
     * 带水平滑动 + 淡入淡出过渡：目标页从 Tab 方向滑入、当前页向反方向视差滑出。
     * 所有页面同在 tab_content_host 容器内，bringToFront 只影响容器内部，不会盖住底栏。
     */
    private void switchTab(int idx, boolean animate) {
        if (idx < 0 || idx >= BottomTabBar.TAB_COUNT) idx = BottomTabBar.TAB_HOME;
        int previous = currentTab;
        currentTab = idx;
        // 「账号」Tab 的「隐藏底栏」开关只在本 Tab 生效，切走一律恢复底栏
        syncBottomBarVisibility();

        if (bottomTabBar != null) bottomTabBar.select(idx, animate);
        if (idx == BottomTabBar.TAB_REQUESTS_LOGS) renderRequests();

        View incoming = pages[idx];
        if (incoming == null) return;
        // 连点或恢复时先取消所有页残留的动画
        for (int i = 0; i < BottomTabBar.TAB_COUNT; i++) {
            if (pages[i] != null) pages[i].animate().cancel();
        }

        // 无动画（初始化 / onResume 恢复）或重复点当前 Tab：直接显示目标页并复位变换
        if (!animate || previous == idx) {
            for (int i = 0; i < BottomTabBar.TAB_COUNT; i++) {
                View p = pages[i];
                if (p == null) continue;
                p.setAlpha(1f);
                p.setTranslationX(0f);
                p.setVisibility(i == idx ? View.VISIBLE : View.GONE);
            }
            incoming.bringToFront();
            return;
        }

        View outgoing = pages[previous];
        float w = getResources().getDisplayMetrics().widthPixels;
        int dir = idx > previous ? 1 : -1;      // 目标页从右 / 左滑入
        // 除进出两页外的页面一律隐藏，避免动画期间叠在上层
        for (int i = 0; i < BottomTabBar.TAB_COUNT; i++) {
            View p = pages[i];
            if (p == null || p == incoming || p == outgoing) continue;
            p.setAlpha(1f);
            p.setTranslationX(0f);
            p.setVisibility(View.GONE);
        }

        incoming.bringToFront();
        incoming.setVisibility(View.VISIBLE);
        incoming.setAlpha(0f);
        incoming.setTranslationX(dir * w * 0.22f);

        long dur = 300;
        incoming.animate().alpha(1f).translationX(0f)
                .setDuration(dur)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();

        if (outgoing != null && outgoing != incoming) {
            outgoing.setVisibility(View.VISIBLE);
            outgoing.setAlpha(1f);
            outgoing.setTranslationX(0f);
            outgoing.animate().alpha(0f).translationX(-dir * w * 0.12f)
                    .setDuration(dur * 2 / 3)
                    .setInterpolator(new AccelerateInterpolator())
                    .withEndAction(() -> {
                        outgoing.setVisibility(View.GONE);
                        outgoing.setAlpha(1f);
                        outgoing.setTranslationX(0f);
                    })
                    .start();
        }
    }

    // ==================== 界面换肤 ====================

    @Override
    protected void onResume() {
        super.onResume();
        // 倾斜几何需强制夜间配置（values-night + 系统控件暗色）。若用户在本页之外切换了主题，
        // attachBaseContext 不会重跑，配置与当前主题不符时重建一次。
        // recreate 会重新执行 attachBaseContext，新实例的 forcedNightAtCreate 随主题对齐，天然无循环。
        if (wantsForcedNight(prefs) != forcedNightAtCreate) {
            recreate();
            return;
        }
        applySkin();
        updateDeveloperUi();   // 主题重建 / 从后台返回时恢复开发者按钮可见性
        if (pendingTabAnim >= 0) {
            // 从设置页点底部 Tab 返回：在这里带滑动动画切换，避免被无动画重置打断
            int idx = pendingTabAnim;
            pendingTabAnim = -1;
            switchTab(idx, true);
        } else {
            switchTab(currentTab, false); // 从设置页/后台返回时恢复当前 Tab 的页面可见性
        }
        renderRequests(); // 桥接对象跨 UI 生命周期复用时，恢复请求列表展示
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 设置页内嵌后没有自己的 onPause，重连参数由这里转发保存
        if (settingsPage != null) settingsPage.onPause();
    }

    /**
     * 套用手机（HyperOS）皮肤：系统栏配色 + 视图换肤 + 列表重建。
     */
    private void applySkin() {
        if (statusText == null) return;

        // 系统栏跟随系统深浅（浅色模式用浅色图标）；暗色玻璃固定深色底 + 浅色图标
        boolean night = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        boolean oblique = prefs != null && prefs.isObliqueStyle();
        getWindow().setStatusBarColor(getColor(oblique ? R.color.oblique_bg : R.color.md_surface));
        getWindow().setNavigationBarColor(getColor(oblique ? R.color.oblique_bg : R.color.md_surface));
        setLightStatusBar(!night && !oblique);

        applyViewSkin();

        // 列表行按当前皮肤重建（字符串颜色/卡片形状）
        renderApps();
        renderRecent();
        if (devicePanel != null && devicePanel.getVisibility() == View.VISIBLE) {
            renderPairedDevices();
        }
        renderDeviceInfo();
        // 分区标题配色（暗色玻璃下用更暗的灰，保持层次）
        int labelColor = getColor(obliqueUi ? R.color.oblique_dim : R.color.md_on_surface_variant);
        for (int id : new int[]{R.id.label_recent, R.id.label_apps}) {
            TextView l = findViewById(id);
            if (l != null) l.setTextColor(labelColor);
        }
        // 底部 Tab 栏与三个内嵌页换肤放在最后，覆盖上面的通用设置
        if (bottomTabBar != null) bottomTabBar.skin(oblique);
        skinRequestsLogsPage(oblique);
        // 账号 / 设置内嵌页：系统栏由上面统一设置，这里只处理页面自身的配色
        if (accountPage != null) accountPage.applyTheme(oblique);
        if (settingsPage != null) settingsPage.applySettingsTheme();
        // 用户中心设备绑定页（覆盖层）：顶栏、网页底色、底部信息浮窗两套主题换肤
        if (bindWebPage != null) bindWebPage.applyTheme(oblique);
    }

    /** 「请求&日志」内嵌页按当前 UI 风格换肤：文字、分隔线、清空按钮与筛选按钮。 */
    private void skinRequestsLogsPage(boolean oblique) {
        if (requestsLogsPage == null) return;
        TextView titleReq = findViewById(R.id.tab_requests_title);
        TextView titleLog = findViewById(R.id.tab_log_title);
        TextView count = findViewById(R.id.requests_count);
        TextView empty = findViewById(R.id.requests_empty);
        View divider = findViewById(R.id.tab_requests_divider);
        Button clear = findViewById(R.id.btn_clear_requests);
        Button devBtn = findViewById(R.id.btn_deviceinfo);
        if (oblique) {
            int ink = getColor(R.color.oblique_ink);
            int dim = getColor(R.color.oblique_dim);
            titleReq.setTextColor(ink);
            titleLog.setTextColor(ink);
            count.setTextColor(dim);
            empty.setTextColor(dim);
            divider.setBackgroundColor(getColor(R.color.oblique_line));
            if (logText != null) logText.setTextColor(ink);
            skinObliqueButton(clear, false);
            if (devBtn != null) skinObliqueButton(devBtn, false);
        } else {
            titleReq.setTextColor(getColor(R.color.md_on_surface));
            titleLog.setTextColor(getColor(R.color.md_on_surface));
            count.setTextColor(getColor(R.color.md_on_surface_variant));
            empty.setTextColor(getColor(R.color.md_on_surface_variant));
            divider.setBackgroundColor(getColor(R.color.md_outline));
            if (logText != null) logText.setTextColor(getColor(R.color.md_log_text));
            skinButton(clear, BTN_OUTLINED);
            if (devBtn != null) skinButton(devBtn, BTN_OUTLINED);
        }
        // 全屏日志按钮跟随主题换肤，全屏查看层本身统一按黑屏处理
        if (btnLogFullscreen != null) {
            if (oblique) skinObliqueButton(btnLogFullscreen, false);
            else skinButton(btnLogFullscreen, BTN_OUTLINED);
        }
        skinLogFullscreen(oblique);
        applyReqFilterSkin();
    }

    /** 兼容 API 26~35 的状态栏浅色图标切换。 */
    private void setLightStatusBar(boolean light) {
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsAppearance(
                        light ? android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS : 0,
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
            }
        } else {
            int flags = decor.getSystemUiVisibility();
            if (light) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            decor.setSystemUiVisibility(flags);
        }
    }

    /** 取资源色（统一入口，原 MD3 双模式已移除，仅返回手机色）。 */
    private int tc(int phoneColorRes, int wearColorRes) {
        return getColor(phoneColorRes);
    }

    /** 取资源 drawable（统一入口，仅返回手机版）。 */
    private int bgr(int phoneDrawableRes, int wearDrawableRes) {
        return phoneDrawableRes;
    }

    /** 当前主题色（强调色，两个 UI 风格通用）。固定为蓝色。 */
    private int accent() {
        return 0xFF3D7DFE;
    }

    /** 强调色之上的对比文字色：深色强调用白，浅色强调用深色。 */
    private int onAccent() {
        int c = accent();
        int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
        double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        return lum < 150 ? 0xFFFFFFFF : 0xFF0A0A0F;
    }

    private static final int BTN_TONAL = 0;
    private static final int BTN_FILLED = 1;
    private static final int BTN_OUTLINED = 2;

    /** 按角色为按钮换肤（手机 HyperOS 风格），强调色随主题色变化。 */
    private void skinButton(Button b, int kind) {
        if (b == null) return;
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setCornerRadius(dp(12));
        switch (kind) {
            case BTN_FILLED:
                d.setColor(accent());
                b.setBackground(d);
                b.setTextColor(onAccent());
                break;
            case BTN_OUTLINED:
                d.setColor(0);
                d.setStroke(Math.max(1, dp(1)), accent());
                b.setBackground(d);
                b.setTextColor(accent());
                break;
            default:
                b.setBackgroundResource(R.drawable.btn_tonal);
                b.setTextColor(accent());
                break;
        }
        b.setMinHeight(0);
    }

    /**
     * 遍历并换肤主要视图（首页 + 设备面板）。
     * 手机模式恢复原 HyperOS 皮肤，手表模式套用 Wear OS MD3（黑底 / 淡紫 / 超大圆角 / 药丸）。
     */
    private void applyViewSkin() {
        boolean w = false;

        // 根容器背景：随主题（纯色 / 自定义背景图，未选图自动回退纯色）
        ThemeManager.applyBackground(this, findViewById(R.id.root));

        obliqueUi = prefs != null && prefs.isObliqueStyle();
        if (obliqueUi) {
            applyObliqueSkin();   // 内含首页 root 与设备选择面板（扫描页）背景
            return;
        }

        // 标题栏：左对齐标题
        TextView titleApp = findViewById(R.id.title_app);
        titleApp.setTextColor(getColor(R.color.md_on_surface));
        titleApp.setTextSize(24);
        titleApp.setGravity(Gravity.START);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) titleApp.getLayoutParams();
        lp.width = 0;
        lp.weight = 1f;
        titleApp.setLayoutParams(lp);

        // 连接状态 / 统计
        statusText.setTextColor(accent());
        statsText.setTextColor(tc(R.color.md_on_surface_variant, R.color.md3_wear_on_surface_variant));

        // Hero 连接卡片
        heroCard.setBackgroundResource(bgr(R.drawable.hero_card_bg, R.drawable.md3_wear_card_high));
        heroTitle.setTextColor(tc(R.color.md_on_primary_container, R.color.md3_wear_on_surface));
        heroSubtitle.setTextColor(tc(R.color.md_on_primary_container, R.color.md3_wear_on_surface_variant));
        findViewById(R.id.hero_icon_tile).setBackgroundResource(
                bgr(R.drawable.hero_icon_tile, R.drawable.md3_wear_tile));
        android.widget.ImageView heroIcon = findViewById(R.id.hero_icon);
        heroIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                getColor(w ? R.color.md3_wear_on_primary : R.color.md_on_primary)));
        heroPill.setBackgroundResource(bgr(R.drawable.hero_pill_bg, R.drawable.md3_wear_chip));
        skinButton(heroScanBtn, BTN_FILLED);
        skinButton(heroDisconnectBtn, BTN_OUTLINED);
        heroManualMacHint.setTextColor(tc(R.color.md_primary, R.color.md3_wear_primary));
        skinButton(heroCancelBtn, BTN_OUTLINED);
        heroContinue.setBackgroundResource(bgr(R.drawable.btn_outlined, R.drawable.md3_wear_pill));
        heroContinueText.setTextColor(tc(R.color.md_on_surface, R.color.md3_wear_on_surface));

        // 刷新应用 / 切换设备 / 刷新设备信息
        skinButton(refreshAppsBtn, BTN_TONAL);
        if (btnSwitchDevice != null) skinButton(btnSwitchDevice, BTN_OUTLINED);
        skinButton(refreshInfoBtn, BTN_OUTLINED);

        // 设备信息（已内联到 Hero 连接卡片内，文字色用卡片容器上的 "on_primary_container"）
        infoTitle.setTextColor(tc(R.color.md_on_primary_container, R.color.md3_wear_on_primary_container));
        ((TextView) findViewById(R.id.info_name_label))
                .setTextColor(tc(R.color.md_on_primary_container, R.color.md3_wear_on_primary_container));
        ((TextView) findViewById(R.id.info_battery_label))
                .setTextColor(tc(R.color.md_on_primary_container, R.color.md3_wear_on_primary_container));
        infoNameText.setTextColor(tc(R.color.md_on_primary_container, R.color.md3_wear_on_primary_container));
        infoBatteryText.setTextColor(tc(R.color.md_on_primary_container, R.color.md3_wear_on_primary_container));

        // 快速绑定卡片（MingChengAPI）：与提示卡片同款容器
        View bindCard = findViewById(R.id.bind_card);
        bindCard.setBackgroundResource(bgr(R.drawable.card_bg, R.drawable.md3_wear_card));
        ((TextView) findViewById(R.id.bind_title))
                .setTextColor(tc(R.color.md_on_surface, R.color.md3_wear_on_surface));
        ((TextView) findViewById(R.id.bind_subtitle))
                .setTextColor(tc(R.color.md_on_surface_variant, R.color.md3_wear_on_surface_variant));
        ((TextView) findViewById(R.id.bind_go)).setTextColor(accent());
        ((android.widget.ImageView) findViewById(R.id.bind_icon)).setImageTintList(
                android.content.res.ColorStateList.valueOf(
                        getColor(w ? R.color.md3_wear_on_primary : R.color.md_on_primary)));

        // 使用提示卡片
        tipsCard.setBackgroundResource(bgr(R.drawable.card_bg, R.drawable.md3_wear_card));
        ((TextView) findViewById(R.id.tips_title))
                .setTextColor(accent());
        ((TextView) findViewById(R.id.tips_state))
                .setTextColor(tc(R.color.md_on_surface, R.color.md3_wear_on_surface));
        ((TextView) findViewById(R.id.tips_faq_title))
                .setTextColor(tc(R.color.md_on_surface_variant, R.color.md3_wear_on_surface_variant));
        ((TextView) findViewById(R.id.tips_faq1))
                .setTextColor(tc(R.color.md_on_surface, R.color.md3_wear_on_surface));
        ((TextView) findViewById(R.id.tips_faq2))
                .setTextColor(tc(R.color.md_on_surface, R.color.md3_wear_on_surface));

        // 分区标题
        ((TextView) findViewById(R.id.label_recent))
                .setTextColor(tc(R.color.md_on_surface_variant, R.color.md3_wear_primary));
        ((TextView) findViewById(R.id.label_apps))
                .setTextColor(tc(R.color.md_on_surface_variant, R.color.md3_wear_primary));

        // 请求数徽标与「任务正在处理」标签（已随请求列表移入「请求&日志」Tab 页）
        ((TextView) findViewById(R.id.req_entry_count)).setTextColor(accent());
        ((TextView) findViewById(R.id.req_processing)).setTextColor(accent());

        // 设备选择面板（背景随主题，与首页保持一致）
        ThemeManager.applyBackground(this, devicePanel);
        // 应用桥接全屏页（背景随主题，与首页保持一致）
        ThemeManager.applyBackground(this, appsPanel);
        ((TextView) findViewById(R.id.apps_panel_title))
                .setTextColor(tc(R.color.md_on_surface, R.color.md3_wear_primary));
        ((TextView) findViewById(R.id.panel_title_text))
                .setTextColor(tc(R.color.md_on_surface, R.color.md3_wear_primary));
        ((TextView) findViewById(R.id.panel_paired_label))
                .setTextColor(tc(R.color.md_on_surface_variant, R.color.md3_wear_primary));
        ((TextView) findViewById(R.id.panel_nearby_label))
                .setTextColor(tc(R.color.md_on_surface_variant, R.color.md3_wear_primary));
        findViewById(R.id.panel_divider)
                .setBackgroundColor(tc(R.color.md_outline, R.color.md3_wear_outline));
        recolorRowAction(panelRescanBtn, accent());
        skinScanAllSwitch(tc(R.color.md_on_surface_variant, R.color.md3_wear_on_surface_variant),
                getColor(R.color.md_primary), 0x663D7DFE, 0x44888888);
    }

    // ==================== 暗色玻璃皮肤 ====================

    /**
     * 暗色玻璃风格：深色半透明玻璃卡片 + 粉红强调 + 等宽数字 + 斜切按钮。
     * 纯色主题时切换到深色底；自定义背景图时保留图片，玻璃卡片直接叠在模糊图上。
     */
    private void applyObliqueSkin() {
        final int ink = getColor(R.color.oblique_ink);
        final int dim = getColor(R.color.oblique_dim);
        final int line = getColor(R.color.oblique_line);
        final int lime = accent();
        // 磨砂面板：半透明深色，让模糊背板透出（模糊透明背景）
        final int panel = getColor(R.color.oblique_panel_frost);
        final int panel2 = getColor(R.color.oblique_panel2_frost);
        final float cut = dp(16);
        // 切角卡片：Hero / 提示 / 入口
        CutCornerDrawable card = new CutCornerDrawable(panel, line, dp(1), cut);

        // 模糊透明背景：纯色模式用深色对角渐变模拟磨砂背板；
        // 自定义背景图（MODE_CUSTOM）时由 ThemeManager 透出模糊图，这里不改 root
        boolean customBg = ThemeManager.MODE_CUSTOM.equals(prefs.getThemeMode());
        if (!customBg) {
            findViewById(R.id.root).setBackground(ThemeManager.createObliqueBackdrop(this));
        }
        // 设备选择面板（扫描页）：背景与首页一致，纯色用深色渐变，自定义图透出模糊图，
        // 避免被 applyBackground 刷成浅色 md_surface 导致倾斜几何风格「漏」在扫描页
        if (customBg) {
            ThemeManager.applyBackground(this, devicePanel);
        } else {
            devicePanel.setBackground(ThemeManager.createObliqueBackdrop(this));
        }
        // 应用桥接全屏页：背景与首页一致
        if (customBg) {
            ThemeManager.applyBackground(this, appsPanel);
        } else {
            appsPanel.setBackground(ThemeManager.createObliqueBackdrop(this));
        }
        ((TextView) findViewById(R.id.apps_panel_title)).setTextColor(ink);
        ((android.widget.ImageButton) findViewById(R.id.btn_apps_back)).setImageTintList(
                android.content.res.ColorStateList.valueOf(ink));

        // 标题栏：标题左对齐，右上角「设备日志」改为斜切次级按钮（设置仅由底栏进入）
        TextView titleApp = findViewById(R.id.title_app);
        titleApp.setTextColor(ink);
        titleApp.setTextSize(21);
        titleApp.setGravity(Gravity.START);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) titleApp.getLayoutParams();
        lp.width = 0;
        lp.weight = 1f;
        titleApp.setLayoutParams(lp);
        skinObliqueButton((Button) findViewById(R.id.btn_logs), false);
        // Eclipse / Eternal 入口：长条主按钮（accent 填充）

        statusText.setTextColor(lime);
        statsText.setTextColor(dim);

        // Hero 连接卡片：切角卡片 + 蓝色方形图标块 + 状态斜切胶囊
        heroCard.setBackground(card);
        heroTitle.setTextColor(ink);
        heroSubtitle.setTextColor(dim);
        heroPill.setBackground(new SlantDrawable(panel2, line, dp(1)));
        // 图标块改为方形（直角蓝色方块），不再用斜切平行四边形
        android.graphics.drawable.GradientDrawable iconTile =
                new android.graphics.drawable.GradientDrawable();
        iconTile.setColor(lime);
        iconTile.setCornerRadius(0f);
        findViewById(R.id.hero_icon_tile).setBackground(iconTile);
        ((ImageView) findViewById(R.id.hero_icon)).setImageTintList(
                android.content.res.ColorStateList.valueOf(onAccent()));
        skinObliqueButton(heroScanBtn, true);
        skinObliqueButton(heroDisconnectBtn, false);
        heroManualMacHint.setTextColor(accent());
        skinObliqueButton(heroCancelBtn, false);
        heroContinue.setBackground(new SlantDrawable(panel2, line, dp(1)));
        heroContinueText.setTextColor(ink);

        skinObliqueButton(refreshAppsBtn, false);
        if (btnSwitchDevice != null) skinObliqueButton(btnSwitchDevice, false);
        skinObliqueButton(refreshInfoBtn, false);

        // 设备信息：小号大写标签 + 等宽数值（电量用石灰强调）
        infoTitle.setTextColor(dim);
        infoTitle.setTextSize(11);
        infoTitle.setText(uppercaseLabel(getString(R.string.section_device_info)));
        TextView nameLabel = findViewById(R.id.info_name_label);
        TextView battLabel = findViewById(R.id.info_battery_label);
        for (TextView t : new TextView[]{nameLabel, battLabel}) {
            t.setTextColor(dim);
            t.setTextSize(11);
            t.setAlpha(1f);
        }
        for (TextView t : new TextView[]{infoNameText, infoBatteryText}) {
            t.setTextColor(ink);
            t.setTextSize(14);
            t.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        }
        infoBatteryText.setTextColor(lime);
        View infoDivider = findViewById(R.id.info_divider);
        if (infoDivider != null) infoDivider.setBackgroundColor(line);

        // 快速绑定卡片（MingChengAPI）：切角卡片 + 方形蓝色图标块
        View bindCard = findViewById(R.id.bind_card);
        bindCard.setBackground(new CutCornerDrawable(panel, line, dp(1), cut));
        ((TextView) findViewById(R.id.bind_title)).setTextColor(ink);
        ((TextView) findViewById(R.id.bind_subtitle)).setTextColor(dim);
        ((TextView) findViewById(R.id.bind_go)).setTextColor(lime);
        android.graphics.drawable.GradientDrawable bindTile =
                new android.graphics.drawable.GradientDrawable();
        bindTile.setColor(lime);
        bindTile.setCornerRadius(0f);
        findViewById(R.id.bind_icon_tile).setBackground(bindTile);
        ((ImageView) findViewById(R.id.bind_icon)).setImageTintList(
                android.content.res.ColorStateList.valueOf(onAccent()));

        // 使用提示卡片：切角卡片
        tipsCard.setBackground(new CutCornerDrawable(panel, line, dp(1), cut));
        ((TextView) findViewById(R.id.tips_title)).setTextColor(ink);
        ((TextView) findViewById(R.id.tips_state)).setTextColor(dim);
        ((TextView) findViewById(R.id.tips_faq_title)).setTextColor(dim);
        ((TextView) findViewById(R.id.tips_faq1)).setTextColor(dim);
        ((TextView) findViewById(R.id.tips_faq2)).setTextColor(dim);
        View tipsNotify = findViewById(R.id.tips_notify);
        if (tipsNotify != null) tipsNotify.setAlpha(0.75f);

        // 分区标题
        ((TextView) findViewById(R.id.label_recent)).setTextColor(dim);
        ((TextView) findViewById(R.id.label_apps)).setTextColor(ink);
        // 主页功能区标题/卡片：倾斜几何下改色 + 切角面板 + 方形蓝图标块
        ((TextView) findViewById(R.id.label_funcs)).setTextColor(dim);
        ((TextView) findViewById(R.id.card_app_bridge_title)).setTextColor(ink);
        ((TextView) findViewById(R.id.card_app_bridge_sub)).setTextColor(dim);
        ((TextView) findViewById(R.id.card_device_syncer_title)).setTextColor(ink);
        ((TextView) findViewById(R.id.card_device_syncer_sub)).setTextColor(dim);
        ((TextView) findViewById(R.id.card_device_info_title)).setTextColor(ink);
        ((TextView) findViewById(R.id.card_device_info_sub)).setTextColor(dim);
        ((TextView) findViewById(R.id.card_install_title)).setTextColor(ink);
        ((TextView) findViewById(R.id.card_install_sub)).setTextColor(dim);
        ((TextView) findViewById(R.id.card_notif_sync_title)).setTextColor(ink);
        ((TextView) findViewById(R.id.card_notif_sync_sub)).setTextColor(dim);
        ((TextView) findViewById(R.id.card_dev_manage_title)).setTextColor(ink);
        ((TextView) findViewById(R.id.card_dev_manage_sub)).setTextColor(dim);
        findViewById(R.id.card_app_bridge).setBackground(
                new CutCornerDrawable(panel2, line, dp(1), dp(12)));
        findViewById(R.id.card_device_syncer).setBackground(
                new CutCornerDrawable(panel2, line, dp(1), dp(12)));
        findViewById(R.id.card_device_info).setBackground(
                new CutCornerDrawable(panel2, line, dp(1), dp(12)));
        findViewById(R.id.card_install).setBackground(
                new CutCornerDrawable(panel2, line, dp(1), dp(12)));
        findViewById(R.id.card_notif_sync).setBackground(
                new CutCornerDrawable(panel2, line, dp(1), dp(12)));
        findViewById(R.id.card_dev_manage).setBackground(
                new CutCornerDrawable(panel2, line, dp(1), dp(12)));
        // 图标 tile 改为方形蓝底（与 Hero 一致），图标着白色
        android.graphics.drawable.GradientDrawable funcTile =
                new android.graphics.drawable.GradientDrawable();
        funcTile.setColor(lime);
        funcTile.setCornerRadius(0f);
        ((android.widget.FrameLayout) findViewById(R.id.card_app_bridge_icon))
                .setBackground(funcTile);
        ((android.widget.FrameLayout) findViewById(R.id.card_device_syncer_icon))
                .setBackground(funcTile);
        ((android.widget.FrameLayout) findViewById(R.id.card_device_info_icon))
                .setBackground(funcTile);
        ((android.widget.FrameLayout) findViewById(R.id.card_install_icon))
                .setBackground(funcTile);
        ((android.widget.FrameLayout) findViewById(R.id.card_notif_sync_icon))
                .setBackground(funcTile);
        ((android.widget.FrameLayout) findViewById(R.id.card_dev_manage_icon))
                .setBackground(funcTile);
        ((ImageView) ((android.widget.FrameLayout) findViewById(R.id.card_app_bridge_icon))
                .getChildAt(0)).setImageTintList(
                android.content.res.ColorStateList.valueOf(onAccent()));
        ((ImageView) ((android.widget.FrameLayout) findViewById(R.id.card_device_syncer_icon))
                .getChildAt(0)).setImageTintList(
                android.content.res.ColorStateList.valueOf(onAccent()));
        ((ImageView) ((android.widget.FrameLayout) findViewById(R.id.card_device_info_icon))
                .getChildAt(0)).setImageTintList(
                android.content.res.ColorStateList.valueOf(onAccent()));
        ((ImageView) ((android.widget.FrameLayout) findViewById(R.id.card_install_icon))
                .getChildAt(0)).setImageTintList(
                android.content.res.ColorStateList.valueOf(onAccent()));
        ((ImageView) ((android.widget.FrameLayout) findViewById(R.id.card_notif_sync_icon))
                .getChildAt(0)).setImageTintList(
                android.content.res.ColorStateList.valueOf(onAccent()));
        ((ImageView) ((android.widget.FrameLayout) findViewById(R.id.card_dev_manage_icon))
                .getChildAt(0)).setImageTintList(
                android.content.res.ColorStateList.valueOf(onAccent()));

        // 请求数徽标与「任务正在处理」标签：蓝色 + 斜切标签底（现位于「请求&日志」Tab 页）
        ((TextView) findViewById(R.id.req_entry_count)).setTextColor(lime);
        TextView processingTag = (TextView) findViewById(R.id.req_processing);
        processingTag.setTextColor(lime);
        processingTag.setBackground(new SlantDrawable(0x223D7DFE, 0x663D7DFE, dp(1)));

        // 快应用搜索框：斜切内嵌框
        searchApps.setBackground(new SlantDrawable(panel2, line, dp(1)));
        searchApps.setTextColor(ink);
        searchApps.setHintTextColor(dim);

        // 设备选择面板（扫描页）：顶栏 / 分区标签 / 重新扫描按钮全部倾斜几何化
        // 扫描页所有小字统一白色（暗色磨砂底上灰色次级文字可读性差）；仅倾斜几何生效
        final int white = 0xFFFFFFFF;
        ((TextView) findViewById(R.id.panel_title_text)).setTextColor(white);
        ((TextView) findViewById(R.id.panel_paired_label)).setTextColor(white);
        ((TextView) findViewById(R.id.panel_nearby_label)).setTextColor(white);
        findViewById(R.id.panel_divider).setBackgroundColor(line);
        // 返回按钮图标在深色底上改为浅色
        ((android.widget.ImageButton) findViewById(R.id.panel_back_btn)).setImageTintList(
                android.content.res.ColorStateList.valueOf(ink));
        // 「重新扫描」图文按钮改为斜切次级按钮
        panelRescanBtn.setBackground(new SlantDrawable(panel2, line, dp(1)));
        panelRescanBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
        recolorRowAction(panelRescanBtn, white);
        // 右上角「扫描全部设备」：白色小字 + 蓝色开关（暗色下不沿用系统浅色拇指）
        skinScanAllSwitch(white, lime, 0x663D7DFE, line);
    }

    /** 小号大写标签（视觉上更接近设计稿的信息栏）。 */
    private static String uppercaseLabel(String s) {
        return s == null ? "" : s.toUpperCase(Locale.getDefault());
    }

    /**
     * 倾斜几何：把 AuthKey 录入 / 确认对话框整体换肤（扫描页点「连接」后的流程也保持同一风格）。
     * 经典主题下不做任何处理。窗口背景透明，圆角由根布局提供，这里换成半透明磨砂切角面板。
     */
    private void skinObliqueDialog(View root) {
        if (root == null || prefs == null || !prefs.isObliqueStyle()) return;
        final int ink = getColor(R.color.oblique_ink);
        final int dim = getColor(R.color.oblique_dim);
        final int line = getColor(R.color.oblique_line);
        // 弹窗主体用不透明实色，不透出后面的模糊背景
        final int panel = getColor(R.color.oblique_panel);
        final int panel2 = getColor(R.color.oblique_panel2);
        root.setBackground(new CutCornerDrawable(panel, line, dp(1), dp(16)));
        skinDialogChild(root, ink, dim, line, panel2);
    }

    /** 递归换肤对话框内的文本 / 输入框 / 按钮。 */
    private void skinDialogChild(View v, int ink, int dim, int line, int panel2) {
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) skinDialogChild(g.getChildAt(i), ink, dim, line, panel2);
        }
        if (v instanceof EditText) {
            EditText e = (EditText) v;
            e.setBackground(new SlantDrawable(panel2, line, dp(1)));
            e.setTextColor(ink);
            e.setHintTextColor(dim);
            // 暗色下显式指定选中高亮与文字光标，避免继承浅色主题的浅光标
            e.setHighlightColor(0x663D7DFE);
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.graphics.drawable.GradientDrawable cursor =
                        new android.graphics.drawable.GradientDrawable();
                cursor.setSize(Math.max(1, dp(2)), (int) e.getTextSize());
                cursor.setColor(0xFF3D7DFE);
                e.setTextCursorDrawable(cursor);
            }
        } else if (v instanceof Button) {
            Button b = (Button) v;
            int id = b.getId();
            boolean primary = id == R.id.dlg_connect || id == R.id.dlg_confirm_ok
                    || id == R.id.btn_bind_onekey || id == R.id.dlg_crash_share;
            boolean faint = id == R.id.dlg_cancel || id == R.id.dlg_confirm_cancel
                    || id == R.id.dlg_confirm_neutral
                    || id == R.id.dlg_crash_view || id == R.id.dlg_crash_ignore;
            if (faint) {
                // 取消：仅改文字色，保持无边框文本按钮观感
                b.setTextColor(dim);
            } else {
                b.setBackground(new SlantDrawable(
                        primary ? accent() : panel2,
                        primary ? 0 : line,
                        primary ? 0 : dp(1)));
                b.setTextColor(primary ? onAccent() : ink);
            }
            b.setAllCaps(false);
            b.setMinHeight(0);
        } else if (v instanceof TextView) {
            TextView t = (TextView) v;
            // 标题（大字号/加粗）用亮色，其余说明文字用次级色
            boolean title = t.getTextSize() >= getResources().getDisplayMetrics().scaledDensity * 18
                    || t.getTypeface() != null && t.getTypeface().isBold();
            t.setTextColor(title ? ink : dim);
        }
    }

    /** 倾斜几何按钮：primary=蓝色斜切主按钮（深色字），否则为斜切次级按钮。 */
    private void skinObliqueButton(Button b, boolean primary) {
        if (b == null) return;
        int fill = primary ? accent() : getColor(R.color.oblique_panel2_frost);
        int stroke = primary ? 0 : getColor(R.color.oblique_line);
        b.setBackground(new SlantDrawable(fill, stroke, primary ? 0 : dp(1)));
        b.setTextColor(primary ? getColor(R.color.oblique_on_accent) : getColor(R.color.oblique_ink));
        b.setMinHeight(0);
        b.setMinWidth(0);
        // 斜框两侧各被斜切吃掉约 30% 高度的水平宽度，加大水平 padding 保证文字落在框内
        b.setPadding(dp(16), b.getPaddingTop(), dp(16), b.getPaddingBottom());
    }


    /** 面板顶部「重新扫描」图文按钮的图标与文字换肤（默认主题色）。 */
    private void recolorRowAction(ViewGroup container) {
        recolorRowAction(container, accent());
    }

    /** 面板顶部图文按钮换肤（指定颜色）。 */
    private void recolorRowAction(ViewGroup container, int color) {
        if (container == null) return;
        for (int i = 0; i < container.getChildCount(); i++) {
            View c = container.getChildAt(i);
            if (c instanceof android.widget.ImageView) {
                ((android.widget.ImageView) c).setImageTintList(
                        android.content.res.ColorStateList.valueOf(color));
            } else if (c instanceof TextView) {
                ((TextView) c).setTextColor(color);
            }
        }
    }

    /** 扫描页右上角「扫描全部设备」开关换肤：文字色 + 开关拇指/轨道（轨道按选中态分色）。 */
    private void skinScanAllSwitch(int labelColor, int thumb, int trackOn, int trackOff) {
        if (panelScanAllLabel != null) panelScanAllLabel.setTextColor(labelColor);
        if (panelScanAllSwitch == null) return;
        panelScanAllSwitch.setThumbTintList(android.content.res.ColorStateList.valueOf(thumb));
        panelScanAllSwitch.setTrackTintList(new android.content.res.ColorStateList(
                new int[][] { new int[]{android.R.attr.state_checked}, new int[]{} },
                new int[] { trackOn, trackOff }));
    }

    // ==================== 返回键拦截 ====================

    /** 返回键优先级：绑定完成确认框 → 设备绑定页 → 全屏日志 → 扫描面板 → 账号页网页回退 → 非首页 Tab 回首页 → 退出。 */
    @Override
    public void onBackPressed() {
        if (bindDoneDialog != null && bindDoneDialog.isShowing()) {
            // 「绑定是否已完成」确认框：返回键先关闭它（不重复弹、不直接退出 Activity）
            bindDoneDialog.dismiss();
        } else if (bindWebLayer != null && bindWebLayer.getVisibility() == View.VISIBLE) {
            if (bindWebPage != null && bindWebPage.onBackPressed()) {
                // WebView 内部回退（浏览历史），不关闭绑定页
            } else {
                closeBindWeb();
            }
        } else if (logFullscreen != null && logFullscreen.getVisibility() == View.VISIBLE) {
            closeLogFullscreen();
        } else if (appsPanel != null && appsPanel.getVisibility() == View.VISIBLE) {
            closeAppsPanel();
        } else if (panelOpen && devicePanel != null && devicePanel.getVisibility() == View.VISIBLE) {
            closeDevicePanel();
        } else if (currentTab == BottomTabBar.TAB_ACCOUNT && accountPage != null
                && accountPage.onBackPressed()) {
            // WebView 内部回退（浏览历史），不离开账号页
        } else if (currentTab != BottomTabBar.TAB_HOME) {
            switchTab(BottomTabBar.TAB_HOME, true);
        } else {
            super.onBackPressed();
        }
    }

    // ==================== 图1 Hero 卡片状态 ====================

    /**
     * 根据是否已连接刷新 Hero 卡片的外观：
     *  - 未连接：显示「未连接」灰色药丸、单个长条「扫描设备」按钮与手动输入 MAC 小字；
     *  - 已连接：显示「已连接」绿色药丸与「断开」按钮，隐藏未连接操作区。
     */
    private void updateHeroStatus(boolean connected) {
        if (heroCard == null) return;
        // 连接中区块默认隐藏，仅 showConnectingState 时显示
        if (heroConnecting != null) heroConnecting.setVisibility(View.GONE);
        if (connected) {
            heroPill.setText(R.string.hero_status_on);
            heroPill.setTextColor(obliqueUi ? accent() : getColor(R.color.md_success));
            heroTitle.setText(connectedName.isEmpty() ? getString(R.string.hero_status_on) : connectedName);
            heroSubtitle.setText(R.string.hero_connected_hint);
            heroDisconnected.setVisibility(View.GONE);
            heroDisconnectBtn.setVisibility(View.VISIBLE);
            if (heroContinue != null) heroContinue.setVisibility(View.GONE);
        } else {
            if (deviceInfoCard != null) deviceInfoCard.setVisibility(View.GONE);
            if (refreshInfoBtn != null) refreshInfoBtn.setVisibility(View.GONE);
            heroPill.setText(R.string.hero_status_off);
            heroPill.setTextColor(getColor(obliqueUi ? R.color.oblique_dim : R.color.md_on_surface_variant));
            heroTitle.setText(R.string.hero_title);
            heroSubtitle.setText(R.string.hero_subtitle);
            heroDisconnected.setVisibility(View.VISIBLE);
            heroDisconnectBtn.setVisibility(View.GONE);
            // 有上次连接的设备时显示「或让我们继续」，点击直接重连
            String lastMac = prefs.getLastDeviceMac();
            if (heroContinue != null) {
                if (!lastMac.isEmpty()) {
                    String lastName = prefs.getLastDeviceName();
                    heroContinueText.setText(getString(R.string.hero_continue) + " · "
                            + (lastName.isEmpty() ? lastMac : lastName));
                    heroContinue.setVisibility(View.VISIBLE);
                } else {
                    heroContinue.setVisibility(View.GONE);
                }
            }
        }
    }

    /** 进入「连接中」视觉态：显示「连接[设备名]中」、进度条与取消键，隐藏输入/扫描/连接/重连选项。 */
    private void showConnectingState(String name) {
        if (heroCard == null) return;
        heroPill.setText(R.string.hero_status_connecting);
        heroPill.setTextColor(accent());
        heroTitle.setText(getString(R.string.hero_connecting,
                name == null || name.isEmpty() ? getString(R.string.hero_status_off) : name));
        heroSubtitle.setText(R.string.hero_connecting_hint);
        heroDisconnected.setVisibility(View.GONE);
        heroDisconnectBtn.setVisibility(View.GONE);
        if (heroContinue != null) heroContinue.setVisibility(View.GONE);
        if (heroConnecting != null) heroConnecting.setVisibility(View.VISIBLE);
    }

    /** 连接中取消：断开当前活动设备并回到未连接态（兜底复位 Hero，避免进度条停留）。 */
    private void cancelConnection() {
        log("用户取消连接: " + connectedName);
        disconnectDevice(sActiveMac, true);
        setStatus("已断开");
        updateHeroStatus(false);
    }

    /** 断开指定设备（用户主动或切换保底）：清理该条目、更新注册表与活动设备。 */
    private void disconnectDevice(String mac, boolean userInitiated) {
        DeviceEntry e = sDevices.get(mac);
        if (e == null) return;
        e.userDisconnecting = userInitiated;
        e.autoReconnectActive = false;
        e.reconnectGen++;
        // 主动断开也要把该设备的请求统计累计到历史（原异步 onDisconnectedFor 因条目已移除直接 return，
        // 这段统计之前被跳过，故在此显式补齐）
        if (e.bridge != null) {
            prefs.addStats(e.bridge.getTotalRequests(), e.bridge.getOkRequests(), e.bridge.getFailedRequests());
            e.bridge.shutdown();
        }
        if (e.session != null) e.session.disconnect();
        if (e.ble != null) e.ble.close();
        sDevices.remove(mac);
        updatePanelRows();
        // 若断开的是活动设备，别名切到另一台在线设备或清空
        if (mac.equals(sActiveMac)) {
            String next = "";
            for (DeviceEntry d : sDevices.values()) {
                if (d.session != null && d.session.isAuthed()) { next = d.mac; break; }
            }
            final String nextMac = next;
            runOnUiThread(() -> {
                applyActiveAliases(nextMac.isEmpty() ? "" : nextMac);
                if (nextMac.isEmpty()) {
                    // 无其它在线设备：完整复位到「未连接 / 连接设置页」，避免 Hero 仍停留已连接态
                    setStatus("已断开");
                    hideConnAlert();
                    updateHeroStatus(false);
                    sessionStart = 0;
                    sSessionStart = 0;
                    if (refreshAppsBtn != null) refreshAppsBtn.setVisibility(View.GONE);
                    if (btnSwitchDevice != null) btnSwitchDevice.setVisibility(View.GONE);
                    if (deviceInfoCard != null) deviceInfoCard.setVisibility(View.GONE);
                    if (refreshInfoBtn != null) refreshInfoBtn.setVisibility(View.GONE);
                    if (tipsCard != null) tipsCard.setVisibility(View.VISIBLE);
                } else {
                    // 切到另一台在线设备：按已连接态刷新 Hero 与各操作区
                    updateHeroStatus(true);
                    if (refreshAppsBtn != null) refreshAppsBtn.setVisibility(View.VISIBLE);
                    if (btnSwitchDevice != null) btnSwitchDevice.setVisibility(View.VISIBLE);
                    if (deviceInfoCard != null) deviceInfoCard.setVisibility(View.VISIBLE);
                    if (refreshInfoBtn != null) refreshInfoBtn.setVisibility(View.VISIBLE);
                    if (tipsCard != null) tipsCard.setVisibility(View.GONE);
                    setStatus("已连接 · 认证成功");
                }
                renderApps();
                renderDeviceInfo();
                renderRecent();
            });
        }
        // 无在线设备则停止保活
        boolean anyOnline = false;
        for (DeviceEntry d : sDevices.values()) {
            if (d.session != null && d.session.isAuthed()) { anyOnline = true; break; }
        }
        if (!anyOnline) cn.b4qaq.simplefetchdroid.service.KeepAliveService.stop(this);
    }

    /** 「或让我们继续」：用上次连接的设备直接重连（AuthKey 已保存则免输入）。 */
    private void continueLastDevice() {
        String mac = prefs.getLastDeviceMac();
        if (mac.isEmpty()) return;
        if (!ble.isReady()) {
            toast("蓝牙未开启");
            return;
        }
        BluetoothDevice dev = ble.getRemoteDevice(mac);
        if (dev == null) {
            toast("无法获取设备: " + mac);
            return;
        }
        String name = prefs.getLastDeviceName();
        String key = prefs.getAuthKey(mac);
        if (!key.isEmpty()) {
            // 已保存 AuthKey：自动填写并直接重连
            doConnect(dev, key);
        } else {
            promptAuthKey(dev, name.isEmpty() ? mac : name);
        }
    }

    // ==================== 图2 设备选择面板 ====================

    /** 打开全屏设备选择面板：延伸到状态栏（同色无缝）、渲染已配对设备并滑入。 */
    /** 打开「应用桥接」全屏页：底部滑入 + 淡入，期间隐藏底部 Tab 栏，并加载快应用列表。 */
    private void openAppsPanel() {
        if (appsPanel == null || appsPanel.getVisibility() == View.VISIBLE) return;
        if (bottomTabBar != null) bottomTabBar.setVisible(false);
        renderApps();
        int slide = getResources().getDisplayMetrics().heightPixels;
        appsPanel.setVisibility(View.VISIBLE);
        appsPanel.setAlpha(0.92f);
        appsPanel.setTranslationY(slide);
        appsPanel.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(260)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    /** 关闭「应用桥接」全屏页：滑出后隐藏并恢复底部 Tab 栏。 */
    private void closeAppsPanel() {
        if (appsPanel == null || appsPanel.getVisibility() != View.VISIBLE) return;
        int slide = getResources().getDisplayMetrics().heightPixels;
        appsPanel.animate()
                .alpha(0.92f)
                .translationY(slide)
                .setDuration(240)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> {
                    appsPanel.setVisibility(View.GONE);
                    appsPanel.setTranslationY(0f);
                    syncBottomBarVisibility();
                })
                .start();
    }

    private void openDevicePanel() {
        if (!hasPermissions()) {
            requestPermissions();
            return;
        }
        if (!ble.isReady()) {
            toast("蓝牙未开启");
            return;
        }
        panelOpen = true;
        // 扫描页为全屏覆盖，期间隐藏底部 Tab 栏
        if (bottomTabBar != null) bottomTabBar.setVisible(false);
        // 根布局已 fitsSystemWindows，内容自动在状态栏/导航栏下方布局，无需手动全屏延伸
        renderPairedDevices();
        // 底部滑入 + 淡入动画
        int slide = getResources().getDisplayMetrics().heightPixels;
        devicePanel.setVisibility(View.VISIBLE);
        devicePanel.setAlpha(0.92f);
        devicePanel.setTranslationY(slide);
        devicePanel.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(300)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(this::startPanelScan)
                .start();
    }

    /** 关闭设备选择面板：滑出动画结束后隐藏并还原全屏状态、停止扫描。 */
    private void closeDevicePanel() {
        if (devicePanel.getVisibility() != View.VISIBLE) {
            panelOpen = false;
            syncBottomBarVisibility();
            return;
        }
        int slide = getResources().getDisplayMetrics().heightPixels;
        devicePanel.animate()
                .alpha(0.92f)
                .translationY(slide)
                .setDuration(260)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> {
                    devicePanel.setVisibility(View.GONE);
                    devicePanel.setTranslationY(0f);
                    panelOpen = false;
                    syncBottomBarVisibility();
                })
                .start();
        ble.stopScan();
        if (scanStopTask != null) main.removeCallbacks(scanStopTask);
    }

    // ==================== 权限 ====================

    private boolean hasPermissions() {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestPermissions() {
        java.util.List<String> list = new java.util.ArrayList<>();
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            list.add(Manifest.permission.BLUETOOTH_SCAN);
            list.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            list.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        // 后台保活的常驻通知需要通知权限（Android 13+）
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            list.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        requestPermissions(list.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMS && hasPermissions()) {
            // 权限授予后：若设备选择面板已打开则刷新并扫描，否则无需处理（首页 Hero 不受影响）
            if (devicePanel != null && devicePanel.getVisibility() == View.VISIBLE) {
                main.postDelayed(this::openDevicePanel, 300);
            }
        }
    }

    // ==================== 图2 已配对设备（系统已配对 + 应用已保存 AuthKey 合并去重） ====================

    /**
     * 渲染「已配对设备」列表：合并「系统蓝牙已配对」与「应用已保存 AuthKey」两套来源，
     * 按 MAC 去重。系统已配对设备直接取 BluetoothDevice；仅应用保存的记录（未在系统配对）
     * 通过 MAC 构造远程设备对象。点击任一设备 → 输入 AuthKey → 连接。
     */
    private void renderPairedDevices() {
        if (panelPairedList == null) return;
        panelPairedList.removeAllViews();

        // 系统已配对设备：MAC -> BluetoothDevice（按类型排序；经典蓝牙也可能是手环的 SPP 端点，不再一律过滤）
        java.util.Map<String, BluetoothDevice> bondedMap = new java.util.LinkedHashMap<>();
        java.util.Set<BluetoothDevice> bonded = ble.getBondedDevices();
        if (bonded != null) {
            List<BluetoothDevice> list = new java.util.ArrayList<>(bonded);
            java.util.Collections.sort(list, (a, b) ->
                    Integer.compare(typeRank(BleClient.deviceType(a)), typeRank(BleClient.deviceType(b))));
            for (BluetoothDevice d : list) {
                bondedMap.put(d.getAddress(), d);
            }
        }
        // 合并「应用已保存 AuthKey」的设备（补全系统未配对的），按 MAC 去重
        java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>();
        merged.addAll(bondedMap.keySet());
        merged.addAll(prefs.getSavedDeviceMacs());

        if (merged.isEmpty()) {
            addEmptyRow(panelPairedList, getString(R.string.panel_paired_empty));
            log("已配对设备为空（系统未配对且无已保存记录）");
            return;
        }

        // 排序：已完成连接（已保存 AuthKey）的设备置顶，其次系统已配对，最后按 MAC
        List<String> macs = new java.util.ArrayList<>(merged);
        java.util.Collections.sort(macs, (a, b) -> {
            boolean sa = !prefs.getAuthKey(a).isEmpty();
            boolean sb = !prefs.getAuthKey(b).isEmpty();
            if (sa != sb) return sa ? -1 : 1;                 // 已保存 AuthKey 优先
            boolean ba = bondedMap.containsKey(a);
            boolean bb = bondedMap.containsKey(b);
            if (ba != bb) return ba ? -1 : 1;                 // 系统已配对次之
            int ta = ba ? typeRank(BleClient.deviceType(bondedMap.get(a))) : 99;
            int tb = bb ? typeRank(BleClient.deviceType(bondedMap.get(b))) : 99;
            if (ta != tb) return Integer.compare(ta, tb);    // BLE/双模优先于纯经典
            return a.compareTo(b);
        });

        int n = 0;
        for (String mac : macs) {
            boolean isBonded = bondedMap.containsKey(mac);
            BluetoothDevice dev = isBonded ? bondedMap.get(mac) : ble.getRemoteDevice(mac);
            if (dev == null) continue;
            String btName = dev.getName();
            String savedName = prefs.getDeviceName(mac);
            String name = (btName != null && !btName.isEmpty()) ? btName
                    : (savedName != null && !savedName.isEmpty()) ? savedName : mac;
            boolean saved = !prefs.getAuthKey(mac).isEmpty();
            // 过滤模式下仅显示名称含 Xiaomi / REDMI 的设备；已保存 AuthKey 的设备始终可见
            if (!scanAllDevices && !saved && !isXiaomiOrRedmiName(name)) continue;
            addPairedRow(dev, name, mac, isBonded, saved);
            n++;
        }
        if (n == 0) {
            addEmptyRow(panelPairedList, getString(R.string.panel_paired_filtered_empty));
        } else {
            log("已加载 " + n + " 台已配对设备（已完成连接的置顶，系统配对 + 应用保存合并）"
                    + (scanAllDevices ? "" : "，已按 Xiaomi / REDMI 过滤"));
        }
    }

    /** 在指定容器内显示一行占位提示（无设备时）。 */
    private void addEmptyRow(LinearLayout container, String text) {
        if (prefs != null) obliqueUi = prefs.isObliqueStyle();
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        // 扫描页空态小字在倾斜几何下改白色
        t.setTextColor(obliqueUi ? 0xFFFFFFFF
                : getColor(R.color.md_on_surface_variant));
        t.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        container.addView(t, lp);
    }

    /** BLE/双模排最前，UNKNOWN 次之，CLASSIC（耳机/车载）最后。 */
    private static int typeRank(int type) {
        switch (type) {
            case BluetoothDevice.DEVICE_TYPE_LE: return 0;
            case BluetoothDevice.DEVICE_TYPE_DUAL: return 1;
            case BluetoothDevice.DEVICE_TYPE_UNKNOWN: return 2;
            default: return 3; // CLASSIC
        }
    }

    private static String typeName(int type) {
        switch (type) {
            case BluetoothDevice.DEVICE_TYPE_LE: return "BLE";
            case BluetoothDevice.DEVICE_TYPE_DUAL: return "双模";
            case BluetoothDevice.DEVICE_TYPE_CLASSIC: return "经典蓝牙";
            default: return "未知类型";
        }
    }

    /** Android 11 及以下扫描 BLE 需要「位置信息」系统开关处于开启状态。 */
    private boolean isLocationEnabled() {
        try {
            android.location.LocationManager lm =
                    (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm == null) return true;
            return lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
                    || lm.isProviderEnabled(android.location.LocationManager.PASSIVE_PROVIDER);
        } catch (Exception e) {
            return true; // 无法判断时不阻塞扫描
        }
    }

    @Override
    public void onScanResult(BluetoothDevice device, String name, int rssi) {
        // 默认仅显示名称含 Xiaomi / REDMI 的设备（忽略大小写）；开启「扫描全部设备」后不过滤
        if (!scanAllDevices && !isXiaomiOrRedmiName(name)) return;
        String mac = device.getAddress();
        if (foundDevices.containsKey(mac)) {
            // 已在列表中：若此前无名字而现在广播出了名字，则更新显示
            TextView label = scanRows.get(mac);
            if (label != null && name != null && !name.isEmpty()) {
                String current = (String) label.getTag();
                if (current == null || current.isEmpty()) {
                    label.setTag(name);
                    String rssiText = rssi == 127 ? "信号未知" : rssi + " dBm";
                    label.setText(String.format(Locale.getDefault(), "%s\n%s  (%s)", name, mac, rssiText));
                }
            }
            return;
        }
        // 扫描结果进入图2 面板下半「附近设备」列表；首个设备到达时清掉「正在扫描」占位
        if (panelNearbyList != null && foundDevices.isEmpty()) {
            panelNearbyList.removeAllViews();
        }
        addRow(panelNearbyList, device, name, rssi, false, false);
    }

    /** 设备名是否包含 Xiaomi / REDMI（不区分大小写）。空名称一律不显示。 */
    private static boolean isXiaomiOrRedmiName(String name) {
        if (name == null || name.isEmpty()) return false;
        String n = name.toLowerCase(Locale.ROOT);
        return n.contains("xiaomi") || n.contains("redmi");
    }

    /** 添加「已配对设备」条目（图2 上半）：bonded=系统已配对，saved=应用已保存 AuthKey。 */
    private void addPairedRow(BluetoothDevice device, String name, String mac, boolean bonded, boolean saved) {
        addRow(panelPairedList, device, name, 127, bonded, saved);
    }

    /** 通用设备条目构建：渲染到指定容器，点击「连接」进入 AuthKey 录入。 */
    private void addRow(LinearLayout container, BluetoothDevice device, String name, int rssi, boolean bonded, boolean saved) {
        if (container == null) return;
        if (prefs != null) obliqueUi = prefs.isObliqueStyle();
        String mac = device.getAddress();
        foundDevices.put(mac, device);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));

        TextView label = new TextView(this);
        String shown = name == null || name.isEmpty() ? mac : name;
        StringBuilder suffix = new StringBuilder();
        if (bonded) {
            suffix.append(" · 已配对");
            if (BleClient.deviceType(device) != BluetoothDevice.DEVICE_TYPE_LE) suffix.append("(SPP)");
        }
        if (saved) suffix.append(" · ").append(getString(R.string.panel_saved_tag));
        label.setTag(name == null || name.isEmpty() ? "" : name);
        String rssiText = rssi == 127 ? "直连" : rssi + " dBm";
        label.setText(String.format(Locale.getDefault(), "%s%s\n%s  (%s)", shown, suffix, mac, rssiText));
        label.setTextSize(13);
        // 扫描页设备行文字（名称 + MAC / RSSI 副标题）在倾斜几何下统一白色
        label.setTextColor(obliqueUi ? 0xFFFFFFFF
                : tc(R.color.md_on_surface, R.color.md3_wear_on_surface));
        label.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 每行连接状态标签（连接中 / 已连接 / 未连接），按注册表实时更新
        TextView statusTag = new TextView(this);
        statusTag.setTextSize(11);
        statusTag.setPadding(dp(6), dp(2), dp(6), dp(2));
        DeviceEntry de = sDevices.get(mac);
        String stText, stColor;
        if (de != null && de.session != null && de.session.isAuthed()) {
            stText = "已连接"; stColor = "#FF2E7D32";
        } else if (de != null && de.connecting) {
            stText = "连接中…"; stColor = "#FF3D7DFE";
        } else {
            stText = ""; stColor = "#FF9A9A9E";
        }
        statusTag.setText(stText);
        statusTag.setTextColor(android.graphics.Color.parseColor(stColor));
        rowStatusTags.put(mac, statusTag);

        Button btn = new Button(this, null, 0, R.style.Widget_SFD_Button);
        btn.setText(de != null && de.session != null && de.session.isAuthed()
                ? R.string.hero_status_on
                : (de != null && de.connecting) ? R.string.interrupt_connect
                : (saved ? R.string.reconnect : R.string.connect));
        // 连接中：点击中断该设备连接；否则：发起连接/重连
        btn.setOnClickListener(v -> {
            DeviceEntry cur = sDevices.get(mac);
            if (cur != null && cur.connecting) {
                cancelDeviceConnect(mac);
            } else {
                onDeviceConnect(device, shown, saved);
            }
        });
        rowConnectBtns.put(mac, btn);
        if (obliqueUi) {
            // 倾斜几何：蓝色斜切主按钮
            btn.setBackground(new SlantDrawable(accent(), 0, 0));
            btn.setTextColor(onAccent());
            btn.setAllCaps(false);
            btn.setMinWidth(0);
            btn.setMinHeight(0);
            btn.setPadding(dp(18), dp(8), dp(18), dp(8));
        }

        row.addView(label);
        row.addView(statusTag);
        // 行操作项：未连接显示「忘记」；已连接非当前显示「切换」；已连接且当前显示「[目前]」。
        // 无论是否 saved 都创建，由 refreshSwitchAction 决定显示内容与点击行为。
        TextView action = new TextView(this);
        action.setTextSize(13);
        action.setPadding(dp(10), dp(8), dp(10), dp(8));
        action.setTag(mac);
        action.setClickable(true);
        action.setFocusable(true);
        action.setOnClickListener(v -> onRowActionClicked((String) v.getTag()));
        rowSwitchBtns.put(mac, action);
        refreshSwitchAction(mac);
        row.addView(action);
        row.addView(btn);
        if (obliqueUi) {
            // 倾斜几何：半透明磨砂切角面板，让模糊背板透出
            row.setBackground(new CutCornerDrawable(getColor(R.color.oblique_panel2_frost),
                    getColor(R.color.oblique_line), dp(1), dp(12)));
        } else {
            row.setBackgroundResource(bgr(bonded ? R.drawable.card_bg_accent : R.drawable.card_bg, R.drawable.md3_wear_card));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        container.addView(row, lp);
        // 列表项淡入动效
        row.setAlpha(0f);
        row.animate().alpha(1f).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
        scanRows.put(mac, label);
        if (name != null && !name.isEmpty()) {
            log("设备: " + name + suffix + " (" + mac + ")");
        }
    }

    /** 刷新设备面板所有行的连接状态标签与按钮文字。 */
    private void updatePanelRows() {
        if (isFinishing() || isDestroyed()) return;
        runOnUiThread(() -> {
            for (String mac : new java.util.ArrayList<>(rowStatusTags.keySet())) {
                updatePanelRow(mac);
            }
        });
    }

    /** 刷新单行状态；若对应视图不存在则跳过。 */
    private void updatePanelRow(String mac) {
        TextView tag = rowStatusTags.get(mac);
        Button btn = rowConnectBtns.get(mac);
        DeviceEntry e = sDevices.get(mac);
        boolean authed = e != null && e.session != null && e.session.isAuthed();
        boolean connecting = e != null && e.connecting;
        if (tag != null) {
            if (authed) {
                tag.setText("已连接");
                tag.setTextColor(0xFF2E7D32);
            } else if (connecting) {
                tag.setText("连接中…");
                tag.setTextColor(0xFF3D7DFE);
            } else {
                tag.setText("");
            }
        }
        if (btn != null) {
            btn.setText(authed ? R.string.hero_status_on
                    : connecting ? R.string.interrupt_connect
                    : (!prefs.getAuthKey(mac).isEmpty() ? R.string.reconnect : R.string.connect));
        }
        refreshSwitchAction(mac);
    }

    /**
     * 刷新某设备行的「忘记 / 切换 / 目前」操作项：
     *  - 已连接且是当前活动设备：显示「[目前]」，灰色不可点；
     *  - 已连接但非当前：显示「切换」，点击把该设备设为活动设备；
     *  - 未连接：显示「忘记」（仅已保存 AuthKey 时），点击清空 AuthKey。
     */
    private void refreshSwitchAction(String mac) {
        TextView action = rowSwitchBtns.get(mac);
        if (action == null) return;
        DeviceEntry e = sDevices.get(mac);
        boolean authed = e != null && e.session != null && e.session.isAuthed();
        boolean isCurrent = mac.equals(sActiveMac);
        boolean saved = !prefs.getAuthKey(mac).isEmpty();
        if (authed) {
            if (isCurrent) {
                action.setText(R.string.switch_device_current_mark);
                action.setTextColor(obliqueUi ? 0xFFB9C6DA : 0xFF9AA0A6);
                action.setClickable(false);
            } else {
                action.setText(R.string.switch_device);
                action.setTextColor(obliqueUi ? 0xFFFFFFFF : getColor(R.color.md_primary));
                action.setClickable(true);
            }
        } else if (saved) {
            action.setText(R.string.forget);
            action.setTextColor(obliqueUi ? 0xFFFFFFFF : getColor(R.color.md_primary));
            action.setClickable(true);
        } else {
            action.setText("");
            action.setClickable(false);
        }
    }

    /** 行操作项点击：连接中设备忽略；已连接则切换活动设备；未连接则走忘记。 */
    private void onRowActionClicked(String mac) {
        DeviceEntry e = sDevices.get(mac);
        if (e != null && e.session != null && e.session.isAuthed()) {
            if (mac.equals(sActiveMac)) return;
            setActiveDevice(mac);
            toast(getString(R.string.switch_device_done, e.name == null ? mac : e.name));
        } else {
            BluetoothDevice dev = foundDevices.get(mac);
            if (dev != null) {
                String nm = prefs.getDeviceName(mac);
                if (nm == null || nm.isEmpty()) {
                    nm = dev.getName() != null && !dev.getName().isEmpty() ? dev.getName() : mac;
                }
                forgetAuthKey(dev, nm);
            }
        }
        updatePanelRows();
    }

    /** 设备页「中断连接」：取消指定设备的进行中连接，不影响其它已连接设备。 */
    private void cancelDeviceConnect(String mac) {
        DeviceEntry e = sDevices.get(mac);
        if (e == null) {
            updatePanelRow(mac);
            return;
        }
        log("中断连接: " + e.name + " (" + mac + ")");
        disconnectDevice(mac, true);
        toast("已中断连接: " + e.name);
        updatePanelRows();
    }

    /**
     * 设备条目「连接 / 重连」点击：已保存 AuthKey 直接重连（自动填写），否则弹出输入框录入。
     * saved 表示该设备渲染时已被判定为已保存 AuthKey，但最终仍以实时读取的 AuthKey 为准。
     */
    private void onDeviceConnect(BluetoothDevice device, String name, boolean saved) {
        String key = prefs.getAuthKey(device.getAddress());
        if (saved && !key.isEmpty()) {
            doConnect(device, key); // 自动填写已保存的 AuthKey 并直接重连
        } else {
            promptAuthKey(device, name);
        }
    }

    /** 「忘记」：清空该设备已保存的 AuthKey 并立即重新输入（点击连接改为手动录入）。 */
    private void forgetAuthKey(BluetoothDevice device, String name) {
        String mac = device.getAddress();
        prefs.saveAuthKey(mac, "");
        toast("已忘记该设备的 AuthKey");
        // 立即刷新列表：移除「忘记」按钮，连接改为输入
        if (devicePanel != null && devicePanel.getVisibility() == View.VISIBLE) {
            renderPairedDevices();
        }
        promptAuthKey(device, name);
    }

    /** 录入 AuthKey：弹出 Material Design 3 风格对话框（圆角窗口 + MD3 文本字段 + 文本/填充按钮）。 */
    private void promptAuthKey(BluetoothDevice device, String name) {
        ble.stopScan();
        String saved = prefs.getAuthKey(device.getAddress());

        Dialog d = new Dialog(this, R.style.AppTheme_Dialog_MD3);
        View v = getLayoutInflater().inflate(R.layout.dialog_auth_key, null);
        d.setContentView(v);
        d.setCanceledOnTouchOutside(true);

        TextView title = v.findViewById(R.id.dlg_title);
        EditText input = v.findViewById(R.id.dlg_input);
        Button cancel = v.findViewById(R.id.dlg_cancel);
        Button connect = v.findViewById(R.id.dlg_connect);
        Button getKey = v.findViewById(R.id.dlg_get);

        title.setText(name == null || name.isEmpty() ? getString(R.string.panel_title) : name);
        input.setText(saved);
        if (saved != null && !saved.isEmpty()) {
            input.setSelection(saved.length());
        }
        input.requestFocus();

        // 「获取 AuthKey」：打开应用内教程页（语雀），底部提供「我已阅读教程并完成操作」按钮，
        // 点击后切到本地 AuthKey 提取器（assets 中的 HTML，含文件选择区）
        getKey.setOnClickListener(x -> {
            d.dismiss();
            // 暂存目标设备，以便从提取器回传 AuthKey 后弹出「是否连接」确认框
            pendingAuthKeyDevice = device;
            pendingAuthKeyName = (name == null || name.isEmpty()) ? device.getAddress() : name;
            Intent tut = new Intent(this, WebActivity.class);
            tut.putExtra(WebActivity.EXTRA_URL,
                    "https://www.yuque.com/xiaozhou-xf0uy/gx8p5n/aatqlffcr3top6x0?#");
            tut.putExtra(WebActivity.EXTRA_TITLE, getString(R.string.authkey_tutorial_option));
            tut.putExtra(WebActivity.EXTRA_SHOW_DONE, true);
            tut.putExtra(WebActivity.EXTRA_DONE_ASSET, "authkey_extractor.html");
            startActivityForResult(tut, REQ_WEB);
        });

        cancel.setOnClickListener(x -> d.dismiss());
        connect.setOnClickListener(x -> {
            String raw = input.getText().toString().trim();
            String key = raw.replaceAll("0[xX]", ""); // 允许可选的 0x 前缀
            if (!key.matches("[0-9a-fA-F]{32}")) {
                toast(getString(R.string.authkey_format_error));
                input.setError(getString(R.string.authkey_format_error));
                return;
            }
            prefs.saveAuthKey(device.getAddress(), key);
            d.dismiss();
            doConnect(device, key);
        });

        skinObliqueDialog(v);
        d.show();

        // 限制弹窗宽度：手机端接近全宽留边距，大屏（平板）封顶 400dp，符合 MD3 对话框观感
        Window w = d.getWindow();
        if (w != null) {
            float density = getResources().getDisplayMetrics().density;
            int maxWidth = (int) Math.min(
                    getResources().getDisplayMetrics().widthPixels * 0.92f,
                    400f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 接收 AuthKey 提取器回传的剪贴板 AuthKey，弹出「是否使用连接到设备」确认框。 */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_WEB && resultCode == RESULT_OK && data != null) {
            String key = data.getStringExtra(WebActivity.EXTRA_AUTHKEY);
            if (key != null && !key.isEmpty() && pendingAuthKeyDevice != null) {
                showUseClipboardKeyDialog(key);
            }
            return;
        }
        // 小米账号二次验证回传：Cookie 交给同步弹窗续登
        if (requestCode == MiSyncHelper.REQUEST_TWO_FACTOR) {
            if (resultCode == RESULT_OK && miSyncHelper != null) {
                miSyncHelper.onTwoFactorResult(data);
            }
            return;
        }
        // 设置页内嵌后，图片选择 / 裁剪结果统一由本 Activity 接收并转发
        if (settingsPage != null && settingsPage.onActivityResult(requestCode, resultCode, data)) {
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    /** 弹出确认框（MD3 风格，与连接弹窗一致）：显示剪贴板读到的 AuthKey，询问是否用它连接到目标设备。 */
    private void showUseClipboardKeyDialog(String key) {
        final BluetoothDevice dev = pendingAuthKeyDevice;
        String name = pendingAuthKeyName;
        if (name == null || name.isEmpty()) name = dev.getAddress();

        Dialog d = new Dialog(this, R.style.AppTheme_Dialog_MD3);
        View v = getLayoutInflater().inflate(R.layout.dialog_confirm, null);
        d.setContentView(v);
        d.setCanceledOnTouchOutside(true);

        TextView title = v.findViewById(R.id.dlg_confirm_title);
        TextView msg = v.findViewById(R.id.dlg_confirm_msg);
        Button ok = v.findViewById(R.id.dlg_confirm_ok);
        Button cancel = v.findViewById(R.id.dlg_confirm_cancel);

        title.setText(R.string.authkey_clipboard_title);
        msg.setText(getString(R.string.authkey_clipboard_msg, key, name));
        ok.setText(R.string.authkey_connect);
        cancel.setText(R.string.cancel);

        ok.setOnClickListener(x -> {
            d.dismiss();
            if (dev != null) {
                prefs.saveAuthKey(dev.getAddress(), key);
                doConnect(dev, key);
            }
        });
        cancel.setOnClickListener(x -> d.dismiss());

        skinObliqueDialog(v);
        d.show();

        // 与连接弹窗一致：手机端接近全宽留边距，大屏封顶 400dp
        Window w = d.getWindow();
        if (w != null) {
            float density = getResources().getDisplayMetrics().density;
            int maxWidth = (int) Math.min(
                    getResources().getDisplayMetrics().widthPixels * 0.92f,
                    400f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void doConnect(BluetoothDevice device, String authKey) {
        doConnect(device, authKey, false);
    }

    /** forceSpp=true 强制走经典蓝牙 SPP（用于 BLE 失败回退或用户手动指定）。 */
    private void doConnect(BluetoothDevice device, String authKey, boolean forceSpp) {
        final String mac = device.getAddress();
        String name = device.getName() != null ? device.getName() : mac;

        // 已在注册表且已认证：不重复连接，只切为活动设备
        DeviceEntry exist = sDevices.get(mac);
        if (exist != null && exist.session != null && exist.session.isAuthed()) {
            log("设备已连接，切换为当前设备: " + exist.name);
            setActiveDevice(mac);
            return;
        }
        // 串行保底：关闭时先断开其它已连接设备（同一时刻只保留一个）
        if (!sConcurrent && !sDevices.isEmpty()) {
            for (DeviceEntry e : new java.util.ArrayList<>(sDevices.values())) {
                if (e.mac.equals(mac)) continue;
                if (e.bridge != null) e.bridge.shutdown();
                if (e.session != null) e.session.disconnect();
                if (e.ble != null) e.ble.close();
                sDevices.remove(e.mac);
            }
        }

        // 连接中但尚未认证的旧条目：重建（避免残留半连接）
        if (exist != null) {
            if (exist.bridge != null) exist.bridge.shutdown();
            if (exist.session != null) exist.session.disconnect();
            if (exist.ble != null) exist.ble.close();
            sDevices.remove(mac);
        }

        // 选择传输：已系统配对优先 SPP（不依赖设备广播，免切「连接新手机」）；否则 BLE
        String mode = prefs.getTransportMode();
        boolean bonded = device.getBondState() == BluetoothDevice.BOND_BONDED;
        boolean useSpp = forceSpp || "spp".equals(mode)
                || ("auto".equals(mode) && bonded);
        Transport devTransport = useSpp
                ? new SppClient(getApplicationContext(), new DetachedListener())
                : new BleClient(getApplicationContext(), new DetachedListener());
        DeviceSession devSession = new DeviceSession(devTransport,
                new TaggedSessionListener(mac, this), authKey);
        devTransport.setListener(devSession); // ★ 传输层 → 本设备 session 直连
        SfBridge devBridge = new SfBridge(devSession, new TaggedBridgeListener(mac, this));
        devBridge.setDeviceLabel(name); // 请求记录标注来源设备
        DeviceEntry entry = new DeviceEntry(mac, devTransport, devSession, devBridge, name);
        entry.connecting = true;
        entry.userDisconnecting = false;
        entry.sppFallbackTried = useSpp; // 已走 SPP 不再回退；BLE 失败时由 onDisconnectedFor 兜底
        sDevices.put(mac, entry);

        // 记住此设备（下次启动一键连接），并保存名称供「已配对设备」展示
        prefs.saveLastDevice(mac, name);
        prefs.saveDeviceName(mac, name);

        // 切为活动设备（重设所有单槽位别名 + 复位健康度 + 刷新 UI）
        setActiveDevice(mac);
        setStatus("连接中…");
        showConnectingState(name);
        log("连接设备: " + name + " (" + mac + ") [" + devTransport.kind()
                + (bonded ? " · 系统已配对" : "") + "]");
        // ★ v1.5.151：不再关闭设备面板，便于连续连接多台；行状态由 updatePanelRows 刷新

        devTransport.connect(device);
    }

    /** 「切换设备」弹窗：列出已连接/已保存设备，选择后切换为活动设备并刷新其应用列表。 */
    private void showSwitchDeviceDialog() {
        final java.util.List<String> macs = new java.util.ArrayList<>();
        final java.util.List<String> labels = new java.util.ArrayList<>();
        // 1) 当前已连接的设备（含连接中）优先
        for (DeviceEntry e : sDevices.values()) {
            String tag = e.mac.equals(sActiveMac) ? getString(R.string.switch_device_current)
                    : (e.session != null && e.session.isAuthed()) ? getString(R.string.switch_device_connected)
                    : "...";
            macs.add(e.mac);
            labels.add((e.name == null ? e.mac : e.name) + "  ·  " + tag);
        }
        // 2) 已保存 AuthKey / 系统已配对但未连接的设备
        java.util.LinkedHashSet<String> candidates = new java.util.LinkedHashSet<>();
        candidates.addAll(prefs.getSavedDeviceMacs());
        java.util.Set<BluetoothDevice> bonded = ble != null ? ble.getBondedDevices() : null;
        if (bonded != null) for (BluetoothDevice d : bonded) candidates.add(d.getAddress());
        for (String mac : candidates) {
            if (sDevices.containsKey(mac)) continue;
            String nm = prefs.getDeviceName(mac);
            if (nm == null || nm.isEmpty()) nm = mac;
            macs.add(mac);
            labels.add(nm + "  ·  未连接");
        }
        if (macs.isEmpty()) {
            toast("暂无可切换的设备，请先在设备面板连接");
            return;
        }
        android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_1, labels) { };
        new android.app.AlertDialog.Builder(this, R.style.AppTheme_Dialog_MD3_Alert)
                .setTitle(R.string.switch_device_title)
                .setAdapter(adapter, (dialog, which) -> {
                    String target = macs.get(which);
                    DeviceEntry e = sDevices.get(target);
                    if (e != null && e.session != null && e.session.isAuthed()) {
                        // 已连接：切换活动设备；无缓存则拉取列表
                        setActiveDevice(target);
                        if (e.apps.isEmpty()) e.session.requestAppList();
                        toast("已切换到 " + e.name);
                    } else {
                        // 未连接：发起连接（面板保持关闭即可，用户在首页查看）
                        String key = prefs.getAuthKey(target);
                        BluetoothDevice dev = ble.getRemoteDevice(target);
                        if (dev == null || key == null || key.isEmpty()) {
                            toast("该设备无 AuthKey，请在设备面板重新连接");
                            return;
                        }
                        doConnect(dev, key);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 仅把单槽位别名（session/bridge/connectedMac/connectedName…）指向指定设备条目，
     * 不触发 UI 刷新（用于 onCreate 恢复）。活动设备是「当前 UI 正在查看的那台」。
     */
    private void applyActiveAliases(String mac) {
        DeviceEntry e = (mac == null || mac.isEmpty()) ? null : sDevices.get(mac);
        sActiveMac = (e == null) ? "" : mac;
        sSession = (e == null) ? null : e.session;
        sBridge = (e == null) ? null : e.bridge;
        sConnectedMac = (e == null) ? "" : mac;
        sConnectedName = (e == null) ? "" : (e.name == null ? "" : e.name);
        sSessionStart = 0;
        session = sSession;
        bridge = sBridge;
        connectedMac = sConnectedMac;
        connectedName = sConnectedName;
        sessionStart = 0;
        // 全局健康度与最近应用别名指向活动设备
        appListCount = (e == null) ? 0 : e.appListCount;
        batteryValue = (e == null) ? -1 : e.batteryValue;
        appListResolved = (e == null) ? false : e.appListResolved;
        batteryResolved = (e == null) ? false : e.batteryResolved;
        autoReconnectTries = (e == null) ? 0 : e.autoReconnectTries;
        autoReconnectArmed = (e == null) ? false : e.autoReconnectArmed;
        autoReconnectActive = (e == null) ? false : e.autoReconnectActive;
        reconnectGen = (e == null) ? 0 : e.reconnectGen;
        apps.clear();
        if (e != null) apps.putAll(e.apps);
    }

    /** 切换活动设备：重设别名 + 复位健康度视图 + 全量刷新 UI 与面板行状态。 */
    private void setActiveDevice(String mac) {
        applyActiveAliases(mac);
        if (isFinishing() || isDestroyed()) return;
        runOnUiThread(() -> {
            hideConnAlert();
            if (session != null && session.isAuthed()) {
                updateHeroStatus(true);
                if (refreshAppsBtn != null) refreshAppsBtn.setVisibility(View.VISIBLE);
                if (btnSwitchDevice != null) btnSwitchDevice.setVisibility(View.VISIBLE);
                if (deviceInfoCard != null) deviceInfoCard.setVisibility(View.VISIBLE);
                if (refreshInfoBtn != null) refreshInfoBtn.setVisibility(View.VISIBLE);
                if (tipsCard != null) tipsCard.setVisibility(View.GONE);
            } else if (session != null && session.getState() != DeviceSession.State.DISCONNECTED) {
                showConnectingState(connectedName);
            } else {
                updateHeroStatus(false);
            }
            renderApps();
            renderDeviceInfo();
            renderRecent();
            updatePanelRows();
        });
    }

    // ==================== BleClient.Listener（仅扫描器；设备连接由 entry.ble→session 直连） ====================

    @Override
    public void onConnected(String deviceName) {
        // 扫描器不会触发；设备连接回调由各 DeviceSession 直接接收
    }

    /** 某台设备断开（由 TaggedSessionListener 转发，带 MAC）。 */
    private void onDisconnectedFor(String mac) {
        DeviceEntry e = sDevices.get(mac);
        if (e == null) return;
        // 复位该设备会话状态机（DeviceSession.onDisconnected 内部已调 onBleDisconnected）
        e.connecting = false;
        e.infoQueryGen++;
        e.infoQueryBusy = false;
        boolean wasActive = mac.equals(sActiveMac);

        // auto 模式兜底：BLE 连接失败（设备停止广播 / 已连其他手机）时，自动改走系统配对的 SPP 通道
        String tmode = prefs == null ? "auto" : prefs.getTransportMode();
        String key = prefs == null ? "" : prefs.getAuthKey(mac);
        if ("auto".equals(tmode) && !e.sppFallbackTried
                && "BLE".equals(e.transportKind) && !e.userDisconnecting
                && (e.session == null || !e.session.isAuthed())
                && !key.isEmpty()) {
            e.sppFallbackTried = true;
            BluetoothDevice dev = ble != null ? ble.getRemoteDevice(mac) : null;
            if (dev != null) {
                log("BLE 连接失败，自动回退到 SPP 通道（无需设备重新广播）: " + mac);
                doConnect(dev, key, true);
                return;
            }
        }

        // 自动重连决策（按设备独立）
        boolean armed = e.autoReconnectArmed;
        boolean user = e.userDisconnecting;
        e.userDisconnecting = false;
        if (user) {
            e.autoReconnectArmed = false;
            e.autoReconnectActive = false;
            e.autoReconnectTries = 0;
        } else if (armed && prefs.isAutoReconnectEnabled()) {
            e.autoReconnectActive = true;
            e.reconnectGen++;
            scheduleAutoReconnect(mac, e.reconnectGen);
        } else {
            e.autoReconnectArmed = false;
            e.autoReconnectActive = false;
        }

        // 统计累计到历史
        if (e.bridge != null) {
            prefs.addStats(e.bridge.getTotalRequests(), e.bridge.getOkRequests(), e.bridge.getFailedRequests());
            e.bridge.shutdown();
        }
        e.appListCount = 0;
        e.batteryValue = -1;
        e.appListResolved = false;
        e.batteryResolved = false;

        final boolean active = wasActive;
        runOnUiThread(() -> {
            log("设备连接已断开: " + e.name + " (" + mac + ")");
            updatePanelRows();
            // 断开的设备从注册表移除（重连会新建条目）
            sDevices.remove(mac);
            if (active) {
                // 活动设备断开：别名切到另一台仍在线的设备，或清空
                String next = "";
                for (DeviceEntry d : sDevices.values()) {
                    if (d.session != null && d.session.isAuthed()) { next = d.mac; break; }
                }
                applyActiveAliases(next);
                setStatus("已断开");
                hideConnAlert();
                updateHeroStatus(false);
                sessionStart = 0;
                sSessionStart = 0;
                if (refreshAppsBtn != null) refreshAppsBtn.setVisibility(View.GONE);
                if (btnSwitchDevice != null) btnSwitchDevice.setVisibility(View.GONE);
                if (deviceInfoCard != null) deviceInfoCard.setVisibility(View.GONE);
                if (refreshInfoBtn != null) refreshInfoBtn.setVisibility(View.GONE);
                if (tipsCard != null) tipsCard.setVisibility(View.VISIBLE);
                renderApps();
                renderDeviceInfo();
                renderRecent();
                // 若还有其它在线设备则保持保活
                if (!sDevices.isEmpty()) cn.b4qaq.simplefetchdroid.service.KeepAliveService.start(this);
            }
        });
    }

    /** 按设备调度自动重连（按设备独立的计数与代号）。 */
    private void scheduleAutoReconnect(final String mac, final int gen) {
        final int max = prefs.getReconnectMax();
        final long delayMs = prefs.getReconnectDelaySeconds() * 1000L;
        main.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            DeviceEntry e = sDevices.get(mac);
            if (e == null) return;
            if (gen != e.reconnectGen) return; // 周期已过，作废
            if (e.autoReconnectTries >= max) {
                e.autoReconnectActive = false;
                e.autoReconnectArmed = false;
                log("自动重连已达上限（" + max + " 次），停止尝试: " + mac);
                return;
            }
            if (e.session != null && e.session.isAuthed()) {
                e.autoReconnectActive = false;
                return;
            }
            String key = prefs.getAuthKey(mac);
            BluetoothDevice dev = (mac.isEmpty() || key.isEmpty()) ? null : ble.getRemoteDevice(mac);
            if (dev == null) {
                log("自动重连条件不满足（无已保存设备/AuthKey），本次跳过: " + mac);
                return;
            }
            e.autoReconnectTries++;
            int attempt = e.autoReconnectTries;
            log("设备断开，" + (delayMs / 1000) + " 秒后自动重连（第 " + attempt + "/" + max + " 次）：" + mac);
            if (mac.equals(sActiveMac)) {
                setStatus("自动重连中…（第 " + attempt + "/" + max + " 次）");
                showConnectingState(e.name);
            }
            doConnect(dev, key);
        }, delayMs);
    }

    @Override public void onMtu(int mtu) { }          // 由各 DeviceSession 接收
    @Override public void onData(int channel, int opcode, byte[] payload) { }
    @Override public void onSessionConfig(int opcode) { }

    @Override
    public void onDisconnected() { }   // 扫描器不用；设备断开走 onDisconnectedFor(mac)

    @Override
    public void onError(String stage, String message) {
        // 扫描器错误：仅记日志
        runOnUiThread(() -> log("蓝牙错误[" + stage + "]: " + message));
    }

    /** 某设备的 BLE 错误提示（由 session 通过 onLog 已记录，这里仅处理活动设备的状态文案）。 */
    private void onErrorFor(String mac, String stage, String message) {
        if (!mac.equals(sActiveMac)) return;
        runOnUiThread(() -> {
            log("设备蓝牙错误[" + stage + "]: " + message);
            if ("connect".equals(stage) || "disconnect".equals(stage) || "chars".equals(stage)) {
                setStatus("连接失败");
                toast(message);
                updateHeroStatus(false);
            }
        });
    }

    // ==================== DeviceSession.Listener ====================

    @Override
    public void onStateChanged(DeviceSession.State state) {
        onStateChangedFor(sActiveMac, state);
    }

    private void onStateChangedFor(String mac, DeviceSession.State state) {
        if (!mac.equals(sActiveMac)) return; // 仅活动设备更新状态文案
        switch (state) {
            case SESSION_INIT: setStatus("已连接 · 会话握手中"); break;
            case AUTHENTICATING: setStatus("认证中…"); break;
            case AUTHED: {
                setStatus("已连接 · 认证成功");
                sessionStart = System.currentTimeMillis();
                break;
            }
            case DISCONNECTED: setStatus("已断开"); break;
            default: break;
        }
    }

    @Override
    public void onAuthResult(boolean ok, String message) {
        onAuthResultFor(sActiveMac, ok, message);
    }

    private void onAuthResultFor(final String mac, boolean ok, String message) {
        final DeviceEntry e = sDevices.get(mac);
        final boolean active = mac.equals(sActiveMac);
        runOnUiThread(() -> {
            if (ok) {
                if (e != null) {
                    // 数据写入对应设备条目（后台设备也持续处理任务）
                    e.autoReconnectArmed = true;
                    e.autoReconnectActive = false;
                    e.autoReconnectTries = 0;
                    e.connecting = false;
                    e.appListCount = 0;
                    e.batteryValue = -1;
                    e.appListResolved = false;
                    e.batteryResolved = false;
                    e.infoQueryGen++;
                    e.infoQueryBusy = false;
                    // 应用列表由 DeviceSession 认证成功后自动拉取（device/DeviceSession 内）
                }
                prefs.saveLastDevice(mac, e != null && e.name != null ? e.name : mac);
                prefs.saveDeviceName(mac, e != null && e.name != null ? e.name : mac);
                cn.b4qaq.simplefetchdroid.service.KeepAliveService.start(this);
                log("认证成功: " + (e != null ? e.name : mac) + " · 已进入后台保活模式");
                if (active) {
                    toast("认证成功");
                    sessionStart = System.currentTimeMillis();
                    sSessionStart = sessionStart;
                    updateHeroStatus(true);
                    tipsCard.setVisibility(View.GONE);
                    refreshAppsBtn.setVisibility(View.VISIBLE);
                    if (btnSwitchDevice != null) btnSwitchDevice.setVisibility(View.VISIBLE);
                    deviceInfoCard.setVisibility(View.VISIBLE);
                    refreshInfoBtn.setVisibility(View.VISIBLE);
                    requestDeviceInfo();
                    renderRecent();
                    scheduleHealthCheck();
                }
                updatePanelRows();
            } else {
                log("认证失败: " + (e != null ? e.name : mac) + " · " + message);
                if (active) {
                    toast(message);
                    setStatus("认证失败");
                    updateHeroStatus(false);
                }
                if (e != null) e.connecting = false;
                updatePanelRows();
            }
        });
    }

    @Override
    public void onAppList(List<Wear.AppItem> items) {
        onAppListFor(sActiveMac, items);
    }

    private void onAppListFor(String mac, List<Wear.AppItem> items) {
        final DeviceEntry e = sDevices.get(mac);
        final boolean active = mac.equals(sActiveMac);
        runOnUiThread(() -> {
            if (e != null) {
                e.apps.clear();
                for (Wear.AppItem a : items) e.apps.put(a.packageName, a);
                e.appListCount = items.size();
                e.appListResolved = true;
            }
            if (active) {
                apps.clear();
                for (Wear.AppItem a : items) apps.put(a.packageName, a);
                appListCount = items.size();
                appListResolved = true;
                renderApps();
                evaluateConnectionHealth();
            }
            log((active ? "" : "[" + (e != null ? e.name : mac) + "] ")
                    + "获取到 " + items.size() + " 个快应用");
        });
    }

    @Override
    public void onAppOnline(String pkg) {
        onAppOnlineFor(sActiveMac, pkg);
    }

    private void onAppOnlineFor(String mac, String pkg) {
        DeviceEntry e = sDevices.get(mac);
        if (e == null || e.bridge == null || e.session == null || !e.session.isAuthed()) {
            return;
        }
        // ===== 天气同步器（moe.mcns.Eternal）：快应用上线自动桥接并连接同步器 =====
        // 用户开启「天气应用打开时自动同步」后，不再依赖「自动桥接最近应用」开关和最近应用列表，
        // 只要该快应用上线就主动桥接（与自动桥接最近应用同机制：冷却防抖 + 已桥接则刷新重连）。
        // 桥接 CONNECTED 后由 onStatusChangedFor 触发 EternalClient.autoSyncOnAppOpened 完成连接与同步。
        if (cn.b4qaq.simplefetchdroid.eclipse.EternalClient.PKG.equals(pkg)
                && prefs.isEternalAutoSyncOnAppOpen()) {
            long now = System.currentTimeMillis();
            Long last = lastConnectAt.get(mac + "|" + pkg);
            if (last != null && now - last < APP_ONLINE_COOLDOWN_MS) {
                return;
            }
            SfBridge.Status st = e.bridge.getStatus(pkg);
            if (st == SfBridge.Status.CONNECTED || st == SfBridge.Status.HANDSHAKING) {
                // 已桥接（多为应用重启）：就势触发一次同步（内部有 8 秒防抖，不会重复）
                cn.b4qaq.simplefetchdroid.eclipse.EternalClient.autoSyncOnAppOpened(
                        getApplicationContext(), mac);
            } else {
                log("天气应用「" + pkg + "」上线且自动同步已开启，主动桥接");
                bridgeConnectFor(mac, pkg);
            }
            return;
        }
        // 最近连接过的应用（本次会话已桥接 或 持久化「最近应用」）再次上线时处理：
        //  - 当前未桥接（DISCONNECTED/FAILED）：直接自动桥接，无需用户操作；
        //  - 当前已桥接（CONNECTED/HANDSHAKING）：多为应用重启，先断开再于 1.5 秒后重连握手。
        // 「自动桥接最近应用」关闭时，不自动桥接（仅手动点按「最近应用」或应用列表触发）
        if (!prefs.isAutoBridgeRecentEnabled()) return;
        if (!isAutoBridgeTarget(mac, pkg)) return;
        long now = System.currentTimeMillis();
        Long last = lastConnectAt.get(mac + "|" + pkg);
        if (last != null && now - last < APP_ONLINE_COOLDOWN_MS) {
            log("检测到「" + pkg + "」上线（本机连接启动后的信号），忽略");
            return;
        }
        lastConnectAt.put(mac + "|" + pkg, now);
        final SfBridge b = e.bridge;
        SfBridge.Status st = b.getStatus(pkg);
        if (st == SfBridge.Status.CONNECTED || st == SfBridge.Status.HANDSHAKING) {
            log("检测到「" + pkg + "」上线，刷新桥接（先断开）");
            b.disconnectApp(pkg);
            final String fp = pkg;
            main.postDelayed(() -> {
                DeviceEntry cur = sDevices.get(mac);
                if (cur == null || cur.session == null || !cur.session.isAuthed()) return;
                if (!isAutoBridgeTarget(mac, fp)) return;
                if (cur.bridge.getStatus(fp) == SfBridge.Status.CONNECTED
                        || cur.bridge.getStatus(fp) == SfBridge.Status.HANDSHAKING) return;
                log(REBRIDGE_DELAY_MS + "ms 后重新握手「" + fp + "」");
                bridgeConnectFor(mac, fp);
            }, REBRIDGE_DELAY_MS);
        } else {
            log("检测到「" + pkg + "」上线且未桥接，自动桥接");
            bridgeConnectFor(mac, pkg);
        }
    }

    /** 是否纳入「上线自动桥接」的目标：本设备本次会话已桥接，或持久化「最近应用」列表中的包。 */
    private boolean isAutoBridgeTarget(String mac, String pkg) {
        if (autoBridgePkgs.contains(mac + "|" + pkg)) return true;
        org.json.JSONArray arr = prefs.getRecentApps();
        for (int i = 0; i < arr.length(); i++) {
            if (arr.optJSONObject(i).optString("pkg", "").equals(pkg)) return true;
        }
        return false;
    }

    @Override
    public void onInterconnectMessage(String pkgName, String text) {
        onInterconnectMessageFor(sActiveMac, pkgName, text);
    }

    private void onInterconnectMessageFor(String mac, String pkgName, String text) {
        DeviceEntry e = sDevices.get(mac);
        // 开发者模式：把设备返回的非 SF_ 指令（如 GET_DEVICEINFO 的设备信息回复）原文打印到日志区
        boolean custom = true;
        try {
            String type = new org.json.JSONObject(text).optString("type", "");
            custom = !type.startsWith("SF_");
        } catch (Exception ignored) { }
        boolean active = mac.equals(sActiveMac);
        if (custom) {
            String prefix = active ? "" : "[" + (e != null ? e.name : mac) + "] ";
            // 设备对自定义指令的回复同步镜像到全屏日志（若当前正处于全屏查看）
            if (active) log(getString(R.string.dev_cmd_reply, pkgName, text), true);
            else log(prefix + getString(R.string.dev_cmd_reply, pkgName, text));
        }
        // 快速绑定流程仅针对活动设备；BLE 回调在 Binder 线程，必须切回主线程
        if (bindFlowActive && active) main.post(() -> handleBindMessage(pkgName, text));
        if (e != null && e.bridge != null) e.bridge.onMessage(pkgName, text);
        // Eclipse 同步器协议消息（任意设备）：路由到按 MAC 的客户端实例
        if (cn.b4qaq.simplefetchdroid.eclipse.EclipseClient.PKG.equals(pkgName)) {
            cn.b4qaq.simplefetchdroid.eclipse.EclipseClient.dispatch(mac, text);
        }
        // Eternal 天气同步器协议消息（任意设备）：路由到按 MAC 的客户端实例
        if (cn.b4qaq.simplefetchdroid.eclipse.EternalClient.PKG.equals(pkgName)) {
            cn.b4qaq.simplefetchdroid.eclipse.EternalClient.dispatch(mac, text);
        }
    }

    @Override
    public void onLog(String line) {
        log(line);
    }

    private void onLogFor(String mac, String line) {
        // 后台设备的日志同样进入主日志区（便于统一查看），带设备名前缀区分
        if (mac.equals(sActiveMac)) log(line);
        else log("[" + getStaticNameFor(mac) + "] " + line);
    }

    // ==================== SfBridge.Listener ====================

    @Override
    public void onStatusChanged(String pkg, SfBridge.Status status) {
        onStatusChangedFor(sActiveMac, pkg, status);
    }

    private void onStatusChangedFor(String mac, String pkg, SfBridge.Status status) {
        if (status == SfBridge.Status.CONNECTED) {
            // 桥接握手成功：记录到自动重握手集合（按设备+包名隔离）
            autoBridgePkgs.add(mac + "|" + pkg);
            if (mac.equals(sActiveMac)) addRecentApp(pkg);
        }
        // Eclipse 同步器：桥接状态变化通知协议层（CONNECTED 后自动发 start 握手）
        if (cn.b4qaq.simplefetchdroid.eclipse.EclipseClient.PKG.equals(pkg)) {
            cn.b4qaq.simplefetchdroid.eclipse.EclipseClient.onBridgeStatus(mac, status);
        }
        // Eternal 天气同步器：桥接状态变化通知协议层（CONNECTED 即就绪）
        if (cn.b4qaq.simplefetchdroid.eclipse.EternalClient.PKG.equals(pkg)) {
            cn.b4qaq.simplefetchdroid.eclipse.EternalClient.onBridgeStatus(mac, status);
            // 天气应用打开（桥接 CONNECTED）时，若用户开启自动同步则后台连接并按上次设置同步
            if (status == SfBridge.Status.CONNECTED) {
                cn.b4qaq.simplefetchdroid.eclipse.EternalClient.autoSyncOnAppOpened(
                        getApplicationContext(), mac);
            }
        }
        if (mac.equals(sActiveMac)) runOnUiThread(this::renderApps);
    }

    @Override
    public void onStatsChanged() {
        onStatsChangedFor(sActiveMac);
    }

    private void onStatsChangedFor(String mac) {
        if (mac.equals(sActiveMac)) runOnUiThread(this::renderStats);
        long now = System.currentTimeMillis();
        if (now - lastStatsPersist > 10000) {
            lastStatsPersist = now;
            persistStats();
        }
    }

    @Override
    public void onRequestsChanged() {
        onRequestsChangedFor(sActiveMac);
    }

    private void onRequestsChangedFor(String mac) {
        // 请求列表汇总所有在线设备：任何一台设备的请求变化都要实时刷新，
        // 不能只刷活动设备（否则多设备时要重进页面才能看到另一台的请求）
        runOnUiThread(this::renderRequests);
    }

    // ==================== 请求列表（请求中 / 成功 / 失败） ====================

    /** 刷新「请求列表」入口徽标与「任务正在处理」提示；弹窗打开时按当前筛选刷新窗内列表。 */
    /** 汇总所有已连接设备的请求记录（按时间升序，旧→新）。 */
    private List<SfBridge.RequestEntry> collectAllRequests() {
        List<SfBridge.RequestEntry> all = new java.util.ArrayList<>();
        synchronized (sDevices) {
            for (DeviceEntry e : sDevices.values()) {
                if (e.bridge != null) all.addAll(e.bridge.getRequests());
            }
        }
        // 兼容：注册表为空但静态 bridge 仍有记录（升级过渡）
        if (all.isEmpty() && bridge != null) all.addAll(bridge.getRequests());
        java.util.Collections.sort(all, (a, b) -> Long.compare(a.time, b.time));
        return all;
    }

    private void renderRequests() {
        List<SfBridge.RequestEntry> list = collectAllRequests();
        boolean processing = hasProcessingTask(list);

        // 主页徽标始终显示总条数（不受窗内筛选影响）
        if (reqEntryCount != null) {
            if (list.isEmpty()) {
                reqEntryCount.setVisibility(View.GONE);
            } else {
                reqEntryCount.setText(String.valueOf(list.size()));
                reqEntryCount.setVisibility(View.VISIBLE);
            }
        }
        // 仍有请求处于「请求中」→ 在请求数旁边显示「任务正在处理」
        if (reqProcessing != null) {
            reqProcessing.setVisibility(processing ? View.VISIBLE : View.GONE);
        }
        renderStats();   // 顶部统计栏同步追加/移除「· 任务正在处理」

        if (requestsList == null) return;   // 弹窗未打开
        List<SfBridge.RequestEntry> shown = new ArrayList<>();
        for (SfBridge.RequestEntry e : list) {
            if (reqFilter == 1 && e.state != SfBridge.RequestEntry.State.SUCCESS) continue;
            if (reqFilter == 2 && e.state != SfBridge.RequestEntry.State.FAILURE) continue;
            shown.add(e);
        }
        requestsList.removeAllViews();
        for (int i = shown.size() - 1; i >= 0; i--) {
            requestsList.addView(buildRequestRow(shown.get(i)));
        }
        if (requestsCount != null) {
            if (list.isEmpty()) {
                requestsCount.setText("");
            } else if (reqFilter == 1) {
                requestsCount.setText(getString(R.string.requests_count_success, shown.size(), list.size()));
            } else if (reqFilter == 2) {
                requestsCount.setText(getString(R.string.requests_count_failure, shown.size(), list.size()));
            } else {
                requestsCount.setText(getString(R.string.requests_total, list.size()));
            }
        }
        if (requestsEmpty != null) {
            boolean empty = shown.isEmpty();
            requestsEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
            if (empty) {
                requestsEmpty.setText(reqFilter == 1 ? R.string.requests_empty_success
                        : reqFilter == 2 ? R.string.requests_empty_failure
                        : R.string.requests_empty);
            }
        }
        if (clearReqBtn != null) {
            clearReqBtn.setEnabled(!list.isEmpty());
            clearReqBtn.setAlpha(list.isEmpty() ? 0.4f : 1f);
        }
        applyReqFilterSkin();
    }

    /** 是否仍有任务在处理：存在「请求中」条目即算；5 分钟兜底避免异常残留导致提示常驻。 */
    private boolean hasProcessingTask(List<SfBridge.RequestEntry> list) {
        long now = System.currentTimeMillis();
        for (SfBridge.RequestEntry e : list) {
            if (e.state == SfBridge.RequestEntry.State.REQUESTING
                    && now - e.time < 5 * 60_000L) return true;
        }
        return false;
    }

    /** 刷新三个筛选按钮的选中态；须在 sheet 递归换肤之后调用，否则会被通用换肤覆盖。 */
    private void applyReqFilterSkin() {
        if (reqFilterBtns == null) return;
        boolean oblique = prefs != null && prefs.isObliqueStyle();
        for (int i = 0; i < reqFilterBtns.length; i++) {
            Button b = reqFilterBtns[i];
            if (b == null) continue;
            boolean selected = (i == reqFilter);
            if (oblique) {
                skinObliqueButton(b, selected);
            } else {
                skinButton(b, selected ? BTN_FILLED : BTN_OUTLINED);
            }
            b.setAllCaps(false);
        }
    }

    private View buildRequestRow(SfBridge.RequestEntry e) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackgroundResource(R.drawable.req_row_ripple);
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> showRequestDetail(e));

        // 顶部：状态徽标 + 方法 + 时间
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        // 来源设备标签（仅多设备/有设备名时显示；名称完整显示，可换行不截断）
        if (e.deviceName != null && !e.deviceName.isEmpty()) {
            TextView dev = new TextView(this);
            dev.setText(e.deviceName);
            dev.setTextSize(11);
            dev.setMaxLines(2);
            dev.setTextColor(getColor(R.color.md_primary));
            dev.setPadding(0, 0, dp(6), 0);
            dev.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(dev);
        }

        TextView badge = new TextView(this);
        badge.setTextSize(11);
        badge.setPadding(dp(8), dp(3), dp(8), dp(3));
        badge.setBackgroundResource(R.drawable.chip_bg);
        int badgeColor;
        String badgeText;
        switch (e.state) {
            case SUCCESS:
                badgeColor = getColor(R.color.md_success);
                badgeText = getString(R.string.req_success);
                break;
            case FAILURE:
                badgeColor = getColor(R.color.md_error);
                badgeText = getString(R.string.req_failed);
                break;
            default:
                badgeColor = getColor(R.color.md_primary);
                badgeText = getString(R.string.req_requesting);
                break;
        }
        badge.setText(badgeText);
        badge.setTextColor(badgeColor);

        TextView method = new TextView(this);
        method.setText((e.sse ? "SSE " : "") + e.method.toUpperCase(Locale.getDefault()));
        method.setTextSize(13);
        method.setTypeface(android.graphics.Typeface.MONOSPACE);
        method.setTextColor(getColor(R.color.md_on_surface));
        method.setPadding(dp(8), 0, 0, 0);

        TextView time = new TextView(this);
        time.setText(formatClock(e.time));
        time.setTextSize(11);
        time.setTextColor(getColor(R.color.md_on_surface_variant));

        top.addView(badge);
        top.addView(method);
        top.addView(time);

        // URL（单行，中间省略）
        TextView url = new TextView(this);
        url.setText(e.url);
        url.setTextSize(12);
        url.setTypeface(android.graphics.Typeface.MONOSPACE);
        url.setTextColor(getColor(R.color.md_on_surface_variant));
        url.setSingleLine(true);
        url.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        url.setPadding(0, dp(6), 0, 0);

        row.addView(top);
        row.addView(url);

        // 详情：成功显示状态码；失败显示原因
        String detail;
        int detailColor;
        if (e.state == SfBridge.RequestEntry.State.SUCCESS) {
            detail = "HTTP " + e.statusCode;
            detailColor = getColor(R.color.md_on_surface_variant);
        } else if (e.state == SfBridge.RequestEntry.State.FAILURE) {
            detail = (e.detail == null || e.detail.isEmpty()) ? "请求失败" : e.detail;
            detailColor = getColor(R.color.md_error);
        } else {
            detail = "";
            detailColor = 0;
        }
        if (!detail.isEmpty()) {
            TextView d = new TextView(this);
            d.setText(detail);
            d.setTextSize(11);
            d.setTextColor(detailColor);
            d.setPadding(0, dp(4), 0, 0);
            row.addView(d);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    /** 点击单条请求时弹出详情（链接、状态、来源、时间等），支持复制链接。 */
    private void showRequestDetail(SfBridge.RequestEntry e) {
        Dialog d = new Dialog(this, R.style.AppTheme_Dialog_MD3);
        View v = getLayoutInflater().inflate(R.layout.dialog_request_detail, null);
        d.setContentView(v);
        d.setCanceledOnTouchOutside(true);

        TextView badge = v.findViewById(R.id.dlg_req_status_badge);
        TextView method = v.findViewById(R.id.dlg_req_method);
        TextView sse = v.findViewById(R.id.dlg_req_sse);
        TextView url = v.findViewById(R.id.dlg_req_url);
        TextView meta = v.findViewById(R.id.dlg_req_meta);
        TextView pkg = v.findViewById(R.id.dlg_req_pkg);
        TextView time = v.findViewById(R.id.dlg_req_time);
        Button copy = v.findViewById(R.id.dlg_req_copy);
        Button close = v.findViewById(R.id.dlg_req_close);

        int badgeColor;
        String badgeText;
        switch (e.state) {
            case SUCCESS:
                badgeColor = getColor(R.color.md_success);
                badgeText = getString(R.string.req_success);
                break;
            case FAILURE:
                badgeColor = getColor(R.color.md_error);
                badgeText = getString(R.string.req_failed);
                break;
            default:
                badgeColor = getColor(R.color.md_primary);
                badgeText = getString(R.string.req_requesting);
                break;
        }
        badge.setText(badgeText);
        badge.setTextColor(badgeColor);

        method.setText((e.sse ? "SSE " : "") + e.method.toUpperCase(Locale.getDefault()));
        sse.setVisibility(e.sse ? View.VISIBLE : View.GONE);
        url.setText(e.url);

        if (e.state == SfBridge.RequestEntry.State.SUCCESS) {
            meta.setText(getString(R.string.request_detail_code) + "：HTTP " + e.statusCode);
            meta.setTextColor(getColor(R.color.md_on_surface_variant));
        } else if (e.state == SfBridge.RequestEntry.State.FAILURE) {
            String reason = (e.detail == null || e.detail.isEmpty()) ? getString(R.string.req_failed) : e.detail;
            meta.setText(getString(R.string.request_detail_reason) + "：" + reason);
            meta.setTextColor(getColor(R.color.md_error));
        } else {
            meta.setText(getString(R.string.request_detail_status) + "：" + getString(R.string.req_requesting));
            meta.setTextColor(getColor(R.color.md_on_surface_variant));
        }

        String pkgText = (e.pkg != null && !e.pkg.isEmpty()) ? e.pkg : getString(R.string.info_unknown);
        if (e.deviceName != null && !e.deviceName.isEmpty()) {
            pkgText = pkgText + "\n" + getString(R.string.request_from_device, e.deviceName);
        }
        pkg.setText(pkgText);
        time.setText(formatClock(e.time));

        copy.setOnClickListener(x -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("request_url", e.url));
            Toast.makeText(this, R.string.request_detail_copied, Toast.LENGTH_SHORT).show();
        });
        close.setOnClickListener(x -> d.dismiss());

        skinObliqueDialog(v);
        d.show();

        // 与连接弹窗一致：手机端接近全宽留边距，大屏封顶 400dp
        Window w = d.getWindow();
        if (w != null) {
            float density = getResources().getDisplayMetrics().density;
            int maxWidth = (int) Math.min(
                    getResources().getDisplayMetrics().widthPixels * 0.92f,
                    400f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 毫秒 → HH:mm:ss，用于请求列表时间标记。 */
    private static String formatClock(long ms) {
        return new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date(ms));
    }

    // ==================== 渲染 ====================

    /** 渲染应用列表：扁平样式（名称 + 类型·版本副标题），行间以细分隔线隔开，支持关键字过滤。 */
    private void renderApps() {
        if (prefs != null) obliqueUi = prefs.isObliqueStyle();
        appList.removeAllViews();
        java.util.List<Wear.AppItem> list = new java.util.ArrayList<>(apps.values());
        if (!appQuery.isEmpty()) {
            java.util.List<Wear.AppItem> filtered = new java.util.ArrayList<>();
            for (Wear.AppItem app : list) {
                String name = app.appName.isEmpty() ? app.packageName : app.appName;
                if (name.toLowerCase(Locale.getDefault()).contains(appQuery)
                        || app.packageName.toLowerCase(Locale.getDefault()).contains(appQuery)) {
                    filtered.add(app);
                }
            }
            list = filtered;
        }
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            if (!appQuery.isEmpty()) {
                empty.setText(R.string.apps_no_match);
            } else {
                empty.setText(bridge != null && session != null && session.isAuthed()
                        ? "（点按上方“刷新应用”加载列表）" : "（设备认证后自动加载）");
            }
            empty.setTextColor(getColor(obliqueUi ? R.color.oblique_dim : R.color.md_on_surface_variant));
            empty.setPadding(dp(8), dp(12), dp(8), dp(12));
            appList.addView(empty);
            return;
        }
        // 设备上的快应用：所有快应用连在同一个容器内，行与行之间以横杠（分隔线）隔开（两个主题一致）
        LinearLayout appsBox = new LinearLayout(this);
        appsBox.setOrientation(LinearLayout.VERTICAL);
        if (obliqueUi) {
            appsBox.setBackground(new CutCornerDrawable(getColor(R.color.oblique_panel2_frost),
                    getColor(R.color.oblique_line), dp(1), dp(12)));
        } else {
            android.graphics.drawable.GradientDrawable box = new android.graphics.drawable.GradientDrawable();
            box.setColor(getColor(R.color.md_surface_glass));
            box.setCornerRadius(dp(18));
            box.setStroke(Math.max(1, dp(1)), getColor(R.color.md_card_stroke));
            appsBox.setBackground(box);
        }
        appsBox.setPadding(dp(6), dp(4), dp(6), dp(4));
        int n = list.size();
        int divColor = obliqueUi ? getColor(R.color.oblique_divider) : getColor(R.color.md_outline);
        int divMargin = obliqueUi ? dp(14) : dp(8);
        for (int i = 0; i < n; i++) {
            appsBox.addView(buildAppRow(list.get(i)));
            if (i < n - 1) {
                View div = new View(this);
                div.setBackgroundColor(divColor);
                LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
                dl.setMargins(divMargin, 0, divMargin, 0);
                div.setLayoutParams(dl);
                appsBox.addView(div);
            }
        }
        appList.addView(appsBox);
    }

    /**
     * 主页功能区「设备上应用同步器」：弹出底部 sheet，固定列出两个独立选项
     * （Eclipse 同步器 / Eternal 天气同步器），各自点击进入对应同步器功能页。
     * 不再按设备检测结果合并展示，也不再显示「无可用同步器」提示。
     */
    private void showSyncerPickerSheet() {
        final Dialog sheet = new Dialog(this, R.style.SFDSheetTheme);
        View v = getLayoutInflater().inflate(R.layout.dialog_syncer_picker, null);
        // 倾斜几何主题：底部弹窗改为深色斜切面板，标题/提示/关闭键改浅色
        boolean obliqueSheet = prefs != null && prefs.isObliqueStyle();
        if (obliqueSheet) {
            // 用不透明实色面板：frost 半透明会让背后主页内容透出，与弹窗文字重叠（v1.5.188 修复）
            android.graphics.drawable.GradientDrawable sheetBg =
                    new android.graphics.drawable.GradientDrawable();
            sheetBg.setColor(getColor(R.color.oblique_panel));
            sheetBg.setStroke(Math.max(1, dp(1)), getColor(R.color.oblique_line));
            sheetBg.setCornerRadius(dp(20));
            v.setBackground(sheetBg);
            ((TextView) v.findViewById(R.id.syncer_sheet_title))
                    .setTextColor(getColor(R.color.oblique_ink));
            ((TextView) v.findViewById(R.id.syncer_sheet_hint))
                    .setTextColor(getColor(R.color.oblique_dim));
            ((android.widget.ImageButton) v.findViewById(R.id.syncer_sheet_close))
                    .setImageTintList(android.content.res.ColorStateList.valueOf(
                            getColor(R.color.oblique_ink)));
        }
        sheet.setContentView(v);
        sheet.setCanceledOnTouchOutside(true);
        Window w = sheet.getWindow();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            // 加深背景遮罩，避免背后主页文字透出干扰弹窗（v1.5.188 修复）
            w.setDimAmount(0.72f);
            WindowManager.LayoutParams lp = w.getAttributes();
            // 浮动 Dialog 下 MATCH_PARENT 会被当成 WRAP_CONTENT，导致行内 weight=1
            // 文本框测量异常、右侧溢出并出现横向滚动条。这里宽度交给 show() 后的 setLayout。
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.dimAmount = 0.72f;
            lp.flags |= WindowManager.LayoutParams.FLAG_DIM_BEHIND;
            w.setAttributes(lp);
        }
        // 禁用横向滚动条（弹窗内容异常时不再出现底部灰条）
        disableHorizontalScrollBar(v);
        ((android.widget.ImageButton) v.findViewById(R.id.syncer_sheet_close))
                .setOnClickListener(x -> sheet.dismiss());

        LinearLayout list = v.findViewById(R.id.syncer_sheet_list);
        list.removeAllViews();

        boolean oblique = prefs != null && prefs.isObliqueStyle();
        int accent = oblique ? accent() : getColor(R.color.md_primary);
        int ink = oblique ? getColor(R.color.oblique_ink) : getColor(R.color.md_on_surface);
        int dim = oblique ? getColor(R.color.oblique_dim) : getColor(R.color.md_on_surface_variant);

        // 两个独立选项，固定显示：Eclipse 同步器
        list.addView(buildSyncerRow(R.string.eclipse_title,
                cn.b4qaq.simplefetchdroid.eclipse.EclipseClient.PKG,
                R.drawable.ic_link, ink, dim, accent, oblique, () -> {
                    sheet.dismiss();
                    startActivity(new Intent(this, EclipseSyncActivity.class));
                }));
        // Eternal 天气同步器
        list.addView(buildSyncerRow(R.string.eternal_title,
                cn.b4qaq.simplefetchdroid.eclipse.EternalClient.PKG,
                R.drawable.ic_refresh, ink, dim, accent, oblique, () -> {
                    sheet.dismiss();
                    startActivity(new Intent(this, EternalSyncActivity.class));
                }));
        // 开发者模式专属：文件发送到手环（file_drop），走 CanopusConnect
        if (prefs != null && prefs.isDeveloperModeEnabled()) {
            list.addView(buildSyncerRow(R.string.file_drop_title,
                    cn.b4qaq.simplefetchdroid.canopus.FileDropClient.MODULE_ID,
                    R.drawable.ic_install, ink, dim, accent, oblique, () -> {
                        sheet.dismiss();
                        startActivity(new Intent(this, FileDropActivity.class));
                    }));
            // 开发者模式专属：WebSocket 消息上屏（ws_bridge），走 CanopusConnect
            list.addView(buildSyncerRow(R.string.ws_bridge_title,
                    cn.b4qaq.simplefetchdroid.canopus.WsBridgeClient.MODULE_ID,
                    R.drawable.ic_link, ink, dim, accent, oblique, () -> {
                        sheet.dismiss();
                        startActivity(new Intent(this, WsBridgeActivity.class));
                    }));
        }
        sheet.show();
        // show() 之后 decor 才有真实尺寸：用显式像素宽度撑满，避免浮动 Dialog 的
        // MATCH_PARENT→WRAP_CONTENT 问题（颤抖/右侧裁切/横向滚动条）。
        Window sw = sheet.getWindow();
        if (sw != null) {
            int screenW = getResources().getDisplayMetrics().widthPixels;
            sw.setLayout(screenW, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 递归禁用 View 及其子 View 的水平/垂直滚动条，避免弹窗溢出时出现灰色滚动条。 */
    private static void disableHorizontalScrollBar(View view) {
        if (view == null) return;
        view.setHorizontalScrollBarEnabled(false);
        view.setVerticalScrollBarEnabled(false);
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                disableHorizontalScrollBar(vg.getChildAt(i));
            }
        }
    }

    /** 构造同步器选择弹窗中的单行：图标 + 标题 + 包名副标题 + 箭头（倾斜几何下用斜切块）。 */
    private View buildSyncerRow(int titleRes, String pkg, int iconRes,
                                int ink, int dim, int accent, boolean oblique, Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        if (oblique) {
            // 不透明切角矩形（非平行四边形）：斜切会让行右边缘看起来被裁掉。
            // 用 CutCornerDrawable 只切角不倾斜，保留几何风又不产生裁切错觉。
            row.setBackground(new CutCornerDrawable(getColor(R.color.oblique_panel2),
                    getColor(R.color.oblique_line), dp(1), dp(10)));
        } else {
            row.setBackground(getResources().getDrawable(R.drawable.card_bg));
        }
        row.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(8);
        row.setLayoutParams(rlp);

        FrameLayout tile = new FrameLayout(this);
        tile.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        android.graphics.drawable.GradientDrawable tg = new android.graphics.drawable.GradientDrawable();
        tg.setColor(accent & 0x22FFFFFF);
        tg.setCornerRadius(oblique ? 0f : dp(12));
        tile.setBackground(tg);
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setColorFilter(accent);
        // 父容器是 FrameLayout：必须用 FrameLayout.LayoutParams，gravity=CENTER 才生效，
        // 否则 LinearLayout.LayoutParams 被 FrameLayout 忽略，图标会贴到左上（v1.5.193 修复）
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(20), dp(20));
        ip.gravity = android.view.Gravity.CENTER;
        icon.setLayoutParams(ip);
        tile.addView(icon);
        row.addView(tile);

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.setMargins(dp(12), 0, dp(8), 0);
        textBox.setLayoutParams(tp);
        TextView title = new TextView(this);
        title.setText(titleRes);
        title.setTextColor(ink);
        title.setTextSize(14);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        textBox.addView(title);
        TextView sub = new TextView(this);
        sub.setText(pkg);
        sub.setTextColor(dim);
        sub.setTextSize(11);
        textBox.addView(sub);
        row.addView(textBox);

        ImageView arrow = new ImageView(this);
        arrow.setImageResource(R.drawable.ic_chevron_right);
        arrow.setColorFilter(dim);
        arrow.setLayoutParams(new LinearLayout.LayoutParams(dp(18), dp(18)));
        row.addView(arrow);

        row.setOnClickListener(x -> onClick.run());
        return row;
    }

    private View buildAppRow(Wear.AppItem app) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));

        SfBridge.Status st = bridge != null ? bridge.getStatus(app.packageName) : SfBridge.Status.DISCONNECTED;
        Button btn = new Button(this, null, 0, R.style.Widget_SFD_Button);
        switch (st) {
            case CONNECTED:
                btn.setText(R.string.disconnect);
                btn.setOnClickListener(v -> disconnectAppBridge(app.packageName));
                break;
            case HANDSHAKING:
                btn.setText(R.string.handshaking);
                btn.setEnabled(false);
                break;
            case FAILED:
                btn.setText(R.string.retry);
                btn.setTextColor(getColor(R.color.md_error));
                btn.setOnClickListener(v -> bridgeConnect(app.packageName));
                break;
            default:
                btn.setText(R.string.connect);
                btn.setOnClickListener(v -> bridgeConnect(app.packageName));
                break;
        }
        btn.setTextSize(12);
        btn.setMinWidth(0);
        btn.setMinHeight(0);
        if (obliqueUi) {
            // 斜切（平行四边形）按钮：已桥接=石灰强调，其余=几何次级
            boolean active = st == SfBridge.Status.CONNECTED;
            btn.setBackground(new SlantDrawable(
                    active ? accent() : getColor(R.color.oblique_panel2_frost),
                    active ? 0 : getColor(R.color.oblique_line),
                    active ? 0 : dp(1)));
            btn.setTextColor(active ? getColor(R.color.oblique_on_accent) : getColor(R.color.oblique_ink));
            btn.setAllCaps(false);
            btn.setPadding(dp(20), dp(8), dp(20), dp(8));
        } else {
            btn.setPadding(dp(14), dp(6), dp(14), dp(6));
        }

        // 左侧：名称（粗体）+ 副标题「快应用 · v版本」
        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView label = new TextView(this);
        String name = app.appName.isEmpty() ? app.packageName : app.appName;
        label.setText(name);
        label.setTextSize(17);
        label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        label.setTextColor(obliqueUi
                ? getColor(R.color.oblique_ink)
                : tc(R.color.md_on_surface, R.color.md3_wear_on_surface));

        TextView meta = new TextView(this);
        meta.setText(getString(R.string.app_meta_line, app.versionCode));
        meta.setTextSize(12);
        meta.setTextColor(obliqueUi
                ? getColor(R.color.oblique_dim)
                : tc(R.color.md_on_surface_variant, R.color.md3_wear_on_surface_variant));
        meta.setPadding(0, dp(3), 0, 0);

        textCol.addView(label);
        textCol.addView(meta);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(textCol);
        top.addView(btn);
        row.addView(top);

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = 0;
        row.setLayoutParams(rowLp);
        return row;
    }

    /** 手动断开某应用的桥接：移出自动重握手集合（避免反复重连用户主动断开的应用）。 */
    private void disconnectAppBridge(String pkg) {
        autoBridgePkgs.remove(sActiveMac + "|" + pkg);
        if (bridge != null) bridge.disconnectApp(pkg);
    }

    /** 统一发起快应用连接（活动设备）。 */
    private void bridgeConnect(String pkg) {
        bridgeConnectFor(sActiveMac, pkg);
    }

    /** 统一发起快应用连接：记录发起时间，供「快应用上线」信号冷却去重，避免自触发死循环。 */
    private void bridgeConnectFor(String mac, String pkg) {
        lastConnectAt.put(mac + "|" + pkg, System.currentTimeMillis());
        DeviceEntry e = sDevices.get(mac);
        if (e != null && e.bridge != null) e.bridge.connectApp(pkg);
    }

    private void renderStats() {
        if (bridge == null) return;
        long uptime = sessionStart > 0 ? (System.currentTimeMillis() - sessionStart) / 1000 : 0;
        String stats = String.format(Locale.getDefault(),
                "总请求 %d · 成功 %d · 失败 %d · 在线 %d:%02d",
                bridge.getTotalRequests(), bridge.getOkRequests(), bridge.getFailedRequests(),
                uptime / 60, uptime % 60);
        // 有请求仍在处理中：统计栏也追加提示，与入口徽标旁的标签同步
        if (hasProcessingTask(bridge.getRequests())) {
            stats += getString(R.string.stats_processing_suffix);
        }
        statsText.setText(stats);
    }

    // ==================== 最近应用（成功桥接的 4 个） ====================

    /** 桥接成功（Status.CONNECTED）时记录：置顶去重、最多 4 条、持久化。 */
    private void addRecentApp(String pkg) {
        Wear.AppItem app = apps.get(pkg);
        String name = (app != null && app.appName != null && !app.appName.isEmpty()) ? app.appName : pkg;
        try {
            org.json.JSONArray old = prefs.getRecentApps();
            java.util.List<org.json.JSONObject> keep = new java.util.ArrayList<>();
            for (int i = 0; i < old.length(); i++) {
                org.json.JSONObject o = old.getJSONObject(i);
                if (!o.optString("pkg", "").equals(pkg)) keep.add(o);
            }
            org.json.JSONArray next = new org.json.JSONArray();
            org.json.JSONObject entry = new org.json.JSONObject();
            entry.put("pkg", pkg);
            entry.put("name", name);
            next.put(entry);
            int n = 0;
            for (org.json.JSONObject o : keep) {
                if (n++ >= 3) break; // 加上新置顶共 4 条
                next.put(o);
            }
            prefs.saveRecentApps(next);
        } catch (Exception e) {
            log("最近应用记录失败: " + e.getMessage());
        }
        renderRecent();
    }

    /** 渲染「最近应用」区：最多显示 4 个成功桥接的应用，点击可重连。 */
    private void renderRecent() {
        if (recentList == null) return;
        if (prefs != null) obliqueUi = prefs.isObliqueStyle();
        recentList.removeAllViews();
        org.json.JSONArray arr = prefs.getRecentApps();
        if (arr.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText(R.string.recent_empty);
            empty.setTextColor(getColor(obliqueUi ? R.color.oblique_dim : R.color.md_on_surface_variant));
            empty.setTextSize(13);
            empty.setPadding(dp(8), dp(12), dp(8), dp(12));
            recentList.addView(empty);
            return;
        }
        int count = Math.min(arr.length(), 4);
        for (int i = 0; i < count; i++) {
            final String pkg;
            String name;
            try {
                org.json.JSONObject o = arr.getJSONObject(i);
                pkg = o.optString("pkg", "");
                name = o.optString("name", pkg);
            } catch (Exception e) {
                continue;
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            if (obliqueUi) {
                row.setBackground(new CutCornerDrawable(getColor(R.color.oblique_panel2_frost),
                        getColor(R.color.oblique_line), dp(1), dp(12)));
            } else {
                row.setBackgroundResource(bgr(R.drawable.card_bg, R.drawable.md3_wear_card));
            }

            TextView label = new TextView(this);
            label.setText(name + "\n" + pkg);
            label.setTextSize(13);
            label.setTextColor(obliqueUi
                    ? getColor(R.color.oblique_ink)
                    : tc(R.color.md_on_surface, R.color.md3_wear_on_surface));

            TextView hint = new TextView(this);
            hint.setText("● 已成功桥接 · 点击重连");
            hint.setTextSize(11);
            hint.setTextColor(obliqueUi ? accent() : getColor(R.color.md_success));
            hint.setPadding(0, dp(4), 0, 0);

            row.addView(label);
            row.addView(hint);

            final String fp = pkg;
            // 点击「最近应用」即重新桥接对应应用（与「快应用」列表里的「连接」一致）。
            // 监听始终绑定，未连接设备时给出提示而不是静默无反应。
            row.setOnClickListener(v -> {
                if (bridge != null && session != null && session.isAuthed()) {
                    bridgeConnect(fp);
                    toast("正在桥接: " + name);
                } else {
                    toast("设备未连接，请先连接设备");
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            recentList.addView(row, lp);
        }
    }

    // ==================== 设备信息 ====================

    /** 读取活动设备基础信息（电量/序列号/系统版本/名称）。 */
    private void requestDeviceInfo() {
        requestDeviceInfoFor(sActiveMac);
    }

    /**
     * 读取指定设备电量，与「设备信息」页保持同一方式：
     * 走加密 PB 通道的 System.GetDeviceStatus(id=1) → System.device_status(field2).Battery.capacity，
     * 不再依赖标准 GATT Battery Service（0x2A19）。
     * 结果写入该设备条目，活动设备同时更新全局健康度与界面。
     */
    private void requestDeviceInfoFor(final String mac) {
        final DeviceEntry e = sDevices.get(mac);
        if (e == null || e.session == null || !e.session.isAuthed() || e.infoQueryBusy) return;
        final boolean active = mac.equals(sActiveMac);
        final int gen = ++e.infoQueryGen;
        e.infoQueryBusy = true;
        log("正在查询设备电量（System.GetDeviceStatus）" + (active ? "" : " [" + e.name + "]") + "…");
        new Thread(() -> {
            final int battery = e.session.queryBatteryInfo(8000);
            runOnUiThread(() -> {
                if (gen != e.infoQueryGen) return; // 已断开或已发起新查询，丢弃迟到结果
                e.infoQueryBusy = false;
                if (isFinishing() || isDestroyed()) return;
                e.batteryValue = battery;
                e.batteryResolved = true;
                if (active) {
                    batteryValue = battery;
                    batteryResolved = true;
                    renderDeviceInfo();
                    evaluateConnectionHealth();
                }
                log((active ? "" : "[" + e.name + "] ")
                        + "设备状态：名称 " + (e.name == null || e.name.isEmpty() ? "未知" : e.name)
                        + " · 电量 " + (battery >= 0 ? battery + "%" : "未知"));
            });
        }, "devinfo-battery").start();
    }

    /** 将活动设备条目渲染到连接卡片内的设备信息区块（视图为空或界面已销毁时安全跳过）。 */
    private void renderDeviceInfo() {
        if (deviceInfoCard == null || isFinishing() || isDestroyed()) return;
        DeviceEntry e = sDevices.get(sActiveMac);
        String name = e == null ? "" : e.name;
        if (name == null || name.isEmpty()) name = prefs.getDeviceName(sActiveMac);
        infoNameText.setText(name == null || name.isEmpty()
                ? getString(R.string.info_unknown) : name);
        int battery = e == null ? -1 : e.batteryValue;
        infoBatteryText.setText(battery >= 0 ? (battery + "%") : getString(R.string.info_unknown));
    }

    // ==================== 连接健康度检测 ====================

    /** 调度一次健康度检测（超时后强制判定，用于读取一直没有回调的情况）。 */
    private void scheduleHealthCheck() {
        main.postDelayed(() -> evaluateConnectionHealth(true), HEALTH_CHECK_DELAY_MS);
    }

    /** 单次读取完成后的评估（两项都完成才判定，避免横幅闪现）。 */
    private void evaluateConnectionHealth() {
        evaluateConnectionHealth(false);
    }

    /**
     * 连接健康度判断：仅当「应用列表为空」且「电量不可读（0 或从未读取）」同时成立时，
     * 顶部显示红色异常横幅；任一项恢复正常即隐藏。认证未成功不参与判断。
     *
     * @param force true 表示忽略「两项都完成」门控（定时兜底判定）
     */
    private void evaluateConnectionHealth(boolean force) {
        if (session == null || !session.isAuthed()) {
            hideConnAlert();
            return;
        }
        // 非强制：等待应用列表与电量读取都结束再判定，避免先返回的一项单独触发横幅
        if (!force && (!appListResolved || !batteryResolved)) {
            return;
        }
        boolean batteryUnreadable = batteryValue <= 0; // -1 未读取 / 0 视为不可读
        boolean appEmpty = appListCount <= 0;
        if (appEmpty && batteryUnreadable) {
            showConnAlert();
        } else {
            hideConnAlert();
        }
    }

    private void showConnAlert() {
        if (alertBanner == null) return;
        if (alertBanner.getVisibility() != View.VISIBLE) {
            alertBanner.setVisibility(View.VISIBLE);
            log("检测到连接异常：应用列表为空且电量不可读");
        }
    }

    private void hideConnAlert() {
        if (alertBanner != null) alertBanner.setVisibility(View.GONE);
    }

    // ==================== 底部弹出窗口（日志 / 请求列表） ====================

    /** 兼容旧入口：日志与请求列表已合并到「请求&日志」Tab 页，不再弹窗。 */
    private void openLogSheet() {
        switchTab(BottomTabBar.TAB_REQUESTS_LOGS, true);
    }

    /** 兼容旧入口：统一切换到「请求&日志」Tab 页。 */
    private void openRequestsSheet() {
        switchTab(BottomTabBar.TAB_REQUESTS_LOGS, true);
    }

    /** 以「贴底、圆角、带遮罩、滑入滑出」的方式显示弹出窗口。 */
    private void showSheet(Dialog d, View contentView, float heightRatio) {
        if (prefs != null && prefs.isObliqueStyle()) {
            // 倾斜几何：sheet 根保留 sheet_bg（夜间配置下自动变深色且不透明），
            // 仅递归换肤内部文字/输入框/按钮，统一暗色斜切风格
            skinDialogChild(contentView,
                    getColor(R.color.oblique_ink),
                    getColor(R.color.oblique_dim),
                    getColor(R.color.oblique_line),
                    getColor(R.color.oblique_panel2));
        }
        d.setContentView(contentView);
        d.setCanceledOnTouchOutside(true);
        Window w = d.getWindow();
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        int width = m.widthPixels;
        int height = Math.round(m.heightPixels * heightRatio);
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                    android.graphics.Color.TRANSPARENT));
            // 先写入窗口属性，避免弹出后再改变尺寸造成跳动
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = width;
            lp.height = height;
            lp.gravity = Gravity.BOTTOM;
            lp.dimAmount = 0.45f;
            lp.flags |= WindowManager.LayoutParams.FLAG_DIM_BEHIND;
            w.setAttributes(lp);
        }
        d.show();
        if (w != null) w.setLayout(width, height);
    }

    // ==================== 设置 ====================

    /** 兼容旧入口：设置页已内嵌，直接切到第 4 个 Tab。 */
    private void openSettings() {
        switchTab(BottomTabBar.TAB_SETTINGS, true);
    }

    private void setStatus(String s) {
        statusText.setText(String.format("%s%s", s,
                connectedName.isEmpty() ? "" : "  ·  " + connectedName));
    }

    // ==================== 日志 ====================

    /**
     * 全屏日志查看层：两套主题统一「纯黑屏」处理，不随主题换肤。
     * 整层与日志卡片均为纯黑，标题/日志用浅色文字，提示用灰色，按钮与输入框用深色描边。
     */
    private void skinLogFullscreen(boolean oblique) {
        if (logFullscreen == null) return;
        int bg = getColor(R.color.log_fs_bg);
        int text = getColor(R.color.log_fs_text);
        int dim = getColor(R.color.log_fs_dim);
        logFullscreen.setBackgroundColor(bg);
        TextView title = findViewById(R.id.log_fullscreen_title);
        TextView hint = findViewById(R.id.log_fullscreen_hint);
        if (title != null) title.setTextColor(text);
        if (hint != null) hint.setTextColor(dim);
        if (logFullscreenText != null) logFullscreenText.setTextColor(text);
        if (logFullscreenScroll != null) {
            logFullscreenScroll.setBackgroundResource(R.drawable.log_fs_card_bg);
        }
        skinFsButton(btnLogCopyAll);
        skinFsButton(btnLogFullscreenClose);
        skinFsButton(btnLogCmdSend);
        if (logCmdInput != null) {
            logCmdInput.setTextColor(text);
            logCmdInput.setHintTextColor(dim);
            logCmdInput.setBackgroundResource(R.drawable.log_cmd_input_bg);
        }
        if (logCmdBar != null) logCmdBar.setBackgroundColor(bg);
    }

    /** 黑屏上的统一按钮样式：深色描边 + 浅色文字。 */
    private void skinFsButton(Button b) {
        if (b == null) return;
        b.setBackgroundResource(R.drawable.btn_fs_dark);
        b.setTextColor(getColor(R.color.log_fs_text));
        b.setAllCaps(false);
    }

    /** 收起软键盘（发送指令 / 关闭全屏日志时调用）。 */
    private void hideKeyboard(View anchor) {
        if (anchor == null) return;
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                        getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(anchor.getWindowToken(), 0);
    }

    /**
     * 打开全屏日志查看：以当前日志缓冲生成一次快照，铺满页面并盖住底栏。
     * 采用快照而非实时刷新，避免新日志插入打断用户的文本选择/复制；
     * 想看最新内容关闭再打开即可（主日志区始终实时刷新）。
     */
    private void openLogFullscreen() {
        if (logFullscreen == null || logFullscreenText == null) return;
        StringBuilder sb = new StringBuilder();
        for (String l : logBuffer) sb.append(l).append('\n');
        logFullscreenText.setText(sb.toString());
        // 打开时不要让输入框抢焦点弹出键盘遮住日志；同时按当前开发者模式刷新输入栏
        if (logCmdInput != null) logCmdInput.clearFocus();
        updateDeveloperUi();
        logFullscreen.setVisibility(View.VISIBLE);
        logFullscreen.bringToFront();
        if (logFullscreenScroll != null) {
            logFullscreenScroll.post(() -> logFullscreenScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    /** 关闭全屏日志查看层，回到「请求&日志」页。 */
    private void closeLogFullscreen() {
        if (logFullscreen != null) logFullscreen.setVisibility(View.GONE);
        hideKeyboard(logCmdInput);
        if (logCmdInput != null) logCmdInput.clearFocus();
    }

    /** 复制全屏日志文本（所见即所得）到系统剪贴板。 */
    private void copyAllLogs() {
        String text = (logFullscreenText != null) ? logFullscreenText.getText().toString() : "";
        if (text.isEmpty()) {
            toast(getString(R.string.log_copy_empty));
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("SimpleFetchDroid Log", text));
        int lines = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') lines++;
        toast(getString(R.string.log_copy_done, lines));
    }

    /** 按开发者模式开关刷新日志页 GET_DEVICEINFO 按钮与全屏日志指令输入栏的可见性。 */
    private void updateDeveloperUi() {
        boolean dev = prefs != null && prefs.isDeveloperModeEnabled();
        if (btnDeviceInfoCmd != null) {
            btnDeviceInfoCmd.setVisibility(dev ? View.VISIBLE : View.GONE);
        }
        if (logCmdBar != null) {
            logCmdBar.setVisibility(dev ? View.VISIBLE : View.GONE);
            if (!dev && logCmdInput != null) logCmdInput.setText("");
        }
    }

    /**
     * 全屏日志内开发者专属：手动输入指令并发送给全部已桥接快应用。
     * 支持两种输入：指令名（如 GET_DEVICEINFO，自动包装成 SF 互联 JSON）或一段完整 JSON。
     * 发送记录与设备回复会镜像追加到全屏日志，便于在全屏状态下直接看到结果。
     */
    private void sendCustomCommand() {
        if (prefs == null || !prefs.isDeveloperModeEnabled()) {
            toast(getString(R.string.dev_cmd_need_mode));
            return;
        }
        String raw = (logCmdInput == null) ? "" : logCmdInput.getText().toString().trim();
        if (raw.isEmpty()) {
            toast(getString(R.string.log_cmd_empty));
            return;
        }
        org.json.JSONObject msg = null;
        String label;
        if (raw.startsWith("{")) {
            try {
                msg = new org.json.JSONObject(raw);
            } catch (Exception e) {
                toast(getString(R.string.log_cmd_bad_json));
                return;
            }
            label = msg.optString("type", "CUSTOM_JSON");
        } else {
            label = raw;
        }
        if (!sendCommandPayload(label, msg)) return;
        if (logCmdInput != null) {
            logCmdInput.setText("");
            hideKeyboard(logCmdInput);
            logCmdInput.clearFocus();
        }
    }

    /**
     * 开发者指令统一发送入口：校验设备与已桥接快应用，构造 JSON（preset 为空时按指令名包装），
     * 逐个发送并把每条发送记录打印到主日志 + 全屏日志。返回是否发送成功。
     * 校验顺序与 sendGetDeviceInfo() 保持一致，不改动原有按钮行为。
     */
    private boolean sendCommandPayload(String label, org.json.JSONObject preset) {
        if (prefs == null || !prefs.isDeveloperModeEnabled()) {
            toast(getString(R.string.dev_cmd_need_mode));
            return false;
        }
        if (session == null || !session.isAuthed() || bridge == null) {
            toast(getString(R.string.dev_cmd_no_device));
            return false;
        }
        // 多设备：对所有在线且已桥接应用的设备发送
        java.util.List<DeviceEntry> entries = getConnectedEntries();
        int sent = 0;
        org.json.JSONObject msg = preset;
        if (msg == null) {
            msg = new org.json.JSONObject();
            try {
                msg.put("type", label);
                msg.put("status", "OK");
                msg.put("data", new org.json.JSONObject());
            } catch (Exception ignored) { }
        }
        String payload = msg.toString();
        for (DeviceEntry e : entries) {
            if (e.bridge == null) continue;
            for (String pkg : e.bridge.getConnectedPackages()) {
                e.bridge.sendJson(pkg, msg);
                log("已发送 " + label + " → [" + e.name + "] " + pkg + "  " + payload, true);
                sent++;
            }
        }
        if (sent == 0) {
            toast(getString(R.string.dev_cmd_no_app));
            return false;
        }
        toast(getString(R.string.log_cmd_sent, sent, label));
        if (logScroll != null) {
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
        return true;
    }

    /**
     * 开发者模式专属：向全部已桥接的快应用发送 GET_DEVICEINFO 指令（SF 互联 JSON）。
     * 发送内容与设备回复都会写入日志区，便于调试设备信息上报。
     */
    private void sendGetDeviceInfo() {
        if (prefs == null || !prefs.isDeveloperModeEnabled()) {
            toast(getString(R.string.dev_cmd_need_mode));
            return;
        }
        if (session == null || !session.isAuthed() || bridge == null) {
            toast(getString(R.string.dev_cmd_no_device));
            return;
        }
        org.json.JSONObject msg = new org.json.JSONObject();
        try {
            msg.put("type", "GET_DEVICEINFO");
            msg.put("status", "OK");
            msg.put("data", new org.json.JSONObject());
        } catch (Exception ignored) { }
        String payload = msg.toString();
        // 多设备：对所有在线且已桥接应用的设备发送
        int sent = 0;
        for (DeviceEntry e : getConnectedEntries()) {
            if (e.bridge == null) continue;
            for (String pkg : e.bridge.getConnectedPackages()) {
                e.bridge.sendJson(pkg, msg);
                log("已发送 GET_DEVICEINFO → [" + e.name + "] " + pkg + "  " + payload);
                sent++;
            }
        }
        if (sent == 0) {
            toast(getString(R.string.dev_cmd_no_app));
            return;
        }
        toast(getString(R.string.dev_cmd_sent, sent));
        if (logScroll != null) {
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    // ==================== 快速绑定到 MingChengAPI 账号（基础版） ====================

    /**
     * 主页入口第一步：点击入口卡片弹出「准备快速绑定」弹窗，含「以下信息来源于 X（包名）」
     * 说明（激活类型选项已移除）。点击「已准备，开始」后**不关闭弹窗**，而是隐藏
     * 开始按钮、展开进度条与「正在进行的操作」文字，由读取流程实时更新；流程结束才切换
     * 到结果弹窗。「取消 / 取消读取」始终可见，进行中点击会中止流程。
     */
    private void showBindReadyDialog() {
        if (isFinishing()) return;
        if (bindFlowActive) {
            toast(getString(R.string.bind_running));
            return;
        }
        final Dialog d = new Dialog(this, R.style.AppTheme_Dialog_MD3);
        View v = getLayoutInflater().inflate(R.layout.dialog_bind_progress, null);
        d.setContentView(v);
        d.setCanceledOnTouchOutside(true);
        bindProgressDialog = d;
        bindProgressArea = v.findViewById(R.id.bind_progress_area);
        bindButtonBar = v.findViewById(R.id.bind_button_bar);
        bindProgressBar = v.findViewById(R.id.bind_progress_bar);
        bindProgressText = v.findViewById(R.id.bind_progress_text);
        bindProgressCount = v.findViewById(R.id.bind_progress_count);
        bindSourceText = v.findViewById(R.id.bind_source_text);
        bindCancelBtn = v.findViewById(R.id.dlg_confirm_cancel);
        Button ok = v.findViewById(R.id.dlg_confirm_ok);
        // 读取过程中不提供「一键绑定」按钮（含 3/4 项时也不显示）：
        // 该入口只在读取完成后的结果弹窗中给出，避免中途误点中断读取流程。

        // 打开弹窗即按当前已桥接快应用渲染来源；设备回复到达后会更新为实际回复来源
        resolveBindSource();
        bindSourceText.setText(bindSourceLabel());
        // 进度条统一为倾斜几何的固定蓝（两套主题一致）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            bindProgressBar.setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(accent()));
        }

        ok.setOnClickListener(x -> {
            // 关键：不 dismiss，弹窗保持显示并切换到进度态
            bindButtonBar.setVisibility(View.GONE);
            bindProgressArea.setVisibility(View.VISIBLE);
            bindCancelBtn.setText(R.string.bind_progress_cancel);
            bindProgressBar.setProgress(0);
            startBindFlow();
        });
        bindCancelBtn.setOnClickListener(x -> {
            if (bindFlowActive) cancelBindFlow();
            else dismissBindProgress();
        });
        d.setOnDismissListener(dlg -> {
            if (bindProgressDialog == d) bindProgressDialog = null;
        });

        skinObliqueDialog(v);
        // 换肤会统一染色 TextView，这里把来源 / 进度文字恢复为蓝色或亮色
        if (prefs != null && prefs.isObliqueStyle()) {
            bindSourceText.setTextColor(accent());
            bindProgressText.setTextColor(getColor(R.color.oblique_ink));
            bindProgressCount.setTextColor(getColor(R.color.oblique_dim));
        }
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            float density = getResources().getDisplayMetrics().density;
            int maxWidth = (int) Math.min(
                    getResources().getDisplayMetrics().widthPixels * 0.92f,
                    400f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 按当前已桥接快应用生成「应用名（包名）」来源描述，多个用「、」连接。 */
    private void resolveBindSource() {
        if (bridge == null) return;
        List<String> targets = bridge.getConnectedPackages();
        if (targets.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (String pkg : targets) {
            if (sb.length() > 0) sb.append('、');
            Wear.AppItem app = apps.get(pkg);
            String name = (app != null && app.appName != null && !app.appName.isEmpty())
                    ? app.appName : pkg;
            // 未上报应用名时不重复写成「包名（包名）」
            if (name.equals(pkg)) sb.append(pkg);
            else sb.append(name).append('（').append(pkg).append('）');
        }
        bindSourceDesc = sb.toString();
    }

    /** 设备回复到达后把来源收敛为「实际回复的桥接应用」，比桥接列表更准确。 */
    private void updateBindSourceFromReply(String pkgName) {
        if (pkgName == null || pkgName.isEmpty()) return;
        Wear.AppItem app = apps.get(pkgName);
        String name = (app != null && app.appName != null && !app.appName.isEmpty())
                ? app.appName : pkgName;
        bindSourceDesc = name.equals(pkgName) ? pkgName : name + "（" + pkgName + "）";
        if (bindSourceText != null) bindSourceText.setText(bindSourceLabel());
    }

    private String bindSourceLabel() {
        return getString(R.string.bind_source_from,
                bindSourceDesc == null || bindSourceDesc.isEmpty()
                        ? getString(R.string.bind_source_unknown) : bindSourceDesc);
    }

    /** 更新进度弹窗的进度条、当前操作文字与已读取项数（主线程安全，弹窗已关闭则忽略）。 */
    private void updateBindProgress(String op, int percent) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> updateBindProgress(op, percent));
            return;
        }
        if (bindProgressDialog == null || !bindProgressDialog.isShowing()) return;
        if (bindProgressBar != null) {
            bindProgressBar.setProgress(Math.max(0, Math.min(100, percent)));
        }
        if (bindProgressText != null) bindProgressText.setText(op);
        if (bindProgressCount != null) {
            bindProgressCount.setText(
                    getString(R.string.bind_progress_count, bindProgressGot()));
        }
    }

    private int bindProgressGot() {
        return (bindProduct != null ? 1 : 0) + (bindDeviceId != null ? 1 : 0)
                + (bindSerial != null ? 1 : 0) + (bindApiKey != null ? 1 : 0);
    }

    /** 前置条件不满足时把进度弹窗恢复成可选择状态，方便用户桥接后直接再点开始。 */
    private void restoreBindReadyState() {
        if (bindProgressArea != null) bindProgressArea.setVisibility(View.GONE);
        if (bindButtonBar != null) bindButtonBar.setVisibility(View.VISIBLE);
        if (bindCancelBtn != null) bindCancelBtn.setText(R.string.cancel);
    }

    /** 读取过程中点击「取消读取」：撤掉定时任务、复位状态并关闭进度弹窗。 */
    private void cancelBindFlow() {
        bindFlowActive = false;
        bindResultShown = false;
        main.removeCallbacks(bindTimeoutTask);
        if (bindSecondTask != null) main.removeCallbacks(bindSecondTask);
        log(getString(R.string.bind_log_cancel), true);
        dismissBindProgress();
        toast(getString(R.string.bind_cancelled));
    }

    private void dismissBindProgress() {
        if (bindProgressDialog != null && bindProgressDialog.isShowing()) {
            bindProgressDialog.dismiss();
        }
        bindProgressDialog = null;
    }

    /**
     * 前置条件未满足时不静默返回：用同一套确认弹窗明确告知原因，避免用户以为「点了开始没反应」。
     * 复用 dialog_confirm.xml，隐藏「取消」，只保留一个「知道了」按钮。
     */
    private void showBindBlockedDialog(String reason) {
        if (isFinishing()) return;
        final Dialog d = new Dialog(this, R.style.AppTheme_Dialog_MD3);
        View v = getLayoutInflater().inflate(R.layout.dialog_confirm, null);
        d.setContentView(v);
        d.setCanceledOnTouchOutside(true);

        ((TextView) v.findViewById(R.id.dlg_confirm_title))
                .setText(R.string.bind_ready_title);
        ((TextView) v.findViewById(R.id.dlg_confirm_msg)).setText(reason);
        Button ok = v.findViewById(R.id.dlg_confirm_ok);
        ok.setText(R.string.bind_got_it);
        ok.setOnClickListener(x -> d.dismiss());
        v.findViewById(R.id.dlg_confirm_cancel).setVisibility(View.GONE);

        skinObliqueDialog(v);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            float density = getResources().getDisplayMetrics().density;
            int maxWidth = (int) Math.min(
                    getResources().getDisplayMetrics().widthPixels * 0.92f,
                    400f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /**
     * 读取流程：先向全部已桥接快应用发送 GET_DEVICEINFO，等待 2 秒后再发送 GET_APIKEY。
     * 设备回复在 onInterconnectMessage → handleBindMessage 中解析 product/deviceId/serial 与
     * data(APIKEY)；四项齐全或 12 秒超时后弹出结果弹窗，任一项都可点击复制。
     * 由「准备快速绑定」弹窗的「已准备，开始」按钮触发，此时才校验设备与桥接状态。
     */
    private void startBindFlow() {
        if (bindFlowActive) {
            toast(getString(R.string.bind_running));
            return;
        }
        if (session == null || !session.isAuthed() || bridge == null) {
            restoreBindReadyState();
            String reason = getString(R.string.bind_block_no_device);
            log(reason, true);
            showBindBlockedDialog(reason);
            return;
        }
        List<String> targets = bridge.getConnectedPackages();
        if (targets.isEmpty()) {
            restoreBindReadyState();
            String reason = getString(R.string.bind_block_no_app);
            log(reason, true);
            showBindBlockedDialog(reason);
            return;
        }
        bindDialogRetry = 0;
        bindFlowActive = true;
        bindResultShown = false;
        bindProduct = bindDeviceId = bindSerial = bindApiKey = null;
        resolveBindSource();
        if (bindSourceText != null) bindSourceText.setText(bindSourceLabel());
        log(getString(R.string.bind_log_source,
                bindSourceDesc == null ? getString(R.string.bind_source_unknown)
                        : bindSourceDesc), true);
        toast(getString(R.string.bind_start));
        log(getString(R.string.bind_log_start), true);
        log(getString(R.string.bind_log_targets, targets.size()), true);

        updateBindProgress(getString(R.string.bind_progress_step1), 10);
        sendBindCommand("GET_DEVICEINFO", targets);
        // 第一条已发出：显示「等待 2 秒」这一正在进行的操作
        updateBindProgress(getString(R.string.bind_progress_step2), 35);
        if (bindSecondTask != null) main.removeCallbacks(bindSecondTask);
        bindSecondTask = () -> {
            if (!bindFlowActive) return;
            sendBindCommand("GET_APIKEY", targets);
        };
        // 执行完一条，等待 2 秒再执行另一条
        main.postDelayed(bindSecondTask, 2000);
        main.removeCallbacks(bindTimeoutTask);
        main.postDelayed(bindTimeoutTask, 12000);
    }

    /** 向所有目标快应用发送一条 SF 互联 JSON 指令，并把发送内容写进日志。 */
    private void sendBindCommand(String type, List<String> targets) {
        org.json.JSONObject msg = new org.json.JSONObject();
        try {
            msg.put("type", type);
            msg.put("status", "OK");
            msg.put("data", new org.json.JSONObject());
        } catch (Exception ignored) { }
        String payload = msg.toString();
        if ("GET_DEVICEINFO".equals(type)) {
            updateBindProgress(getString(R.string.bind_progress_step1), 20);
        } else {
            updateBindProgress(getString(R.string.bind_progress_step3), 55);
        }
        for (String pkg : targets) {
            if (bridge == null) break;
            bridge.sendJson(pkg, msg);
            log(getString(R.string.bind_log_sent, type, pkg) + "  " + payload, true);
        }
    }

    /**
     * 解析设备回复：按字段特征区分两类指令。
     * GET_DEVICEINFO 回复含 product / deviceId / serial（可能嵌套在 data 对象里）；
     * GET_APIKEY 回复的 data 是 APIKEY 字符串（也兼容 apiKey / key / token 等命名）。
     */
    private void handleBindMessage(String pkgName, String text) {
        if (!bindFlowActive || text == null) return;
        try {
            org.json.JSONObject o = new org.json.JSONObject(text.trim());
            String type = o.optString("type", "").toUpperCase(Locale.ROOT);
            // SF_ 开头是桥接协议内部消息（含 HTTP 代理响应等），不参与绑定解析
            if (type.startsWith("SF_")) return;
            String product = jsonFindString(o, "product");
            String deviceId = jsonFindString(o, "deviceId");
            String serial = jsonFindString(o, "serial");
            boolean deviceInfo = type.contains("DEVICEINFO")
                    || (!type.contains("APIKEY")
                    && (product != null || deviceId != null || serial != null));
            if (deviceInfo) {
                boolean got = product != null || deviceId != null || serial != null;
                if (product != null) bindProduct = product;
                if (deviceId != null) bindDeviceId = deviceId;
                if (serial != null) bindSerial = serial;
                log(getString(R.string.bind_log_device,
                        nz(bindProduct), nz(bindDeviceId), nz(bindSerial)), true);
                if (got) {
                    updateBindSourceFromReply(pkgName);
                    updateBindProgress(
                            getString(R.string.bind_progress_device, bindProgressGot()), 75);
                }
                // 3/4 项时不显示「一键绑定」按钮：四项读齐后由结果弹窗统一提供入口
            } else {
                String key = jsonFindApiKey(o);
                if (key != null) {
                    bindApiKey = key;
                    log(getString(R.string.bind_log_apikey) + "  " + key, true);
                    updateBindSourceFromReply(pkgName);
                    updateBindProgress(
                            getString(R.string.bind_progress_apikey, bindProgressGot()), 90);
                }
            }
            if (bindProduct != null && bindDeviceId != null
                    && bindSerial != null && bindApiKey != null) {
                finishBindFlow();
            }
        } catch (Exception e) {
            // 解析失败不再静默吞掉：把异常与原文片段写进日志，便于定位设备回复格式问题
            log(getString(R.string.bind_log_parse_fail,
                    e.getClass().getSimpleName(), snippet(text)), true);
        }
    }

    private String nz(String s) { return s == null ? "-" : s; }

    /** 截取回复原文前 160 字符用于诊断日志，避免超长内容刷屏。 */
    private String snippet(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 160 ? t.substring(0, 160) + "…" : t;
    }

    /** 递归在 JSONObject / JSONArray 中查找指定键的第一个非空字符串值（键名忽略大小写与下划线）。 */
    private String jsonFindString(Object node, String key) {
        if (node instanceof org.json.JSONObject) {
            org.json.JSONObject o = (org.json.JSONObject) node;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = o.opt(k);
                if (normKey(k).equals(normKey(key))) {
                    if (v instanceof String && !((String) v).isEmpty()) return (String) v;
                    if (v != null && !(v instanceof org.json.JSONObject)
                            && !(v instanceof org.json.JSONArray)) {
                        String s = String.valueOf(v);
                        if (!s.isEmpty() && !"null".equals(s)) return s;
                    }
                }
                String found = jsonFindString(v, key);
                if (found != null) return found;
            }
        } else if (node instanceof org.json.JSONArray) {
            org.json.JSONArray a = (org.json.JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String found = jsonFindString(a.opt(i), key);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** 键名归一化：deviceId / device_id / Device-ID 视作同一个字段。 */
    private String normKey(String s) {
        return s.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT);
    }

    /** 从 GET_APIKEY 回复里取 APIKEY：优先 data，其次 apiKey / key / token 等常见命名。 */
    private String jsonFindApiKey(org.json.JSONObject o) {
        String data = jsonFindString(o, "data");
        if (isPlausibleKey(data)) return data;
        for (String k : new String[]{"apiKey", "key", "token", "apikey"}) {
            String v = jsonFindString(o, k);
            if (isPlausibleKey(v)) return v;
        }
        return null;
    }

    private boolean isPlausibleKey(String s) {
        return s != null && s.length() >= 8 && !s.startsWith("{");
    }

    /** 四项齐全或超时：结束流程并弹出结果（缺失项显示「未读取到」）。 */
    private void finishBindFlow() {
        // 兜底：无论由设备回复还是超时任务触发，都保证在主线程结束流程并显示弹窗
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::finishBindFlow);
            return;
        }
        if (!bindFlowActive || bindResultShown) return;
        bindResultShown = true;
        bindFlowActive = false;
        main.removeCallbacks(bindTimeoutTask);
        if (bindSecondTask != null) main.removeCallbacks(bindSecondTask);
        if (bindProduct == null || bindDeviceId == null
                || bindSerial == null || bindApiKey == null) {
            log(getString(R.string.bind_log_timeout), true);
            updateBindProgress(getString(R.string.bind_progress_timeout), 95);
        }
        int got = bindProgressGot();
        // 进度条走到 100%、显示「读取完成」，随后关闭进度弹窗并弹出结果弹窗
        updateBindProgress(getString(R.string.bind_progress_done, got), 100);
        log(getString(R.string.bind_log_show, got), true);
        dismissBindProgress();
        try {
            showBindResultDialog();
        } catch (Exception e) {
            // 万一弹窗仍显示失败：复位状态并安排重试，避免「流程结束但一个弹窗都没有」
            bindResultShown = false;
            bindFlowActive = true;
            if (bindDialogRetry < 2) {
                bindDialogRetry++;
                log(getString(R.string.bind_log_dialog_failed, e.toString()), true);
                main.removeCallbacks(bindTimeoutTask);
                main.postDelayed(bindTimeoutTask, 2000);
            } else {
                log(getString(R.string.bind_log_dialog_give_up), true);
            }
        }
    }

    /**
     * 结果弹窗「前往 用户中心进行绑定」：不再打开独立覆盖页，改为切到「账号」Tab
     * 并在其常驻 WebView 中加载 /user/devices，同时显示顶部信息浮窗。
     */
    private void openBindWeb() {
        log(getString(R.string.bind_log_open_user), true);
        openAccountBindPage(AccountPage.DEVICES_URL, false);
    }

    /**
     * 统一入口：切到「账号」Tab 并让同一个 WebView 加载目标网页。
     * 未登录时在网页内完成登录后 Cookie 会留在账号页 WebView 中，
     * 不再出现「绑定页登录了、账号页仍是未登录」的不同步问题。
     */
    private void openAccountBindPage(String url, boolean oneKey) {
        // 旧的独立绑定覆盖层不再使用，确保不会盖在账号页上
        if (bindWebLayer != null) bindWebLayer.setVisibility(View.GONE);
        if (accountPage == null) return;
        bindFlowUrl = url;
        bindFlowOneKey = oneKey;
        accountPage.openBindFlow(bindProduct, bindDeviceId, bindSerial, bindApiKey,
                bindSourceDesc, url, oneKey);
        switchTab(BottomTabBar.TAB_ACCOUNT, true);
    }

    /** 已停用：旧的独立绑定覆盖层不再打开，保留供 BindWebPage 构造回调引用。 */
    private void closeBindWeb() {
        if (bindWebPage != null) bindWebPage.hide();
        if (bindWebLayer != null) bindWebLayer.setVisibility(View.GONE);
        showBindDoneDialog();
    }

    /**
     * 账号页顶栏「我已完成」触发的确认弹窗：点击「我已完成」时网页已先返回网站首页
     * /user/overview 并结束绑定流程，此处只负责确认入口是否隐藏。三个选项：
     * 「尚未完成」→ 重新进入绑定流程，加载刚才的 /user/devices 或 /bind 页继续绑定；
     * 「已完成，并隐藏该选项」→ 持久化隐藏主页快速绑定入口，仍可在设置页再次绑定；
     * 「忽略」→ 仅关闭提示，不做任何更改（不隐藏入口、不重开绑定页、不改设置）。
     * 复用 dialog_confirm.xml 与 skinObliqueDialog()，两套主题都换肤。
     */
    // ==================== 上次闪退提醒 ====================

    /** 启动后检测上次异常退出：有记录则弹提醒（摘要读取后即清除，避免每次启动重复弹）。 */
    private void checkLastCrashAndReport() {
        String last = CrashReporter.consumeLastCrash(this);
        if (last == null || last.trim().isEmpty()) return;
        main.postDelayed(() -> {
            if (!isFinishing()) showCrashReportDialog(last);
        }, 500);
    }

    /**
     * 闪退提醒弹窗：标题 / 小字 / 可能闪退原因（通俗说明 + 异常摘要）/ 三个按钮。
     * 「读取并分享日志」打开日志页并自动读取+分享；「查看日志」仅自动读取；
     * 「忽略」只关闭弹窗，不做任何其他更改。
     */
    private void showCrashReportDialog(String detail) {
        if (isFinishing()) return;
        final Dialog d = new Dialog(this, R.style.AppTheme_Dialog_MD3);
        View v = getLayoutInflater().inflate(R.layout.dialog_crash_report, null);
        d.setContentView(v);
        d.setCanceledOnTouchOutside(false);
        d.setCancelable(true);
        ((TextView) v.findViewById(R.id.dlg_crash_reason)).setText(crashReasonText(detail));
        v.findViewById(R.id.dlg_crash_share).setOnClickListener(x -> {
            d.dismiss();
            openLogs(true, true);
        });
        v.findViewById(R.id.dlg_crash_view).setOnClickListener(x -> {
            d.dismiss();
            openLogs(true, false);
        });
        v.findViewById(R.id.dlg_crash_ignore).setOnClickListener(x -> d.dismiss());
        skinObliqueDialog(v);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            float density = getResources().getDisplayMetrics().density;
            int maxWidth = (int) Math.min(
                    getResources().getDisplayMetrics().widthPixels * 0.92f,
                    420f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 打开日志页；readCrash=自动读取闪退日志，share=读取后自动分享。 */
    private void openLogs(boolean readCrash, boolean share) {
        Intent i = new Intent(this, LogsActivity.class);
        if (readCrash) i.putExtra(LogsActivity.EXTRA_AUTO_READ_CRASH, true);
        if (share) i.putExtra(LogsActivity.EXTRA_AUTO_SHARE, true);
        startActivity(i);
    }

    /** 把异常摘要映射成通俗的「可能闪退原因」；原文附在后面供开发者参考。 */
    private String crashReasonText(String detail) {
        StringBuilder sb = new StringBuilder();
        String d = detail == null ? "" : detail;
        String lower = d.toLowerCase(Locale.US);
        sb.append("根据上次退出的异常信息，可能原因如下：\n");
        if (lower.contains("outofmemory") || lower.contains("oom")) {
            sb.append("• 内存不足：背景图过大或同时打开过多应用，建议降低背景模糊强度或重启设备。\n");
        } else if (lower.contains("nullpointer")) {
            sb.append("• 空引用：某处数据尚未初始化就被访问，多发生在设备连接状态切换时。\n");
        } else if (lower.contains("resources$notfound") || lower.contains("resourcesnotfound")) {
            sb.append("• 资源缺失：系统主题或资源异常，建议重启应用或恢复默认主题。\n");
        } else if (lower.contains("securityexception") || lower.contains("permission")) {
            sb.append("• 权限不足：蓝牙/存储/通知权限被系统回收，请重新授予应用权限。\n");
        } else if (lower.contains("bluetooth") || lower.contains("gatt") || lower.contains("ble")) {
            sb.append("• 蓝牙连接异常：设备断开或信号不稳，建议靠近设备后重试。\n");
        } else if (lower.contains("webview") || lower.contains("account")) {
            sb.append("• 网页加载异常：账号页因网络或 Cookie 失效出错，可重试或重新登录。\n");
        } else {
            sb.append("• 未知异常：可能是系统资源紧张或兼容性问题，建议重启应用后重试。\n");
        }
        sb.append("• 其他：应用版本与系统/设备存在兼容性问题，请更新到最新版本。\n");
        if (d.trim().isEmpty()) {
            sb.append("\n").append(getString(R.string.crash_report_no_detail));
        } else {
            sb.append("\n异常摘要：\n").append(d);
        }
        return sb.toString();
    }

    // ==================== 快速绑定完成确认 ====================
    private void showBindDoneDialog() {
        if (isFinishing()) return;
        final Dialog d = new Dialog(this, R.style.AppTheme_Dialog_MD3);
        View v = getLayoutInflater().inflate(R.layout.dialog_confirm, null);
        d.setContentView(v);
        d.setCanceledOnTouchOutside(false);
        d.setCancelable(true);   // 返回键由 onBackPressed 统一关闭，避免窗口泄漏
        bindDoneDialog = d;
        d.setOnDismissListener(dlg -> {
            if (bindDoneDialog == d) bindDoneDialog = null;
        });
        ((TextView) v.findViewById(R.id.dlg_confirm_title))
                .setText(R.string.bind_done_title);
        TextView msg = v.findViewById(R.id.dlg_confirm_msg);
        msg.setText(R.string.bind_done_msg);
        msg.setTextSize(12);   // 标题下方小字
        Button yes = v.findViewById(R.id.dlg_confirm_ok);
        Button notYet = v.findViewById(R.id.dlg_confirm_cancel);
        yes.setText(R.string.bind_done_yes);
        notYet.setText(R.string.bind_done_not_yet);
        yes.setOnClickListener(x -> {
            prefs.setBindEntryHidden(true);
            View card = findViewById(R.id.bind_card);
            if (card != null) card.setVisibility(View.GONE);
            if (accountPage != null) accountPage.clearBindFlow();
            log(getString(R.string.bind_log_done_yes), true);
            d.dismiss();
            toast(getString(R.string.bind_entry_hidden_toast));
        });
        notYet.setOnClickListener(x -> {
            log(getString(R.string.bind_log_done_no), true);
            d.dismiss();
            // 点「我已完成」时网页已回到网站首页，这里重新进入绑定流程加载原绑定页继续
            openAccountBindPage(bindFlowUrl != null ? bindFlowUrl : AccountPage.DEVICES_URL,
                    bindFlowOneKey);
        });
        // 「忽略」：仅关闭提示，不隐藏入口、不重新打开绑定页、不改动任何设置
        Button ignore = v.findViewById(R.id.dlg_confirm_neutral);
        ignore.setVisibility(View.VISIBLE);
        ignore.setText(R.string.bind_done_ignore);
        ignore.setOnClickListener(x -> d.dismiss());
        skinObliqueDialog(v);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            float density = getResources().getDisplayMetrics().density;
            int maxWidth = (int) Math.min(
                    getResources().getDisplayMetrics().widthPixels * 0.92f,
                    400f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 设置页「快速绑定MingChengAPI账号」入口：与主页卡片一致，直接弹准备框开始读取。 */
    private void startBindFromSettings() {
        showBindReadyDialog();
    }

    /** 一键绑定三项（product / deviceId / serial）是否已读取完整；未齐时提示。 */
    private boolean bindOneKeyReady() {
        if (bindProduct != null && bindDeviceId != null && bindSerial != null) return true;
        toast(getString(R.string.bind_onekey_missing));
        return false;
    }

    /**
     * 拼接一键绑定链接：
     * https://api.b4qaq.cn/bind?deviceName=[product]&deviceId=[deviceId]&onlyId=[serial]
     * 三个值均做 URL 编码，来源于 GET_DEVICEINFO 的设备回复。
     */
    private String buildBindUrl() {
        return "https://api.b4qaq.cn/bind?deviceName=" + Uri.encode(bindProduct)
                + "&deviceId=" + Uri.encode(bindDeviceId)
                + "&onlyId=" + Uri.encode(bindSerial);
    }

    /** 一键绑定：在「账号」Tab 的常驻 WebView 中打开拼接好的 /bind 页面（无需 APIKEY）。 */
    private void openBindOneKey() {
        if (!bindOneKeyReady()) return;
        String url = buildBindUrl();
        log(getString(R.string.bind_log_onekey) + url, true);
        openAccountBindPage(url, true);
    }

    /** 结果弹窗：四项信息各占一行，点击整行复制；另有复制全部与关闭。 */
    private void showBindResultDialog() {
        // 双保险：即便被非 UI 线程直接调用，也切回主线程再创建 Dialog
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::showBindResultDialog);
            return;
        }
        if (isFinishing()) return;
        final Dialog d = new Dialog(this, R.style.AppTheme_Dialog_MD3);
        View v = getLayoutInflater().inflate(R.layout.dialog_bind_result, null);
        d.setContentView(v);
        d.setCanceledOnTouchOutside(true);

        final int[] rowIds = {R.id.bind_row_product, R.id.bind_row_device_id,
                R.id.bind_row_serial, R.id.bind_row_apikey};
        final int[] valueIds = {R.id.bind_value_product, R.id.bind_value_device_id,
                R.id.bind_value_serial, R.id.bind_value_apikey};
        final String[] labels = {getString(R.string.bind_label_product),
                getString(R.string.bind_label_device_id),
                getString(R.string.bind_label_serial),
                getString(R.string.bind_label_apikey)};
        final String[] values = {bindProduct, bindDeviceId, bindSerial, bindApiKey};

        // 信息来源：以下信息来源于 [当前桥接应用名]（应用包名）
        final TextView src = v.findViewById(R.id.bind_source_text);
        src.setText(bindSourceLabel());
        // 信息分类标题（仅作归类说明，不再是可选中的激活类型）
        final TextView g1 = v.findViewById(R.id.bind_group1_title);
        final TextView g2 = v.findViewById(R.id.bind_group2_title);
        g1.setText(R.string.bind_group1);
        g2.setText(R.string.bind_group2);

        for (int i = 0; i < rowIds.length; i++) {
            final String label = labels[i];
            final String value = values[i];
            TextView tv = v.findViewById(valueIds[i]);
            tv.setText(value == null ? getString(R.string.bind_not_found) : value);
            v.findViewById(rowIds[i]).setOnClickListener(x -> copyBindValue(label, value));
        }

        ((Button) v.findViewById(R.id.dlg_connect))
                .setOnClickListener(x -> copyBindAll(labels, values));
        ((Button) v.findViewById(R.id.dlg_cancel)).setOnClickListener(x -> d.dismiss());
        // 一键绑定：拼接 deviceName/deviceId/onlyId 后在「账号」Tab 打开 /bind 链接（无需 APIKEY）
        ((Button) v.findViewById(R.id.btn_bind_onekey)).setOnClickListener(x -> {
            d.dismiss();
            openBindOneKey();
        });
        // 读取完成后前往用户中心绑定：关闭结果弹窗，切到「账号」Tab 并显示信息浮窗
        ((Button) v.findViewById(R.id.btn_bind_goto)).setOnClickListener(x -> {
            d.dismiss();
            openBindWeb();
        });

        skinObliqueDialog(v);
        if (prefs != null && prefs.isObliqueStyle()) {
            int panel2 = getColor(R.color.oblique_panel2);
            int line = getColor(R.color.oblique_line);
            int ink = getColor(R.color.oblique_ink);
            for (int rowId : rowIds) {
                v.findViewById(rowId).setBackground(new SlantDrawable(panel2, line, dp(1)));
            }
            for (int valueId : valueIds) {
                ((TextView) v.findViewById(valueId)).setTextColor(ink);
            }
            src.setTextColor(accent());
            g1.setTextColor(accent());
            g2.setTextColor(accent());
        }
        d.show();
        log(getString(R.string.bind_log_dialog_shown), true);
        Window w = d.getWindow();
        if (w != null) {
            float density = getResources().getDisplayMetrics().density;
            int maxWidth = (int) Math.min(
                    getResources().getDisplayMetrics().widthPixels * 0.94f,
                    420f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 复制单项；未读取到时给出提示而不是复制占位文字。 */
    private void copyBindValue(String label, String value) {
        if (value == null || value.isEmpty()) {
            toast(getString(R.string.bind_copy_empty));
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("MingChengAPI", value));
        toast(getString(R.string.bind_copied, label));
    }

    /** 复制全部：按「标签: 值」逐行拼接，跳过未读取到的项。 */
    private void copyBindAll(String[] labels, String[] values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < labels.length; i++) {
            if (values[i] == null || values[i].isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(labels[i]).append(": ").append(values[i]);
        }
        if (sb.length() == 0) {
            toast(getString(R.string.bind_copy_empty));
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("MingChengAPI", sb.toString()));
        toast(getString(R.string.bind_copied_all));
    }

    private void log(String line) {
        log(line, false);
    }

    /**
     * @param mirrorToFullscreen 为 true 时，若全屏日志正处于打开状态，把这一行同步追加到
     *   全屏日志文本（用于开发者指令的发送记录与设备回复）；普通日志仍保持打开瞬间的快照，
     *   不会打断用户的长按选择 / 复制。
     */
    private void log(String line, boolean mirrorToFullscreen) {
        runOnUiThread(() -> {
            String entry = timeFmt.format(new Date()) + "  " + line;
            logBuffer.addLast(entry);
            while (logBuffer.size() > 400) logBuffer.removeFirst();
            StringBuilder sb = new StringBuilder();
            for (String l : logBuffer) sb.append(l).append('\n');
            final ScrollView sc = logScroll;
            if (logText != null) logText.setText(sb.toString());
            if (sc != null) sc.post(() -> sc.fullScroll(View.FOCUS_DOWN));
            if (mirrorToFullscreen && logFullscreen != null
                    && logFullscreen.getVisibility() == View.VISIBLE
                    && logFullscreenText != null) {
                logFullscreenText.append(entry + "\n");
                if (logFullscreenScroll != null) {
                    logFullscreenScroll.post(() -> logFullscreenScroll.fullScroll(View.FOCUS_DOWN));
                }
            }
        });
        // 持久化到「手环日志」文件（连接 / 会话 / 认证 / 桥接等全部事件统一入口）
        BandLogger.record(this, line);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void persistStats() {
        if (bridge == null) return;
        // 断开时把当前会话统计累计到历史
        prefs.addStats(bridge.getTotalRequests(), bridge.getOkRequests(), bridge.getFailedRequests());
    }

    @Override
    protected void onDestroy() {
        // 账号页 / 设备绑定页 WebView 常驻内嵌，只有 Activity 真正销毁时才释放
        if (accountPage != null) accountPage.destroy();
        if (bindWebPage != null) bindWebPage.destroy();
        // 先关闭弹出窗口，避免 Activity 销毁后残留窗口
        if (logSheet != null && logSheet.isShowing()) logSheet.dismiss();
        if (requestsSheet != null && requestsSheet.isShowing()) requestsSheet.dismiss();
        dismissBindProgress();
        if (bindDoneDialog != null && bindDoneDialog.isShowing()) bindDoneDialog.dismiss();
        // 多设备：所有活跃设备切为静默监听，后台继续处理请求
        DetachedListener dummy = new DetachedListener();
        if (ble != null) ble.setListener(dummy); // 扫描器
        boolean anyOnline = false;
        synchronized (sDevices) {
            for (DeviceEntry e : sDevices.values()) {
                if (e.session != null && e.session.isAuthed()) {
                    anyOnline = true;
                    e.session.setListener(dummy);
                    if (e.bridge != null) e.bridge.setListener(dummy);
                }
            }
        }
        if (anyOnline) {
            log("界面已退出，后台继续为 " + sDevices.size() + " 台设备处理快应用请求");
        } else {
            // 无活跃会话：完整清理（进程退出，不触发自动重连）
            synchronized (sDevices) {
                for (DeviceEntry e : sDevices.values()) {
                    if (e.bridge != null) e.bridge.shutdown();
                    if (e.session != null) e.session.disconnect();
                    if (e.ble != null) e.ble.close();
                }
                sDevices.clear();
            }
            sActiveMac = "";
            if (ble != null) { ble.close(); sBle = null; }
            sSession = null;
            sBridge = null;
            sConnectedMac = "";
            sConnectedName = "";
            sSessionStart = 0;
            cn.b4qaq.simplefetchdroid.service.KeepAliveService.stop(this);
        }
        super.onDestroy();
    }

    // ==================== 手动 MAC 连接 ====================

    /**
     * 首页长条扫描按钮下方小字「搜索不到设备？点击手动输入MAC蓝牙地址」的入口：
     * 弹出 MAC 录入弹窗（复用 dlg_* 布局与 skinObliqueDialog 换肤），校验通过后直连。
     */
    private void showManualMacDialog() {
        Dialog d = new Dialog(this, R.style.AppTheme_Dialog_MD3);
        View v = getLayoutInflater().inflate(R.layout.dialog_manual_mac, null);
        d.setContentView(v);
        d.setCanceledOnTouchOutside(true);

        EditText input = v.findViewById(R.id.dlg_input);
        Button cancel = v.findViewById(R.id.dlg_cancel);
        Button connect = v.findViewById(R.id.dlg_connect);
        input.requestFocus();
        cancel.setOnClickListener(x -> d.dismiss());
        connect.setOnClickListener(x -> {
            String mac = input.getText().toString().trim();
            if (!mac.matches("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")) {
                input.setError(getString(R.string.manual_mac_invalid));
                return;
            }
            d.dismiss();
            connectByMac(mac);
        });

        skinObliqueDialog(v);
        d.show();

        Window w = d.getWindow();
        if (w != null) {
            // 打开即弹出软键盘，省去再点一次输入框
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            float density = getResources().getDisplayMetrics().density;
            int maxWidth = (int) Math.min(
                    getResources().getDisplayMetrics().widthPixels * 0.92f,
                    400f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 手动输入 MAC 连接：校验格式后走现有 getRemoteDevice → promptAuthKey（GATT 直连，无需系统已配对）。 */
    private void connectByMac(String rawMac) {
        if (!ble.isReady()) {
            toast("蓝牙未开启");
            return;
        }
        String mac = rawMac == null ? "" : rawMac.trim();
        if (!mac.matches("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")) {
            toast("MAC 格式不正确，应为 AA:BB:CC:DD:EE:FF");
            return;
        }
        BluetoothDevice dev = ble.getRemoteDevice(mac);
        if (dev == null) {
            toast("无法获取设备: " + mac);
            return;
        }
        promptAuthKey(dev, mac);
    }

    // ==================== 图2 扫描附近设备 ====================

    /**
     * 面板「扫描并添加」：底层始终扫描全部 BLE 设备，UI 层按右上角开关过滤——
     * 关闭（默认）只显示名称含 Xiaomi / REDMI 的设备，开启则显示所有设备；12 秒自动停止。
     */
    private void startPanelScan() {
        if (!hasPermissions()) {
            requestPermissions();
            return;
        }
        if (!ble.isReady()) {
            toast("蓝牙未开启");
            return;
        }
        scanRows.clear();
        foundDevices.clear();
        if (panelNearbyList != null) panelNearbyList.removeAllViews();
        // 先放一条占位，扫描到设备后逐条追加
        addEmptyRow(panelNearbyList, getString(scanAllDevices
                ? R.string.panel_nearby_empty : R.string.panel_nearby_filtered));
        log(scanAllDevices ? "开始扫描附近设备（任意 BLE 设备）…"
                : "开始扫描附近设备（仅显示 Xiaomi / REDMI）…");
        ble.startScanAll();
        // 12 秒后自动停止，避免后台持续扫描耗电；重新扫描 / 切换开关时先移除旧任务
        if (scanStopTask != null) main.removeCallbacks(scanStopTask);
        scanStopTask = () -> {
            if (ble.isScanning()) {
                ble.stopScan();
                log("扫描结束（自动停止，可再次点击扫描）");
                // 若仍无任何设备，给出提示（过滤模式下提示可开启「扫描全部设备」）
                if (panelNearbyList != null && panelNearbyList.getChildCount() <= 1) {
                    panelNearbyList.removeAllViews();
                    addEmptyRow(panelNearbyList, scanAllDevices
                            ? "未扫描到附近设备 —— 请确保手表处于可被发现状态"
                            : getString(R.string.panel_nearby_filtered_empty));
                }
            }
        };
        main.postDelayed(scanStopTask, 12000);
    }
}

package cn.b4qaq.simplefetchdroid.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.eclipse.EternalClient;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.sf.HttpAgent;
import cn.b4qaq.simplefetchdroid.store.Prefs;
import cn.b4qaq.simplefetchdroid.theme.ThemeManager;

/**
 * Eternal 天气同步器页：手机直连手表上的 Eternal 快应用（moe.mcns.Eternal），
 * 通过 interconnect 协议读写天气数据、城市、设置与背景图。
 * 与 Eclipse 同步器共用原生移植架构（按 MAC 的客户端实例 + 桥接连接 + 缓存持久化）。
 */
public class EternalSyncActivity extends BaseActivity {

    private static final long TIMEOUT_NORMAL = 15000;
    private static final long TIMEOUT_HEAVY = 25000;
    /** 单个分片传输超时：超过 10 秒无回执即判超时。 */
    private static final long UPLOAD_CHUNK_TIMEOUT = 10000;
    /** 插件服务端 API 基址（与插件 state.rs 的 API_BASE_URL 一致）。 */
    private static final String API_BASE = "https://api.b4qaq.cn";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private Prefs prefs;

    private TextView stateCard, overviewView, bgView;
    private TextView syncCityPick, syncDaysPick;
    private android.widget.Switch rememberSyncSwitch, autoSyncAppOpenSwitch;
    private LinearLayout citiesBox;
    private FlowLayout bgActions;
    private Button connectBtn;
    /** 顶部任务状态条：代替系统 Toast，常驻显示当前任务/进度/结果。 */
    private TextView taskBanner;

    /** 「同步天气」选项框中勾选的城市索引。 */
    private final java.util.Set<Integer> selectedSyncCities = new java.util.LinkedHashSet<>();
    /** 同步前设置的天数（默认 7 天）。 */
    private int syncDays = 7;
    /** 背景图文件名 → 中文天气名称（来自官方文档「背景图映射」）。 */
    private static final java.util.Map<String, String> BG_WEATHER_NAMES = buildBgWeatherNames();

    private static java.util.Map<String, String> buildBgWeatherNames() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        m.put("sunny", "晴");
        m.put("cloudy", "多云");
        m.put("overcast", "阴");
        m.put("sunny-n", "晴（夜间）");
        m.put("cloudy-n", "多云（夜间）");
        m.put("rain-m", "阵雨");
        m.put("storm", "雷阵雨");
        m.put("ice", "雷阵雨伴有冰雹");
        m.put("rain-l", "小雨");
        m.put("rain-h", "大雨");
        m.put("snow-l", "小雪");
        m.put("snow-m", "中雪");
        m.put("snow-h", "大雪");
        m.put("rain-snow", "雨夹雪");
        m.put("haze-l", "薄雾");
        m.put("haze", "霾");
        m.put("sand", "扬沙");
        m.put("dust", "浮尘");
        return java.util.Collections.unmodifiableMap(m);
    }
    /** 背景上传进度弹窗。 */
    private AlertDialog bgProgressDialog;
    private android.widget.ProgressBar bgProgressBar;
    private TextView bgProgressPct, bgProgressBlocks;
    /** 进度弹窗失败态控件。 */
    private TextView bgProgressError, bgProgressTarget;
    private Button bgProgressRetry, bgProgressRemember, bgProgressClose, bgProgressCancel;
    /** 用户主动取消当前批次传输（不记为失败任务）。 */
    private volatile boolean uploadCancelled = false;
    /** 当前上传任务上下文（供失败重试 / 记住任务 / 断点续传使用）。 */
    private String uploadPath = "", uploadName = "";
    private int uploadNextBlock = 0, uploadTotalBlocks = 0, uploadNameIdx = 0;
    /** 当前任务的完整队列（含全部目标背景名），失败时整体记住，续传时整体恢复。 */
    private java.util.List<String> uploadNames = new ArrayList<>();
    /** 选图后的处理决策：本批目标背景名列表（单张=1项，批量=勾选项）。null 表示普通单张。 */
    private java.util.List<String> pendingUploadNames = null;
    /** 选图落盘的持久目录。 */
    private static final String BG_DIR = "bg_import";

    /** 当前选中的目标设备 MAC（点击状态卡片切换）。 */
    private String selectedMac = "";
    private final List<String> targetMacs = new ArrayList<>();
    private final List<String> targetLabels = new ArrayList<>();

    private EternalClient client;

    // 各区块缓存
    private JSONArray citiesData;
    private String ovApiKey, ovDeviceInfo, ovSettings;

    /** 概览区块是否展开（默认收起）。 */
    private boolean overviewExpanded = false;
    /** 本次由用户主动点「连接」触发：就绪后强制重新拉数据。 */
    private boolean forceRefreshOnReady = false;

    /** 当前 APIKey（从手表 GET_APIKEY 读取，用于服务器 API 请求）。 */
    private String apiKey = "";

    /** 设备概览 GET_DEVICEINFO 返回的 product 名，用于自动选择裁剪预设。 */
    private String deviceProduct = "";

    /** 文件选择（背景图上传）。 */
    private static final int REQ_PICK_BG = 4501;
    private int pendingBgIndex = -1;
    private String pendingBgName = "";

    // ==================== 通用工具 ====================

    private int dialogTheme() {
        return prefs.isObliqueStyle()
                ? R.style.AppTheme_Dialog_SFD_Alert : R.style.AppTheme_Dialog_MD3_Alert;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 顶部任务条提示（替代系统 Toast）：显示文本，durMs 后自动收起；durMs<=0 常驻。 */
    private void postTask(String text, long durMs) {
        main.post(() -> {
            if (taskBanner == null) taskBanner = findViewById(R.id.eternal_task_banner);
            if (taskBanner == null || isFinishing() || isDestroyed()) return;
            taskBanner.setText(text);
            taskBanner.setVisibility(View.VISIBLE);
            taskBanner.removeCallbacks(taskHide);
            if (durMs > 0) taskBanner.postDelayed(taskHide, durMs);
        });
    }

    /** 短暂任务提示（3 秒后收起）。 */
    private void toast(String text) {
        postTask(text, 3000);
    }

    /** 进行中任务提示（常驻，直到被下一条覆盖或显式收起）。 */
    private void taskOngoing(String text) {
        postTask(text, 0);
    }

    /** 收起顶部任务条。 */
    private void hideTask() {
        main.post(() -> {
            if (taskBanner != null) {
                taskBanner.removeCallbacks(taskHide);
                taskBanner.setVisibility(View.GONE);
            }
        });
    }

    private final Runnable taskHide = () -> {
        if (taskBanner != null) taskBanner.setVisibility(View.GONE);
    };

    @Override
    public void onBackPressed() {
        if (isCitySearchShown()) {
            hideCitySearchScreen();
            return;
        }
        if (isFullscreenShown()) {
            hideFullscreen();
            return;
        }
        super.onBackPressed();
    }

    // ==================== 全屏查看层 ====================

    private void showFullscreen(String title, String content) {
        ((TextView) findViewById(R.id.eternal_fs_title)).setText(title);
        LinearLayout body = findViewById(R.id.eternal_fs_body);
        body.removeAllViews();
        TextView t = new TextView(this);
        t.setText(content);
        t.setTextSize(13);
        t.setLineSpacing(dp(2), 1f);
        t.setTextColor(getColor(R.color.md_on_surface));
        t.setTextIsSelectable(true);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        body.addView(t);
        findViewById(R.id.eternal_fullscreen).setVisibility(View.VISIBLE);
    }

    private void hideFullscreen() {
        findViewById(R.id.eternal_fullscreen).setVisibility(View.GONE);
    }

    private boolean isFullscreenShown() {
        return findViewById(R.id.eternal_fullscreen).getVisibility() == View.VISIBLE;
    }

    // ==================== 添加城市全屏搜索页 ====================

    private boolean isCitySearchShown() {
        return findViewById(R.id.eternal_city_search_screen).getVisibility() == View.VISIBLE;
    }

    private void showCitySearchScreen() {
        if (!ensureReady()) return;
        findViewById(R.id.eternal_city_search_screen).setVisibility(View.VISIBLE);
        LinearLayout results = findViewById(R.id.eternal_city_search_results);
        results.removeAllViews();
        results.addView(hintRow(getString(R.string.eternal_city_hint)));
        android.widget.EditText input = findViewById(R.id.eternal_city_search_input);
        input.requestFocus();
    }

    private void hideCitySearchScreen() {
        findViewById(R.id.eternal_city_search_screen).setVisibility(View.GONE);
        hideKeyboard();
    }

    private void hideKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                android.view.View v = getCurrentFocus();
                if (v != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    /** 从全屏搜索框取关键词发起搜索，结果显示在搜索页下方列表。 */
    private void doCitySearch() {
        String kw = ((android.widget.EditText) findViewById(R.id.eternal_city_search_input))
                .getText().toString().trim();
        hideKeyboard();
        if (kw.isEmpty()) {
            toast(getString(R.string.eternal_city_hint));
            return;
        }
        searchCity(kw);
    }

    // ==================== 生命周期 ====================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_eternal_sync);
        prefs = new Prefs(this);

        stateCard = findViewById(R.id.eternal_state);
        overviewView = findViewById(R.id.eternal_overview);
        citiesBox = findViewById(R.id.eternal_cities);
        syncCityPick = findViewById(R.id.eternal_sync_city_pick);
        syncDaysPick = findViewById(R.id.eternal_sync_days_pick);
        bgView = findViewById(R.id.eternal_bg);
        bgActions = findViewById(R.id.eternal_bg_actions);
        connectBtn = findViewById(R.id.btn_eternal_connect);

        findViewById(R.id.eternal_back).setOnClickListener(v -> finish());
        stateCard.setOnClickListener(v -> showTargetDeviceDialog());
        connectBtn.setOnClickListener(v -> onConnectClicked());
        findViewById(R.id.btn_eternal_overview).setOnClickListener(v -> refreshOverview());
        findViewById(R.id.eternal_overview_header).setOnClickListener(v -> toggleOverview());
        findViewById(R.id.btn_eternal_city).setOnClickListener(v -> refreshCities());
        findViewById(R.id.btn_eternal_city_add).setOnClickListener(v -> showCitySearchScreen());
        syncCityPick.setOnClickListener(v -> showSyncCityPicker());
        syncDaysPick.setOnClickListener(v -> showSyncDaysPicker());
        rememberSyncSwitch = findViewById(R.id.eternal_remember_sync_switch);
        autoSyncAppOpenSwitch = findViewById(R.id.eternal_auto_sync_app_open_switch);
        rememberSyncSwitch.setChecked(prefs.isEternalRememberSync());
        autoSyncAppOpenSwitch.setChecked(prefs.isEternalAutoSyncOnAppOpen());
        rememberSyncSwitch.setOnCheckedChangeListener((v, on) -> {
            prefs.setEternalRememberSync(on);
            if (!on) {
                // 关闭「记住设置」时，自动同步也失去依据，一并关闭
                if (autoSyncAppOpenSwitch.isChecked()) autoSyncAppOpenSwitch.setChecked(false);
            }
        });
        autoSyncAppOpenSwitch.setOnCheckedChangeListener((v, on) -> {
            prefs.setEternalAutoSyncOnAppOpen(on);
            if (on) {
                // 开启自动同步时，联动开启「记住上一次同步设置」
                if (!rememberSyncSwitch.isChecked()) rememberSyncSwitch.setChecked(true);
            }
        });
        restoreLastSyncSettings();
        findViewById(R.id.btn_eternal_sync_start).setOnClickListener(v -> onStartSyncClicked());
        findViewById(R.id.btn_eternal_bg).setOnClickListener(v -> refreshBgInfo());
        findViewById(R.id.btn_eternal_bg_batch).setOnClickListener(v -> showBatchMenu());
        findViewById(R.id.btn_eternal_bg_resume).setOnClickListener(v -> resumeFailedTask());
        findViewById(R.id.eternal_fs_back).setOnClickListener(v -> hideFullscreen());
        // 全屏搜索页
        findViewById(R.id.eternal_city_search_back).setOnClickListener(v -> hideCitySearchScreen());
        findViewById(R.id.eternal_city_search_go).setOnClickListener(v -> doCitySearch());
        ((android.widget.EditText) findViewById(R.id.eternal_city_search_input))
                .setOnEditorActionListener((tv, actionId, event) -> {
                    if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                        doCitySearch();
                        return true;
                    }
                    return false;
                });
        applyOverviewVisibility(false);

        applySkin();
        refreshConnection();
        renderFromCache();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySkin();
        refreshConnection();
        rebindListener();
        refreshResumeButton();
    }

    @Override
    protected void onDestroy() {
        if (client != null) client.setStateListener(null);
        pool.shutdownNow();
        super.onDestroy();
    }

    // ==================== 换肤（倾斜几何 UI） ====================

    private void applySkin() {
        applyOverviewVisibility(overviewExpanded);
        if (!prefs.isObliqueStyle()) return;
        try {
            final int ink = getColor(R.color.oblique_ink);
            final int dim = getColor(R.color.oblique_dim);
            final int line = getColor(R.color.oblique_line);
            final int panel = getColor(R.color.oblique_panel_frost);
            final int panel2 = getColor(R.color.oblique_panel2_frost);
            final int accent = 0xFF3D7DFE; // 固定蓝，不随主题色变化
            final int onAccent = getColor(R.color.oblique_on_accent);

            View root = findViewById(R.id.eternal_root);
            boolean customBg = ThemeManager.MODE_CUSTOM.equals(prefs.getThemeMode());
            if (customBg) ThemeManager.applyBackground(this, root);
            else root.setBackground(ThemeManager.createObliqueBackdrop(this));
            skinOblique(root, ink, dim, line, panel, panel2, accent, onAccent);
        } catch (Throwable ignored) {
        }
    }

    private void skinOblique(View v, int ink, int dim, int line,
                             int panel, int panel2, int accent, int onAccent) {
        if (v == null) return;
        if (v instanceof ViewGroup) {
            if ("card".equals(v.getTag())) {
                v.setBackground(new CutCornerDrawable(panel, line, dp(1), dp(16)));
            }
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                skinOblique(g.getChildAt(i), ink, dim, line, panel, panel2, accent, onAccent);
            }
        }
        if (v.getId() == R.id.eternal_state) {
            v.setBackground(new SlantDrawable(panel2, line, dp(1)));
        } else if (v instanceof android.widget.Switch) {
            // Switch 是 Button 子类，必须先于 Button 分支处理，否则会被错当按钮换肤
            android.widget.Switch sw = (android.widget.Switch) v;
            android.content.res.ColorStateList onOff = new android.content.res.ColorStateList(
                    new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                    new int[]{accent, line});
            sw.setThumbTintList(onOff);
            sw.setTrackTintList(onOff);
        } else if (v instanceof Button) {
            Button b = (Button) v;
            boolean primary = b.getId() == R.id.btn_eternal_connect
                    || b.getId() == R.id.btn_eternal_sync_start
                    || b.getId() == R.id.btn_eternal_bg_resume;
            b.setBackground(new SlantDrawable(primary ? accent : panel2,
                    primary ? 0 : line, primary ? 0 : dp(1)));
            b.setTextColor(primary ? onAccent : ink);
            b.setAllCaps(false);
            b.setMinHeight(0);
            b.setPadding(dp(16), b.getPaddingTop(), dp(16), b.getPaddingBottom());
        } else if (v instanceof TextView) {
            TextView t = (TextView) v;
            int c = t.getCurrentTextColor();
            if (c == 0xFF1A1B1E || c == 0xFFF5F5F8) t.setTextColor(ink);
            else if (c == 0xFF5B5E66 || c == 0xFF8E8EA6) t.setTextColor(dim);
        }
    }

    private void toggleOverview() {
        applyOverviewVisibility(!overviewExpanded);
    }

    private void applyOverviewVisibility(boolean expanded) {
        overviewExpanded = expanded;
        overviewView.setVisibility(expanded ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.eternal_overview_arrow))
                .setText(expanded ? "▾" : "▸");
    }

    // ==================== 设备选择与连接 ====================

    private void refreshTargets() {
        List<MainActivity.DeviceEntry> entries = MainActivity.getConnectedEntries();
        targetMacs.clear();
        targetLabels.clear();
        for (MainActivity.DeviceEntry e : entries) {
            targetMacs.add(e.mac);
            targetLabels.add(e.name == null || e.name.isEmpty() ? e.mac : e.name);
        }
        if (!targetMacs.contains(selectedMac)) {
            selectedMac = targetMacs.isEmpty() ? "" : targetMacs.get(0);
        }
    }

    private String selectedName() {
        int idx = targetMacs.indexOf(selectedMac);
        return idx >= 0 && idx < targetLabels.size() ? targetLabels.get(idx) : "";
    }

    private void refreshConnection() {
        refreshTargets();
        DeviceSession s = selectedMac.isEmpty() ? null : MainActivity.getStaticSessionFor(selectedMac);
        if (s == null) {
            selectedMac = "";
            stateCard.setText("⚠ " + getString(R.string.install_not_connected)
                    + "\n" + getString(R.string.eternal_target_prompt));
            stateCard.setTextColor(0xFFC62828);
        } else if (!s.isAuthed()) {
            stateCard.setText("⚠ " + getString(R.string.install_not_authed)
                    + "\n" + getString(R.string.eternal_target_prompt));
            stateCard.setTextColor(0xFFC62828);
        } else {
            stateCard.setText("✓ " + selectedName() + " · " + getString(R.string.install_authed)
                    + "\n" + getString(R.string.eternal_target_prompt));
            stateCard.setTextColor(0xFF2E7D32);
        }
        rebindListener();
    }

    /** 点击状态卡片：弹出在线设备列表切换目标。 */
    private void showTargetDeviceDialog() {
        refreshTargets();
        if (targetMacs.isEmpty()) {
            toast(getString(R.string.install_not_connected));
            return;
        }
        String[] items = new String[targetLabels.size()];
        for (int i = 0; i < targetLabels.size(); i++) {
            items[i] = targetLabels.get(i) + (targetMacs.get(i).equals(selectedMac)
                    ? "  [" + getString(R.string.switch_device_current_mark) + "]" : "");
        }
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eternal_target_dialog)
                .setSingleChoiceItems(items, Math.max(0, targetMacs.indexOf(selectedMac)),
                        (dialog, which) -> {
                            selectedMac = targetMacs.get(which);
                            if (client != null) {
                                client.setStateListener(null);
                                client.shutdown();
                            }
                            client = null;
                            clearSections();
                            refreshConnection();
                            toast(getString(R.string.install_target_changed, targetLabels.get(which)));
                            dialog.dismiss();
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void onConnectClicked() {
        refreshConnection();
        DeviceSession s = selectedMac.isEmpty() ? null : MainActivity.getStaticSessionFor(selectedMac);
        if (s == null || !s.isAuthed()) {
            toast(getString(R.string.install_not_connected));
            return;
        }
        if (client == null) client = EternalClient.forDevice(selectedMac);
        rebindListener();
        forceRefreshOnReady = true;
        stateCard.setText("… " + getString(R.string.eternal_state_connecting));
        stateCard.setTextColor(0xFFE6A700);
        client.connect();
    }

    private void rebindListener() {
        if (selectedMac.isEmpty()) return;
        EternalClient c = EternalClient.forDevice(selectedMac);
        if (c == null) return;
        client = c;
        c.setStateListener(state -> main.post(() -> onClientStateChanged(state)));
        // 关键修复：监听器注册不会回放「当前状态」。若 client 已 READY（页面重建/切设备后实例复用），
        // 或桥接已 CONNECTED 但本层未补齐，则不会收到 READY 回调 → 卡片/按钮停留在「连接天气同步器」，
        // 尽管城市/背景/概览都能正常读出。这里主动补齐并按真实状态刷新一次 UI。
        c.ensureReadyFromBridge();
        syncClientStateUi();
    }

    /** 依据 client 的真实状态同步连接卡片与按钮（不弹 toast）。IDLE 时保留设备认证文案。 */
    private void syncClientStateUi() {
        main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            EternalClient c = client;
            if (c == null) {
                connectBtn.setText(R.string.eternal_connect);
                return;
            }
            int st = c.getState();
            if (st == EternalClient.STATE_READY) {
                stateCard.setText("✓ " + getString(R.string.eternal_state_ready));
                stateCard.setTextColor(0xFF2E7D32);
                connectBtn.setText(R.string.eternal_reconnect);
            } else if (st == EternalClient.STATE_CONNECTING) {
                stateCard.setText("… " + getString(R.string.eternal_state_connecting));
                stateCard.setTextColor(0xFFE6A700);
            } else {
                connectBtn.setText(R.string.eternal_connect);
            }
        });
    }

    private void onClientStateChanged(int state) {
        if (isFinishing() || isDestroyed()) return;
        if (state == EternalClient.STATE_READY) {
            stateCard.setText("✓ " + getString(R.string.eternal_state_ready));
            stateCard.setTextColor(0xFF2E7D32);
            connectBtn.setText(R.string.eternal_reconnect);
            toast(getString(R.string.eternal_ready_toast));
            if (forceRefreshOnReady) {
                forceRefreshOnReady = false;
                refreshAll();
            } else if (client.hasCache()) {
                renderFromCache();
            } else {
                refreshAll();
            }
        } else if (state == EternalClient.STATE_CONNECTING) {
            stateCard.setText("… " + getString(R.string.eternal_state_connecting));
            stateCard.setTextColor(0xFFE6A700);
        } else {
            stateCard.setText("✗ " + getString(R.string.eternal_state_idle));
            stateCard.setTextColor(0xFFC62828);
            connectBtn.setText(R.string.eternal_connect);
        }
    }

    /** 从 client 持久缓存渲染各区块（页面重建/重进时使用，不发请求）。 */
    private void renderFromCache() {
        if (client == null) return;
        String ov = client.getCacheOverview();
        if (ov != null) overviewView.setText(ov);
        JSONArray cs = client.getCacheCities();
        if (cs != null) {
            // 关键：缓存恢复必须同步赋值 citiesData，否则「选择要同步的城市」会因
            // citiesData 为 null 而误报「请先连接天气同步器」（实际 client 已就绪）。
            citiesData = cs;
            renderCities(cs);
        }
        JSONObject bg = client.getCacheBgInfo();
        if (bg != null) renderBgInfo(bg);
    }

    private void clearSections() {
        citiesBox.removeAllViews();
        bgActions.removeAllViews();
        overviewView.setText(R.string.eternal_empty);
        bgView.setText(R.string.eternal_empty);
        citiesData = null;
        selectedSyncCities.clear();
        updateSyncCityPick();
        ovApiKey = ovDeviceInfo = ovSettings = null;
        apiKey = "";
    }

    private void refreshAll() {
        refreshOverview();
        refreshCities();
        refreshBgInfo();
    }

    private boolean ensureReady() {
        // client 为空时先从已选设备取实例（页面重建后可能尚未 rebind）
        if (client == null && !selectedMac.isEmpty()) rebindListener();
        // 设备 SF 桥接已连接但本层 client 仍是 IDLE/CONNECTING 时，尝试补齐就绪
        // （页面重建/切设备后新建实例、或用户未点连接按钮导致的「已连接却提示未连接」）
        if (client != null && client.getState() != EternalClient.STATE_READY) {
            client.ensureReadyFromBridge();
        }
        if (client == null || client.getState() != EternalClient.STATE_READY) {
            toast(getString(R.string.eternal_not_ready));
            return false;
        }
        return true;
    }

    // ==================== 概览 ====================

    private void refreshOverview() {
        if (!ensureReady()) return;
        ovApiKey = ovDeviceInfo = ovSettings = null;
        overviewView.setText(R.string.eternal_loading);
        client.getApiKey(TIMEOUT_NORMAL, (ok, st, d) -> {
            apiKey = ok ? asString(d) : "";
            ovApiKey = ok ? maskKey(apiKey) : "✗ " + st;
            rebuildOverview();
        });
        client.getDeviceInfo(TIMEOUT_NORMAL, (ok, st, d) -> {
            ovDeviceInfo = ok ? dumpJson(d) : "✗ " + st;
            if (ok) deviceProduct = findProduct(d);
            rebuildOverview();
        });
        client.getSettings(TIMEOUT_NORMAL, (ok, st, d) -> {
            ovSettings = ok ? dumpJson(d) : "✗ " + st;
            rebuildOverview();
        });
    }

    private void rebuildOverview() {
        if (isFinishing() || isDestroyed()) return;
        StringBuilder sb = new StringBuilder();
        sb.append("APIKEY: ").append(ovApiKey == null ? "…" : ovApiKey).append('\n');
        sb.append("设备信息: ").append(ovDeviceInfo == null ? "…" : ovDeviceInfo).append('\n');
        sb.append("设置: ").append(ovSettings == null ? "…" : ovSettings);
        overviewView.setText(sb.toString());
        client.putCacheOverview(sb.toString());
    }

    // ==================== 城市管理 ====================

    private void refreshCities() {
        if (!ensureReady()) return;
        taskOngoing(getString(R.string.eternal_loading));
        client.getCityList(TIMEOUT_HEAVY, (ok, st, d) -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok || !(d instanceof JSONArray)) {
                toast(getString(R.string.eternal_req_fail, st));
                return;
            }
            hideTask();
            citiesData = (JSONArray) d;
            client.putCacheCities(citiesData);
            renderCities(citiesData);
        });
    }

    private void renderCities(JSONArray arr) {
        citiesBox.removeAllViews();
        if (arr == null || arr.length() == 0) {
            citiesBox.addView(hintRow(getString(R.string.eternal_empty)));
            selectedSyncCities.clear();
            updateSyncCityPick();
            return;
        }
        // 默认选择城市管理最上方城市（索引 0）
        if (selectedSyncCities.isEmpty()) selectedSyncCities.add(0);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject c = arr.optJSONObject(i);
            if (c == null) continue;
            final int idx = i;
            String name = c.optString("name", "?");
            String adm = c.optString("adm1", "");
            String adm2 = c.optString("adm2", "");
            String loc = (adm + " " + adm2).trim();
            TextView row = new TextView(this);
            row.setText((idx + 1) + ". " + name + (loc.isEmpty() ? "" : "  (" + loc + ")"));
            row.setTextSize(14);
            row.setTextColor(getColor(R.color.md_on_surface));
            row.setPadding(dp(12), dp(12), dp(12), dp(12));
            row.setBackgroundResource(R.drawable.md3_field);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            row.setLayoutParams(lp);
            row.setOnClickListener(v -> showCityActions(idx, name));
            citiesBox.addView(row);
        }
        updateSyncCityPick();
    }

    private View hintRow(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(getColor(R.color.md_on_surface_variant));
        t.setPadding(dp(12), dp(10), dp(12), dp(10));
        return t;
    }

    /** 城市操作菜单：查看天气 / 查看预警 / 同步天气 / 上移 / 下移 / 删除。 */
    private void showCityActions(final int idx, String name) {
        String[] items = {
                getString(R.string.eternal_view_weather),
                getString(R.string.eternal_view_warn),
                getString(R.string.eternal_sync_weather),
                getString(R.string.eternal_city_move_up),
                getString(R.string.eternal_city_move_down),
                getString(R.string.eternal_city_delete)
        };
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(name)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: viewWeatherData(idx, name); break;
                        case 1: viewWarnData(idx, name); break;
                        case 2: showSyncDaysDialog(idx, name); break;
                        case 3: orderCity(idx, -1); break;
                        case 4: orderCity(idx, 1); break;
                        case 5: confirmDeleteCity(idx, name); break;
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private JSONObject cityIndexData(int idx) {
        JSONObject d = new JSONObject();
        try {
            d.put("cityindex", idx);
        } catch (Exception ignored) {
        }
        return d;
    }

    private void viewWeatherData(int idx, String name) {
        if (!ensureReady()) return;
        client.getWeatherData(cityIndexData(idx), TIMEOUT_HEAVY, (ok, st, d) -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok) {
                toast(getString(R.string.eternal_req_fail, st));
                return;
            }
            showFullscreen(getString(R.string.eternal_weather_detail) + " · " + name, pretty(d));
        });
    }

    private void viewWarnData(int idx, String name) {
        if (!ensureReady()) return;
        client.getWarnData(cityIndexData(idx), TIMEOUT_HEAVY, (ok, st, d) -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok) {
                toast(getString(R.string.eternal_req_fail, st));
                return;
            }
            showFullscreen(getString(R.string.eternal_warn_detail) + " · " + name, pretty(d));
        });
    }

    private void confirmDeleteCity(int idx, String name) {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(getString(R.string.eternal_city_delete))
                .setMessage(name)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    if (!ensureReady()) return;
                    client.delCity(cityIndexData(idx), TIMEOUT_NORMAL, (ok, st, data) -> {
                        if (!ok) toast(getString(R.string.eternal_req_fail, st));
                        else {
                            toast(getString(R.string.eternal_city_deleted));
                            refreshCities();
                        }
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void orderCity(int idx, int offset) {
        if (!ensureReady()) return;
        JSONObject d = new JSONObject();
        try {
            d.put("cityindex", idx);
            d.put("offset", offset);
        } catch (Exception ignored) {
        }
        client.orderCity(d, TIMEOUT_NORMAL, (ok, st, data) -> {
            if (!ok) toast(getString(R.string.eternal_req_fail, st));
            else {
                toast(getString(R.string.eternal_city_reordered));
                refreshCities();
            }
        });
    }

    /** 服务器搜索城市（关键词来自全屏搜索页输入框）。 */
    private void searchCity(String keyword) {
        final String key = apiKey;
        if (key == null || key.isEmpty()) {
            toast(getString(R.string.eternal_not_ready));
            refreshOverview();
            return;
        }
        taskOngoing(getString(R.string.eternal_loading));
        pool.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("Key", key);
                body.put("location", keyword);
                body.put("range", "");
                body.put("number", 10);
                Map<String, String> headers = new HashMap<>();
                headers.put("Content-Type", "application/json; charset=utf-8");
                HttpAgent.Response resp = HttpAgent.execute("POST",
                        API_BASE + "/api/v2/weather/getCity/Eternal", headers,
                        body.toString().getBytes(StandardCharsets.UTF_8), 15000);
                String txt = new String(resp.body, StandardCharsets.UTF_8);
                JSONObject json = new JSONObject(txt);
                Object resObj = json.opt("result");
                JSONArray arr = resObj instanceof JSONArray ? (JSONArray) resObj
                        : (resObj instanceof JSONObject ? ((JSONObject) resObj).optJSONArray("results") : null);
                if (arr == null) arr = json.optJSONArray("data");
                final List<JSONObject> cities = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject c = arr.optJSONObject(i);
                        if (c != null) cities.add(c);
                    }
                }
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    renderCitySearchResults(cities);
                });
            } catch (Exception e) {
                main.post(() -> toast(getString(R.string.eternal_req_fail, String.valueOf(e.getMessage()))));
            }
        });
    }

    /** 把搜索结果渲染为全屏搜索页下方的竖向列表，点击某项即添加城市。 */
    private void renderCitySearchResults(final List<JSONObject> cities) {
        LinearLayout results = findViewById(R.id.eternal_city_search_results);
        if (results == null) return;
        results.removeAllViews();
        if (cities.isEmpty()) {
            results.addView(hintRow(getString(R.string.eternal_search_empty)));
            return;
        }
        results.addView(hintRow(getString(R.string.eternal_search_result_count, cities.size())));
        for (JSONObject c : cities) {
            final JSONObject city = c;
            String name = c.optString("name", "?");
            String loc = (c.optString("adm1", "") + " " + c.optString("adm2", "")).trim();
            TextView row = new TextView(this);
            row.setText(name + (loc.isEmpty() ? "" : "  (" + loc + ")"));
            row.setTextSize(14);
            row.setTextColor(getColor(R.color.md_on_surface));
            row.setPadding(dp(12), dp(12), dp(12), dp(12));
            row.setBackgroundResource(R.drawable.md3_field);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            row.setLayoutParams(lp);
            row.setOnClickListener(v -> addCity(city));
            results.addView(row);
        }
    }

    private void addCity(JSONObject city) {
        if (!ensureReady()) return;
        JSONObject d = new JSONObject();
        try {
            JSONObject result = new JSONObject();
            result.put("name", city.optString("name", ""));
            result.put("lat", city.optString("lat", ""));
            result.put("lon", city.optString("lon", ""));
            result.put("adm1", city.optString("adm1", ""));
            result.put("adm2", city.optString("adm2", ""));
            result.put("country", city.optString("country", ""));
            d.put("result", result);
        } catch (Exception ignored) {
        }
        client.putCity(d, TIMEOUT_NORMAL, (ok, st, data) -> {
            if (!ok) toast(getString(R.string.eternal_req_fail, st));
            else {
                toast(getString(R.string.eternal_city_added, city.optString("name", "")));
                if (isCitySearchShown()) hideCitySearchScreen();
                refreshCities();
            }
        });
    }

    // ==================== 天气数据 ====================

    /** 从 Prefs 恢复上一次同步设置（仅当「记住上次设置」开关开启）。 */
    private void restoreLastSyncSettings() {
        if (prefs == null || !prefs.isEternalRememberSync()) return;
        String csv = prefs.getEternalLastSyncCities();
        if (!csv.isEmpty()) {
            for (String s : csv.split(",")) {
                try {
                    int v = Integer.parseInt(s.trim());
                    if (v >= 0) selectedSyncCities.add(v);
                } catch (Exception ignored) {
                }
            }
        }
        syncDays = prefs.getEternalLastSyncDays();
        updateSyncCityPick();
        updateSyncDaysPick();
    }

    /** 保存本次同步设置（仅当「记住上次设置」开关开启）。 */
    private void saveLastSyncSettings() {
        if (prefs == null || !prefs.isEternalRememberSync()) return;
        StringBuilder sb = new StringBuilder();
        for (int i : selectedSyncCities) {
            if (sb.length() > 0) sb.append(',');
            sb.append(i);
        }
        prefs.setEternalLastSyncCities(sb.toString());
        prefs.setEternalLastSyncDays(syncDays);
    }

    /** 刷新「同步天气」选项框文字：显示已选城市数量与名称。 */
    private void updateSyncCityPick() {
        if (syncCityPick == null) return;
        if (citiesData == null || citiesData.length() == 0) {
            syncCityPick.setText(R.string.eternal_sync_pick_city);
            return;
        }
        if (selectedSyncCities.isEmpty()) {
            syncCityPick.setText(R.string.eternal_sync_pick_city);
            return;
        }
        StringBuilder names = new StringBuilder();
        for (int i : selectedSyncCities) {
            if (citiesData == null || i >= citiesData.length()) continue;
            JSONObject c = citiesData.optJSONObject(i);
            String name = c != null ? c.optString("name", "城市" + (i + 1)) : "城市" + (i + 1);
            if (names.length() > 0) names.append("、");
            names.append(name);
        }
        syncCityPick.setText(getString(R.string.eternal_sync_picked_cities,
                selectedSyncCities.size(), names.toString()));
    }

    /**
     * 确保同步天气用的城市数据可用后执行 action。
     * 关键：citiesData 为空不代表「未连接」——client 可能已就绪（概览/背景/城市管理都正常），
     * 只是本页尚未拉取过城市列表。此时主动拉取，绝不再误报「请先连接天气同步器」。
     */
    private void ensureCitiesThen(final Runnable action) {
        if (citiesData != null && citiesData.length() > 0) {
            action.run();
            return;
        }
        if (!ensureReady()) return;
        taskOngoing(getString(R.string.eternal_loading));
        client.getCityList(TIMEOUT_HEAVY, (ok, st, d) -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok || !(d instanceof JSONArray)) {
                toast(getString(R.string.eternal_req_fail, st));
                return;
            }
            hideTask();
            citiesData = (JSONArray) d;
            client.putCacheCities(citiesData);
            main.post(action);
        });
    }

    /** 点击选项框：弹出城市复选列表，勾选后更新选择（不立即同步）。 */
    private void showSyncCityPicker() {
        ensureCitiesThen(() -> {
            if (isFinishing() || isDestroyed()) return;
            final int n = citiesData.length();
            final String[] labels = new String[n];
            final boolean[] checked = new boolean[n];
            for (int i = 0; i < n; i++) {
                JSONObject c = citiesData.optJSONObject(i);
                labels[i] = c != null ? c.optString("name", "城市" + (i + 1)) : "城市" + (i + 1);
                checked[i] = selectedSyncCities.contains(i);
            }
            new AlertDialog.Builder(this, dialogTheme())
                    .setTitle(R.string.eternal_sync_pick_city)
                    .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> {
                        if (isChecked) selectedSyncCities.add(which);
                        else selectedSyncCities.remove(which);
                    })
                    .setPositiveButton(android.R.string.ok, (d, w) -> updateSyncCityPick())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });
    }

    /** 点击「开始同步」：按同步前设置好的天数，对已选城市依次串行同步。 */
    private void onStartSyncClicked() {
        if (!ensureReady()) return;
        if (selectedSyncCities.isEmpty()) {
            toast(getString(R.string.eternal_sync_no_city));
            return;
        }
        final java.util.List<Integer> order = new ArrayList<>(selectedSyncCities);
        java.util.Collections.sort(order);
        // 记住本次同步设置，供下次及「天气应用打开自动同步」沿用
        saveLastSyncSettings();
        syncNextCity(order, 0);
    }

    /** 串行同步第 pos 个城市（天数取同步前设置值），完成后进入下一个。 */
    private void syncNextCity(final java.util.List<Integer> order, final int pos) {
        if (pos >= order.size()) return;
        final int idx = order.get(pos);
        if (citiesData == null || idx >= citiesData.length()) {
            syncNextCity(order, pos + 1);
            return;
        }
        JSONObject c = citiesData.optJSONObject(idx);
        final String name = c != null ? c.optString("name", "城市" + (idx + 1)) : "城市" + (idx + 1);
        doSyncWeather(idx, name, syncDays, () -> syncNextCity(order, pos + 1));
    }

    /** 同步前设置天数：单选 3/7/14/30 天，默认 7 天。 */
    private void showSyncDaysPicker() {
        final String[] dayOpts = {"3", "7", "14", "30"};
        final int[] values = {3, 7, 14, 30};
        int checked = 1;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == syncDays) { checked = i; break; }
        }
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eternal_sync_days_title)
                .setSingleChoiceItems(dayOpts, checked, (d, w) -> {
                    syncDays = values[w];
                    updateSyncDaysPick();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 刷新「同步天数」选项框文字。 */
    private void updateSyncDaysPick() {
        if (syncDaysPick == null) return;
        syncDaysPick.setText(getString(R.string.eternal_sync_days_picked, syncDays));
    }

    /** 城市操作「同步天气」：先选择同步天数，点「确认」后才开始同步。 */
    private void showSyncDaysDialog(final int idx, final String name) {
        final String[] dayOpts = {"3", "7", "14", "30"};
        final int[] values = {3, 7, 14, 30};
        int checked = 1;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == syncDays) { checked = i; break; }
        }
        final int[] chosen = {values[checked]};
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(getString(R.string.eternal_sync_weather) + " · " + name)
                .setSingleChoiceItems(dayOpts, checked, (d, w) -> chosen[0] = values[w])
                .setPositiveButton(R.string.confirm, (d, w) ->
                        doSyncWeather(idx, name, chosen[0], null))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 服务器拉天气 → 按 14 天分块倒序 PUT_WEATHERDATA → 再拉预警 PUT_WARNDATA。onDone 可为 null。 */
    private void doSyncWeather(final int idx, final String name, final int days, final Runnable onDone) {
        if (!ensureReady()) { if (onDone != null) onDone.run(); return; }
        if (citiesData == null || idx >= citiesData.length()) { if (onDone != null) onDone.run(); return; }
        final JSONObject city = citiesData.optJSONObject(idx);
        if (city == null) { if (onDone != null) onDone.run(); return; }
        final String key = apiKey;
        if (key == null || key.isEmpty()) {
            toast(getString(R.string.eternal_not_ready));
            refreshOverview();
            if (onDone != null) onDone.run();
            return;
        }
        taskOngoing(getString(R.string.eternal_syncing, 0, 1));
        pool.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("Key", key);
                body.put("longitude", city.optString("lon", ""));
                body.put("latitude", city.optString("lat", ""));
                body.put("days", days);
                Map<String, String> headers = new HashMap<>();
                headers.put("Content-Type", "application/json; charset=utf-8");
                HttpAgent.Response resp = HttpAgent.execute("POST",
                        API_BASE + "/api/v2/weather/getWeather/Eternal", headers,
                        body.toString().getBytes(StandardCharsets.UTF_8), 20000);
                JSONObject json = new JSONObject(new String(resp.body, StandardCharsets.UTF_8));
                JSONArray daily = json.optJSONArray("result");
                if (daily == null || daily.length() == 0) {
                    main.post(() -> {
                        toast(getString(R.string.eternal_sync_fail, "无天气数据"));
                        if (onDone != null) onDone.run();
                    });
                    return;
                }
                // 按 14 天一块，倒序发送（与插件一致）
                final int chunk = 14;
                final int total = (daily.length() + chunk - 1) / chunk;
                for (int c = total - 1; c >= 0; c--) {
                    final int ci = c;
                    JSONArray part = new JSONArray();
                    for (int j = c * chunk; j < Math.min((c + 1) * chunk, daily.length()); j++) {
                        part.put(daily.opt(j));
                    }
                    final int num = total - ci;
                    final boolean[] done = {false};
                    final String[] err = {null};
                    main.post(() -> taskOngoing(getString(R.string.eternal_syncing, num, total)));
                    // 与插件 send_weather_data 一致：result 必须是完整的天气对象
                    // {"status":..., "result":[...本块...]}，而非裸数组——设备端读 result.result。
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
                    client.putWeatherData(req, TIMEOUT_HEAVY, (ok, st, data) -> {
                        synchronized (done) {
                            done[0] = true;
                            if (!ok) err[0] = st;
                            done.notifyAll();
                        }
                    });
                    synchronized (done) {
                        long deadline = System.currentTimeMillis() + TIMEOUT_HEAVY + 3000;
                        while (!done[0] && System.currentTimeMillis() < deadline) {
                            try {
                                done.wait(200);
                            } catch (InterruptedException ie) {
                                if (onDone != null) main.post(onDone);
                                return;
                            }
                        }
                    }
                    if (err[0] != null) {
                        main.post(() -> {
                            toast(getString(R.string.eternal_sync_fail, err[0]));
                            if (onDone != null) onDone.run();
                        });
                        return;
                    }
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException ignored) {
                    }
                }
                // 预警同步（可选失败不影响天气结果）
                syncWarnSilent(idx, key, city);
                main.post(() -> {
                    toast(getString(R.string.eternal_sync_done));
                    if (onDone != null) onDone.run();
                });
            } catch (Exception e) {
                main.post(() -> {
                    toast(getString(R.string.eternal_sync_fail, String.valueOf(e.getMessage())));
                    if (onDone != null) onDone.run();
                });
            }
        });
    }

    /** 拉取并写入预警数据（静默，失败不弹出）。 */
    private void syncWarnSilent(int idx, String key, JSONObject city) {
        try {
            JSONObject body = new JSONObject();
            body.put("Key", key);
            body.put("longitude", city.optString("lon", ""));
            body.put("latitude", city.optString("lat", ""));
            Map<String, String> headers = new HashMap<>();
            headers.put("Content-Type", "application/json; charset=utf-8");
            HttpAgent.Response resp = HttpAgent.execute("POST",
                    API_BASE + "/api/v2/weather/getWarn/Eternal", headers,
                    body.toString().getBytes(StandardCharsets.UTF_8), 15000);
            JSONObject json = new JSONObject(new String(resp.body, StandardCharsets.UTF_8));
            JSONObject req = new JSONObject();
            req.put("cityindex", idx);
            req.put("result", json);
            final boolean[] done = {false};
            client.putWarnData(req, TIMEOUT_HEAVY, (ok, st, data) -> {
                synchronized (done) {
                    done[0] = true;
                    done.notifyAll();
                }
            });
            synchronized (done) {
                long deadline = System.currentTimeMillis() + TIMEOUT_HEAVY + 3000;
                while (!done[0] && System.currentTimeMillis() < deadline) {
                    try {
                        done.wait(200);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    // ==================== 背景图管理 ====================

    private void refreshBgInfo() {
        if (!ensureReady()) return;
        bgView.setText(R.string.eternal_loading);
        client.getBgInfo(TIMEOUT_HEAVY, (ok, st, d) -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok || !(d instanceof JSONObject)) {
                bgView.setText(getString(R.string.eternal_req_fail, st));
                return;
            }
            JSONObject info = (JSONObject) d;
            client.putCacheBgInfo(info);
            renderBgInfo(info);
        });
    }

    private void renderBgInfo(JSONObject info) {
        JSONArray supported = info.optJSONArray("supported");
        JSONArray installed = info.optJSONArray("installed");
        // 摘要文字精简为一行（详细列表见下方逐项）
        bgView.setText(getString(R.string.eternal_bg_installed, arrText(installed)));

        bgActions.removeAllViews();
        if (supported == null || supported.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText(R.string.eternal_empty);
            empty.setTextSize(12);
            empty.setTextColor(getColor(R.color.md_on_surface_variant));
            bgActions.addView(empty);
            return;
        }
        // 竖向列表：每个背景一项，左「名称 + 状态」，右「操作」按钮，行间分隔线（对齐主页快应用列表样式）
        for (int i = 0; i < supported.length(); i++) {
            final String name = supported.optString(i, "");
            if (name.isEmpty()) continue;
            final boolean isInstalled = installed != null && installed.toString().contains("\"" + name + "\"");

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(9), dp(4), dp(9));

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            TextView label = new TextView(this);
            label.setText(name);
            label.setTextSize(15);
            label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            label.setTextColor(getColor(R.color.md_on_surface));
            TextView meta = new TextView(this);
            // 中文天气名（来自官方「背景图映射」）+ 安装状态
            String wxName = BG_WEATHER_NAMES.get(name);
            String status = getString(isInstalled
                    ? R.string.eternal_bg_state_installed : R.string.eternal_bg_state_missing);
            meta.setText(wxName == null ? status : wxName + " · " + status);
            meta.setTextSize(11);
            meta.setPadding(0, dp(2), 0, 0);
            meta.setTextColor(isInstalled ? getColor(R.color.md_primary) : getColor(R.color.md_on_surface_variant));
            textCol.addView(label);
            textCol.addView(meta);
            textCol.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button b = new Button(this, null, 0, R.style.Widget_SFD_Button_Outlined);
            b.setText(isInstalled ? R.string.eternal_bg_manage : R.string.eternal_bg_upload);
            b.setAllCaps(false);
            b.setTextSize(12);
            b.setMinWidth(0);
            b.setMinHeight(0);
            b.setPadding(dp(14), dp(6), dp(14), dp(6));
            b.setOnClickListener(v -> {
                if (isInstalled) {
                    new AlertDialog.Builder(this, dialogTheme())
                            .setTitle(name)
                            .setItems(new String[]{
                                    getString(R.string.eternal_bg_upload),
                                    getString(R.string.eternal_bg_delete)
                            }, (dd, ww) -> {
                                if (ww == 0) pickBg(name);
                                else deleteBg(name);
                            })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                } else {
                    pickBg(name);
                }
            });

            row.addView(textCol);
            row.addView(b);
            // 每行独占一整宽（FlowLayout 遇到 MATCH_PARENT 子项自动换行成独立一行）
            row.setLayoutParams(new FlowLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            bgActions.addView(row);
            if (i < supported.length() - 1) {
                View div = new View(this);
                div.setBackgroundColor(getColor(R.color.md_outline));
                div.setLayoutParams(new FlowLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
                bgActions.addView(div);
            }
        }
        // 末行：刷新背景缓存（独占一行）
        Button refresh = new Button(this, null, 0, R.style.Widget_SFD_Button_Outlined);
        refresh.setText(R.string.eternal_bg_refresh);
        refresh.setAllCaps(false);
        refresh.setTextSize(12);
        refresh.setOnClickListener(v -> {
            if (!ensureReady()) return;
            taskOngoing(getString(R.string.eternal_bg_refreshing));
            client.refreshBg(TIMEOUT_NORMAL, (ok, st, d) -> {
                if (!ok) toast(getString(R.string.eternal_req_fail, st));
                else {
                    toast(getString(R.string.eternal_bg_done));
                    refreshBgInfo();
                }
            });
        });
        refresh.setLayoutParams(new FlowLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bgActions.addView(refresh);
        refreshResumeButton();
    }

    private String arrText(JSONArray arr) {
        if (arr == null || arr.length() == 0) return "-";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(arr.optString(i, ""));
        }
        return sb.toString();
    }

    /** 单张背景上传：设置单张目标后打开系统选图。 */
    private void pickBg(String name) {
        if (!ensureReady()) return;
        pendingBgName = name;
        pendingUploadNames = null; // 单张模式
        startPickImage();
    }

    private void startPickImage() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(intent, getString(R.string.eternal_bg_pick_png)), REQ_PICK_BG);
        } catch (Exception e) {
            toast(String.valueOf(e.getMessage()));
        }
    }

    private static final int REQ_IMAGE_TOOL = 4502;

    /** 选图落盘完成回调（避免依赖 java.util.function，兼容低版本安卓）。 */
    private interface PathCallback {
        void onPath(String path);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_BG && resultCode == RESULT_OK && data != null && data.getData() != null) {
            // 选图后先落盘到持久目录，再弹窗询问「是否处理该图片」
            savePickedImage(data.getData(), this::askProcessImage);
        } else if (requestCode == REQ_IMAGE_TOOL && resultCode == RESULT_OK && data != null) {
            String path = data.getStringExtra(ImageToolActivity.EXTRA_RESULT_PATH);
            String name = data.getStringExtra(ImageToolActivity.EXTRA_BG_NAME);
            if (!android.text.TextUtils.isEmpty(name)) pendingBgName = name;
            if (!android.text.TextUtils.isEmpty(path)) {
                // 工具页返回的处理后图片，直接进入上传（不再二次询问）
                dispatchUpload(path);
            }
        }
    }

    /** 选图后弹窗询问：竖排列表，取消置于最下面。 */
    private void askProcessImage(final String srcPath) {
        if (isFinishing() || isDestroyed()) return;
        // 自定义竖排布局：规避部分 ROM（MIUI）下 setMessage+setItems 组合
        // 只渲染标题/说明、列表项消失的显示异常；同时保证「取消」在最下面。
        View v = getLayoutInflater().inflate(R.layout.dialog_bg_process_ask, null);
        final AlertDialog dlg = new AlertDialog.Builder(this, dialogTheme())
                .setView(v)
                .show();
        v.findViewById(R.id.bg_ask_tool).setOnClickListener(x -> {
            dlg.dismiss();
            openImageTool(srcPath);
        });
        v.findViewById(R.id.bg_ask_direct).setOnClickListener(x -> {
            dlg.dismiss();
            dispatchUpload(srcPath);
        });
        v.findViewById(R.id.bg_ask_cancel).setOnClickListener(x -> dlg.dismiss());
    }

    /**
     * 把选中的图片 URI 落到持久目录（filesDir，避免 cache 被清理导致断点续传失效），
     * 完成后回调把绝对路径交回主线程。绝不把 base64 放进 Intent extra（Binder 1MB 限制）。
     */
    private void savePickedImage(Uri uri, final PathCallback onSaved) {
        pool.execute(() -> {
            java.io.FileOutputStream fos = null;
            InputStream is = null;
            try {
                is = getContentResolver().openInputStream(uri);
                if (is == null) throw new Exception("无法读取该图片（open failed）");
                java.io.File dir = new java.io.File(getFilesDir(), BG_DIR);
                if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建图片目录");
                java.io.File src = new java.io.File(dir, "src_" + System.currentTimeMillis() + ".img");
                fos = new java.io.FileOutputStream(src);
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                fos.flush();
                final String path = src.getAbsolutePath();
                main.post(() -> onSaved.onPath(path));
            } catch (Exception e) {
                main.post(() -> toast(getString(R.string.eternal_req_fail, String.valueOf(e.getMessage()))));
            } finally {
                try { if (fos != null) fos.close(); } catch (Exception ignored) { }
                try { if (is != null) is.close(); } catch (Exception ignored) { }
            }
        });
    }

    /** 启动图片处理工具页（传持久化的源图路径）。 */
    private void openImageTool(String srcPath) {
        Intent it = new Intent(this, ImageToolActivity.class);
        it.putExtra(ImageToolActivity.EXTRA_IMAGE_PATH, srcPath);
        it.putExtra(ImageToolActivity.EXTRA_BG_NAME, pendingBgName);
        it.putExtra(ImageToolActivity.EXTRA_PRESET, productToPreset(deviceProduct));
        try {
            startActivityForResult(it, REQ_IMAGE_TOOL);
        } catch (Exception e) {
            toast(String.valueOf(e.getMessage()));
        }
    }

    /** 根据当前模式分发上传：单张=目标列表 1 项；批量=全部背景名。 */
    private void dispatchUpload(String path) {
        java.util.List<String> targets = pendingUploadNames;
        if (targets == null || targets.isEmpty()) {
            targets = new ArrayList<>();
            targets.add(pendingBgName);
        }
        uploadBgPath(path, targets, 0, 0);
    }

    /** 显示背景上传进度弹窗（确定性进度条 + 百分比 + 块计数）。失败态控件默认隐藏。 */
    private void showBgProgressDialog(final int total) {
        main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            // 批量时每项都会调用本方法：先关掉上一个弹窗，避免多个 AlertDialog 叠加导致完成后残留
            if (bgProgressDialog != null && bgProgressDialog.isShowing()) {
                try { bgProgressDialog.dismiss(); } catch (Exception ignored) { }
            }
            View v = getLayoutInflater().inflate(R.layout.dialog_bg_progress, null);
            bgProgressBar = v.findViewById(R.id.bg_progress_bar);
            bgProgressPct = v.findViewById(R.id.bg_progress_pct);
            bgProgressBlocks = v.findViewById(R.id.bg_progress_blocks);
            bgProgressError = v.findViewById(R.id.bg_progress_error);
            bgProgressRetry = v.findViewById(R.id.bg_progress_retry);
            bgProgressRemember = v.findViewById(R.id.bg_progress_remember);
            bgProgressClose = v.findViewById(R.id.bg_progress_close);
            bgProgressTarget = v.findViewById(R.id.bg_progress_target);
            bgProgressCancel = v.findViewById(R.id.bg_progress_cancel);
            bgProgressBar.setMax(total);
            bgProgressBar.setProgress(0);
            bgProgressPct.setText(getString(R.string.eternal_bg_progress_pct, 0));
            bgProgressBlocks.setText(getString(R.string.eternal_bg_progress_blocks, 0, total));
            // 正常传输态：显示取消、隐藏「正在传输到」（有值时由 updateBgTarget 显示）
            bgProgressCancel.setVisibility(View.VISIBLE);
            bgProgressCancel.setOnClickListener(x -> {
                uploadCancelled = true;
                // 主动取消视为「中断」：保存完整队列断点，供「继续上次中断的任务」恢复，
                // 与失败中断共用同一套续传机制（而不是直接丢弃任务）。
                if (!android.text.TextUtils.isEmpty(uploadPath)
                        && uploadNames != null && !uploadNames.isEmpty()) {
                    prefs.setEternalBgFailTask(uploadPath, uploadNames, uploadNameIdx,
                            uploadNextBlock, uploadTotalBlocks, "upload");
                }
                dismissBgProgress();
                main.post(() -> {
                    refreshResumeButton();
                    toast(getString(R.string.eternal_bg_cancelled_saved));
                });
            });
            bgProgressDialog = new AlertDialog.Builder(this, dialogTheme())
                    .setView(v)
                    .setCancelable(false)
                    .show();
        });
    }

    /** 上传失败：保留进度弹窗，切换为错误态（错误文案 + 重试/记住/关闭）。 */
    private void showBgFailure(final String errMsg) {
        main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            // 弹窗可能在超时期间被回收，兜底重建
            if (bgProgressDialog == null || !bgProgressDialog.isShowing()) {
                showBgProgressDialog(uploadTotalBlocks > 0 ? uploadTotalBlocks : 1);
            }
            if (bgProgressError != null) {
                bgProgressError.setText(getString(R.string.eternal_bg_fail_detail, errMsg));
                bgProgressError.setVisibility(View.VISIBLE);
            }
            if (bgProgressCancel != null) bgProgressCancel.setVisibility(View.GONE);
            if (bgProgressRetry != null) bgProgressRetry.setVisibility(View.VISIBLE);
            if (bgProgressRemember != null) bgProgressRemember.setVisibility(View.VISIBLE);
            if (bgProgressClose != null) bgProgressClose.setVisibility(View.VISIBLE);
            bgProgressRetry.setOnClickListener(x -> {
                dismissBgProgress();
                // 从当前队列项的断点续传，并继续处理队列剩余项
                retryUpload();
            });
            bgProgressRemember.setOnClickListener(x -> {
                // 记住完整队列（从当前项当前块起），而非只记失败那一张
                prefs.setEternalBgFailTask(uploadPath, uploadNames, uploadNameIdx,
                        uploadNextBlock, uploadTotalBlocks, "upload");
                dismissBgProgress();
                refreshResumeButton();
                toast(getString(R.string.eternal_bg_task_saved));
            });
            bgProgressClose.setOnClickListener(x -> dismissBgProgress());
        });
    }

    /** 从当前 upload 上下文的断点重试上传：恢复完整队列，从当前项的当前块继续并跑完整个队列。 */
    private void retryUpload() {
        if (android.text.TextUtils.isEmpty(uploadPath)) return;
        java.util.List<String> queue = uploadNames;
        int nIdx = uploadNameIdx, next = uploadNextBlock;
        // 页面重建后内存队列可能为空：回退到 Prefs 的完整队列，
        // 且仅当路径一致才认定是同一个任务，避免只重试中断那一张。
        if (queue == null || queue.isEmpty()) {
            JSONObject task = prefs.getEternalBgFailTask();
            if (task != null && "upload".equals(task.optString("op", "upload"))
                    && uploadPath.equals(task.optString("path", ""))) {
                resumeFailedTask();
                return;
            }
            queue = java.util.Collections.singletonList(uploadName);
        }
        uploadBgPath(uploadPath, queue, nIdx, next);
    }

    /** 更新背景上传进度（doneBlocks/totalBlocks）。 */
    private void updateBgProgress(final int done, final int total) {
        main.post(() -> {
            if (bgProgressBar == null) return;
            bgProgressBar.setProgress(done);
            int pct = total > 0 ? (int) (done * 100L / total) : 0;
            bgProgressPct.setText(getString(R.string.eternal_bg_progress_pct, pct));
            bgProgressBlocks.setText(getString(R.string.eternal_bg_progress_blocks, done, total));
        });
    }

    /** 更新「正在传输到：X（第 i/n 个）」（仅批量多目标时显示）。 */
    private void updateBgTarget(final String name, final int cur, final int total) {
        main.post(() -> {
            if (bgProgressTarget == null) return;
            if (total <= 1) {
                bgProgressTarget.setVisibility(View.GONE);
                return;
            }
            bgProgressTarget.setText(getString(R.string.eternal_bg_progress_target, name, cur, total));
            bgProgressTarget.setVisibility(View.VISIBLE);
        });
    }

    /** 关闭背景上传进度弹窗。 */
    private void dismissBgProgress() {
        main.post(() -> {
            if (bgProgressDialog != null && bgProgressDialog.isShowing()) {
                try { bgProgressDialog.dismiss(); } catch (Exception ignored) { }
            }
            bgProgressDialog = null;
            bgProgressBar = null;
            bgProgressError = null;
            bgProgressTarget = null;
            bgProgressRetry = null;
            bgProgressRemember = null;
            bgProgressClose = null;
            bgProgressCancel = null;
        });
    }

    /**
     * 上传图片到指定背景名列表（批量=多项，单张=单项）。
     * @param path 源图绝对路径
     * @param names 目标背景名完整队列（逐项串行，每项独立写同一张图）
     * @param startNameIdx 从第几个队列项开始（断点续传；普通上传传 0）
     * @param startBlockIdx 起始项的起始块索引（断点续传；普通上传传 0）
     */
    private void uploadBgPath(final String path, final java.util.List<String> names,
                              final int startNameIdx, final int startBlockIdx) {
        if (names == null || names.isEmpty()) return;
        // 保存完整队列到上下文，供失败 重试/记住 使用
        uploadPath = path;
        uploadNames = new ArrayList<>(names);
        uploadCancelled = false; // 新一轮传输：清除上次可能的取消标志
        pool.execute(() -> {
            try {
                byte[] png = readAllBytes(path);
                final int chunk = 10 * 1024;
                final int total = (png.length + chunk - 1) / chunk;
                for (int ni = startNameIdx; ni < names.size(); ni++) {
                    if (uploadCancelled) { dismissBgProgress(); return; }
                    final String name = names.get(ni);
                    if (android.text.TextUtils.isEmpty(name)) continue;
                    final int fromBlock = (ni == startNameIdx) ? startBlockIdx : 0;
                    // 更新当前上传上下文（供失败弹窗 重试/记住 使用）
                    uploadName = name;
                    uploadNameIdx = ni;
                    uploadNextBlock = fromBlock;
                    uploadTotalBlocks = total;
                    showBgProgressDialog(total);
                    // 批量时显示「正在传输到：X（第 i/n 个）」
                    updateBgTarget(name, ni + 1, names.size());
                    if (!uploadOneBg(png, chunk, total, name, fromBlock)) {
                        if (uploadCancelled) { dismissBgProgress(); return; } // 主动取消：不记失败任务
                        // 上传失败：uploadOneBg 已更新 uploadNextBlock 到失败块，交由错误态处理
                        showBgFailure(uploadLastErr);
                        return; // 中断整个队列，等待用户 重试/记住/关闭
                    }
                    updateBgProgress(total, total);
                    if (ni < names.size() - 1) {
                        // 批量中下一项：短暂提示当前进度后继续
                        final int doneCnt = ni + 1, allCnt = names.size();
                        main.post(() -> taskOngoing(getString(R.string.eternal_bg_progress_blocks, doneCnt, allCnt)));
                    }
                }
                // 全部项上传完成 → 统一 REFRESH_BG
                final boolean[] done = {false};
                final boolean[] okRef = {false};
                final String[] errRef = {null};
                client.refreshBg(TIMEOUT_NORMAL, (ok, st, data2) -> {
                    synchronized (done) {
                        done[0] = true;
                        okRef[0] = ok;
                        if (!ok) errRef[0] = st;
                        done.notifyAll();
                    }
                });
                synchronized (done) {
                    long deadline = System.currentTimeMillis() + TIMEOUT_NORMAL + 3000;
                    while (!done[0] && System.currentTimeMillis() < deadline) {
                        if (uploadCancelled) { dismissBgProgress(); return; }
                        try { done.wait(200); } catch (InterruptedException ie) { dismissBgProgress(); return; }
                    }
                }
                if (uploadCancelled) { dismissBgProgress(); return; }
                dismissBgProgress();
                if (!done[0] || !okRef[0]) {
                    uploadName = names.get(names.size() - 1);
                    uploadNextBlock = 0;
                    uploadPath = path;
                    uploadTotalBlocks = 1;
                    showBgFailure(errRef[0] != null ? errRef[0] : (done[0] ? "REFRESH_BG 失败" : "REFRESH_BG 超时无回执"));
                    return;
                }
                prefs.clearEternalBgFailTask();
                refreshResumeButton();
                main.post(() -> {
                    toast(getString(R.string.eternal_bg_done));
                    refreshBgInfo();
                });
            } catch (Exception e) {
                dismissBgProgress();
                main.post(() -> toast(getString(R.string.eternal_req_fail, String.valueOf(e.getMessage()))));
            }
        });
    }

    private String uploadLastErr = "";

    /** 读取文件全部字节。 */
    private byte[] readAllBytes(String path) throws Exception {
        InputStream is = new java.io.FileInputStream(path);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            is.close();
        }
    }

    /**
     * 单个背景的分片上传（同步阻塞，运行在 pool 线程）。
     * 成功返回 true；失败返回 false，并把失败块索引写入 uploadNextBlock、错误写入 uploadLastErr。
     */
    private boolean uploadOneBg(byte[] png, int chunk, int total, String name, int fromBlock) {
        for (int i = fromBlock; i < total; i++) {
            if (uploadCancelled) return false;
            uploadNextBlock = i;
            final int idx = i;
            try {
                byte[] part = new byte[Math.min(chunk, png.length - i * chunk)];
                System.arraycopy(png, i * chunk, part, 0, part.length);
                String b64 = Base64.encodeToString(part, Base64.NO_WRAP);
                JSONObject d = new JSONObject();
                d.put("uri", "internal://files/bg/" + name + ".png");
                d.put("data", b64);
                d.put("append", idx > 0); // 首块覆盖，后续追加（断点续传时 idx>0 天然追加）
                final boolean[] done = {false};
                final String[] err = {null};
                client.uploadFile(d, UPLOAD_CHUNK_TIMEOUT, (ok, st, data2) -> {
                    synchronized (done) {
                        done[0] = true;
                        if (!ok) err[0] = st;
                        done.notifyAll();
                    }
                });
                synchronized (done) {
                    // 关键：单个分片超过 10 秒无回执即判超时，不再等 25 秒
                    long deadline = System.currentTimeMillis() + UPLOAD_CHUNK_TIMEOUT;
                    while (!done[0] && System.currentTimeMillis() < deadline) {
                        if (uploadCancelled) return false;
                        try { done.wait(200); } catch (InterruptedException ie) { return false; }
                    }
                    if (!done[0] && err[0] == null) err[0] = getString(R.string.eternal_bg_chunk_timeout);
                }
                if (err[0] != null) {
                    uploadLastErr = err[0];
                    return false;
                }
                // 成功推进断点到「下一待传块」：取消/失败续传时 UploadNextBlock 始终指向
                // 尚未写入的块，全部传完后为 total（续传可跳过上传直接做 REFRESH_BG）。
                uploadNextBlock = idx + 1;
                updateBgProgress(idx + 1, total);
            } catch (Exception e) {
                uploadLastErr = String.valueOf(e.getMessage());
                return false;
            }
        }
        return true;
    }

    private void deleteBg(String name) {
        if (!ensureReady()) return;
        delBgOne(name, () -> {
            main.post(() -> {
                toast(getString(R.string.eternal_bg_done));
                refreshBgInfo();
            });
        }, st -> toast(getString(R.string.eternal_req_fail, st)));
    }

    /** 删除单个背景（回调在协议线程），供批量复用。 */
    private void delBgOne(String name, Runnable onOk, final FailCallback onFail) {
        JSONObject d = new JSONObject();
        try {
            d.put("uri", "internal://files/bg/" + name + ".png");
        } catch (Exception ignored) {
        }
        client.delFile(d, TIMEOUT_NORMAL, (ok, st, data) -> {
            if (!ok) {
                if (onFail != null) onFail.onFail(st);
                return;
            }
            client.refreshBg(TIMEOUT_NORMAL, (ok2, st2, data2) -> {
                if (!ok2) {
                    if (onFail != null) onFail.onFail(st2);
                } else if (onOk != null) {
                    onOk.run();
                }
            });
        });
    }

    private interface FailCallback {
        void onFail(String msg);
    }

    // ==================== 批量管理背景图 ====================

    // ==================== 批量管理背景图（勾选 → 确认 → 操作） ====================

    /** 批量入口：加载背景信息后弹出勾选对话框。 */
    private void showBatchMenu() {
        if (!ensureReady()) return;
        JSONObject info = client.getCacheBgInfo();
        if (info != null && info.optJSONArray("supported") != null) {
            showBatchPickDialog(info);
            return;
        }
        client.getBgInfo(TIMEOUT_HEAVY, (ok, st, d) -> {
            if (!ok || !(d instanceof JSONObject)) {
                toast(getString(R.string.eternal_req_fail, st));
                return;
            }
            JSONObject i2 = (JSONObject) d;
            client.putCacheBgInfo(i2);
            main.post(() -> showBatchPickDialog(i2));
        });
    }

    /** 勾选对话框：列出所有支持的天气背景（多选），确认后选择「添加/删除」。 */
    private void showBatchPickDialog(JSONObject info) {
        if (isFinishing() || isDestroyed()) return;
        JSONArray supported = info.optJSONArray("supported");
        JSONArray installed = info.optJSONArray("installed");
        if (supported == null || supported.length() == 0) {
            toast(getString(R.string.eternal_empty));
            return;
        }
        final int n = supported.length();
        final String[] labels = new String[n];
        final String[] names = new String[n];
        final boolean[] checked = new boolean[n];
        for (int i = 0; i < n; i++) {
            String name = supported.optString(i, "");
            names[i] = name;
            String wx = BG_WEATHER_NAMES.get(name);
            String base = (wx == null ? name : wx + "（" + name + "）");
            boolean isInst = installed != null && installed.toString().contains("\"" + name + "\"");
            labels[i] = base + (isInst ? " · 已安装" : " · 未安装");
            checked[i] = false; // 默认不勾选，由用户选择
        }
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eternal_bg_batch_pick_title)
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    final java.util.List<String> selected = new ArrayList<>();
                    for (int i = 0; i < n; i++) if (checked[i] && !names[i].isEmpty()) selected.add(names[i]);
                    if (selected.isEmpty()) {
                        toast(getString(R.string.eternal_bg_batch_none));
                        return;
                    }
                    showBatchActionDialog(selected);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 对勾选的背景选择操作：添加背景图 / 删除背景图。 */
    private void showBatchActionDialog(final java.util.List<String> selected) {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eternal_bg_batch_action_title)
                .setItems(new String[]{
                        getString(R.string.eternal_bg_batch_add),
                        getString(R.string.eternal_bg_batch_del)
                }, (d, w) -> {
                    if (w == 0) {
                        // 添加：把勾选背景设为本批目标，走系统选图 + 询问处理
                        pendingUploadNames = new ArrayList<>(selected);
                        pendingBgName = selected.get(0);
                        toast(getString(R.string.eternal_bg_batch_add_done, selected.size()));
                        startPickImage();
                    } else {
                        // 删除：确认后逐个删除勾选背景
                        new AlertDialog.Builder(this, dialogTheme())
                                .setTitle(R.string.eternal_bg_batch_del)
                                .setMessage(getString(R.string.eternal_bg_batch_delete_confirm))
                                .setPositiveButton(android.R.string.ok, (dd, ww) -> {
                                    taskOngoing(getString(R.string.eternal_bg_batch_deleting, 0, selected.size()));
                                    batchDeleteAt(selected, 0, 0);
                                })
                                .setNegativeButton(android.R.string.cancel, null)
                                .show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 递归删除批量队列（支持整体续传）。
     * @param names 完整队列
     * @param idx 当前项索引
     * @param doneCnt 已完成项数（续传时非 0）
     */
    private void batchDeleteAt(final java.util.List<String> names, final int idx, final int doneCnt) {
        if (idx >= names.size()) {
            prefs.clearEternalBgFailTask();
            refreshResumeButton();
            main.post(() -> {
                toast(getString(R.string.eternal_bg_batch_done));
                refreshBgInfo();
            });
            return;
        }
        final int done = doneCnt + 1;
        main.post(() -> taskOngoing(getString(R.string.eternal_bg_batch_deleting, done, names.size())));
        delBgOne(names.get(idx), () -> batchDeleteAt(names, idx + 1, done),
                st -> main.post(() -> {
                    // 删除失败：记住完整队列（从当前项继续），不半途丢失
                    prefs.setEternalBgFailTask("", names, idx, 0, 0, "delete");
                    refreshResumeButton();
                    toast(getString(R.string.eternal_bg_batch_task_failed, names.get(idx), st));
                }));
    }

    // ==================== 失败任务断点续传 ====================

    /** 背景列表卡片渲染后调用：有失败任务则显示「继续上次中断的任务」。 */
    private void refreshResumeButton() {
        main.post(() -> {
            View btn = findViewById(R.id.btn_eternal_bg_resume);
            if (btn == null) return;
            JSONObject task = prefs.getEternalBgFailTask();
            if (task == null) {
                btn.setVisibility(View.GONE);
                return;
            }
            JSONArray arr = task.optJSONArray("names");
            int remaining = arr != null ? Math.max(0, arr.length() - task.optInt("nameIdx", 0)) : 1;
            ((Button) btn).setText(getString(R.string.eternal_bg_continue_queue, remaining));
            btn.setVisibility(View.VISIBLE);
        });
    }

    /** 点击「继续上次中断的任务」：读取 Prefs 失败任务，整体恢复队列。 */
    private void resumeFailedTask() {
        if (!ensureReady()) return;
        JSONObject task = prefs.getEternalBgFailTask();
        if (task == null) {
            refreshResumeButton();
            return;
        }
        final String op = task.optString("op", "upload");
        final String path = task.optString("path", "");
        final int nameIdx = task.optInt("nameIdx", 0);
        final int next = task.optInt("next", 0);
        java.util.List<String> names = new ArrayList<>();
        JSONArray arr = task.optJSONArray("names");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String n = arr.optString(i, "");
                if (!n.isEmpty()) names.add(n);
            }
        }
        if (names.isEmpty()) {
            prefs.clearEternalBgFailTask();
            refreshResumeButton();
            return;
        }
        if ("delete".equals(op)) {
            // 删除队列：从中断项继续（已完成项数=nameIdx）
            names = names.subList(Math.min(nameIdx, names.size()), names.size());
            taskOngoing(getString(R.string.eternal_bg_batch_deleting, 0, names.size()));
            batchDeleteAt(names, 0, 0);
            return;
        }
        // 上传队列：检查源图存在后，从中断项的中断块继续，之后继续剩余项
        if (android.text.TextUtils.isEmpty(path) || !new java.io.File(path).exists()) {
            prefs.clearEternalBgFailTask();
            refreshResumeButton();
            toast(getString(R.string.eternal_bg_task_gone));
            return;
        }
        uploadBgPath(path, names, Math.min(nameIdx, names.size() - 1), next);
    }

    // ==================== 设置 ====================

    private void showApiKeyDialog() {
        if (!ensureReady()) return;
        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setText(apiKey);
        et.setHint(R.string.eternal_apikey);
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eternal_set_apikey)
                .setView(et)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String key = et.getText().toString().trim();
                    if (key.isEmpty()) return;
                    JSONObject req = new JSONObject();
                    try {
                        req.put("APIKey", key);
                    } catch (Exception ignored) {
                    }
                    client.putSettings(req, TIMEOUT_NORMAL, (ok, st, data) -> {
                        if (!ok) toast(getString(R.string.eternal_req_fail, st));
                        else {
                            apiKey = key;
                            toast(getString(R.string.eternal_apikey_saved));
                            refreshOverview();
                        }
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ==================== 设备概览 product → 裁剪预设 ====================

    /**
     * 从 GET_DEVICEINFO 的回执中递归查找 product 字段（可能在顶层、data 对象或数组里）。
     * 返回原样字符串，交由 {@link #productToPreset(String)} 归一化匹配。
     */
    private static String findProduct(Object o) {
        if (o == null) return "";
        if (o instanceof String) {
            try {
                return findProduct(new JSONObject((String) o));
            } catch (Exception e) {
                return (String) o;
            }
        }
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            String p = j.optString("product", "");
            if (!android.text.TextUtils.isEmpty(p)) return p;
            Object data = j.opt("data");
            if (data != null && data != o) return findProduct(data);
            return "";
        }
        if (o instanceof JSONArray) {
            JSONArray arr = (JSONArray) o;
            for (int i = 0; i < arr.length(); i++) {
                String p = findProduct(arr.opt(i));
                if (!android.text.TextUtils.isEmpty(p)) return p;
            }
        }
        return "";
    }

    /**
     * 按产品名推断裁剪预设（不区分大小写、忽略空格）。
     * 1=小米手表 S 系列 466×466  2=小米手环 Pro 系列 336×480
     * 3=小米手环 10 212×520      4=红米手表系列 432×514   0=自由裁剪
     * 注意：必须先判 Pro（"Smart Band 9 Pro" 同时含 "smart band"），否则会被普通手环规则抢先命中。
     */
    private static int productToPreset(String product) {
        if (android.text.TextUtils.isEmpty(product)) return 0;
        String n = product.toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
        if (n.contains("smartband") && n.contains("pro")) return 2;
        if (n.contains("watchs")) return 1;
        if (n.contains("redmiwatch")) return 4;
        if (n.contains("smartband")) return 3;
        return 0;
    }

    // ==================== 格式化工具 ====================

    private static String asString(Object o) {
        if (o == null) return "";
        if (o instanceof String) return (String) o;
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            String k = j.optString("APIKey", j.optString("apiKey", ""));
            return k.isEmpty() ? j.toString() : k;
        }
        return String.valueOf(o);
    }

    private static String maskKey(String key) {
        if (key == null || key.isEmpty()) return "-";
        if (key.length() <= 8) return key;
        return key.substring(0, 4) + "…" + key.substring(key.length() - 4);
    }

    private static String dumpJson(Object o) {
        if (o == null) return "-";
        if (o instanceof String) return (String) o;
        String s;
        try {
            s = o instanceof JSONArray ? ((JSONArray) o).toString(2) : ((JSONObject) o).toString(2);
        } catch (Exception e) {
            s = String.valueOf(o);
        }
        return s.length() > 600 ? s.substring(0, 600) + "…" : s;
    }

    private static String pretty(Object o) {
        if (o == null) return "-";
        try {
            if (o instanceof JSONArray) return ((JSONArray) o).toString(2);
            if (o instanceof JSONObject) return ((JSONObject) o).toString(2);
        } catch (Exception ignored) {
        }
        return String.valueOf(o);
    }
}

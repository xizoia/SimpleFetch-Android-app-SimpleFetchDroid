package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.eclipse.EclipseClient;
import cn.b4qaq.simplefetchdroid.store.Prefs;
import cn.b4qaq.simplefetchdroid.theme.ThemeManager;

/**
 * Eclipse 同步器页：手机端原生实现 AstroBox「Eclipse 同步器」插件的同步能力。
 *
 * <p>通过 SfBridge 的 interconnect 通道直连手表上的 Eclipse 快应用
 * （moe.mcns.Eclipse），按其 interconnect 协议完成：纯文本 "start" 握手 →
 * 会话 / 消息 / 供应商 / AI 设定 / 文件总览的读取与管理 / 全量备份导出。
 * 协议字段来自 Eclipse 通讯协议文档（interconnect-api.md）。
 */
public class EclipseSyncActivity extends BaseActivity {

    private static final long TIMEOUT_NORMAL = 15000;
    private static final long TIMEOUT_HEAVY = 20000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;

    private TextView stateCard, overviewView, filesView, backupHint;
    private LinearLayout sessionsBox, providersBox, promptsBox, filesBox;
    private Button connectBtn, backupBtn, restoreBtn;

    /** 当前选中的目标设备 MAC（点击状态卡片切换）。 */
    private String selectedMac = "";
    private final List<String> targetMacs = new ArrayList<>();
    private final List<String> targetLabels = new ArrayList<>();

    private EclipseClient client;

    // 各区块缓存（渲染与备份共用）
    private JSONArray sessionsData;
    private JSONObject providersData;
    private JSONArray promptsData;

    // 概览字段（分别到达后重建文本）
    private String ovApiKey = null, ovDeviceInfo = null, ovSettings = null, ovFetchAva = null;

    private volatile boolean backingUp = false;

    /** 概览区块是否展开（默认收起）。 */
    private boolean overviewExpanded = false;

    /** 本次由用户主动点「连接」触发：就绪后强制重新拉数据，不被持久缓存拦截。 */
    private boolean forceRefreshOnReady = false;

    // ==================== 全屏查看层（对话 / 文件列表 / 文件内容） ====================

    private void showFullscreen(String title, View content) {
        ((TextView) findViewById(R.id.eclipse_fs_title)).setText(title);
        LinearLayout body = findViewById(R.id.eclipse_fs_body);
        body.removeAllViews();
        if (content != null) body.addView(content);
        findViewById(R.id.eclipse_fullscreen).setVisibility(View.VISIBLE);
    }

    private void hideFullscreen() {
        findViewById(R.id.eclipse_fullscreen).setVisibility(View.GONE);
    }

    private boolean isFullscreenShown() {
        return findViewById(R.id.eclipse_fullscreen).getVisibility() == View.VISIBLE;
    }

    /**
     * 弹窗主题跟随当前使用的主题风格：
     * 倾斜几何开启时用 SFD 弹窗主题（不透明深色磨砂面板 + 固定蓝高亮），
     * 经典主题下用 MD3.Alert（浅色/暗色跟随系统）。
     */
    private int dialogTheme() {
        return prefs.isObliqueStyle()
                ? R.style.AppTheme_Dialog_SFD_Alert : R.style.AppTheme_Dialog_MD3_Alert;
    }

    @Override
    public void onBackPressed() {
        if (isFullscreenShown()) {
            hideFullscreen();
            return;
        }
        super.onBackPressed();
    }

    /** 概览展开/收起切换。 */
    private void toggleOverview() {
        applyOverviewVisibility(!overviewExpanded);
    }

    private void applyOverviewVisibility(boolean expanded) {
        overviewExpanded = expanded;
        overviewView.setVisibility(expanded ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.eclipse_overview_arrow))
                .setText(expanded ? "▾" : "▸");
    }

    /** 构建全屏内容页通用行：标题 + 可选正文（文本可选可复制）。 */
    private TextView fsText(String text, boolean selectable, boolean monospace) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setLineSpacing(dp(2), 1f);
        t.setTextColor(getColor(R.color.md_on_surface));
        t.setTextIsSelectable(selectable);
        if (monospace) t.setTypeface(android.graphics.Typeface.MONOSPACE);
        return t;
    }

    private View fsDivider() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        v.setBackgroundColor(getColor(R.color.md_outline));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        lp.setMargins(0, dp(8), 0, dp(8));
        v.setLayoutParams(lp);
        return v;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_eclipse_sync);
        prefs = new Prefs(this);

        stateCard = findViewById(R.id.eclipse_state);
        overviewView = findViewById(R.id.eclipse_overview);
        filesView = findViewById(R.id.eclipse_files);
        filesBox = findViewById(R.id.eclipse_files_box);
        backupHint = findViewById(R.id.eclipse_backup_hint);
        sessionsBox = findViewById(R.id.eclipse_sessions);
        providersBox = findViewById(R.id.eclipse_providers);
        promptsBox = findViewById(R.id.eclipse_prompts);
        connectBtn = findViewById(R.id.btn_eclipse_connect);
        backupBtn = findViewById(R.id.btn_eclipse_backup);
        restoreBtn = findViewById(R.id.btn_eclipse_restore);

        findViewById(R.id.eclipse_back).setOnClickListener(v -> finish());
        stateCard.setOnClickListener(v -> showTargetDeviceDialog());
        connectBtn.setOnClickListener(v -> onConnectClicked());
        findViewById(R.id.btn_eclipse_overview).setOnClickListener(v -> refreshOverview());
        // 概览默认收起：点击标题行展开/收起
        findViewById(R.id.eclipse_overview_header).setOnClickListener(v -> toggleOverview());
        findViewById(R.id.btn_eclipse_sessions).setOnClickListener(v -> refreshSessions());
        findViewById(R.id.btn_eclipse_session_new).setOnClickListener(v -> showNewSessionDialog());
        findViewById(R.id.btn_eclipse_providers).setOnClickListener(v -> refreshProviders());
        findViewById(R.id.btn_eclipse_provider_add).setOnClickListener(v -> showProviderEditor(null));
        findViewById(R.id.btn_eclipse_prompts).setOnClickListener(v -> refreshPrompts());
        findViewById(R.id.btn_eclipse_prompt_add).setOnClickListener(v -> showPromptEditor(null));
        findViewById(R.id.btn_eclipse_files).setOnClickListener(v -> refreshFiles());
        backupBtn.setOnClickListener(v -> runBackup());
        restoreBtn.setOnClickListener(v -> pickRestoreFile());
        findViewById(R.id.eclipse_fs_back).setOnClickListener(v -> hideFullscreen());
        applyOverviewVisibility(false);

        applySkin();
        refreshConnection();
        renderFromCache(); // 进页面先渲染持久缓存（无缓存则保持空白），手动刷新才请求
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySkin();
        refreshConnection();
        rebindListener();
    }

    @Override
    protected void onDestroy() {
        if (client != null) client.setStateListener(null);
        super.onDestroy();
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
                    + "\n" + getString(R.string.eclipse_target_prompt));
            stateCard.setTextColor(0xFFC62828);
        } else if (!s.isAuthed()) {
            stateCard.setText("⚠ " + getString(R.string.install_not_authed)
                    + "\n" + getString(R.string.eclipse_target_prompt));
            stateCard.setTextColor(0xFFC62828);
        } else {
            stateCard.setText("✓ " + selectedName() + " · " + getString(R.string.install_authed)
                    + "\n" + getString(R.string.eclipse_target_prompt));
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
                .setTitle(R.string.eclipse_target_dialog)
                .setSingleChoiceItems(items, Math.max(0, targetMacs.indexOf(selectedMac)),
                        (dialog, which) -> {
                            selectedMac = targetMacs.get(which);
                            // 切换设备后复位协议层状态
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
        if (client == null) client = EclipseClient.forDevice(selectedMac);
        rebindListener();
        // 主动连接意味着要最新数据：即使有持久缓存也在就绪后强制刷新
        forceRefreshOnReady = true;
        stateCard.setText("… " + getString(R.string.eclipse_state_connecting));
        stateCard.setTextColor(0xFFE6A700);
        client.connect();
    }

    private void rebindListener() {
        if (selectedMac.isEmpty()) return;
        EclipseClient c = EclipseClient.forDevice(selectedMac);
        if (c == null) return;
        client = c;
        c.setStateListener(state -> main.post(() -> onClientStateChanged(state)));
    }

    private void onClientStateChanged(int state) {
        if (isFinishing() || isDestroyed()) return;
        if (state == EclipseClient.STATE_READY) {
            stateCard.setText("✓ " + getString(R.string.eclipse_state_ready));
            stateCard.setTextColor(0xFF2E7D32);
            connectBtn.setText(R.string.eclipse_reconnect);
            toast(getString(R.string.eclipse_ready_toast));
            // 主动点「连接」后强制拉最新数据；否则（如重进页面）有缓存就只渲染
            if (forceRefreshOnReady) {
                forceRefreshOnReady = false;
                refreshAll();
            } else if (client.hasCache()) {
                renderFromCache();
            } else {
                refreshAll();
            }
        } else if (state == EclipseClient.STATE_CONNECTING) {
            stateCard.setText("… " + getString(R.string.eclipse_state_connecting));
            stateCard.setTextColor(0xFFE6A700);
        } else {
            stateCard.setText("✗ " + getString(R.string.eclipse_state_idle));
            stateCard.setTextColor(0xFFC62828);
            connectBtn.setText(R.string.eclipse_connect);
        }
    }

    /** 从 client 持久缓存渲染各区块（页面重建/重进时使用，不发请求）。 */
    private void renderFromCache() {
        if (client == null) return;
        String ov = client.getCacheOverview();
        if (ov != null) overviewView.setText(ov);
        JSONArray ss = client.getCacheSessions();
        if (ss != null) renderSessions(ss);
        JSONObject pv = client.getCacheProviders();
        if (pv != null) renderProviders(pv);
        JSONArray pp = client.getCachePrompts();
        if (pp != null) renderPrompts(pp);
        String fv = client.getCacheFilesView();
        if (fv != null) filesView.setText(fv);
        JSONArray ff = client.getCacheFiles();
        if (ff != null) renderFileGroups(ff);
    }

    private void clearSections() {
        sessionsBox.removeAllViews();
        providersBox.removeAllViews();
        promptsBox.removeAllViews();
        overviewView.setText(R.string.eclipse_empty);
        filesView.setText(R.string.eclipse_empty);
        sessionsData = null;
        providersData = null;
        promptsData = null;
        ovApiKey = ovDeviceInfo = ovSettings = ovFetchAva = null;
    }

    private void refreshAll() {
        refreshOverview();
        refreshSessions();
        refreshProviders();
        refreshPrompts();
        refreshFiles();
    }

    private boolean ensureReady() {
        if (client == null || client.getState() != EclipseClient.STATE_READY) {
            toast(getString(R.string.eclipse_not_ready));
            return false;
        }
        return true;
    }

    // ==================== 概览 ====================

    private void refreshOverview() {
        if (!ensureReady()) return;
        ovApiKey = ovDeviceInfo = ovSettings = ovFetchAva = null;
        overviewView.setText(R.string.eclipse_loading);
        client.getApiKey(TIMEOUT_NORMAL, (ok, st, d) -> {
            ovApiKey = ok ? maskKey(asObjString(d)) : "✗ " + st;
            rebuildOverview();
        });
        client.getDeviceInfo(TIMEOUT_NORMAL, (ok, st, d) -> {
            ovDeviceInfo = ok ? dumpJson(asObj(d)) : "✗ " + st;
            rebuildOverview();
        });
        client.getSettings(TIMEOUT_NORMAL, (ok, st, d) -> {
            ovSettings = ok ? dumpSettings(asObj(d)) : "✗ " + st;
            rebuildOverview();
        });
        client.getFetchAva(TIMEOUT_NORMAL, (ok, st, d) -> {
            ovFetchAva = ok ? dumpJson(asObj(d)) : "✗ " + st;
            rebuildOverview();
        });
    }

    private void rebuildOverview() {
        if (isFinishing() || isDestroyed()) return;
        StringBuilder sb = new StringBuilder();
        sb.append("APIKEY: ").append(ovApiKey == null ? "…" : ovApiKey).append('\n');
        sb.append("设备信息: ").append(ovDeviceInfo == null ? "…" : ovDeviceInfo).append('\n');
        sb.append("设置: ").append(ovSettings == null ? "…" : ovSettings).append('\n');
        sb.append("FETCH: ").append(ovFetchAva == null ? "…" : ovFetchAva);
        overviewView.setText(sb.toString());
        client.putCacheOverview(sb.toString());
    }

    // ==================== 会话 ====================

    private void refreshSessions() {
        if (!ensureReady()) return;
        sessionsBox.removeAllViews();
        sessionsBox.addView(hintRow(getString(R.string.eclipse_loading)));
        client.getSessionList(TIMEOUT_HEAVY, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok || !(d instanceof JSONArray)) {
                sessionsBox.removeAllViews();
                sessionsBox.addView(hintRow("✗ " + getString(R.string.eclipse_req_fail, st)));
                return;
            }
            JSONArray arr = (JSONArray) d;
            client.putCacheSessions(arr);
            renderSessions(arr);
            toast(getString(R.string.eclipse_sessions_loaded, arr.length()));
        }));
    }

    /** 渲染会话列表（refresh 与缓存渲染共用）。 */
    private void renderSessions(JSONArray arr) {
        sessionsBox.removeAllViews();
        sessionsData = arr;
        int n = arr.length();
        if (n == 0) {
            sessionsBox.addView(hintRow(getString(R.string.eclipse_empty)));
            return;
        }
        for (int i = 0; i < n; i++) {
            JSONObject sess = arr.optJSONObject(i);
            if (sess == null) continue;
            sessionsBox.addView(buildSessionRow(sess));
        }
    }

    private View buildSessionRow(JSONObject sess) {
        String id = sess.optString("id", "");
        String title = sess.optString("title", getString(R.string.eclipse_untitled));
        long updatedAt = sess.optLong("updatedAt", 0);
        int chunks = sess.optInt("msgChunks", 0);
        String time = updatedAt > 0
                ? new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(updatedAt))
                : "";

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(10);
        row.setPadding(pad, pad, pad, pad);
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextSize(14);
        t1.setTextColor(getColor(R.color.md_on_surface));
        TextView t2 = new TextView(this);
        t2.setText(getString(R.string.eclipse_session_meta, time, chunks));
        t2.setTextSize(12);
        t2.setTextColor(getColor(R.color.md_on_surface_variant));
        row.addView(t1);
        row.addView(t2);
        row.setOnClickListener(v -> showSessionActions(sess, title));
        return row;
    }

    private void showSessionActions(JSONObject sess, String title) {
        String id = sess.optString("id", "");
        if (id.isEmpty()) return;
        String[] acts = {
                getString(R.string.eclipse_act_view),
                getString(R.string.eclipse_act_export),
                getString(R.string.eclipse_act_rename),
                getString(R.string.eclipse_act_delete)
        };
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(title)
                .setItems(acts, (dialog, which) -> {
                    if (which == 0) viewSessionMessages(id, title);
                    else if (which == 1) exportSession(id, title);
                    else if (which == 2) renameSession(sess, title);
                    else confirmDeleteSession(id, title);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void viewSessionMessages(String id, String title) {
        if (!ensureReady()) return;
        JSONObject req = new JSONObject();
        try {
            req.put("id", id);
        } catch (Exception ignored) {
        }
        toast(getString(R.string.eclipse_file_reading, title));
        client.getMessages(req, TIMEOUT_HEAVY, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok || !(d instanceof JSONArray)) {
                toast(getString(R.string.eclipse_req_fail, st));
                return;
            }
            JSONArray msgs = (JSONArray) d;
            // 全屏查看：完整消息内容，可选可复制
            LinearLayout page = new LinearLayout(this);
            page.setOrientation(LinearLayout.VERTICAL);
            if (msgs.length() == 0) page.addView(hintRow(getString(R.string.eclipse_empty)));
            for (int i = 0; i < msgs.length(); i++) {
                JSONObject m = msgs.optJSONObject(i);
                if (m == null) continue;
                boolean user = "user".equals(m.optString("role"));
                TextView role = fsText(user ? "用户" : "助手", false, false);
                role.setTextSize(12);
                role.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                role.setTextColor(user ? getColor(R.color.md_primary)
                        : getColor(R.color.md_on_surface_variant));
                page.addView(role);
                page.addView(fsText(m.optString("content", ""), true, false));
                if (i < msgs.length() - 1) page.addView(fsDivider());
            }
            showFullscreen(getString(R.string.eclipse_msg_count, msgs.length(), title), page);
        }));
    }

    private void exportSession(String id, String title) {
        if (!ensureReady()) return;
        JSONObject req = new JSONObject();
        try {
            req.put("id", id);
        } catch (Exception ignored) {
        }
        client.getMessages(req, TIMEOUT_HEAVY, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok) {
                toast(getString(R.string.eclipse_req_fail, st));
                return;
            }
            JSONObject sess = findSession(id);
            JSONObject out = new JSONObject();
            try {
                out.put("type", "eclipse_session_export");
                out.put("exportedAt", System.currentTimeMillis());
                out.put("session", sess != null ? sess : new JSONObject());
                out.put("messages", d instanceof JSONArray ? d : new JSONArray());
            } catch (Exception ignored) {
            }
            String safe = title.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
            String path = saveBackupFile("eclipse_session_" + safe + ".json", out.toString());
            toast(path == null ? getString(R.string.eclipse_backup_fail, "IO")
                    : getString(R.string.eclipse_backup_done, path));
        }));
    }

    private void renameSession(JSONObject sess, String oldTitle) {
        if (!ensureReady()) return;
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(oldTitle);
        input.setSelection(oldTitle.length());
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eclipse_act_rename)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String t = input.getText().toString().trim();
                    if (t.isEmpty()) return;
                    JSONObject req = new JSONObject();
                    try {
                        req.put("id", sess.optString("id", ""));
                        req.put("patch", new JSONObject().put("title", t));
                    } catch (Exception ignored) {
                    }
                    client.putSessionUpdate(req, TIMEOUT_NORMAL, (ok, st, dd) -> main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        toast(ok ? getString(R.string.eclipse_done) : getString(R.string.eclipse_req_fail, st));
                        if (ok) refreshSessions();
                    }));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmDeleteSession(String id, String title) {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eclipse_act_delete)
                .setMessage(getString(R.string.eclipse_confirm_del_session, title))
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    if (!ensureReady()) return;
                    JSONObject req = new JSONObject();
                    try {
                        req.put("id", id);
                    } catch (Exception ignored) {
                    }
                    client.delSession(req, TIMEOUT_NORMAL, (ok, st, dd) -> main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        toast(ok ? getString(R.string.eclipse_done) : getString(R.string.eclipse_req_fail, st));
                        if (ok) refreshSessions();
                    }));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showNewSessionDialog() {
        if (!ensureReady()) return;
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint(R.string.eclipse_new_session_hint);
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eclipse_session_new)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String t = input.getText().toString().trim();
                    JSONObject req = new JSONObject();
                    try {
                        if (!t.isEmpty()) req.put("title", t);
                    } catch (Exception ignored) {
                    }
                    client.putSessionCreate(req, TIMEOUT_NORMAL, (ok, st, dd) -> main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        toast(ok ? getString(R.string.eclipse_done) : getString(R.string.eclipse_req_fail, st));
                        if (ok) refreshSessions();
                    }));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private JSONObject findSession(String id) {
        if (sessionsData == null) return null;
        for (int i = 0; i < sessionsData.length(); i++) {
            JSONObject s = sessionsData.optJSONObject(i);
            if (s != null && id.equals(s.optString("id", ""))) return s;
        }
        return null;
    }

    // ==================== 供应商 ====================

    private void refreshProviders() {
        if (!ensureReady()) return;
        providersBox.removeAllViews();
        providersBox.addView(hintRow(getString(R.string.eclipse_loading)));
        client.getProviders(TIMEOUT_NORMAL, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok || !(d instanceof JSONObject)) {
                providersBox.removeAllViews();
                providersBox.addView(hintRow("✗ " + getString(R.string.eclipse_req_fail, st)));
                return;
            }
            JSONObject arr = (JSONObject) d;
            client.putCacheProviders(arr);
            renderProviders(arr);
        }));
    }

    /** 渲染供应商列表（refresh 与缓存渲染共用）。 */
    private void renderProviders(JSONObject d) {
        providersBox.removeAllViews();
        providersData = d;
        JSONObject active = d.optJSONObject("active");
        String activeId = active != null ? active.optString("id", "") : "";
        JSONArray list = d.optJSONArray("list");
        // 当前生效供应商（可能是内置官方中转）
        if (active != null && !active.optString("name", "").isEmpty()) {
            providersBox.addView(buildProviderRow(active, "official".equals(activeId)
                    || active.optBoolean("isOfficialProvider", false)));
        }
        if (list == null || list.length() == 0) {
            providersBox.addView(hintRow(getString(R.string.eclipse_no_custom_providers)));
            return;
        }
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.optJSONObject(i);
            if (p == null) continue;
            providersBox.addView(buildProviderRow(p, p.optString("id", "").equals(activeId)));
        }
    }

    private View buildProviderRow(JSONObject p, boolean active) {
        String name = p.optString("name", "");
        String baseUrl = p.optString("baseUrl", "");
        String model = p.optString("activeModel", "");
        String id = p.optString("id", "");

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(10);
        row.setPadding(pad, pad, pad, pad);
        TextView t1 = new TextView(this);
        t1.setText(name + (active ? "  [" + getString(R.string.eclipse_provider_active) + "]" : ""));
        t1.setTextSize(14);
        t1.setTextColor(active ? 0xFF3D7DFE : getColor(R.color.md_on_surface));
        TextView t2 = new TextView(this);
        t2.setText(baseUrl + (model.isEmpty() ? "" : " · " + model));
        t2.setTextSize(12);
        t2.setTextColor(getColor(R.color.md_on_surface_variant));
        row.addView(t1);
        row.addView(t2);
        boolean official = "official".equals(id) || p.optBoolean("isOfficialProvider", false);
        row.setOnClickListener(v -> {
            if (official) {
                // 官方中转：编辑模型缓存（把现有模型列表传入，供「导入自定义模型」寻找匹配）
                showOfficialModelsEditor(model, p.optJSONArray("models"));
            } else {
                showProviderActions(p, active);
            }
        });
        return row;
    }

    /** 自定义供应商行操作菜单：切换为当前 / 编辑 / 删除。 */
    private void showProviderActions(JSONObject p, boolean active) {
        String id = p.optString("id", "");
        String name = p.optString("name", "");
        List<String> acts = new ArrayList<>();
        List<Integer> ids = new ArrayList<>();
        if (!active) {
            acts.add(getString(R.string.eclipse_provider_switch));
            ids.add(0);
        }
        acts.add(getString(R.string.eclipse_act_edit));
        ids.add(1);
        acts.add(getString(R.string.eclipse_provider_del));
        ids.add(2);
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(name)
                .setItems(acts.toArray(new String[0]), (dialog, which) -> {
                    int op = ids.get(which);
                    if (op == 0) doSwitchProvider(id, name);
                    else if (op == 1) showProviderEditor(p);
                    else confirmDeleteProvider(id, name);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void doSwitchProvider(String id, String name) {
        if (!ensureReady()) return;
        JSONObject req = new JSONObject();
        try {
            req.put("id", id);
        } catch (Exception ignored) {
        }
        client.putProviderActive(req, TIMEOUT_NORMAL, (ok, st, dd) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            toast(ok ? getString(R.string.eclipse_done) : getString(R.string.eclipse_req_fail, st));
            if (ok) refreshProviders();
        }));
    }

    /**
     * 供应商编辑器（新增/编辑两用）。existing==null 为新增（不传 id，手表生成）；
     * 传 id 则覆盖更新。
     */
    private void showProviderEditor(JSONObject existing) {
        if (!ensureReady()) return;
        boolean editing = existing != null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, dp(8), pad, 0);

        final EditText etName = field(box, getString(R.string.eclipse_provider_name),
                editing ? existing.optString("name", "") : "");
        final EditText etUrl = field(box, getString(R.string.eclipse_provider_base_url),
                editing ? existing.optString("baseUrl", "") : "");
        final EditText etKey = field(box, getString(R.string.eclipse_provider_api_key),
                editing ? existing.optString("apiKey", "") : "");
        JSONArray models = editing ? existing.optJSONArray("models") : null;
        // 模型列表不再提供手动输入框：统一通过「获取模型列表」多选生成
        final java.util.LinkedHashSet<String> pickedModels = new java.util.LinkedHashSet<>();
        if (models != null) {
            for (int i = 0; i < models.length(); i++) {
                String m = models.optString(i, "");
                if (!m.isEmpty()) pickedModels.add(m);
            }
        }
        final EditText etActive = field(box, getString(R.string.eclipse_provider_active_model),
                editing ? existing.optString("activeModel", "") : "");

        // 「获取模型列表」：用 baseUrl + apiKey 请求 OpenAI 兼容 /models 接口，
        // 返回模型多选列表，勾选后直接作为供应商的模型列表
        Button fetchModels = new Button(this, null, 0);
        fetchModels.setText(pickedModels.isEmpty()
                ? getString(R.string.eclipse_fetch_models)
                : getString(R.string.eclipse_models_picked, pickedModels.size()));
        fetchModels.setAllCaps(false);
        fetchModels.setTextSize(13);
        fetchModels.setTextColor(getColor(R.color.md_primary));
        fetchModels.setBackgroundResource(R.drawable.btn_outlined);
        fetchModels.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(12);
        fetchModels.setLayoutParams(flp);
        box.addView(fetchModels);
        fetchModels.setOnClickListener(v -> fetchModelList(
                etUrl.getText().toString().trim(),
                etKey.getText().toString().trim(),
                fetchModels, pickedModels, etActive));

        // 「插入新模型」：点击后在编辑页内动态新增一个可输入栏（非弹窗），
        // 可多次点击添加多栏；输入多个模型名，保存时随其他字段一起写回设备。
        final java.util.List<EditText> insertedModelInputs = new java.util.ArrayList<>();
        Button insertModels = new Button(this, null, 0);
        insertModels.setText(R.string.eclipse_models_insert_new);
        insertModels.setAllCaps(false);
        insertModels.setTextSize(13);
        insertModels.setTextColor(getColor(R.color.md_primary));
        insertModels.setBackgroundResource(R.drawable.btn_outlined);
        insertModels.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(8);
        insertModels.setLayoutParams(ilp);
        box.addView(insertModels);
        insertModels.setOnClickListener(v -> {
            EditText input = new EditText(this);
            input.setHint(R.string.eclipse_models_insert_hint);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            input.setMinLines(2);
            input.setGravity(android.view.Gravity.TOP);
            input.setTextSize(14);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ip.topMargin = dp(8);
            input.setLayoutParams(ip);
            box.addView(input);
            insertedModelInputs.add(input);
            input.requestFocus();
        });

        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(editing ? R.string.eclipse_provider_edit : R.string.eclipse_provider_add)
                .setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String name = etName.getText().toString().trim();
                    String url = etUrl.getText().toString().trim();
                    if (name.isEmpty() || url.isEmpty()) {
                        toast(getString(R.string.eclipse_field_required));
                        return;
                    }
                    JSONObject req = new JSONObject();
                    try {
                        if (editing) req.put("id", existing.optString("id", ""));
                        req.put("name", name);
                        req.put("baseUrl", url);
                        req.put("apiKey", etKey.getText().toString().trim());
                        // 解析编辑页动态新增输入栏里的模型名（逗号/中文逗号/换行/空格分隔），去重并入
                        for (EditText input : insertedModelInputs) {
                            String s = input.getText().toString().trim();
                            if (s.isEmpty()) continue;
                            for (String part : s.split("[,，\\r\\n\\s]+")) {
                                String m = part.trim();
                                if (!m.isEmpty()) pickedModels.add(m);
                            }
                        }
                        if (!pickedModels.isEmpty()) {
                            JSONArray arr = new JSONArray();
                            for (String m : pickedModels) arr.put(m);
                            req.put("models", arr);
                        }
                        String activeModel = etActive.getText().toString().trim();
                        if (!activeModel.isEmpty()) req.put("activeModel", activeModel);
                    } catch (Exception ignored) {
                    }
                    client.putProvider(req, TIMEOUT_NORMAL, (ok, st, dd) -> main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        toast(ok ? getString(R.string.eclipse_done) : getString(R.string.eclipse_req_fail, st));
                        if (ok) refreshProviders();
                    }));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 请求 OpenAI 兼容 /models 接口获取模型列表（后台线程），成功后弹出多选列表，
     * 勾选的模型直接作为供应商的模型列表（首个勾选同时填入当前模型，若为空）。
     */
    private void fetchModelList(String baseUrl, String apiKey, Button btn,
                                java.util.LinkedHashSet<String> pickedModels, EditText etActive) {
        if (baseUrl.isEmpty()) {
            toast(getString(R.string.eclipse_fetch_models_need_url));
            return;
        }
        btn.setEnabled(false);
        btn.setText(R.string.eclipse_fetching_models);
        final List<String> models = new ArrayList<>();
        final String[] error = {null};
        new Thread(() -> {
            java.net.HttpURLConnection conn = null;
            try {
                String base = baseUrl.endsWith("/")
                        ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
                String[] candidates = base.endsWith("/v1")
                        ? new String[]{base + "/models"}
                        : new String[]{base + "/v1/models", base + "/models"};
                for (String u : candidates) {
                    try {
                        java.net.URL url = new java.net.URL(u);
                        conn = (java.net.HttpURLConnection) url.openConnection();
                        conn.setConnectTimeout(12000);
                        conn.setReadTimeout(15000);
                        conn.setRequestProperty("Accept", "application/json");
                        if (!apiKey.isEmpty()) {
                            conn.setRequestProperty("Authorization", "Bearer " + apiKey);
                        }
                        int code = conn.getResponseCode();
                        if (code >= 400) { conn.disconnect(); conn = null; continue; }
                        java.io.InputStream in = code >= 200 && code < 300
                                ? conn.getInputStream() : conn.getErrorStream();
                        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                        in.close();
                        parseModelList(new String(bos.toByteArray(), StandardCharsets.UTF_8), models);
                        break;
                    } catch (Exception inner) {
                        error[0] = inner.getMessage();
                        if (conn != null) { conn.disconnect(); conn = null; }
                    }
                }
            } catch (Exception e) {
                error[0] = e.getMessage();
            } finally {
                if (conn != null) conn.disconnect();
            }
            java.util.Collections.sort(models);
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                btn.setEnabled(true);
                btn.setText(R.string.eclipse_fetch_models);
                if (models.isEmpty()) {
                    toast(getString(R.string.eclipse_fetch_models_fail,
                            error[0] == null ? "empty" : error[0]));
                    return;
                }
                showModelPicker(models, btn, pickedModels, etActive);
            });
        }, "eclipse-fetch-models").start();
    }

    /** 解析 OpenAI 兼容模型列表：{"data":[{id}]} / {"models":[...]} / 数组。 */
    private static void parseModelList(String body, List<String> out) {
        try {
            JSONObject root = new JSONObject(body);
            JSONArray arr = root.optJSONArray("data");
            if (arr == null) arr = root.optJSONArray("models");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                Object o = arr.opt(i);
                String id = o instanceof JSONObject ? ((JSONObject) o).optString("id", "")
                        : String.valueOf(o);
                if (!id.isEmpty() && !out.contains(id)) out.add(id);
            }
        } catch (Exception ignored) {
        }
    }

    /** 模型多选弹窗：勾选的模型直接作为模型列表（当前模型为空时填入首个勾选）。 */
    private void showModelPicker(final List<String> models, final Button fetchBtn,
                                 final java.util.LinkedHashSet<String> pickedModels,
                                 final EditText etActive) {
        String[] items = models.toArray(new String[0]);
        boolean[] checked = new boolean[items.length];
        for (int i = 0; i < items.length; i++) checked[i] = pickedModels.contains(items[i]);
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eclipse_models_pick)
                .setMultiChoiceItems(items, checked, (d, w, c) -> checked[w] = c)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    pickedModels.clear();
                    String first = null;
                    for (int i = 0; i < items.length; i++) {
                        if (checked[i]) {
                            if (first == null) first = items[i];
                            pickedModels.add(items[i]);
                        }
                    }
                    if (pickedModels.isEmpty()) return;
                    fetchBtn.setText(getString(R.string.eclipse_models_picked, pickedModels.size()));
                    if (etActive.getText().toString().trim().isEmpty() && first != null) {
                        etActive.setText(first);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmDeleteProvider(String id, String name) {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eclipse_provider_del)
                .setMessage(getString(R.string.eclipse_confirm_del_provider, name))
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    if (!ensureReady()) return;
                    JSONObject req = new JSONObject();
                    try {
                        req.put("id", id);
                    } catch (Exception ignored) {
                    }
                    client.delProvider(req, TIMEOUT_NORMAL, (ok, st, dd) -> main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        toast(ok ? getString(R.string.eclipse_done) : getString(R.string.eclipse_req_fail, st));
                        if (ok) refreshProviders();
                    }));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 官方中转模型缓存编辑：{models, activeModel}。
     * 「导入自定义模型」支持一次输入多个模型名（逗号/中文逗号/换行/空格分隔）：
     * 对每个输入项在设备现有模型缓存里「寻找」匹配（不区分大小写的精确/包含匹配），
     * 命中则用缓存中的真实 ID；未命中则按输入原样作为自定义模型添加。
     * 结果去重后与现有模型合并写回（先寻找并添加，不覆盖原有模型）。
     */
    private void showOfficialModelsEditor(String currentModel, JSONArray existingModels) {
        if (!ensureReady()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, dp(8), pad, 0);
        final EditText etModels = field(box, getString(R.string.eclipse_provider_models), "");
        etModels.setMinLines(3);
        TextView hint = new TextView(this);
        hint.setText(R.string.eclipse_models_import_hint);
        hint.setTextSize(11.5f);
        hint.setTextColor(getColor(R.color.md_on_surface_variant));
        hint.setPadding(0, dp(6), 0, 0);
        box.addView(hint);
        final EditText etActive = field(box, getString(R.string.eclipse_provider_active_model),
                currentModel == null ? "" : currentModel);
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eclipse_provider_edit_models)
                .setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String modelsStr = etModels.getText().toString().trim();
                    if (modelsStr.isEmpty()) {
                        toast(getString(R.string.eclipse_models_import_empty));
                        return;
                    }
                    // 现有缓存模型（保序、去重）
                    java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>();
                    if (existingModels != null) {
                        for (int i = 0; i < existingModels.length(); i++) {
                            String e = existingModels.optString(i, "").trim();
                            if (!e.isEmpty()) merged.add(e);
                        }
                    }
                    final int[] counts = {0, 0}; // {匹配数, 新增数}
                    String[] tokens = modelsStr.split("[,，\\r\\n\\s]+");
                    for (String token : tokens) {
                        String mm = token.trim();
                        if (mm.isEmpty()) continue;
                        // 在现有缓存里「寻找」：命中真实 ID，否则原样添加
                        String found = findModelInCache(mm, existingModels);
                        if (found != null) {
                            counts[0]++;
                            merged.add(found);   // 用缓存里的真实大小写/ID
                        } else {
                            counts[1]++;
                            merged.add(mm);
                        }
                    }
                    if (merged.isEmpty()) {
                        toast(getString(R.string.eclipse_models_import_empty));
                        return;
                    }
                    JSONArray arr = new JSONArray();
                    for (String m : merged) arr.put(m);
                    JSONObject req = new JSONObject();
                    try {
                        req.put("models", arr);
                        String am = etActive.getText().toString().trim();
                        if (!am.isEmpty()) req.put("activeModel", am);
                    } catch (Exception ignored) {
                    }
                    client.putOfficialModels(req, TIMEOUT_NORMAL, (ok, st, dd) -> main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (ok) {
                            toast(getString(R.string.eclipse_models_import_result, counts[0], counts[1]));
                            refreshProviders();
                        } else {
                            toast(getString(R.string.eclipse_req_fail, st));
                        }
                    }));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 在现有模型缓存里寻找输入项的匹配：先不区分大小写精确匹配，再做包含匹配。
     * 命中返回缓存里的真实模型 ID；未命中返回 null。
     */
    private static String findModelInCache(String input, JSONArray existing) {
        if (existing == null || input == null || input.isEmpty()) return null;
        String low = input.toLowerCase(java.util.Locale.ROOT);
        // 1) 精确（忽略大小写）
        for (int i = 0; i < existing.length(); i++) {
            String m = existing.optString(i, "");
            if (m.equalsIgnoreCase(input)) return m;
        }
        // 2) 包含匹配：输入是缓存项的子串，或缓存项是输入的子串
        for (int i = 0; i < existing.length(); i++) {
            String m = existing.optString(i, "");
            if (m.isEmpty()) continue;
            String ml = m.toLowerCase(java.util.Locale.ROOT);
            if (low.contains(ml) || ml.contains(low)) return m;
        }
        return null;
    }

    /** 弹窗表单：标题 + 单行输入框，返回 EditText。 */
    private EditText field(LinearLayout box, String hint, String text) {
        TextView label = new TextView(this);
        label.setText(hint);
        label.setTextSize(12);
        label.setTextColor(getColor(R.color.md_on_surface_variant));
        box.addView(label);
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setText(text);
        et.setSelection(text.length());
        et.setTextSize(14);
        box.addView(et);
        return et;
    }

    // ==================== AI 设定 ====================

    private void refreshPrompts() {
        if (!ensureReady()) return;
        promptsBox.removeAllViews();
        promptsBox.addView(hintRow(getString(R.string.eclipse_loading)));
        client.getPrompts(TIMEOUT_NORMAL, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok || !(d instanceof JSONArray)) {
                promptsBox.removeAllViews();
                promptsBox.addView(hintRow("✗ " + getString(R.string.eclipse_req_fail, st)));
                return;
            }
            JSONArray arr = (JSONArray) d;
            client.putCachePrompts(arr);
            renderPrompts(arr);
        }));
    }

    /** 渲染 AI 设定列表（refresh 与缓存渲染共用）。 */
    private void renderPrompts(JSONArray arr) {
        promptsBox.removeAllViews();
        promptsData = arr;
        int n = arr.length();
        if (n == 0) {
            promptsBox.addView(hintRow(getString(R.string.eclipse_empty)));
            return;
        }
        for (int i = 0; i < n; i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p == null) continue;
            String name = p.optString("name", getString(R.string.eclipse_untitled));
            String content = p.optString("content", "");
            String preview = content.length() > 60 ? content.substring(0, 60) + "…" : content;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(10);
            row.setPadding(pad, pad, pad, pad);
            TextView t1 = new TextView(this);
            t1.setText(name);
            t1.setTextSize(14);
            t1.setTextColor(getColor(R.color.md_on_surface));
            TextView t2 = new TextView(this);
            t2.setText(preview);
            t2.setTextSize(12);
            t2.setTextColor(getColor(R.color.md_on_surface_variant));
            row.addView(t1);
            row.addView(t2);
            row.setOnClickListener(v -> showPromptActions(p, name, content));
            promptsBox.addView(row);
        }
    }

    /** AI 设定行操作菜单：查看全文 / 编辑 / 删除。 */
    private void showPromptActions(JSONObject p, String name, String content) {
        String[] acts = {
                getString(R.string.eclipse_act_view_content),
                getString(R.string.eclipse_act_edit),
                getString(R.string.eclipse_prompt_del)
        };
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(name)
                .setItems(acts, (dialog, which) -> {
                    if (which == 0) {
                        new AlertDialog.Builder(this, dialogTheme())
                                .setTitle(name)
                                .setMessage(content)
                                .setPositiveButton(android.R.string.ok, null)
                                .show();
                    } else if (which == 1) {
                        showPromptEditor(p);
                    } else {
                        confirmDeletePrompt(p.optString("id", ""), name);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * AI 设定编辑器（新增/编辑两用）。existing==null 为新增（不传 id）；
     * 传 id 则覆盖更新。name 最长 12 字由手表端截断。
     */
    private void showPromptEditor(JSONObject existing) {
        if (!ensureReady()) return;
        boolean editing = existing != null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, dp(8), pad, 0);

        TextView lName = new TextView(this);
        lName.setText(R.string.eclipse_prompt_name);
        lName.setTextSize(12);
        lName.setTextColor(getColor(R.color.md_on_surface_variant));
        box.addView(lName);
        final EditText etName = new EditText(this);
        etName.setInputType(InputType.TYPE_CLASS_TEXT);
        etName.setTextSize(14);
        if (editing) {
            String nm = existing.optString("name", "");
            etName.setText(nm);
            etName.setSelection(nm.length());
        }
        box.addView(etName);

        TextView lContent = new TextView(this);
        lContent.setText(R.string.eclipse_prompt_content);
        lContent.setTextSize(12);
        lContent.setTextColor(getColor(R.color.md_on_surface_variant));
        box.addView(lContent);
        final EditText etContent = new EditText(this);
        etContent.setMinLines(4);
        etContent.setGravity(android.view.Gravity.TOP);
        etContent.setTextSize(14);
        if (editing) {
            String ct = existing.optString("content", "");
            etContent.setText(ct);
            etContent.setSelection(ct.length());
        }
        box.addView(etContent);

        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(editing ? R.string.eclipse_prompt_edit : R.string.eclipse_prompt_add)
                .setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String content = etContent.getText().toString().trim();
                    if (content.isEmpty()) {
                        toast(getString(R.string.eclipse_field_required));
                        return;
                    }
                    JSONObject req = new JSONObject();
                    try {
                        if (editing) req.put("id", existing.optString("id", ""));
                        String nm = etName.getText().toString().trim();
                        if (!nm.isEmpty()) req.put("name", nm);
                        req.put("content", content);
                    } catch (Exception ignored) {
                    }
                    client.putPrompt(req, TIMEOUT_NORMAL, (ok, st, dd) -> main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        toast(ok ? getString(R.string.eclipse_done) : getString(R.string.eclipse_req_fail, st));
                        if (ok) refreshPrompts();
                    }));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmDeletePrompt(String id, String name) {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.eclipse_prompt_del)
                .setMessage(getString(R.string.eclipse_confirm_del_prompt, name))
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    if (!ensureReady()) return;
                    JSONObject req = new JSONObject();
                    try {
                        req.put("id", id);
                    } catch (Exception ignored) {
                    }
                    client.delPrompt(req, TIMEOUT_NORMAL, (ok, st, dd) -> main.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        toast(ok ? getString(R.string.eclipse_done) : getString(R.string.eclipse_req_fail, st));
                        if (ok) refreshPrompts();
                    }));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ==================== 文件总览 ====================

    private void refreshFiles() {
        if (!ensureReady()) return;
        filesView.setText(R.string.eclipse_loading);
        filesBox.removeAllViews();
        client.getFilesGrouped(TIMEOUT_NORMAL, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok || !(d instanceof JSONArray)) {
                filesView.setText("✗ " + getString(R.string.eclipse_req_fail, st));
                return;
            }
            JSONArray groups = (JSONArray) d;
            client.putCacheFiles(groups);
            renderFileGroups(groups);
        }));
    }

    /** 渲染文件总览：摘要文本 + 可点击分组行（refresh 与缓存渲染共用）。 */
    private void renderFileGroups(JSONArray groups) {
        filesBox.removeAllViews();
        StringBuilder sb = new StringBuilder();
        int totalFiles = 0;
        for (int i = 0; i < groups.length(); i++) {
            JSONObject g = groups.optJSONObject(i);
            if (g == null) continue;
            JSONArray files = g.optJSONArray("files");
            int cnt = files == null ? 0 : files.length();
            totalFiles += cnt;
            sb.append(g.optString("title", "?")).append("：").append(cnt).append(" 个文件\n");
        }
        String text = (totalFiles == 0 ? getString(R.string.eclipse_empty)
                : getString(R.string.eclipse_files_summary, totalFiles) + "\n" + sb.toString())
                + getString(R.string.eclipse_file_tap_hint);
        filesView.setText(text);
        client.putCacheFilesView(text);
        if (totalFiles == 0) return;
        // 分组行：标题（文件数），点击弹文件列表
        for (int i = 0; i < groups.length(); i++) {
            final JSONObject g = groups.optJSONObject(i);
            if (g == null) continue;
            JSONArray files = g.optJSONArray("files");
            int cnt = files == null ? 0 : files.length();
            if (cnt == 0) continue;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(10);
            row.setPadding(pad, pad, pad, pad);
            TextView t1 = new TextView(this);
            t1.setText(g.optString("title", "?") + "（" + cnt + "）");
            t1.setTextSize(14);
            t1.setTextColor(getColor(R.color.md_on_surface));
            TextView t2 = new TextView(this);
            t2.setText(getString(R.string.eclipse_file_tap_hint));
            t2.setTextSize(11);
            t2.setTextColor(getColor(R.color.md_on_surface_variant));
            row.addView(t1);
            row.addView(t2);
            row.setOnClickListener(v -> showFileListDialog(g));
            filesBox.addView(skinDynamicRow(row));
        }
    }

    /** 全屏展示某分组的文件列表，点击文件即读取内容。 */
    private void showFileListDialog(JSONObject group) {
        JSONArray files = group.optJSONArray("files");
        if (files == null || files.length() == 0) {
            toast(getString(R.string.eclipse_empty));
            return;
        }
        final List<String> paths = new ArrayList<>();
        for (int i = 0; i < files.length(); i++) {
            String p = files.optString(i, "");
            if (!p.isEmpty()) paths.add(p);
        }
        if (paths.isEmpty()) {
            toast(getString(R.string.eclipse_empty));
            return;
        }
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        for (String p : paths) {
            String label = p.contains("/") ? p.substring(p.lastIndexOf('/') + 1) : p;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(10);
            row.setPadding(pad, pad, pad, pad);
            row.setBackgroundResource(R.drawable.req_row_ripple);
            row.setClickable(true);
            row.setFocusable(true);
            TextView t1 = new TextView(this);
            t1.setText(label);
            t1.setTextSize(14);
            t1.setTextColor(getColor(R.color.md_on_surface));
            TextView t2 = new TextView(this);
            t2.setText(p);
            t2.setTextSize(11);
            t2.setTextColor(getColor(R.color.md_on_surface_variant));
            row.addView(t1);
            if (!p.equals(label)) row.addView(t2);
            row.setOnClickListener(v -> readFile(group, p));
            page.addView(skinDynamicRow(row));
            page.addView(fsDivider());
        }
        page.addView(hintRow(getString(R.string.eclipse_fs_view_hint)));
        showFullscreen(group.optString("title", ""), page);
    }

    /**
     * 读取单个文件内容（GET_SESSION_FILE {id, name}）：
     * 文本（base64:0）→ 全屏显示完整内容，附「导出到 Download」按钮；
     * 二进制（base64:1）→ 解码直接导出到系统 Download/EclipseSync/。
     * 协议错误（如超过 256 KB 上限）按 status 原样提示。
     */
    private void readFile(JSONObject group, String path) {
        if (!ensureReady()) return;
        final String id = group.optString("id", "");
        final String name = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
        JSONObject req = new JSONObject();
        try {
            req.put("id", id);
            req.put("name", name);
        } catch (Exception ignored) {
        }
        toast(getString(R.string.eclipse_file_reading, name));
        client.getSessionFile(req, TIMEOUT_HEAVY, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok || !(d instanceof JSONObject)) {
                toast(getString(R.string.eclipse_req_fail, st));
                return;
            }
            JSONObject f = (JSONObject) d;
            boolean b64 = f.optInt("base64", 0) == 1;
            String data = f.optString("data", "");
            if (b64) {
                // 二进制：解码导出到 Download
                try {
                    byte[] bytes = android.util.Base64.decode(data, android.util.Base64.DEFAULT);
                    String where = saveExportFile(name, bytes);
                    toast(where == null ? getString(R.string.eclipse_export_fail, "IO")
                            : getString(R.string.eclipse_export_done, where));
                } catch (Exception e) {
                    toast(getString(R.string.eclipse_export_fail, "IO"));
                }
            } else {
                // 文本：全屏显示完整内容 + 导出按钮
                LinearLayout page = new LinearLayout(this);
                page.setOrientation(LinearLayout.VERTICAL);
                page.addView(fsText(data.isEmpty() ? getString(R.string.eclipse_empty) : data,
                        true, false));
                Button export = new Button(this, null, 0);
                export.setText(R.string.eclipse_export_btn);
                export.setAllCaps(false);
                export.setTextColor(getColor(R.color.md_primary));
                export.setBackgroundResource(R.drawable.btn_outlined);
                export.setPadding(dp(16), dp(10), dp(16), dp(10));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = dp(14);
                export.setLayoutParams(lp);
                export.setOnClickListener(v -> {
                    String where = saveExportFile(name,
                            data.getBytes(StandardCharsets.UTF_8));
                    toast(where == null ? getString(R.string.eclipse_export_fail, "IO")
                            : getString(R.string.eclipse_export_done, where));
                });
                page.addView(export);
                showFullscreen(name, page);
            }
        }));
    }

    // ==================== 备份还原 ====================

    private static final int REQ_RESTORE_FILE = 4201;

    private int restoreStep, restoreTotal;
    private int restoredSessions, restoredProviders, restoredPrompts;
    private final java.util.Map<String, String> restoreProviderIds =
            new java.util.LinkedHashMap<>();

    /** 选择备份文件（SAF）。 */
    private void pickRestoreFile() {
        if (!ensureReady()) return;
        android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(android.content.Intent.CATEGORY_OPENABLE);
        it.setType("application/json");
        try {
            startActivityForResult(it, REQ_RESTORE_FILE);
        } catch (Exception e) {
            it.setType("*/*");
            startActivityForResult(it, REQ_RESTORE_FILE);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_RESTORE_FILE && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            startRestore(data.getData());
        }
    }

    /**
     * 后台线程读取并解析备份 JSON，主线程弹确认后串行写回手表：
     * 会话（PUT_SESSION_CREATE → PUT_MESSAGES 新 id）→ 供应商（PUT_PROVIDER 去 id）→
     * AI 设定（PUT_PROMPT），全部走 client 串行队列，进度实时显示。
     */
    private void startRestore(android.net.Uri uri) {
        if (!ensureReady()) return;
        restoreBtn.setEnabled(false);
        backupHint.setText(R.string.eclipse_loading);
        new Thread(() -> {
            final JSONObject root;
            try {
                StringBuilder sb = new StringBuilder();
                java.io.InputStream is = getContentResolver().openInputStream(uri);
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(is, StandardCharsets.UTF_8));
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
                r.close();
                root = new JSONObject(sb.toString());
            } catch (Exception e) {
                main.post(() -> {
                    restoreBtn.setEnabled(true);
                    toast(getString(R.string.eclipse_restore_parse_fail));
                });
                return;
            }
            // 兼容全量备份（messages: [{session, messages}]）与仅会话骨架（sessions）
            final JSONArray msgs = root.optJSONArray("messages");
            final JSONArray sessions = root.optJSONArray("sessions");
            final JSONArray entries = msgs != null ? msgs : sessions;
            final JSONObject providers = root.optJSONObject("providers");
            final JSONArray prompts = root.optJSONArray("prompts");
            final JSONArray provList = providers == null ? null : providers.optJSONArray("list");
            int total = (entries != null ? entries.length() : 0)
                    + (provList != null ? provList.length() : 0)
                    + (prompts != null ? prompts.length() : 0);
            final int totalSteps = total;
            final int sessCount = entries != null ? entries.length() : 0;
            main.post(() -> {
                if (totalSteps == 0) {
                    restoreBtn.setEnabled(true);
                    toast(getString(R.string.eclipse_restore_empty));
                    return;
                }
                new AlertDialog.Builder(this, dialogTheme())
                        .setTitle(R.string.eclipse_restore)
                        .setMessage(getString(R.string.eclipse_restore_confirm, sessCount))
                        .setPositiveButton(android.R.string.ok, (d, w) -> {
                            restoreStep = 0;
                            restoreTotal = totalSteps;
                            restoredSessions = restoredProviders = restoredPrompts = 0;
                            restoreProviderIds.clear();
                            restoreEntries(entries, 0, providers, prompts);
                        })
                        .setNegativeButton(android.R.string.cancel,
                                (d, w) -> restoreBtn.setEnabled(true))
                        .show();
            });
        }).start();
    }

    private void restoreAdvance() {
        restoreStep++;
        backupHint.setText(getString(R.string.eclipse_restore_running, restoreStep, restoreTotal));
    }

    private void restoreAbort(String why) {
        restoreBtn.setEnabled(true);
        backupHint.setText(getString(R.string.eclipse_restore_fail, why));
        toast(getString(R.string.eclipse_restore_fail, why));
    }

    /** ① 逐个还原会话（含消息）。 */
    private void restoreEntries(JSONArray entries, int i, JSONObject providers, JSONArray prompts) {
        if (isFinishing() || isDestroyed() || client == null
                || client.getState() != EclipseClient.STATE_READY) {
            restoreAbort("aborted");
            return;
        }
        if (entries == null || i >= entries.length()) {
            restoreProviders(providers, prompts);
            return;
        }
        JSONObject entry = entries.optJSONObject(i);
        JSONObject sess = entry != null ? entry.optJSONObject("session") : null;
        if (sess == null) {
            restoreAdvance();
            restoreEntries(entries, i + 1, providers, prompts);
            return;
        }
        String title = sess.optString("title", getString(R.string.eclipse_untitled));
        JSONObject create = new JSONObject();
        try {
            create.put("title", title);
        } catch (Exception ignored) {
        }
        client.putSessionCreate(create, TIMEOUT_HEAVY, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            final String newId = (ok && d instanceof JSONObject)
                    ? ((JSONObject) d).optString("id", "") : "";
            if (ok && !newId.isEmpty()) restoredSessions++;
            JSONArray msgsArr = entry != null ? entry.optJSONArray("messages") : null;
            if (ok && !newId.isEmpty() && msgsArr != null && msgsArr.length() > 0) {
                JSONObject put = new JSONObject();
                try {
                    put.put("id", newId);
                    put.put("messages", msgsArr);
                } catch (Exception ignored) {
                }
                client.putMessages(put, TIMEOUT_HEAVY, (ok2, st2, d2) -> main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    restoreAdvance();
                    restoreEntries(entries, i + 1, providers, prompts);
                }));
            } else {
                restoreAdvance();
                restoreEntries(entries, i + 1, providers, prompts);
            }
        }));
    }

    /** ② 逐个还原供应商（去掉 id 以新条目写入），完成后按备份恢复当前生效。 */
    private void restoreProviders(JSONObject providers, JSONArray prompts) {
        JSONArray list = providers == null ? null : providers.optJSONArray("list");
        if (list == null || list.length() == 0) {
            restorePrompts(prompts);
            return;
        }
        restoreProviderAt(list, 0, providers, prompts);
    }

    private void restoreProviderAt(JSONArray list, int i, JSONObject providers, JSONArray prompts) {
        if (isFinishing() || isDestroyed() || client == null
                || client.getState() != EclipseClient.STATE_READY) {
            restoreAbort("aborted");
            return;
        }
        if (i >= list.length()) {
            // 按备份恢复「当前生效供应商」：官方中转不还原，自定义按名称映射新 id
            JSONObject active = providers.optJSONObject("active");
            String an = active != null ? active.optString("name", "") : "";
            boolean official = active != null && ("official".equals(active.optString("id", ""))
                    || active.optBoolean("isOfficialProvider", false));
            String mapped = official ? null : restoreProviderIds.get(an);
            if (mapped != null && !mapped.isEmpty()) {
                JSONObject req = new JSONObject();
                try {
                    req.put("id", mapped);
                } catch (Exception ignored) {
                }
                client.putProviderActive(req, TIMEOUT_NORMAL, (ok, st, d) -> main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    restorePrompts(prompts);
                }));
                return;
            }
            restorePrompts(prompts);
            return;
        }
        JSONObject p = list.optJSONObject(i);
        if (p == null) {
            restoreAdvance();
            restoreProviderAt(list, i + 1, providers, prompts);
            return;
        }
        JSONObject copy = new JSONObject();
        try {
            copy.put("name", p.optString("name", ""));
            copy.put("baseUrl", p.optString("baseUrl", ""));
            copy.put("apiKey", p.optString("apiKey", ""));
            JSONArray models = p.optJSONArray("models");
            if (models != null) copy.put("models", models);
            String am = p.optString("activeModel", "");
            if (!am.isEmpty()) copy.put("activeModel", am);
        } catch (Exception ignored) {
        }
        client.putProvider(copy, TIMEOUT_NORMAL, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (ok && d instanceof JSONObject) {
                restoredProviders++;
                String nm = ((JSONObject) d).optString("name", p.optString("name", ""));
                String nid = ((JSONObject) d).optString("id", "");
                if (!nm.isEmpty() && !nid.isEmpty()) restoreProviderIds.put(nm, nid);
            }
            restoreAdvance();
            restoreProviderAt(list, i + 1, providers, prompts);
        }));
    }

    /** ③ 逐个还原 AI 设定。 */
    private void restorePrompts(JSONArray prompts) {
        restorePromptAt(prompts, 0);
    }

    private void restorePromptAt(JSONArray prompts, int i) {
        if (isFinishing() || isDestroyed() || client == null
                || client.getState() != EclipseClient.STATE_READY) {
            restoreAbort("aborted");
            return;
        }
        if (prompts == null || i >= prompts.length()) {
            finishRestore();
            return;
        }
        JSONObject p = prompts.optJSONObject(i);
        if (p == null) {
            restoreAdvance();
            restorePromptAt(prompts, i + 1);
            return;
        }
        JSONObject req = new JSONObject();
        try {
            String nm = p.optString("name", "");
            if (!nm.isEmpty()) req.put("name", nm);
            req.put("content", p.optString("content", ""));
        } catch (Exception ignored) {
        }
        client.putPrompt(req, TIMEOUT_NORMAL, (ok, st, d) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (ok) restoredPrompts++;
            restoreAdvance();
            restorePromptAt(prompts, i + 1);
        }));
    }

    private void finishRestore() {
        restoreBtn.setEnabled(true);
        String msg = getString(R.string.eclipse_restore_done,
                restoredSessions, restoredProviders, restoredPrompts);
        backupHint.setText(msg);
        toast(msg);
        refreshAll();
    }

    // ==================== 全量备份 ====================

    private void runBackup() {
        if (backingUp) {
            toast(getString(R.string.eclipse_backup_busy));
            return;
        }
        if (!ensureReady()) return;
        backingUp = true;
        backupBtn.setEnabled(false);
        backupHint.setText(R.string.eclipse_backup_running);

        final JSONObject out = new JSONObject();
        try {
            out.put("app", "SimpleFetchDroid");
            out.put("type", "eclipse_backup");
            out.put("exportedAt", System.currentTimeMillis());
            out.put("device", selectedMac);
        } catch (Exception ignored) {
        }

        // ① 会话列表
        client.getSessionList(TIMEOUT_HEAVY, (okS, stS, dS) -> main.post(() -> {
            if (isFinishing() || isDestroyed()) {
                backingUp = false;
                return;
            }
            JSONArray sessions = dS instanceof JSONArray ? (JSONArray) dS : new JSONArray();
            try {
                out.put("sessions", sessions);
            } catch (Exception ignored) {
            }
            pullAllMessages(sessions, 0, out);
        }));
    }

    /** ② 串行拉取每个会话的全部消息，完成后拉供应商与设定并落盘。 */
    private void pullAllMessages(final JSONArray sessions, final int index, final JSONObject out) {
        if (isFinishing() || isDestroyed() || !backingUp
                || client == null || client.getState() != EclipseClient.STATE_READY) {
            finishBackup(null, "aborted");
            return;
        }
        if (index >= sessions.length()) {
            // ③ 供应商 + AI 设定
            client.getProviders(TIMEOUT_NORMAL, (okP, stP, dP) -> main.post(() -> {
                try {
                    out.put("providers", dP instanceof JSONObject ? dP : new JSONObject());
                } catch (Exception ignored) {
                }
                client.getPrompts(TIMEOUT_NORMAL, (okPr, stPr, dPr) -> main.post(() -> {
                    try {
                        out.put("prompts", dPr instanceof JSONArray ? dPr : new JSONArray());
                    } catch (Exception ignored) {
                    }
                    // ④ 落盘
                    String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
                            .format(new Date());
                    String path = saveBackupFile("eclipse_backup_" + ts + ".json", out.toString());
                    finishBackup(path, null);
                }));
            }));
            return;
        }
        JSONObject sess = sessions.optJSONObject(index);
        String sid = sess != null ? sess.optString("id", "") : "";
        JSONObject entry = new JSONObject();
        try {
            entry.put("session", sess != null ? sess : new JSONObject());
        } catch (Exception ignored) {
        }
        final JSONObject entryRef = entry;
        if (sid.isEmpty()) {
            pullAllMessages(sessions, index + 1, out);
            return;
        }
        JSONObject req = new JSONObject();
        try {
            req.put("id", sid);
        } catch (Exception ignored) {
        }
        final int next = index + 1;
        client.getMessages(req, TIMEOUT_HEAVY, (ok, st, d) -> main.post(() -> {
            try {
                entryRef.put("messages", d instanceof JSONArray ? d : new JSONArray());
                JSONArray arr = out.optJSONArray("messages");
                if (arr == null) {
                    arr = new JSONArray();
                    out.put("messages", arr);
                }
                arr.put(entryRef);
            } catch (Exception ignored) {
            }
            backupHint.setText(getString(R.string.eclipse_backup_progress, next, sessions.length()));
            pullAllMessages(sessions, next, out);
        }));
    }

    private void finishBackup(String path, String error) {
        backingUp = false;
        if (isFinishing() || isDestroyed()) return;
        backupBtn.setEnabled(true);
        if (path != null) {
            backupHint.setText(getString(R.string.eclipse_backup_done, path));
            toast(getString(R.string.eclipse_backup_done, path));
        } else {
            backupHint.setText(getString(R.string.eclipse_backup_fail, error));
            toast(getString(R.string.eclipse_backup_fail, error));
        }
    }

    /** 写入导出文件（JSON）：统一保存到系统 Download/EclipseSync/ 目录，返回展示路径。 */
    private String saveBackupFile(String fileName, String content) {
        return saveExportFile(fileName, content.getBytes(StandardCharsets.UTF_8));
    }

    private static final int REQ_WRITE_STORAGE = 4301;
    /** 待授权后重试的导出动作（仅 API < 29 需要 WRITE_EXTERNAL_STORAGE）。 */
    private Runnable pendingExport;

    /**
     * 导出到系统 Download/EclipseSync/：
     * API ≥ 29 用 MediaStore.Downloads（无需权限）；更早版本直写公共目录（需运行时授权）。
     * 返回展示用路径（失败返回 null）。
     */
    private String saveExportFile(String fileName, byte[] data) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, guessMime(fileName));
                cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_DOWNLOADS + "/EclipseSync");
                android.net.Uri uri = getContentResolver().insert(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return null;
                java.io.OutputStream os = getContentResolver().openOutputStream(uri);
                if (os == null) return null;
                os.write(data);
                os.flush();
                os.close();
                return "Download/EclipseSync/" + fileName;
            }
            // API < 29：先检查存储权限
            if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                pendingExport = () -> saveExportFile(fileName, data);
                requestPermissions(new String[]{
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE_STORAGE);
                return null;
            }
            File dir = new File(
                    android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_DOWNLOADS), "EclipseSync");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, fileName);
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(data);
            fos.flush();
            fos.close();
            return f.getAbsolutePath();
        } catch (SecurityException se) {
            toast(getString(R.string.eclipse_export_need_perm));
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_WRITE_STORAGE) {
            Runnable job = pendingExport;
            pendingExport = null;
            if (results != null && results.length > 0
                    && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
                    && job != null) {
                main.post(job);
            }
        }
    }

    /** 按扩展名猜测 MIME（MediaStore 用）。 */
    private static String guessMime(String name) {
        String n = name.toLowerCase(Locale.getDefault());
        if (n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".log")) return "text/plain";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html";
        if (n.endsWith(".css")) return "text/css";
        if (n.endsWith(".js")) return "application/javascript";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".zip")) return "application/zip";
        return "application/octet-stream";
    }

    // ==================== 动态行换肤与工具 ====================

    /** 动态添加的行单独几何化（addView 后 XML 的 applySkin 不会覆盖到）。 */
    private View skinDynamicRow(View row) {
        if (!prefs.isObliqueStyle()) return row;
        try {
            row.setBackground(new SlantDrawable(getColor(R.color.oblique_panel2_frost),
                    getColor(R.color.oblique_line), dp(1)));
        } catch (Throwable ignored) {
        }
        return row;
    }

    private View hintRow(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(getColor(R.color.md_on_surface_variant));
        t.setPadding(dp(10), dp(8), dp(10), dp(8));
        return skinDynamicRow(t);
    }

    // ==================== 倾斜几何换肤（与安装页同一套规则） ====================

    private void applySkin() {
        if (!prefs.isObliqueStyle()) return;
        try {
            final int ink = getColor(R.color.oblique_ink);
            final int dim = getColor(R.color.oblique_dim);
            final int line = getColor(R.color.oblique_line);
            final int panel = getColor(R.color.oblique_panel_frost);
            final int panel2 = getColor(R.color.oblique_panel2_frost);
            final int accent = 0xFF3D7DFE; // 固定蓝，不随主题色变化
            final int onAccent = getColor(R.color.oblique_on_accent);

            View root = findViewById(R.id.eclipse_root);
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
        if (v.getId() == R.id.eclipse_state) {
            v.setBackground(new SlantDrawable(panel2, line, dp(1)));
        } else if (v instanceof Button) {
            Button b = (Button) v;
            boolean primary = b.getId() == R.id.btn_eclipse_connect
                    || b.getId() == R.id.btn_eclipse_backup;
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
            // 语义色（连接绿/红/黄、供应商蓝）不覆盖
        }
    }

    // ==================== 小工具 ====================

    private JSONObject asObj(Object o) {
        return o instanceof JSONObject ? (JSONObject) o : new JSONObject();
    }

    private String asObjString(Object o) {
        if (o instanceof JSONObject) {
            JSONObject d = (JSONObject) o;
            // 常见包装：{apiKey: "..."} 或直接字符串字段
            String k = d.optString("apiKey", d.optString("APIKey", d.optString("key", "")));
            if (!k.isEmpty()) return k;
            return d.toString();
        }
        return o == null ? "" : o.toString();
    }

    private String maskKey(String key) {
        if (key == null || key.isEmpty()) return "空";
        if (key.length() <= 12) return key;
        return key.substring(0, 10) + "…" + key.substring(key.length() - 4);
    }

    /** 通用 JSON 对象摘要（最多 8 个键值对）。 */
    private String dumpJson(JSONObject o) {
        if (o == null || o.length() == 0) return getString(R.string.eclipse_empty);
        StringBuilder sb = new StringBuilder();
        Iterator<String> it = o.keys();
        int n = 0;
        while (it.hasNext() && n < 8) {
            String k = it.next();
            String v = String.valueOf(o.opt(k));
            if (v.length() > 40) v = v.substring(0, 40) + "…";
            if (n > 0) sb.append(" · ");
            sb.append(k).append("=").append(v);
            n++;
        }
        return sb.toString();
    }

    /** 设置摘要：优先展示关键字段。 */
    private String dumpSettings(JSONObject o) {
        if (o == null || o.length() == 0) return getString(R.string.eclipse_empty);
        StringBuilder sb = new StringBuilder();
        String[] keys = {"officialModel", "thinkingLevel", "sandboxMode", "circleKeyboard",
                "chatKeepScreenOn", "动画选项", "msgRenderLimit"};
        for (String k : keys) {
            if (o.has(k)) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(k).append("=").append(o.opt(k));
            }
        }
        if (sb.length() == 0) return dumpJson(o);
        return sb.toString();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}

package cn.b4qaq.simplefetchdroid.ui;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.canopus.CanopusClient;
import cn.b4qaq.simplefetchdroid.canopus.WsBridgeClient;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.store.Prefs;

/**
 * 开发者模式 · WebSocket 消息上屏（ws_bridge）。
 * <p>
 * 手机连真实 ws/wss 服务器，轮询收到消息后经 CanopusConnect 转发到手环 ws_display 模块
 * 内存重组上屏。入口仅在「设备上应用同步器」里、开发者模式可见。纯黑开发者风格，不随主题换肤。
 */
public class WsBridgeActivity extends BaseActivity {

    private static final int POLL_TIMEOUT_MS = 1200;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int LOG_LIMIT = 400;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
    private final Deque<String> logLines = new ArrayDeque<>();
    private Prefs prefs;

    private String selectedMac = "";
    private final List<String> targetMacs = new ArrayList<>();
    private final List<String> targetLabels = new ArrayList<>();

    private volatile WsBridgeClient client;
    private volatile boolean running = false;

    private TextView deviceCard, stateCard, logView;
    private android.widget.ScrollView logScroll;
    private EditText urlInput, moduleInput, localInput;
    private Button connectBtn, disconnectBtn, clearBtn, localSendBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ws_bridge);
        prefs = new Prefs(this);
        if (!prefs.isDeveloperModeEnabled()) {
            Toast.makeText(this, R.string.dev_cmd_need_mode, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        deviceCard = findViewById(R.id.ws_bridge_device);
        stateCard = findViewById(R.id.ws_bridge_state);
        logView = findViewById(R.id.ws_bridge_log);
        logScroll = findViewById(R.id.ws_bridge_log_scroll);
        urlInput = findViewById(R.id.ws_bridge_url);
        moduleInput = findViewById(R.id.ws_bridge_module);
        localInput = findViewById(R.id.ws_bridge_local_text);
        connectBtn = findViewById(R.id.ws_bridge_connect);
        disconnectBtn = findViewById(R.id.ws_bridge_disconnect);
        clearBtn = findViewById(R.id.ws_bridge_clear);
        localSendBtn = findViewById(R.id.ws_bridge_local_send);

        findViewById(R.id.ws_bridge_back).setOnClickListener(v -> finish());
        deviceCard.setOnClickListener(v -> showDeviceDialog());
        connectBtn.setOnClickListener(v -> startConnect());
        disconnectBtn.setOnClickListener(v -> stopPolling("已手动断开", "idle"));
        clearBtn.setOnClickListener(v -> doClear());
        localSendBtn.setOnClickListener(v -> doLocalSend());
        findViewById(R.id.ws_bridge_copy_log).setOnClickListener(v -> copyAllLogs());

        refreshTargets();
        updateConnectUi(false);
        appendLog(getString(R.string.ws_bridge_ready_hint));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshTargets();
    }

    @Override
    protected void onDestroy() {
        running = false;
        if (client != null) client.disconnect();
        pool.shutdownNow();
        super.onDestroy();
    }

    private int dialogTheme() {
        return prefs.isObliqueStyle()
                ? R.style.AppTheme_Dialog_SFD_Alert : R.style.AppTheme_Dialog_MD3_Alert;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    // ==================== 设备与连接 ====================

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
        updateStateUi();
    }

    private String selectedName() {
        int i = targetMacs.indexOf(selectedMac);
        return i >= 0 && i < targetLabels.size() ? targetLabels.get(i) : "";
    }

    private void showDeviceDialog() {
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
                            // 切换设备需先断开当前连接
                            if (running) stopPolling("设备已切换，连接已断开", "idle");
                            selectedMac = targetMacs.get(which);
                            updateStateUi();
                            toast(getString(R.string.install_target_changed, targetLabels.get(which)));
                            dialog.dismiss();
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private DeviceSession session() {
        return selectedMac.isEmpty() ? null : MainActivity.getStaticSessionFor(selectedMac);
    }

    private void updateStateUi() {
        if (selectedMac.isEmpty()) {
            stateCard.setText(R.string.ws_bridge_no_device);
            deviceCard.setText(R.string.dev_upload_device_none);
            return;
        }
        deviceCard.setText(getString(R.string.dev_upload_device_fmt, selectedName(), selectedMac));
        DeviceSession s = session();
        if (s == null || !s.isAuthed()) {
            stateCard.setText(R.string.install_not_connected);
        } else if (s.canopusAvailable()) {
            stateCard.setText(R.string.file_drop_canopus_ready);
        } else {
            stateCard.setText(R.string.file_drop_canopus_unready);
        }
    }

    // ==================== 连接 + 轮询 ====================

    private void startConnect() {
        if (running) return;
        String url = urlInput.getText().toString().trim();
        String module = moduleInput.getText().toString().trim();
        if (url.isEmpty()) {
            toast(getString(R.string.ws_bridge_url_empty));
            return;
        }
        DeviceSession s = session();
        if (s == null || !s.isAuthed() || !s.canopusAvailable()) {
            toast(getString(R.string.ws_bridge_need_canopus));
            return;
        }
        final String u = url;
        final String m = module.isEmpty() ? WsBridgeClient.MODULE_ID : module;
        running = true;
        updateConnectUi(true);
        appendLog(getString(R.string.ws_bridge_connecting, u));

        pool.execute(() -> {
            try {
                WsBridgeClient c = new WsBridgeClient(s);
                WsBridgeClient.PollResult r = c.connect(u, selectedMac, m, CONNECT_TIMEOUT_MS);
                client = c;
                handleResult(r);
                if (!"connected".equals(r.phase)) {
                    running = false;
                    main.post(() -> updateConnectUi(false));
                    return;
                }
                // 轮询循环：每 250ms 拉一条消息（与插件前端一致）
                while (running && c.isConnected()) {
                    WsBridgeClient.PollResult pr = c.pollOnce(POLL_TIMEOUT_MS);
                    handleResult(pr);
                    if ("closed".equals(pr.phase) || "error".equals(pr.phase)) {
                        running = false;
                        main.post(() -> updateConnectUi(false));
                        break;
                    }
                    if (!"message".equals(pr.phase)) {
                        try { Thread.sleep(250); } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt(); break;
                        }
                    }
                }
            } catch (Exception e) {
                appendLog("✗ " + getString(R.string.ws_bridge_error, e.getMessage()));
                running = false;
                main.post(() -> updateConnectUi(false));
            }
        });
    }

    private void stopPolling(String msg, String phase) {
        running = false;
        WsBridgeClient c = client;
        if (c != null) c.disconnect();
        client = null;
        updateConnectUi(false);
        stateCard.setText(msg);
        appendLog("■ " + msg);
    }

    private void doClear() {
        DeviceSession s = session();
        if (s == null || !s.canopusAvailable()) {
            toast(getString(R.string.ws_bridge_need_canopus));
            return;
        }
        // 主线程读取 UI 状态，避免后台线程访问控件
        final String mac = selectedMac;
        String mod = moduleInput.getText().toString().trim();
        final String modFinal = mod.isEmpty() ? WsBridgeClient.MODULE_ID : mod;
        pool.execute(() -> {
            try {
                WsBridgeClient existing = client;
                WsBridgeClient c = (existing != null) ? existing : new WsBridgeClient(s);
                // 未连 WS 时新建的实例 addr 为空，需显式设置目标，避免误报「未选设备」
                if (existing == null) c.setTarget(mac, modFinal);
                WsBridgeClient.PollResult r = c.clearDisplay(CONNECT_TIMEOUT_MS);
                handleResult(r);
                if (existing == null) c.disconnect();
            } catch (Exception e) {
                appendLog("✗ " + getString(R.string.ws_bridge_error, e.getMessage()));
            }
        });
    }

    private void doLocalSend() {
        String text = localInput.getText().toString();
        if (text.isEmpty()) {
            toast(getString(R.string.ws_bridge_local_empty));
            return;
        }
        DeviceSession s = session();
        if (s == null || !s.canopusAvailable()) {
            toast(getString(R.string.ws_bridge_need_canopus));
            return;
        }
        // 主线程读取 UI 状态，避免后台线程访问控件
        final String mac = selectedMac;
        String mod = moduleInput.getText().toString().trim();
        final String modFinal = mod.isEmpty() ? WsBridgeClient.MODULE_ID : mod;
        pool.execute(() -> {
            try {
                WsBridgeClient existing = client;
                WsBridgeClient c = (existing != null) ? existing : new WsBridgeClient(s);
                // 未连 WS 时新建的实例 addr 为空，需显式设置目标，避免误报「未选设备」
                if (existing == null) c.setTarget(mac, modFinal);
                WsBridgeClient.PollResult r = c.sendLocal(text, CONNECT_TIMEOUT_MS);
                handleResult(r);
                if (existing == null) c.disconnect();
                main.post(() -> localInput.setText(""));
            } catch (Exception e) {
                appendLog("✗ " + getString(R.string.ws_bridge_error, e.getMessage()));
            }
        });
    }

    /** 处理协议层结果：更新状态 + 写日志（关键事件必记，no_message 静默）。 */
    private void handleResult(WsBridgeClient.PollResult r) {
        if (r == null) return;
        final String phase = r.phase;
        final String msg = r.message;
        main.post(() -> {
            if ("connected".equals(phase)) stateCard.setText(getString(R.string.ws_bridge_connected, msg));
            else if ("message".equals(phase)) stateCard.setText(msg);
            else if ("error".equals(phase) || "closed".equals(phase)) stateCard.setText(msg);
        });
        if ("no_message".equals(phase)) return; // 静默
        String line = msg;
        if (r.frames > 0) line += " · " + getString(R.string.ws_bridge_frames, r.frames, r.bytes);
        if ("error".equals(phase) || "closed".equals(phase)) line = "✗ " + line;
        else if ("message".equals(phase)) line = "✓ " + line;
        appendLog(line);
    }

    private void updateConnectUi(boolean connected) {
        connectBtn.setEnabled(!connected);
        disconnectBtn.setEnabled(connected);
    }

    // ==================== 日志（与「请求&日志」页一致的环形缓冲） ====================

    private void appendLog(final String line) {
        final String entry = timeFmt.format(new Date()) + "  " + line;
        synchronized (logLines) {
            logLines.addLast(entry);
            while (logLines.size() > LOG_LIMIT) logLines.removeFirst();
        }
        main.post(() -> {
            if (logView == null || isFinishing() || isDestroyed()) return;
            StringBuilder sb = new StringBuilder();
            synchronized (logLines) {
                for (String l : logLines) sb.append(l).append('\n');
            }
            logView.setText(sb.toString());
            if (logScroll != null) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void copyAllLogs() {
        StringBuilder sb = new StringBuilder();
        synchronized (logLines) {
            for (String l : logLines) sb.append(l).append('\n');
        }
        String text = sb.toString();
        if (text.trim().isEmpty()) {
            toast(getString(R.string.log_copy_empty));
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("ws_bridge_log", text));
        toast(getString(R.string.log_copy_done, logLines.size()));
    }
}

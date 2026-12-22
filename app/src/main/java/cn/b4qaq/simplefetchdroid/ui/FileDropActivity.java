package cn.b4qaq.simplefetchdroid.ui;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.canopus.CanopusClient;
import cn.b4qaq.simplefetchdroid.canopus.FileDropClient;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.store.Prefs;

/**
 * 开发者模式 · 文件发送到手环（file_drop）。
 * 通过 CanopusConnect 把本地文件分块发到手环已安装的 file_drop 模块，
 * 落盘到 /data/Filetransfer/。入口仅在「设备上应用同步器」里、开发者模式可见。
 * 纯黑开发者风格，不随主题换肤。
 */
public class FileDropActivity extends BaseActivity {

    private static final int REQ_PICK_FILE = 3101;
    private static final long FRAME_TIMEOUT = 10000;
    private static final int CHUNK = 468;
    /** 日志环形缓冲上限（与「请求&日志」页一致，防止长传输把日志撑爆导致卡顿）。 */
    private static final int LOG_LIMIT = 400;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final AtomicBoolean abort = new AtomicBoolean(false);
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
    /** 带时间戳的日志行环形缓冲。 */
    private final Deque<String> logLines = new ArrayDeque<>();
    private Prefs prefs;

    private String selectedMac = "";
    private final List<String> targetMacs = new ArrayList<>();
    private final List<String> targetLabels = new ArrayList<>();

    private Uri pickedUri;
    private String pickedName = "";
    private long pickedSize = -1;
    private volatile boolean sending = false;

    // v2：传输模式与速度档位（默认可靠模式 + 快档，保持插件默认行为）
    private volatile boolean reliableMode = true;
    private volatile int speed = FileDropClient.SPEED_FAST;
    private volatile boolean deleting = false;

    private TextView deviceCard, stateCard, fileInfo, preview, logView, progressText;
    private android.widget.ScrollView logScroll;
    private ProgressBar progressBar;
    private View progressArea;
    private Button startBtn, abortBtn;
    private Button modeBtn, speedSlowBtn, speedMediumBtn, speedFastBtn, deleteBtn;
    private EditText deleteNameInput;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_file_drop);
        prefs = new Prefs(this);
        if (!prefs.isDeveloperModeEnabled()) {
            Toast.makeText(this, R.string.dev_cmd_need_mode, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        deviceCard = findViewById(R.id.file_drop_device);
        stateCard = findViewById(R.id.file_drop_state);
        fileInfo = findViewById(R.id.file_drop_file_info);
        preview = findViewById(R.id.file_drop_preview);
        logView = findViewById(R.id.file_drop_log);
        logScroll = findViewById(R.id.file_drop_log_scroll);
        progressText = findViewById(R.id.file_drop_progress_text);
        progressBar = findViewById(R.id.file_drop_progress_bar);
        progressArea = findViewById(R.id.file_drop_progress_area);
        startBtn = findViewById(R.id.file_drop_start);
        abortBtn = findViewById(R.id.file_drop_abort);
        modeBtn = findViewById(R.id.file_drop_mode);
        speedSlowBtn = findViewById(R.id.file_drop_speed_slow);
        speedMediumBtn = findViewById(R.id.file_drop_speed_medium);
        speedFastBtn = findViewById(R.id.file_drop_speed_fast);
        deleteBtn = findViewById(R.id.file_drop_delete_btn);
        deleteNameInput = findViewById(R.id.file_drop_delete_name);

        findViewById(R.id.file_drop_back).setOnClickListener(v -> finish());
        deviceCard.setOnClickListener(v -> showDeviceDialog());
        findViewById(R.id.file_drop_pick).setOnClickListener(v -> pickFile());
        startBtn.setOnClickListener(v -> startSend());
        abortBtn.setOnClickListener(v -> {
            abort.set(true);
            toast(getString(R.string.file_drop_aborting));
        });
        findViewById(R.id.file_drop_copy_log).setOnClickListener(v -> copyAllLogs());

        modeBtn.setOnClickListener(v -> {
            reliableMode = !reliableMode;
            updateModeUi();
            appendLog(reliableMode ? getString(R.string.file_drop_mode_reliable)
                    : getString(R.string.file_drop_mode_fast));
        });
        speedSlowBtn.setOnClickListener(v -> setSpeed(FileDropClient.SPEED_SLOW));
        speedMediumBtn.setOnClickListener(v -> setSpeed(FileDropClient.SPEED_MEDIUM));
        speedFastBtn.setOnClickListener(v -> setSpeed(FileDropClient.SPEED_FAST));
        deleteBtn.setOnClickListener(v -> startDelete());

        refreshTargets();
        updatePreview();
        updateModeUi();
        updateSpeedUi();
        appendLog(getString(R.string.file_drop_ready_hint));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshTargets();
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }

    private int dialogTheme() {
        return prefs.isObliqueStyle()
                ? R.style.AppTheme_Dialog_SFD_Alert : R.style.AppTheme_Dialog_MD3_Alert;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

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
            stateCard.setText(R.string.file_drop_no_device);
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

    // ==================== v2：模式 / 速度 / 删除 ====================

    private void updateModeUi() {
        if (modeBtn == null) return;
        modeBtn.setText(reliableMode ? R.string.file_drop_mode_reliable : R.string.file_drop_mode_fast);
        modeBtn.setBackgroundResource(reliableMode ? R.drawable.btn_filled : R.drawable.btn_fs_dark);
        modeBtn.setTextColor(getResources().getColor(reliableMode
                ? android.R.color.white : R.color.log_fs_text));
    }

    private void setSpeed(int s) {
        speed = s;
        updateSpeedUi();
    }

    private void updateSpeedUi() {
        applySpeedBtn(speedSlowBtn, FileDropClient.SPEED_SLOW);
        applySpeedBtn(speedMediumBtn, FileDropClient.SPEED_MEDIUM);
        applySpeedBtn(speedFastBtn, FileDropClient.SPEED_FAST);
    }

    private void applySpeedBtn(Button b, int s) {
        if (b == null) return;
        boolean on = s == speed;
        b.setBackgroundResource(on ? R.drawable.btn_filled : R.drawable.btn_fs_dark);
        b.setTextColor(getResources().getColor(on ? android.R.color.white : R.color.log_fs_dim));
    }

    private void startDelete() {
        if (deleting) return;
        String name = deleteNameInput.getText().toString().trim();
        if (name.isEmpty()) {
            toast(getString(R.string.file_drop_delete_need_name));
            return;
        }
        DeviceSession s = session();
        if (s == null || !s.isAuthed() || !s.canopusAvailable()) {
            toast(getString(R.string.file_drop_delete_need_device));
            return;
        }
        deleting = true;
        deleteBtn.setEnabled(false);
        final String fn = name;
        final boolean rel = reliableMode;
        appendLog(getString(R.string.file_drop_delete_working) + " " + fn);
        pool.execute(() -> {
            try {
                String result = FileDropClient.delete(s, fn, FRAME_TIMEOUT, rel);
                appendLog(getString(R.string.file_drop_delete_result, result));
            } catch (Exception e) {
                appendLog("✗ " + getString(R.string.file_drop_error, e.getMessage()));
            } finally {
                deleting = false;
                main.post(() -> deleteBtn.setEnabled(true));
            }
        });
    }

    // ==================== 文件选择 ====================

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_PICK_FILE);
        } catch (Exception e) {
            toast(getString(R.string.web_load_fail));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_PICK_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                pickedUri = uri;
                pickedName = queryName(uri);
                pickedSize = querySize(uri);
                fileInfo.setText(getString(R.string.file_drop_file_fmt,
                        pickedName, humanSize(pickedSize)));
                updatePreview();
                appendLog(getString(R.string.dev_upload_file_picked, pickedName));
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private String queryName(Uri uri) {
        String name = null;
        Cursor c = getContentResolver().query(uri, null, null, null, null);
        if (c != null) {
            try {
                if (c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) name = c.getString(idx);
                }
            } catch (Exception ignored) {
            } finally {
                c.close();
            }
        }
        if (name == null || name.isEmpty()) {
            String[] parts = uri.toString().split("/");
            name = parts[parts.length - 1];
        }
        return name;
    }

    private long querySize(Uri uri) {
        long size = -1;
        Cursor c = getContentResolver().query(uri, null, null, null, null);
        if (c != null) {
            try {
                if (c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.SIZE);
                    if (idx >= 0) size = c.getLong(idx);
                }
            } catch (Exception ignored) {
            } finally {
                c.close();
            }
        }
        return size;
    }

    private byte[] readAll(Uri uri) throws Exception {
        InputStream is = getContentResolver().openInputStream(uri);
        if (is == null) throw new Exception("openInputStream null");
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

    private void updatePreview() {
        if (preview == null) return;
        if (pickedSize < 0) {
            preview.setText("");
            return;
        }
        int frames = (int) ((pickedSize + CHUNK - 1) / CHUNK);
        String clean = FileDropClient.sanitizeName(pickedName);
        preview.setText(getString(R.string.file_drop_preview,
                clean, frames, pickedSize > FileDropClient.MAX_FILE_SIZE));
    }

    // ==================== 发送 ====================

    private void startSend() {
        if (sending) return;
        if (pickedUri == null) {
            toast(getString(R.string.dev_upload_no_file));
            return;
        }
        DeviceSession s = session();
        if (s == null || !s.isAuthed()) {
            toast(getString(R.string.install_not_connected));
            return;
        }
        if (!s.canopusAvailable()) {
            toast(getString(R.string.file_drop_canopus_unready));
            return;
        }
        final byte[] bytes;
        try {
            bytes = readAll(pickedUri);
        } catch (Exception e) {
            toast(getString(R.string.dev_upload_read_fail, e.getMessage()));
            return;
        }
        if (bytes.length > FileDropClient.MAX_FILE_SIZE) {
            toast(getString(R.string.file_drop_too_big));
            return;
        }

        abort.set(false);
        sending = true;
        main.post(() -> {
            progressArea.setVisibility(View.VISIBLE);
            progressBar.setProgress(0);
            progressText.setText(getString(R.string.file_drop_progress, 0, 0, 0, 0));
            startBtn.setEnabled(false);
            abortBtn.setVisibility(View.VISIBLE);
        });

        final String name = pickedName;
        final boolean rel = reliableMode;
        final int spd = speed;
        final int[] lastLogPct = {-1};
        final String[] lastPhase = {""};
        pool.execute(() -> {
            try {
                appendLog(getString(R.string.file_drop_begin, name, bytes.length));
                FileDropClient.send(s, name, bytes, FRAME_TIMEOUT, abort, rel, spd,
                        (phase, sentBytes, totalBytes, sentFrames, totalFrames, detail) -> {
                            final int pct = totalBytes > 0 ? (int) (sentBytes * 100L / totalBytes) : 0;
                            // 进度条每次回调都刷新；日志按里程碑节流（每 10% 或 phase 变化记一条），
                            // 避免并发窗口下每帧收割都写日志导致日志区刷屏卡顿。异常阶段（resume/retry/
                            // unconfirmed/done/aborted）无论百分比都记一条，保证关键事件可见。
                            main.post(() -> {
                                progressBar.setProgress(pct);
                                progressText.setText(getString(R.string.file_drop_progress,
                                        sentBytes, totalBytes, sentFrames, totalFrames));
                            });
                            boolean phaseChanged = !phase.equals(lastPhase[0]);
                            boolean milestone = pct / 10 > lastLogPct[0] / 10;
                            boolean keyPhase = "resume".equals(phase) || "retry".equals(phase)
                                    || "unconfirmed".equals(phase) || "done".equals(phase)
                                    || "aborted".equals(phase);
                            if (phaseChanged || milestone || keyPhase) {
                                lastLogPct[0] = pct;
                                lastPhase[0] = phase;
                                String line = getString(R.string.file_drop_frame_log,
                                        phaseLabel(phase), sentFrames, totalFrames);
                                if (detail != null && !detail.isEmpty()) line += " · " + detail;
                                appendLog(line);
                            }
                        });
                final String doneMsg = getString(R.string.file_drop_done);
                appendLog("✓ " + doneMsg);
                main.post(() -> {
                    sending = false;
                    progressArea.setVisibility(View.GONE);
                    startBtn.setEnabled(true);
                    abortBtn.setVisibility(View.GONE);
                    toast(doneMsg);
                });
            } catch (CanopusClient.CanopusException e) {
                fail(getString(R.string.file_drop_error, e.code + ": " + e.getMessage()));
            } catch (Exception e) {
                fail(getString(R.string.file_drop_error, e.getMessage()));
            }
        });
    }

    /** 把线协议 phase 映射为中文标签（与 strings 里的阶段名一致）。 */
    private String phaseLabel(String phase) {
        if ("resume".equals(phase)) return getString(R.string.file_drop_phase_resume);
        if ("retry".equals(phase)) return getString(R.string.file_drop_phase_retry);
        if ("unconfirmed".equals(phase)) return getString(R.string.file_drop_phase_unconfirmed);
        if ("done".equals(phase)) return getString(R.string.file_drop_done);
        if ("aborted".equals(phase)) return getString(R.string.file_drop_aborting);
        if ("error".equals(phase)) return getString(R.string.file_drop_error, "");
        return phase; // sending 等保持原样
    }

    private void fail(final String msg) {
        appendLog("✗ " + msg);
        main.post(() -> {
            sending = false;
            progressArea.setVisibility(View.GONE);
            startBtn.setEnabled(true);
            abortBtn.setVisibility(View.GONE);
            toast(msg);
        });
    }

    /**
     * 追加一行日志：与「请求&日志」页的日志机制一致——HH:mm:ss 时间戳、400 行环形缓冲、
     * StringBuilder 重建（不再 getText().toString() 做 O(n²) 拼接）、自动滚动到底部。
     */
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

    /** 一键复制全部日志（所见即所得），与全屏日志「复制全部」一致。 */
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
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("file_drop_log", text));
        }
        toast(getString(R.string.log_copy_done, logLines.size()));
    }

    private static String humanSize(long bytes) {
        if (bytes < 0) return "?";
        if (bytes < 1024) return bytes + " B";
        int u = (int) (Math.log(bytes) / Math.log(1024));
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double v = bytes / Math.pow(1024, u);
        return String.format(java.util.Locale.US, "%.1f %s", v, units[u]);
    }
}

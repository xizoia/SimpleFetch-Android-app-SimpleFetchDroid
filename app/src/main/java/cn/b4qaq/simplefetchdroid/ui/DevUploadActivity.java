package cn.b4qaq.simplefetchdroid.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.eclipse.EternalClient;
import cn.b4qaq.simplefetchdroid.store.Prefs;

/**
 * 开发者模式 · 任意文件上传页。
 * 选择本地任意文件 + 指定设备端任意目录（uri），走 Eternal interconnect 的
 * UPLOAD_FILE 协议分片上传（首块覆盖、后续追加，单块 10KB / 10s 超时）。
 * 仅开发者模式可进入；纯黑开发者风格，不随主题换肤。
 */
public class DevUploadActivity extends BaseActivity {

    private static final int REQ_PICK_FILE = 3001;
    private static final int CHUNK = 10 * 1024;
    private static final long CHUNK_TIMEOUT = 10000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private Prefs prefs;
    private EternalClient client;

    private String selectedMac = "";
    private final List<String> targetMacs = new ArrayList<>();
    private final List<String> targetLabels = new ArrayList<>();

    private Uri pickedUri;
    private String pickedName = "";
    private volatile boolean cancelled = false;
    private volatile boolean pendingUpload = false;

    private TextView deviceCard, stateCard, fileInfo, uriPreview, logView, progressText;
    private ProgressBar progressBar;
    private View progressArea;
    private EditText dirInput, nameInput;
    private Button startBtn, cancelBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_dev_upload);
        prefs = new Prefs(this);
        if (!prefs.isDeveloperModeEnabled()) {
            Toast.makeText(this, R.string.dev_cmd_need_mode, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        deviceCard = findViewById(R.id.dev_upload_device);
        stateCard = findViewById(R.id.dev_upload_state);
        fileInfo = findViewById(R.id.dev_upload_file_info);
        uriPreview = findViewById(R.id.dev_upload_uri_preview);
        logView = findViewById(R.id.dev_upload_log);
        progressText = findViewById(R.id.dev_upload_progress_text);
        progressBar = findViewById(R.id.dev_upload_progress_bar);
        progressArea = findViewById(R.id.dev_upload_progress_area);
        dirInput = findViewById(R.id.dev_upload_dir);
        nameInput = findViewById(R.id.dev_upload_name);
        startBtn = findViewById(R.id.dev_upload_start);
        cancelBtn = findViewById(R.id.dev_upload_cancel);

        findViewById(R.id.dev_upload_back).setOnClickListener(v -> finish());
        deviceCard.setOnClickListener(v -> showDeviceDialog());
        findViewById(R.id.dev_upload_pick).setOnClickListener(v -> pickFile());
        startBtn.setOnClickListener(v -> onStartUpload());
        cancelBtn.setOnClickListener(v -> {
            cancelled = true;
            toast(getString(R.string.dev_upload_cancelling));
        });

        TextWatcher uriWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { updateUriPreview(); }
        };
        dirInput.addTextChangedListener(uriWatcher);
        nameInput.addTextChangedListener(uriWatcher);

        refreshTargets();
        rebindClient();
        updateUriPreview();
        appendLog(getString(R.string.dev_upload_ready_hint));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshTargets();
        rebindClient();
    }

    @Override
    protected void onDestroy() {
        if (client != null) client.setStateListener(null);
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
                            if (client != null) client.setStateListener(null);
                            client = null;
                            rebindClient();
                            toast(getString(R.string.install_target_changed, targetLabels.get(which)));
                            dialog.dismiss();
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void rebindClient() {
        if (selectedMac.isEmpty()) {
            stateCard.setText(R.string.dev_upload_no_device);
            deviceCard.setText(R.string.dev_upload_device_none);
            return;
        }
        deviceCard.setText(getString(R.string.dev_upload_device_fmt, selectedName(), selectedMac));
        EternalClient c = EternalClient.forDevice(selectedMac);
        if (c == null) return;
        client = c;
        c.setStateListener(state -> main.post(() -> {
            updateStateUi();
            if (state == EternalClient.STATE_READY && pendingUpload) {
                pendingUpload = false;
                startUploadWork();
            }
        }));
        c.ensureReadyFromBridge();
        updateStateUi();
    }

    private void updateStateUi() {
        DeviceSession s = MainActivity.getStaticSessionFor(selectedMac);
        if (s == null || !s.isAuthed()) {
            stateCard.setText(R.string.install_not_connected);
            return;
        }
        if (client != null && client.getState() == EternalClient.STATE_READY) {
            stateCard.setText(R.string.eternal_state_ready);
        } else {
            stateCard.setText(R.string.dev_upload_connect_hint);
        }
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
                fileInfo.setText(getString(R.string.dev_upload_file_fmt,
                        pickedName, humanSize(querySize(uri))));
                if (nameInput.getText().toString().trim().isEmpty() && pickedName != null) {
                    nameInput.setText(pickedName);
                }
                updateUriPreview();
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

    // ==================== 目标路径 ====================

    private String buildUri() {
        String dir = dirInput.getText().toString().trim();
        if (dir.isEmpty()) dir = getString(R.string.dev_upload_dir_default);
        if (!dir.endsWith("/")) dir = dir + "/";
        String name = nameInput.getText().toString().trim();
        if (name.isEmpty()) name = pickedName;
        if (name == null || name.isEmpty()) return null;
        return dir + name;
    }

    private void updateUriPreview() {
        if (uriPreview == null) return;
        String uri = buildUri();
        uriPreview.setText(getString(R.string.dev_upload_uri_preview,
                uri == null ? getString(R.string.dev_upload_uri_none) : uri));
    }

    // ==================== 上传 ====================

    private void onStartUpload() {
        if (pickedUri == null) {
            toast(getString(R.string.dev_upload_no_file));
            return;
        }
        String uri = buildUri();
        if (uri == null) {
            toast(getString(R.string.dev_upload_no_name));
            return;
        }
        if (selectedMac.isEmpty()) {
            toast(getString(R.string.install_not_connected));
            return;
        }
        if (client == null) client = EternalClient.forDevice(selectedMac);
        if (client == null) return;
        if (client.getState() != EternalClient.STATE_READY) {
            pendingUpload = true;
            client.ensureReadyFromBridge();
            if (client.getState() != EternalClient.STATE_READY) {
                client.connect();
                toast(getString(R.string.dev_upload_connecting));
            }
            return;
        }
        startUploadWork();
    }

    private void startUploadWork() {
        cancelled = false;
        main.post(() -> {
            progressArea.setVisibility(View.VISIBLE);
            progressBar.setProgress(0);
            progressText.setText(getString(R.string.dev_upload_progress, 0, 0));
            startBtn.setEnabled(false);
            cancelBtn.setVisibility(View.VISIBLE);
        });
        pool.execute(() -> {
            final String uri = buildUri();
            byte[] bytes;
            try {
                bytes = readAll(pickedUri);
            } catch (Exception e) {
                fail(getString(R.string.dev_upload_read_fail, e.getMessage()));
                return;
            }
            final int total = Math.max(1, (bytes.length + CHUNK - 1) / CHUNK);
            appendLog(getString(R.string.dev_upload_begin, uri, bytes.length, total));
            for (int i = 0; i < total; i++) {
                if (cancelled) { finishCancel(); return; }
                final int idx = i;
                try {
                    byte[] part = new byte[Math.min(CHUNK, bytes.length - i * CHUNK)];
                    System.arraycopy(bytes, i * CHUNK, part, 0, part.length);
                    String b64 = Base64.encodeToString(part, Base64.NO_WRAP);
                    JSONObject d = new JSONObject();
                    d.put("uri", uri);
                    d.put("data", b64);
                    d.put("append", idx > 0);
                    final boolean[] done = {false};
                    final String[] err = {null};
                    client.uploadFile(d, CHUNK_TIMEOUT, (ok, st, data) -> {
                        synchronized (done) {
                            done[0] = true;
                            if (!ok) err[0] = st;
                            done.notifyAll();
                        }
                    });
                    synchronized (done) {
                        long deadline = System.currentTimeMillis() + CHUNK_TIMEOUT;
                        while (!done[0] && System.currentTimeMillis() < deadline) {
                            if (cancelled) { finishCancel(); return; }
                            try { done.wait(200); } catch (InterruptedException ie) { return; }
                        }
                        if (!done[0] && err[0] == null) err[0] = getString(R.string.eternal_bg_chunk_timeout);
                    }
                    if (err[0] != null) {
                        fail(getString(R.string.dev_upload_block_fail, idx + 1, total, err[0]));
                        return;
                    }
                    final int doneBlocks = idx + 1;
                    main.post(() -> {
                        progressText.setText(getString(R.string.dev_upload_progress, doneBlocks, total));
                        progressBar.setProgress((int) (doneBlocks * 100L / total));
                    });
                    if (idx == 0 || idx == total - 1 || idx % 10 == 9) {
                        appendLog(getString(R.string.dev_upload_block_ok, idx + 1, total));
                    }
                } catch (Exception e) {
                    fail(getString(R.string.dev_upload_block_fail, idx + 1, total, e.getMessage()));
                    return;
                }
            }
            final int blocks = total;
            main.post(() -> {
                progressArea.setVisibility(View.GONE);
                startBtn.setEnabled(true);
                cancelBtn.setVisibility(View.GONE);
                toast(getString(R.string.dev_upload_done, blocks));
            });
            appendLog(getString(R.string.dev_upload_done, blocks));
        });
    }

    private void fail(final String msg) {
        appendLog("✗ " + msg);
        main.post(() -> {
            progressArea.setVisibility(View.GONE);
            startBtn.setEnabled(true);
            cancelBtn.setVisibility(View.GONE);
            toast(msg);
        });
    }

    private void finishCancel() {
        appendLog(getString(R.string.dev_upload_cancelled));
        main.post(() -> {
            progressArea.setVisibility(View.GONE);
            startBtn.setEnabled(true);
            cancelBtn.setVisibility(View.GONE);
        });
    }

    private void appendLog(final String line) {
        main.post(() -> {
            if (logView == null || isFinishing() || isDestroyed()) return;
            String cur = logView.getText().toString();
            logView.setText((cur.isEmpty() ? "" : cur + "\n") + line);
        });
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

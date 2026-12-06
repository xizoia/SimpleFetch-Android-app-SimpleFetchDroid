package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.content.ContentValues;
import android.text.method.ScrollingMovementMethod;
import android.view.View;
import android.widget.ImageView;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import cn.b4qaq.simplefetchdroid.R;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import cn.b4qaq.simplefetchdroid.BuildConfig;
import cn.b4qaq.simplefetchdroid.util.BandLogger;
import cn.b4qaq.simplefetchdroid.util.CrashReporter;

/**
 * 「日志」页：读取本应用闪退日志、应用日志并保存到「下载」或分享。
 * 闪退日志来自 {@link CrashReporter} 写入的崩溃文件 + 自身进程 logcat；
 * 应用日志为本应用信息 + 自身进程 logcat。
 */
public class LogsActivity extends BaseActivity {

    /** 由闪退提醒弹窗传入：打开后自动读取闪退日志。 */
    public static final String EXTRA_AUTO_READ_CRASH = "auto_read_crash";
    /** 由闪退提醒弹窗传入：读取后自动弹出系统分享面板。 */
    public static final String EXTRA_AUTO_SHARE = "auto_share";

    private TextView logView;
    private TextView logStatus;
    /** 最近一次保存得到的 MediaStore URI，供「分享」复用。 */
    private Uri lastSavedUri;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_logs);

        logView = findViewById(R.id.log_view);
        logView.setMovementMethod(new ScrollingMovementMethod());
        logStatus = findViewById(R.id.log_status);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_read_crash).setOnClickListener(v -> readCrashLogs());
        findViewById(R.id.btn_read_app).setOnClickListener(v -> readAppLogs());
        findViewById(R.id.btn_read_band).setOnClickListener(v -> readBandLogs());
        findViewById(R.id.btn_clear_all).setOnClickListener(v -> clearAllLogs());
        findViewById(R.id.btn_save).setOnClickListener(v -> saveLogs());
        findViewById(R.id.btn_share).setOnClickListener(v -> shareLogs());

        // 闪退提醒弹窗的三个按钮：「读取并分享日志」自动读取 + 分享；「查看日志」仅自动读取
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_AUTO_READ_CRASH, false)) {
            logView.postDelayed(() -> {
                if (isFinishing()) return;
                readCrashLogs();
                if (getIntent().getBooleanExtra(EXTRA_AUTO_SHARE, false)) {
                    logView.postDelayed(this::shareLogs, 300);
                }
            }, 250);
        }
    }

    // ==================== 读取 ====================

    /** 闪退日志：崩溃文件（按时间倒序）+ 自身进程实时 logcat。 */
    private void readCrashLogs() {
        StringBuilder sb = new StringBuilder();
        sb.append("========== 闪退日志（Crash）==========\n");
        File dir = CrashReporter.crashDir(this);
        File[] files = dir.listFiles((d, name) -> name.startsWith("crash_") && name.endsWith(".log"));
        if (files == null || files.length == 0) {
            sb.append("\n").append(getString(R.string.log_crash_none)).append('\n');
        } else {
            List<File> sorted = new ArrayList<>(Arrays.asList(files));
            sorted.sort((a, b) -> b.getName().compareTo(a.getName())); // 新 → 旧
            for (File f : sorted) {
                sb.append("\n----- ").append(f.getName()).append(" -----\n");
                sb.append(readFile(f));
            }
        }
        sb.append("\n========== 本进程运行日志（logcat）==========\n");
        sb.append(runLogcat(true));
        showLog(sb.toString(), R.string.log_ready_crash);
    }

    /** 应用日志：仅本应用信息 + 自身进程 logcat（用于报告 bug）。 */
    private void readAppLogs() {
        StringBuilder sb = new StringBuilder();
        sb.append("========== 应用日志（App）==========\n");
        sb.append("应用      : ").append(BuildConfig.APPLICATION_ID)
                .append("  v").append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        sb.append("\n========== 本进程日志（logcat）==========\n");
        sb.append(runLogcat(true));
        showLog(sb.toString(), R.string.log_ready_app);
    }

    /** 手环日志：读取持久化的手环通信记录文件（连接 / 会话 / 认证 / 桥接等）。 */
    private void readBandLogs() {
        String content = BandLogger.read(this);
        if (content.isEmpty()) {
            showLog(getString(R.string.log_band_empty), R.string.log_band_empty);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("========== 手环日志（Band）==========\n");
        sb.append("文件：").append(BandLogger.file(this).getAbsolutePath()).append('\n');
        sb.append("（连接设备后自动记录；可在「下载」中保存）\n\n");
        sb.append(content);
        showLog(sb.toString(), R.string.log_ready_band);
    }

    /** 清空手环日志：仅清空持久化记录文件，当前展示内容同步置空。 */
    private void clearBandLogs() {
        BandLogger.clear(this);
        logView.setText("");
        logStatus.setText(R.string.log_cleared);
        Toast.makeText(this, R.string.log_cleared, Toast.LENGTH_SHORT).show();
    }

    /** 清空所有日志文件：手环日志（BandLogger）+ 闪退日志（CrashReporter），并清空当前展示。 */
    private void clearAllLogs() {
        BandLogger.clear(this);
        CrashReporter.clearAll(this);
        logView.setText("");
        logStatus.setText(R.string.log_cleared_all);
        Toast.makeText(this, R.string.log_cleared_all, Toast.LENGTH_SHORT).show();
    }

    // ==================== 展示 ====================

    private void showLog(String text, int statusRes) {
        logView.setText(text);
        logView.scrollTo(0, 0);
        logStatus.setText(statusRes);
    }

    // ==================== 保存 / 分享 ====================

    /** 保存到「下载」目录（MediaStore，无需存储权限，用户可在下载管理中找到）。 */
    private void saveLogs() {
        String text = logView.getText().toString();
        if (text.isEmpty() || text.equals(getString(R.string.log_empty))) {
            Toast.makeText(this, R.string.log_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String name = "SimpleFetchDroid_log_" + ts + ".txt";
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
        cv.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        }
        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) {
            Toast.makeText(this, "保存失败：无法创建文件", Toast.LENGTH_LONG).show();
            return;
        }
        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
            os.write(text.getBytes(StandardCharsets.UTF_8));
            lastSavedUri = uri;
            Toast.makeText(this, getString(R.string.log_saved, name), Toast.LENGTH_LONG).show();
            logStatus.setText(getString(R.string.log_saved, name));
        } catch (IOException e) {
            Toast.makeText(this, getString(R.string.log_read_fail, e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    /** 分享最近一次保存的日志；若尚未保存，则先保存再分享。 */
    private void shareLogs() {
        if (lastSavedUri == null) {
            saveLogs();
            if (lastSavedUri == null) return;
        }
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_STREAM, lastSavedUri);
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(share, getString(R.string.log_share_title)));
    }

    // ==================== 工具 ====================

    private String runLogcat(boolean ownPidOnly) {
        List<String> cmd = new ArrayList<>();
        cmd.add("logcat");
        cmd.add("-d");
        cmd.add("-v");
        cmd.add("time");
        if (ownPidOnly) {
            cmd.add("--pid");
            cmd.add(String.valueOf(android.os.Process.myPid()));
        }
        String out = runProcess(cmd.toArray(new String[0]));
        return out.isEmpty() ? "（无日志，或系统未授权读取本应用日志）\n" : out;
    }

    private String runProcess(String[] cmd) {
        try {
            Process p = Runtime.getRuntime().exec(cmd);
            StringWriter sw = new StringWriter();
            try (InputStream is = p.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) {
                    sw.write(new String(buf, 0, n, StandardCharsets.UTF_8));
                }
            }
            p.waitFor();
            return sw.toString();
        } catch (Exception e) {
            return "执行失败: " + e.getMessage() + "\n";
        }
    }

    private String readFile(File f) {
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (IOException e) {
            return "读取失败: " + e.getMessage() + "\n";
        }
    }
}

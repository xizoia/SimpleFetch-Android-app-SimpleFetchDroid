package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.device.DeviceLogArchive;
import cn.b4qaq.simplefetchdroid.device.DeviceLogFileProvider;
import cn.b4qaq.simplefetchdroid.device.DeviceLogPull;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;

/**
 * 设备日志拉取页（与 SF Next 同协议），入口位于设置页。
 * 导出请求 → 设备经 CH_DATA(MASS) 反向推送分片 → 校验拼装 → 保存归档并解包 tmp.log。
 */
public final class DeviceLogActivity extends Activity {

    private Button btnPull;
    private TextView tvStatus;
    private ProgressBar pbPull;
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_device_log);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        btnPull = findViewById(R.id.btn_pull);
        tvStatus = findViewById(R.id.tv_status);
        pbPull = findViewById(R.id.pb_pull);
        list = findViewById(R.id.log_file_list);
        btnPull.setOnClickListener(v -> {
            if (DeviceLogPull.isActive()) {
                DeviceLogPull.cancel();
            } else {
                startPull();
            }
        });
        refreshList();
    }

    @Override
    protected void onDestroy() {
        if (DeviceLogPull.isActive()) DeviceLogPull.cancel();
        super.onDestroy();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private File dir() {
        File d = new File(getFilesDir(), "device_logs");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private void startPull() {
        DeviceSession session = MainActivity.getStaticSession();
        if (session == null || !session.isAuthed()) {
            toast("请先连接手环后再拉取设备日志");
            return;
        }
        btnPull.setText("取消拉取");
        tvStatus.setText("已发送导出请求，等待手环应答…（未应答将自动重发）");
        pbPull.setVisibility(View.VISIBLE);
        pbPull.setProgress(0);
        DeviceLogPull.start(session, new DeviceLogPull.Callback() {
            @Override
            public void onStage(String stage) {
                tvStatus.setText(stage);
            }

            @Override
            public void onProgress(double progress, String fileName, int currentPart, int totalParts) {
                pbPull.setProgress((int) (progress * 100));
                tvStatus.setText("传输中 " + currentPart + "/" + totalParts + " · " + fileName);
            }

            @Override
            public void onComplete(byte[] archive, String fileName) {
                btnPull.setText("拉取设备日志");
                pbPull.setVisibility(View.GONE);
                List<File> saved = saveArchive(archive, fileName);
                refreshList();
                StringBuilder names = new StringBuilder();
                for (File f : saved) {
                    if (names.length() > 0) names.append("、");
                    names.append(f.getName());
                }
                tvStatus.setText("已完成：" + names);
                toast("设备日志已保存（" + saved.size() + " 个文件）");
            }

            @Override
            public void onError(String message) {
                btnPull.setText("拉取设备日志");
                pbPull.setVisibility(View.GONE);
                tvStatus.setText("失败：" + message);
                toast(message);
            }
        });
    }

    private List<File> saveArchive(byte[] archive, String deviceName) {
        List<File> out = new ArrayList<>();
        try {
            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            String safe = deviceName == null ? "" : deviceName.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_");
            if (safe.length() > 60) safe = safe.substring(0, 60);
            String base = "device-" + ts + (safe.isEmpty() ? "" : "-" + safe);
            String lower = safe.toLowerCase(Locale.US);
            boolean hasExt = lower.endsWith(".tar.gz") || lower.endsWith(".tgz")
                    || lower.endsWith(".zip") || lower.endsWith(".gz");
            File file = new File(dir(), hasExt ? base : base + ".tar.gz");
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(archive);
            }
            out.add(file);
            byte[] tmp = DeviceLogArchive.extractCurrentDeviceLog(archive);
            if (tmp != null) {
                String stem = file.getName().replaceFirst("\\.(tar\\.gz|tgz|zip|gz)$", "");
                File logFile = new File(dir(), stem + "-tmp.log");
                try (FileOutputStream fos = new FileOutputStream(logFile)) {
                    fos.write(tmp);
                }
                out.add(logFile);
            }
        } catch (Exception e) {
            Toast.makeText(this, "保存日志失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
        return out;
    }

    private void refreshList() {
        list.removeAllViews();
        File[] arr = dir().listFiles();
        if (arr == null) arr = new File[0];
        List<File> files = new ArrayList<>(Arrays.asList(arr));
        files.sort(Comparator.comparingLong(File::lastModified).reversed());
        if (files.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无已拉取的日志");
            empty.setTextColor(getColor(R.color.md_on_surface_variant));
            empty.setTextSize(13);
            empty.setPadding(0, dp(8), 0, dp(8));
            list.addView(empty);
            return;
        }
        for (File f : files) {
            list.addView(itemView(f));
        }
    }

    private View itemView(File file) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setTag("card");
        card.setBackgroundResource(R.drawable.card_bg);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(10);
        card.setLayoutParams(cp);
        int pad = dp(14);
        card.setPadding(pad, pad, pad, pad);

        TextView name = new TextView(this);
        name.setText(file.getName());
        name.setTextColor(getColor(R.color.md_on_surface));
        name.setTextSize(14);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        card.addView(name);

        TextView meta = new TextView(this);
        meta.setText(String.format(Locale.US, "%.1f KB", file.length() / 1024.0));
        meta.setTextColor(getColor(R.color.md_on_surface_variant));
        meta.setTextSize(12);
        card.addView(meta);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.START);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ap.topMargin = dp(8);
        actions.setLayoutParams(ap);
        actions.addView(action("分享", v -> share(file)));
        actions.addView(action("复制到下载", v -> {
            if (copyToDownloads(file)) toast("已复制到 Download：" + file.getName());
            else toast("复制失败，请重试");
        }));
        actions.addView(action("删除", v -> {
            if (file.delete()) {
                refreshList();
                toast("已删除：" + file.getName());
            }
        }));
        card.addView(actions);
        return card;
    }

    private TextView action(String label, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(getColor(R.color.md_primary));
        tv.setTextSize(13);
        int pad = dp(8);
        tv.setPadding(pad, dp(4), pad, dp(4));
        tv.setOnClickListener(click);
        return tv;
    }

    private void share(File file) {
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(DeviceLogFileProvider.getTypeFor(file.getName()));
            intent.putExtra(Intent.EXTRA_STREAM, DeviceLogFileProvider.uriFor(file));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "分享设备日志"));
        } catch (Exception e) {
            toast("分享失败：" + e.getMessage());
        }
    }

    /** 复制到系统 Download 目录，原文件保留在应用列表中。 */
    private boolean copyToDownloads(File file) {
        try {
            Uri uri;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, file.getName());
                cv.put(MediaStore.Downloads.MIME_TYPE, DeviceLogFileProvider.getTypeFor(file.getName()));
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return false;
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (!dir.exists() && !dir.mkdirs()) return false;
                try (FileOutputStream out = new FileOutputStream(new File(dir, file.getName()));
                     FileInputStream in = new FileInputStream(file)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                return true;
            }
            try (android.os.ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "w");
                 FileOutputStream out = new FileOutputStream(pfd.getFileDescriptor());
                 FileInputStream in = new FileInputStream(file)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return true;
        } catch (Exception e) {
            android.util.Log.w("DeviceLogActivity", "复制到 Download 失败: " + e.getMessage());
            return false;
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}

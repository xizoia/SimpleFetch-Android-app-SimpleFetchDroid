package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import cn.b4qaq.simplefetchdroid.R;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 内置文件选择器：直接定位到 {@link #EXTRA_ROOT}（默认 /Download/wearablelog），
 * 列出该目录下的文件 / 子目录，供 AuthKey 提取器选择日志 / 数据库文件。
 * 选中文件后通过 {@link #EXTRA_RESULT_URI} 回传 {@code file://} Uri 给 {@link WebActivity}，
 * 由其转交 WebView 的文件选择器回调。Android 11+ 需「管理所有文件」权限
 * （未授予即直接打开系统权限授予页）；Android 7-10 需 READ_EXTERNAL_STORAGE；
 * 若仍无法访问目录，底部「系统文件选择器」走 SAF 兜底。
 */
public class FilePickerActivity extends BaseActivity {

    public static final String EXTRA_ROOT = "extra_root";
    public static final String EXTRA_RESULT_URI = "extra_result_uri";

    private static final int REQ_SAF = 2001;
    private static final int REQ_STORAGE_PERM = 2002;

    private boolean firstResume = true;     // 跳过进入后首次 onResume 的权限回检
    private boolean pendingAllFiles = false; // 已拉起「管理所有文件」权限授予页，等待返回

    private static final String DEFAULT_ROOT =
            Environment.getExternalStorageDirectory() + "/Download/wearablelog";

    private File currentDir;
    private ListView listView;
    private TextView emptyView;
    private TextView pathView;
    private TextView titleView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_file_picker);

        String root = getIntent().getStringExtra(EXTRA_ROOT);
        if (root == null || root.isEmpty()) root = DEFAULT_ROOT;
        currentDir = new File(root);

        listView = findViewById(R.id.fp_list);
        emptyView = findViewById(R.id.fp_empty);
        pathView = findViewById(R.id.fp_path);
        titleView = findViewById(R.id.fp_title);

        ImageButton close = findViewById(R.id.fp_close);
        Button up = findViewById(R.id.fp_up);
        Button system = findViewById(R.id.fp_system);

        close.setOnClickListener(v -> finish());
        up.setOnClickListener(v -> goUp());
        system.setOnClickListener(v -> launchSaf());

        listView.setOnItemClickListener(this::onItemClick);

        // 进入即检测访问权限：无权限直接打开「管理所有文件」权限授予页
        ensureAccess();
    }

    /**
     * 检测访问 /Download/wearablelog 所需权限：
     * - Android 11（R, API 30）及以上：需要「管理所有文件」权限（MANAGE_EXTERNAL_STORAGE），
     *   未授予则直接打开系统权限授予页，返回后由 onResume 回检。
     * - Android 7-10：需 READ_EXTERNAL_STORAGE，未授予则弹系统授权框。
     * - 已授权：直接列目录。
     */
    private void ensureAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) {
                loadList();
            } else {
                pendingAllFiles = true;
                Toast.makeText(this, R.string.picker_perm_allfiles, Toast.LENGTH_LONG).show();
                openAllFilesSettings();
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_STORAGE_PERM);
        } else {
            loadList();
        }
    }

    /** 打开「管理所有文件」权限授予页（指向本应用）。 */
    private void openAllFilesSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (android.content.ActivityNotFoundException e) {
            // 极少数 ROM 无此页：回退到应用详情设置页
            try {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (android.content.ActivityNotFoundException e2) {
                Toast.makeText(this, R.string.picker_perm_denied_allfiles, Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 跳过进入后首次 onResume（此时尚未从权限页返回）
        if (firstResume) {
            firstResume = false;
            return;
        }
        // 从「管理所有文件」权限授予页返回后，回检授权状态
        if (pendingAllFiles && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingAllFiles = false;
            if (Environment.isExternalStorageManager()) {
                loadList();
            } else {
                // 仍未授予：提示并保留系统文件选择器兜底
                Toast.makeText(this, R.string.picker_perm_denied_allfiles, Toast.LENGTH_LONG).show();
            }
        }
    }

    private void goUp() {
        File parent = currentDir.getParentFile();
        if (parent != null && !parent.getAbsolutePath().equals(currentDir.getAbsolutePath())) {
            currentDir = parent;
            loadList();
        } else {
            Toast.makeText(this, R.string.picker_up, Toast.LENGTH_SHORT).show();
        }
    }

    private void loadList() {
        pathView.setText(currentDir.getAbsolutePath());
        titleView.setText(currentDir.getName().isEmpty() ? "/" : currentDir.getName());

        File[] files = currentDir.listFiles();
        List<File> dirs = new ArrayList<>();
        List<File> regular = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) dirs.add(f);
                else if (f.isFile()) regular.add(f);
            }
        }
        // 目录在前、文件在后；各自按修改时间倒序（最新的排前面）
        Comparator<File> byTime = (a, b) -> Long.compare(b.lastModified(), a.lastModified());
        dirs.sort(byTime);
        regular.sort(byTime);
        List<File> all = new ArrayList<>(dirs);
        all.addAll(regular);

        // 最新文件（用于蓝色背景提示「最新」）
        final File latestFile = regular.isEmpty() ? null : regular.get(0);

        if (all.isEmpty()) {
            listView.setVisibility(View.GONE);
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
            listView.setVisibility(View.VISIBLE);
            listView.setAdapter(new ArrayAdapter<File>(this, R.layout.item_file_picker, R.id.fp_item_name, all) {
                @Override
                public View getView(int position, View convertView, android.view.ViewGroup parent) {
                    View v = super.getView(position, convertView, parent);
                    File f = getItem(position);
                    TextView icon = v.findViewById(R.id.fp_item_icon);
                    TextView meta = v.findViewById(R.id.fp_item_meta);
                    boolean isLatest = latestFile != null && f != null && !f.isDirectory()
                            && latestFile.equals(f);
                    if (f != null && f.isDirectory()) {
                        icon.setText("📁");
                        meta.setText("");
                        v.setBackgroundResource(0);
                    } else {
                        icon.setText("📄");
                        if (isLatest) {
                            meta.setText("最新 · " + humanSize(f.length()));
                            v.setBackgroundResource(R.drawable.fp_item_latest);
                        } else {
                            meta.setText(f != null ? humanSize(f.length()) : "");
                            v.setBackgroundResource(0);
                        }
                    }
                    return v;
                }
            });
        }
    }

    private void onItemClick(AdapterView<?> parent, View view, int position, long id) {
        File f = (File) parent.getItemAtPosition(position);
        if (f == null) return;
        if (f.isDirectory()) {
            currentDir = f;
            loadList();
        } else {
            returnUri(Uri.fromFile(f));
        }
    }

    private void launchSaf() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_SAF);
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, R.string.web_load_fail, Toast.LENGTH_SHORT).show();
        }
    }

    private void returnUri(Uri uri) {
        Intent result = new Intent();
        result.putExtra(EXTRA_RESULT_URI, uri.toString());
        setResult(RESULT_OK, result);
        finish();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_STORAGE_PERM) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                Toast.makeText(this, R.string.picker_perm_rationale, Toast.LENGTH_LONG).show();
            }
            loadList();
        } else {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_SAF) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                returnUri(data.getData());
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        int u = (int) (Math.log(bytes) / Math.log(1024));
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double v = bytes / Math.pow(1024, u);
        return String.format(java.util.Locale.US, "%.1f %s", v, units[u]);
    }
}

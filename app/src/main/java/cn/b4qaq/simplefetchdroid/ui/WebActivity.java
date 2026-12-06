package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import cn.b4qaq.simplefetchdroid.R;

/**
 * 应用内 WebView 页：用于「获取 AuthKey」流程。
 * - 先加载语雀教程（远程 URL），底部显示「我已阅读教程并完成操作」；
 * - 点击后切到本地 AuthKey 提取器（assets 中的 HTML，含文件选择区）；
 * - 文件选择通过 {@link WebChromeClient#onShowFileChooser} 走系统选择器，
 *   并在 Android 12 及以下先申请存储权限以便访问日志 / 数据库文件。
 */
public class WebActivity extends BaseActivity {

    public static final String EXTRA_URL = "extra_url";
    public static final String EXTRA_ASSET = "extra_asset";
    public static final String EXTRA_TITLE = "extra_title";
    public static final String EXTRA_SHOW_DONE = "extra_show_done";
    public static final String EXTRA_DONE_ASSET = "extra_done_asset";
    /** 提取器页「我已完成读取选项」读取剪贴板 AuthKey 成功后回传给调用方。 */
    public static final String EXTRA_AUTHKEY = "extra_authkey";

    private static final int REQ_FILE_CHOOSER = 1001;
    private static final int REQ_BUILTIN_PICKER = 1002;
    private static final int REQ_STORAGE_PERM = 1003;

    /** 内置文件选择器默认定位目录。 */
    private static final String WEARABLELOG_DIR =
            android.os.Environment.getExternalStorageDirectory() + "/Download/wearablelog";

    private WebView webView;
    private ProgressBar progress;
    private LinearLayout bottomBar;
    private ValueCallback<Uri[]> uploadCallback;

    /** 点击「完成」后要加载的本地 assets 路径。 */
    private String doneAsset;
    /** 当前是否处于「本地提取器」阶段（用于判断是否需要在文件选择前申请存储权限）。 */
    private boolean onLocalExtractor;

    /** 底部按钮：教程阶段「我已阅读教程并完成操作」/ 提取器阶段「我已完成读取选项」。 */
    private Button doneBtn;
    private Button doneReadBtn;

    /** 进入提取器页 5 秒后才允许点击「我已完成读取选项」，避免误操作。 */
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable enableDoneRead = () -> {
        if (doneReadBtn != null) {
            doneReadBtn.setEnabled(true);
            doneReadBtn.setAlpha(1f);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_web);

        webView = findViewById(R.id.web_view);
        progress = findViewById(R.id.web_progress);
        bottomBar = findViewById(R.id.web_bottom_bar);
        TextView titleView = findViewById(R.id.web_title);
        ImageButton back = findViewById(R.id.web_back);
        doneBtn = findViewById(R.id.web_done);
        doneReadBtn = findViewById(R.id.web_done_read);

        String title = getIntent().getStringExtra(EXTRA_TITLE);
        if (title != null && !title.isEmpty()) {
            titleView.setText(title);
        }
        doneAsset = getIntent().getStringExtra(EXTRA_DONE_ASSET);

        back.setOnClickListener(v -> finish());
        doneBtn.setOnClickListener(v -> openLocalExtractor());
        doneReadBtn.setOnClickListener(v -> readClipboardKeyAndReturn());

        boolean showDone = getIntent().getBooleanExtra(EXTRA_SHOW_DONE, false);
        bottomBar.setVisibility(showDone ? android.view.View.VISIBLE : android.view.View.GONE);

        configureWebView();

        // 优先加载本地 assets；否则加载远程 URL
        String asset = getIntent().getStringExtra(EXTRA_ASSET);
        String url = getIntent().getStringExtra(EXTRA_URL);
        if (asset != null && !asset.isEmpty()) {
            loadLocalAsset(asset);
        } else if (url != null && !url.isEmpty()) {
            webView.loadUrl(url);
        }
    }

    private void configureWebView() {
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        // 允许 file:// 页面（assets 中的提取器）读取外部存储选中的 file:// 文件
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setAllowUniversalAccessFromFileURLs(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        // 伪装为 Chrome 移动端 UA，避免部分站点（如语雀）对 WebView 的拦截 / 强制跳转浏览器
        ws.setUserAgentString("Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                view.loadUrl(url);
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    view.loadUrl(request.getUrl().toString());
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                progress.setVisibility(android.view.View.VISIBLE);
                progress.setProgress(0);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progress.setVisibility(android.view.View.GONE);
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                if (!onLocalExtractor) {
                    Toast.makeText(WebActivity.this, R.string.web_load_fail, Toast.LENGTH_SHORT).show();
                }
                progress.setVisibility(android.view.View.GONE);
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progress.getVisibility() == android.view.View.VISIBLE) {
                    progress.setProgress(newProgress);
                }
            }

            @Override
            public boolean onShowFileChooser(WebView wv, ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams fileChooserParams) {
                if (uploadCallback != null) {
                    uploadCallback.onReceiveValue(null);
                    uploadCallback = null;
                }
                uploadCallback = filePathCallback;
                if (onLocalExtractor) {
                    // 提取器页：转内置文件选择器，直接定位到 /Download/wearablelog
                    Intent fp = new Intent(WebActivity.this, FilePickerActivity.class);
                    fp.putExtra(FilePickerActivity.EXTRA_ROOT, WEARABLELOG_DIR);
                    startActivityForResult(fp, REQ_BUILTIN_PICKER);
                } else {
                    // 其他情况（理论上教程页无文件输入）：走系统选择器
                    ensureStoragePermissionThenPick(fileChooserParams);
                }
                return true;
            }
        });
    }

    /** 点击底部「完成」：切到本地 AuthKey 提取器，并切换底部按钮为「我已完成读取选项」。 */
    private void openLocalExtractor() {
        doneBtn.setVisibility(android.view.View.GONE);
        if (doneAsset != null && !doneAsset.isEmpty()) {
            loadLocalAsset(doneAsset);
        }
        // 显示「我已完成读取选项」：点击后读取剪贴板 AuthKey 并回传；进入页面 5 秒后才可点击
        bottomBar.setVisibility(android.view.View.VISIBLE);
        doneReadBtn.setVisibility(android.view.View.VISIBLE);
        doneReadBtn.setEnabled(false);
        doneReadBtn.setAlpha(0.5f);
        uiHandler.removeCallbacks(enableDoneRead);
        uiHandler.postDelayed(enableDoneRead, 5000);
        Toast.makeText(this, R.string.web_done_read_hint, Toast.LENGTH_SHORT).show();
    }

    /** 「我已完成读取选项」：读取剪贴板 AuthKey，校验 32 位十六进制后回传给连接页。 */
    private void readClipboardKeyAndReturn() {
        String raw = readClipboardText();
        if (raw == null) {
            Toast.makeText(this, R.string.web_clipboard_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String key = raw.trim().replaceAll("0[xX]", ""); // 允许可选的 0x 前缀
        if (key.matches("[0-9a-fA-F]{32}")) {
            Intent result = new Intent();
            result.putExtra(EXTRA_AUTHKEY, key);
            setResult(RESULT_OK, result);
            finish();
        } else {
            Toast.makeText(this, R.string.authkey_clipboard_error, Toast.LENGTH_LONG).show();
        }
    }

    /** 读取系统剪贴板纯文本（失败 / 为空返回 null）。 */
    private String readClipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) return null;
            CharSequence text = cd.getItemAt(0).getText();
            return text == null ? null : text.toString();
        } catch (Throwable e) {
            return null;
        }
    }

    private void loadLocalAsset(String asset) {
        onLocalExtractor = true;
        // 进入提取器即申请存储权限（供文件选择使用）
        ensureStoragePermissionIfNeeded();
        webView.loadUrl("file:///android_asset/" + asset);
    }

    // ==================== 存储权限 ====================

    /** 仅当处于本地提取器阶段、且系统版本 < 13 时申请存储权限（更高版本走 SAF 选择器，无需权限）。 */
    private void ensureStoragePermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_STORAGE_PERM);
    }

    /** 文件选择前：< 13 先申请权限再弹选择器；>= 13 直接弹系统选择器。 */
    private void ensureStoragePermissionThenPick(WebChromeClient.FileChooserParams params) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            launchFileChooser(params);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            pendingChooserParams = params;
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_STORAGE_PERM);
            return;
        }
        launchFileChooser(params);
    }

    private WebChromeClient.FileChooserParams pendingChooserParams;

    private void launchFileChooser(WebChromeClient.FileChooserParams params) {
        Intent intent;
        try {
            intent = params.createIntent();
        } catch (Throwable t) {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_FILE_CHOOSER);
        } catch (android.content.ActivityNotFoundException e) {
            if (uploadCallback != null) {
                uploadCallback.onReceiveValue(null);
                uploadCallback = null;
            }
            Toast.makeText(this, R.string.web_load_fail, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_STORAGE_PERM) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted && onLocalExtractor) {
                Toast.makeText(this, R.string.web_perm_denied, Toast.LENGTH_LONG).show();
            }
            if (pendingChooserParams != null) {
                WebChromeClient.FileChooserParams p = pendingChooserParams;
                pendingChooserParams = null;
                launchFileChooser(p);
            }
        } else {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE_CHOOSER) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                Uri uri = data.getData();
                if (uri != null) {
                    results = new Uri[]{uri};
                }
            }
            if (uploadCallback != null) {
                uploadCallback.onReceiveValue(results);
                uploadCallback = null;
            }
            return;
        }
        if (requestCode == REQ_BUILTIN_PICKER) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                String uriStr = data.getStringExtra(FilePickerActivity.EXTRA_RESULT_URI);
                if (uriStr != null && !uriStr.isEmpty()) {
                    results = new Uri[]{Uri.parse(uriStr)};
                }
            }
            if (uploadCallback != null) {
                uploadCallback.onReceiveValue(results);
                uploadCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onBackPressed() {
        // 本地提取器阶段：直接关闭返回连接页，不回退到教程
        if (onLocalExtractor) {
            finish();
            return;
        }
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacks(enableDoneRead);
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }
}

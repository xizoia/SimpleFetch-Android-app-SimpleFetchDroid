package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.store.Prefs;

/**
 * 图片处理工具页：内嵌 WebView 加载 assets/image_tool.html（本地图片处理，不上传）。
 * 流程：Eternal 背景图选择图片 → 以 data URL 传入本页 → 自动导入 HTML →
 * 用户裁剪/压缩后点「压缩并下载」→ HTML 回调 {@link SfdBridge#onCompressed} →
 * 弹出预览窗口（确认导入到手环 / 大图预览 / 取消）→ 确认后把处理后 PNG 保存为临时文件，
 * 通过 setResult 回传 URI 给 EternalSyncActivity 执行真正的分片上传。
 */
public class ImageToolActivity extends BaseActivity {

    /** 兼容旧调用：直接传 data URL（不推荐，大图会撑爆 Binder）；新流程改传 EXTRA_IMAGE_PATH。 */
    public static final String EXTRA_DATA_URL = "extra_data_url";
    /** 新流程：选中的源图本地临时文件绝对路径，由本页读取并构造 data URL。 */
    public static final String EXTRA_IMAGE_PATH = "extra_image_path";
    public static final String EXTRA_BG_NAME = "extra_bg_name";
    /** 由设备 product 推断出的裁剪预设索引（0=自由裁剪，1..4=对应预设）。 */
    public static final String EXTRA_PRESET = "extra_preset";
    /** 回传给调用方：处理后的图片临时文件绝对路径（避免 file:// 的 FileUriExposedException）。 */
    public static final String EXTRA_RESULT_PATH = "extra_result_path";

    private static final String ASSET_URL = "file:///android_asset/image_tool.html";

    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView webView;
    private TextView topHint;
    private Prefs prefs;

    private String dataUrl;
    private String bgName;
    private int preset = 0;
    private boolean injected = false;
    private volatile boolean imageReady = false;

    /** 最近一次压缩结果（base64，无 data: 前缀）。 */
    private String lastBase64;
    private long lastSize;
    private String lastName;

    private AlertDialog previewDialog;
    private AlertDialog largeDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_image_tool);
        prefs = new Prefs(this);

        bgName = getIntent().getStringExtra(EXTRA_BG_NAME);
        if (TextUtils.isEmpty(bgName)) bgName = "bg";
        preset = getIntent().getIntExtra(EXTRA_PRESET, 0);
        // 优先走文件路径：源图已由调用方落到本地，本页读取后自行构造 data URL。
        dataUrl = getIntent().getStringExtra(EXTRA_DATA_URL); // 兼容旧调用
        String imagePath = getIntent().getStringExtra(EXTRA_IMAGE_PATH);
        if (!TextUtils.isEmpty(imagePath)) {
            dataUrl = buildDataUrlFromFile(imagePath);
        }

        webView = findViewById(R.id.imgtool_webview);
        topHint = findViewById(R.id.imgtool_hint);
        // 网站未加载完成时，原生顶栏先显示「正在加载」，页面就绪后恢复常规提示
        topHint.setText(R.string.imgtool_loading_site);
        findViewById(R.id.imgtool_back).setOnClickListener(v -> finish());

        setupWebView();
        webView.loadUrl(ASSET_URL);
    }

    private void setupWebView() {
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        try {
            ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
        } catch (Throwable ignored) {
        }
        webView.addJavascriptInterface(new SfdBridge(), "SfdBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                // 网页已加载完成，顶栏恢复常规提示；图片是否注入成功由 JS 回调另行通知
                if (topHint != null) topHint.setText(R.string.imgtool_hint);
                if (!injected && !TextUtils.isEmpty(dataUrl)) {
                    injected = true;
                    injectImage();
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                super.onReceivedError(view, errorCode, description, failingUrl);
                if (topHint != null) topHint.setText(R.string.imgtool_loading_site);
                toast(getString(R.string.eternal_req_fail, String.valueOf(description)));
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
        // HTML「压缩并下载」会触发 <a download>，图片已通过 JS 回调拿到底层 base64，
        // 这里吞掉 WebView 的默认下载，避免重复下载/下载管理器提示。
        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            // no-op：真正的图片数据已走 SfdBridge.onCompressed 回调
        });
    }

    /** 从本地源图文件读取字节并构造 data URL（含正确的 MIME）。 */
    private String buildDataUrlFromFile(String path) {
        java.io.FileInputStream fis = null;
        try {
            fis = new java.io.FileInputStream(path);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            byte[] bytes = bos.toByteArray();
            String mime = sniffMime(bytes);
            String b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
            return "data:" + mime + ";base64," + b64;
        } catch (Exception e) {
            toast(getString(R.string.eternal_req_fail, String.valueOf(e.getMessage())));
            return null;
        } finally {
            try { if (fis != null) fis.close(); } catch (Exception ignored) { }
        }
    }

    /** 依据文件头判定图片 MIME，避免把 JPEG 强行标成 PNG。 */
    private static String sniffMime(byte[] b) {
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (b.length >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "image/gif";
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        if (b.length >= 2 && b[0] == 0xFF && b[1] == 0xD8) return "image/jpeg";
        return "image/png";
    }

    /** 把选中的图片 data URL 注入到 HTML 工具，自动载入预览。 */
    private void injectImage() {
        if (TextUtils.isEmpty(dataUrl)) return;
        final String safeName = bgName + ".png";
        // 关键修复：evaluateJavascript 需要纯 JS 表达式，不能带 "javascript:" 前缀（会静默失败）。
        // data URL 经 JS 桥接 getter 读取，避免把数 MB 字符串直接拼进 JS 源码。
        // 同时做轮询重试：页面脚本可能晚于 onPageFinished 才定义 __imageTool。
        final String js = "(function(){"
                + "var u='',n=" + jsString(safeName) + ",p=" + preset + ";"
                + "try{if(window.SfdBridge&&window.SfdBridge.getImageDataUrl){"
                + "u=window.SfdBridge.getImageDataUrl()||'';}}catch(e){}"
                + "function tryLoad(){"
                + "if(u&&window.__imageTool&&window.__imageTool.loadDataUrl){"
                + "window.__imageTool.loadDataUrl(u,n,p);return true;}return false;}"
                + "if(!tryLoad()){var t=setInterval(function(){if(tryLoad())clearInterval(t);},100);"
                + "setTimeout(function(){clearInterval(t);},6000);}"
                + "})()";
        webView.evaluateJavascript(js, null);
        // 关键修复：不再立即提示「已导入」。图片解码是异步的，必须等 HTML 的
        // Image.onload 回调 onImageReady() 后才提示，避免「提示已导入但页面仍在加载」。
        // 若 8 秒内未收到回调，仅提示等待（不谎报成功）。
        main.postDelayed(() -> {
            if (!imageReady && !isFinishing() && !isDestroyed()) {
                toast(getString(R.string.imgtool_loading_site));
            }
        }, 8000);
    }

    private static String jsString(String s) {
        if (s == null) s = "";
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'")
                .replace("\n", "\\n").replace("\r", "") + "'";
    }

    // ==================== JS 桥接 ====================

    public class SfdBridge {
        /** 供 HTML 拉取待注入的源图 data URL（避免把大字符串拼进 JS 源码）。 */
        @JavascriptInterface
        public String getImageDataUrl() {
            return dataUrl;
        }

        /** 图片已真正解码并渲染到 HTML：此时才提示用户「已导入」。 */
        @JavascriptInterface
        public void onImageReady() {
            main.post(() -> {
                imageReady = true;
                if (topHint != null) topHint.setText(R.string.imgtool_ready);
                toast(getString(R.string.imgtool_ready));
            });
        }

        /** 图片无法解码：弹窗引导用户前往在线工具网站处理后再导入。 */
        @JavascriptInterface
        public void onImageError(final String msg) {
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                final String url = getString(R.string.imgtool_site_url);
                new AlertDialog.Builder(ImageToolActivity.this, dialogTheme())
                        .setTitle(R.string.imgtool_decode_fail_title)
                        .setMessage(getString(R.string.imgtool_decode_fail_msg)
                                + "\n" + url)
                        .setPositiveButton(R.string.imgtool_open_site, (d, w) -> {
                            try {
                                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(i);
                            } catch (Exception e) {
                                toast(getString(R.string.eternal_req_fail, String.valueOf(e.getMessage())));
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            });
        }

        /** HTML 压缩完成后回调：base64 为纯数据（无 data: 前缀）。 */
        @JavascriptInterface
        public void onCompressed(final String base64, final long size, final String fileName) {
            if (TextUtils.isEmpty(base64)) return;
            main.post(() -> {
                lastBase64 = base64;
                lastSize = size;
                lastName = TextUtils.isEmpty(fileName) ? bgName : fileName;
                showPreviewDialog();
            });
        }
    }

    // ==================== 预览窗口 ====================

    private void showPreviewDialog() {
        if (isFinishing() || isDestroyed()) return;
        if (previewDialog != null && previewDialog.isShowing()) return;

        byte[] bytes;
        try {
            bytes = Base64.decode(lastBase64, Base64.NO_WRAP);
        } catch (Exception e) {
            toast(getString(R.string.imgpreview_title) + "：解码失败");
            return;
        }
        Bitmap bm = null;
        try {
            bm = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (Throwable ignored) {
        }

        View v = getLayoutInflater().inflate(R.layout.dialog_image_preview, null);
        ((TextView) v.findViewById(R.id.imgpreview_meta)).setText(getString(
                R.string.imgpreview_meta,
                bm != null ? bm.getWidth() : 0,
                bm != null ? bm.getHeight() : 0,
                (lastSize / 1024.0) + " KB"));
        ImageView iv = v.findViewById(R.id.imgpreview_image);
        if (bm != null) iv.setImageBitmap(bm);

        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme())
                .setView(v)
                .setCancelable(true)
                .setOnCancelListener(d -> previewDialog = null);

        previewDialog = b.create();
        previewDialog.show();

        v.findViewById(R.id.imgpreview_confirm).setOnClickListener(x -> {
            previewDialog.dismiss();
            previewDialog = null;
            importToBand();
        });
        v.findViewById(R.id.imgpreview_large).setOnClickListener(x -> showLargePreview(bytes));
        v.findViewById(R.id.imgpreview_cancel).setOnClickListener(x -> {
            previewDialog.dismiss();
            previewDialog = null;
        });
    }

    /** 大图预览：可缩放的对话框（ImageView  multivariate touch 由 scale gesture 简化为点击放大）。 */
    private void showLargePreview(byte[] bytes) {
        Bitmap bm = null;
        try {
            bm = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (Throwable ignored) {
        }
        if (bm == null) return;
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageBitmap(bm);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        iv.setAdjustViewBounds(true);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(iv, new android.widget.ScrollView.LayoutParams(
                android.widget.ScrollView.LayoutParams.MATCH_PARENT,
                android.widget.ScrollView.LayoutParams.WRAP_CONTENT));
        largeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle(R.string.imgpreview_large)
                .setView(sv)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** 确认导入：把处理后的 PNG 写入本应用私有临时文件，回传 URI。 */
    private void importToBand() {
        try {
            byte[] bytes = Base64.decode(lastBase64, Base64.NO_WRAP);
            java.io.File dir = new java.io.File(getCacheDir(), "bg_import");
            if (!dir.exists()) dir.mkdirs();
            // 每次用唯一文件名，避免覆盖导致调用方读到旧内容
            java.io.File f = new java.io.File(dir, "bg_" + System.currentTimeMillis() + ".png");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            fos.write(bytes);
            fos.flush();
            fos.close();
            Intent result = new Intent();
            result.putExtra(EXTRA_RESULT_PATH, f.getAbsolutePath());
            result.putExtra(EXTRA_BG_NAME, bgName);
            setResult(RESULT_OK, result);
            // 此时仅把处理后的图片交给 EternalSyncActivity，真正上传是异步的。
            // 成功/失败由 uploadBgPath() 完成后提示，避免「假导入」。
            toast(getString(R.string.imgtool_submitting));
            finish();
        } catch (Exception e) {
            toast(getString(R.string.imgpreview_title) + "：保存失败 " + String.valueOf(e.getMessage()));
        }
    }

    private int dialogTheme() {
        return prefs != null && prefs.isObliqueStyle()
                ? R.style.AppTheme_Dialog_SFD_Alert : R.style.AppTheme_Dialog_MD3_Alert;
    }

    private void toast(String text) {
        main.post(() -> android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show());
    }

    @Override
    public void onBackPressed() {
        if (previewDialog != null && previewDialog.isShowing()) {
            previewDialog.dismiss();
            return;
        }
        if (largeDialog != null && largeDialog.isShowing()) {
            largeDialog.dismiss();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            try {
                webView.loadUrl("about:blank");
                webView.destroy();
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }
}

package cn.b4qaq.simplefetchdroid.ui;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.proto.Wear;
import cn.b4qaq.simplefetchdroid.store.Prefs;

/**
 * 设备查询页：读取手表的「已安装表盘列表」与「存储空间」。
 * 复用当前已认证 DeviceSession 的 protobuf 请求-响应闩，查询在后台线程执行。
 */
public class DeviceQueryActivity extends BaseActivity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private TextView resultView;
    private TextView hintView;
    private volatile boolean querying = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);

        int pad = dp(18);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.md_surface));
        root.setPadding(pad, dp(20), pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.devquery_title);
        title.setTextSize(20);
        title.setTextColor(getColor(R.color.md_on_surface));
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView intro = new TextView(this);
        intro.setText(R.string.devquery_intro);
        intro.setTextSize(12);
        intro.setTextColor(getColor(R.color.md_on_surface_variant));
        intro.setPadding(0, dp(10), 0, dp(14));
        root.addView(intro);

        Button wfBtn = new Button(this, null, 0);
        wfBtn.setText(R.string.devquery_watchface);
        wfBtn.setAllCaps(false);
        styleButton(wfBtn);
        root.addView(wfBtn, matchWrap(dp(2)));
        wfBtn.setOnClickListener(v -> queryWatchfaces());

        Button infoBtn = new Button(this, null, 0);
        infoBtn.setText(R.string.devquery_deviceinfo);
        infoBtn.setAllCaps(false);
        styleButton(infoBtn);
        root.addView(infoBtn, matchWrap(dp(8)));
        infoBtn.setOnClickListener(v -> queryDeviceInfo());

        Button stBtn = new Button(this, null, 0);
        stBtn.setText(R.string.devquery_storage);
        stBtn.setAllCaps(false);
        styleButton(stBtn);
        root.addView(stBtn, matchWrap(dp(8)));
        stBtn.setOnClickListener(v -> queryStorage());

        TextView hint = new TextView(this);
        hint.setText(R.string.devquery_querying);
        hint.setTextSize(11);
        hint.setTextColor(getColor(R.color.md_on_surface_variant));
        hint.setVisibility(android.view.View.GONE);
        hintView = hint;
        root.addView(hint, matchWrap(dp(6)));

        resultView = new TextView(this);
        resultView.setTextSize(13);
        resultView.setTextColor(getColor(R.color.md_on_surface));
        resultView.setTextIsSelectable(true);
        resultView.setPadding(dp(12), dp(12), dp(12), dp(12));
        resultView.setBackgroundResource(R.drawable.card_bg);
        root.addView(resultView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button back = new Button(this, null, 0);
        back.setText(android.R.string.cancel);
        back.setAllCaps(false);
        styleButton(back);
        root.addView(back, matchWrap(dp(12)));
        back.setOnClickListener(v -> finish());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    private void styleButton(Button b) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setCornerRadius(dp(12));
        d.setColor(0xFF3D7DFE);
        b.setBackground(d);
        b.setTextColor(0xFFFFFFFF);
        b.setMinHeight(0);
    }

    private LinearLayout.LayoutParams matchWrap(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        return lp;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private DeviceSession session() {
        return MainActivity.getStaticSessionFor("");
    }

    private void setBusy(boolean busy) {
        querying = busy;
        if (hintView != null) hintView.setVisibility(busy ? android.view.View.VISIBLE : android.view.View.GONE);
        resultView.setEnabled(!busy);
    }

    private void ensureReady(Runnable onReady) {
        DeviceSession s = session();
        if (s == null || !s.isAuthed()) {
            resultView.setText(R.string.devquery_no_device);
            return;
        }
        if (querying) return;
        onReady.run();
    }

    private void queryDeviceInfo() {
        ensureReady(() -> {
            setBusy(true);
            resultView.setText(R.string.devquery_querying);
            new Thread(() -> {
                final Wear.DeviceInfo info = session().queryDeviceInfo(8000);
                main.post(() -> {
                    setBusy(false);
                    if (info == null) {
                        resultView.setText(R.string.devquery_info_empty);
                        return;
                    }
                    String unknown = getString(R.string.devquery_unknown);
                    StringBuilder sb = new StringBuilder();
                    sb.append(getString(R.string.devquery_info_title)).append("\n\n");
                    sb.append(getString(R.string.devquery_info_model)).append("：")
                            .append(na(info.model, unknown)).append("\n");
                    sb.append(getString(R.string.devquery_info_serial)).append("：")
                            .append(na(info.serialNumber, unknown)).append("\n");
                    sb.append(getString(R.string.devquery_info_fw)).append("：")
                            .append(na(info.firmwareVersion, unknown)).append("\n");
                    sb.append(getString(R.string.devquery_info_imei)).append("：")
                            .append(na(info.imei, unknown)).append("\n");
                    sb.append(getString(R.string.devquery_info_product)).append("：")
                            .append(na(info.productDevice, unknown)).append("\n");
                    resultView.setText(sb.toString());
                });
            }, "devquery-info").start();
        });
    }

    private String na(String v, String fallback) {
        return v == null || v.trim().isEmpty() ? fallback : v.trim();
    }

    private void queryWatchfaces() {
        ensureReady(() -> {
            setBusy(true);
            resultView.setText(R.string.devquery_querying);
            new Thread(() -> {
                final java.util.List<Wear.WatchfaceItem> list = session().queryWatchfaceList(8000);
                main.post(() -> {
                    setBusy(false);
                    if (list == null || list.isEmpty()) {
                        resultView.setText(R.string.devquery_wf_empty);
                        return;
                    }
                    StringBuilder sb = new StringBuilder();
                    sb.append(getString(R.string.devquery_wf_count, list.size())).append("\n\n");
                    for (int i = 0; i < list.size(); i++) {
                        Wear.WatchfaceItem w = list.get(i);
                        sb.append(i + 1).append(". ")
                                .append(w.name == null || w.name.isEmpty() ? w.id : w.name);
                        if (w.current) sb.append(" 〔").append(getString(R.string.devquery_wf_current)).append("〕");
                        sb.append("\n");
                        if (w.id != null && !w.id.isEmpty()) sb.append("    ID: ").append(w.id).append("\n");
                    }
                    resultView.setText(sb.toString());
                });
            }, "devquery-wf").start();
        });
    }

    private void queryStorage() {
        ensureReady(() -> {
            setBusy(true);
            resultView.setText(R.string.devquery_querying);
            new Thread(() -> {
                final Wear.StorageInfo info = session().queryStorageInfo(8000);
                main.post(() -> {
                    setBusy(false);
                    if (info == null || info.total <= 0) {
                        resultView.setText(R.string.devquery_wf_empty);
                        return;
                    }
                    int pct = (int) (info.used * 100 / info.total);
                    if (pct < 0) pct = 0;
                    if (pct > 100) pct = 100;
                    String used = fmtSize(info.used);
                    String total = fmtSize(info.total);
                    resultView.setText(getString(R.string.devquery_storage_result, used, total, pct));
                });
            }, "devquery-st").start();
        });
    }

    private String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (wantsForcedNight(prefs) != forcedNightAtCreate) {
            recreate();
            return;
        }
    }
}

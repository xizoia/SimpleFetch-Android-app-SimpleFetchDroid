package cn.b4qaq.simplefetchdroid.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.proto.Wear;
import cn.b4qaq.simplefetchdroid.store.Prefs;
import cn.b4qaq.simplefetchdroid.theme.ThemeManager;

/**
 * 设备信息页（v1.5.188 按设计稿重做，不保留底部导航栏）：
 * 倾斜几何毛玻璃风格，两张切角卡片「设备」「标识信息」。
 * 序列号与 AuthKey 默认星号遮蔽，点击切换明文，长按任意行复制完整值。
 */
public class DeviceInfoActivity extends BaseActivity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private boolean oblique;

    private TextView nameView;
    private TextView modelView;
    private TextView fwView;
    private TextView batteryView;
    private TextView storageView;
    private TextView serialView;
    private TextView addrView;
    private TextView authView;

    private String serialRaw = "";
    private String authRaw = "";
    private boolean serialVisible = false;
    private boolean authVisible = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        oblique = prefs.isObliqueStyle();

        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setId(View.generateViewId());
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, 0, 0, dp(24));

        // ===== 顶栏：返回 + 工具箱 =====
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(pad, dp(14), pad, dp(6));
        ImageButton back = new ImageButton(this);
        back.setBackground(null);
        back.setImageResource(R.drawable.ic_arrow_back);
        back.setColorFilter(inkColor());
        back.setPadding(0, 0, dp(8), 0);
        top.addView(back, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView topLabel = new TextView(this);
        topLabel.setText(R.string.devinfo_back_label);
        topLabel.setTextSize(14);
        topLabel.setTextColor(inkColor());
        top.addView(topLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        back.setOnClickListener(v -> finish());
        root.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 大标题：装饰条 + 设备信息 =====
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(pad, dp(14), pad, dp(10));
        View bar = new View(this);
        // 本页统一使用蓝色主题色（固定蓝 0xFF3D7DFE）
        int barColor = getColor(R.color.md_primary);
        bar.setBackgroundColor(barColor);
        titleRow.addView(bar, new LinearLayout.LayoutParams(dp(5), dp(28)));
        TextView title = new TextView(this);
        title.setText(R.string.devinfo_title);
        title.setTextSize(24);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(inkColor());
        title.setPadding(dp(12), 0, 0, 0);
        titleRow.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 卡片1：设备 =====
        LinearLayout card1 = new LinearLayout(this);
        card1.setOrientation(LinearLayout.VERTICAL);
        styleCard(card1);
        root.addView(card1, cardLp(pad));

        cardHeader(card1, R.string.devinfo_group_device);
        nameView = addField(card1, R.string.devinfo_name, false);
        modelView = addField(card1, R.string.devinfo_model, false);
        fwView = addField(card1, R.string.devinfo_firmware, false);
        batteryView = addField(card1, R.string.devinfo_battery, false);
        storageView = addField(card1, R.string.devinfo_storage, false);

        // ===== 卡片2：标识信息 =====
        LinearLayout card2 = new LinearLayout(this);
        card2.setOrientation(LinearLayout.VERTICAL);
        styleCard(card2);
        root.addView(card2, cardLp(pad));

        cardHeader(card2, R.string.devinfo_group_identity);
        serialView = addField(card2, R.string.devinfo_serial, true);
        addrView = addField(card2, R.string.devinfo_address, false);
        authView = addField(card2, R.string.devinfo_authkey, true);

        TextView copyHint = new TextView(this);
        copyHint.setText(R.string.devinfo_copy_hint);
        copyHint.setTextSize(11);
        copyHint.setTextColor(dimColor());
        copyHint.setPadding(pad, dp(10), pad, 0);
        root.addView(copyHint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        // 防顶栏遮挡：与主页根布局一致，让内容避开系统状态栏/导航栏
        scroll.setFitsSystemWindows(true);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 背景挂到全屏 ScrollView，壁纸/背板铺满整屏；root 保持透明
        applyPageBackground(scroll);
        setContentView(scroll);

        loadInfo();
    }

    /** 背景设在全屏 ScrollView 上：内容 wrap_content 时也不会在下方露出窗口黑底。 */
    private void applyPageBackground(android.view.View view) {
        if (!oblique) {
            view.setBackgroundColor(getColor(R.color.md_surface));
            return;
        }
        boolean customBg = ThemeManager.MODE_CUSTOM.equals(prefs.getThemeMode());
        if (customBg) ThemeManager.applyBackground(this, view);
        else view.setBackground(ThemeManager.createObliqueBackdrop(this));
    }

    private int inkColor() {
        return oblique ? getColor(R.color.oblique_ink) : getColor(R.color.md_on_surface);
    }

    private int dimColor() {
        return oblique ? getColor(R.color.oblique_dim) : getColor(R.color.md_on_surface_variant);
    }

    private void styleCard(LinearLayout card) {
        card.setPadding(dp(16), dp(4), dp(16), dp(4));
        if (oblique) {
            card.setBackground(new CutCornerDrawable(
                    getColor(R.color.oblique_panel_frost),
                    getColor(R.color.oblique_line), dp(1), dp(12)));
        } else {
            card.setBackgroundResource(R.drawable.card_bg);
        }
    }

    private LinearLayout.LayoutParams cardLp(int pad) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        lp.leftMargin = pad;
        lp.rightMargin = pad;
        return lp;
    }

    /** 卡片标题：小色块 + 分组名。 */
    private void cardHeader(LinearLayout parent, int titleRes) {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(0, dp(14), 0, dp(10));
        View ico = new View(this);
        ico.setBackground(oblique
                ? new CutCornerDrawable(getColor(R.color.md_primary),
                        getColor(R.color.oblique_line), dp(1), dp(4))
                : getResources().getDrawable(R.drawable.hero_icon_tile));
        h.addView(ico, new LinearLayout.LayoutParams(dp(16), dp(16)));
        TextView t = new TextView(this);
        t.setText(titleRes);
        t.setTextSize(14);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setTextColor(inkColor());
        t.setPadding(dp(10), 0, 0, 0);
        h.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(h, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 字段行：上方小标签 + 下方值，行间分隔线。sensitive=true 时点击切换/长按复制。 */
    private TextView addField(LinearLayout parent, int labelRes, boolean sensitive) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(9), 0, dp(9));
        if (oblique) row.setBackgroundResource(R.drawable.devinfo_row_divider);

        TextView key = new TextView(this);
        key.setText(labelRes);
        key.setTextSize(11);
        key.setTextColor(dimColor());
        row.addView(key);

        TextView value = new TextView(this);
        value.setTextSize(14);
        value.setTextColor(inkColor());
        value.setTextIsSelectable(false);
        row.addView(value, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView target = value;
        if (sensitive) {
            value.setOnClickListener(v -> {
                if (target == serialView) {
                    serialVisible = !serialVisible;
                    target.setText(serialVisible ? serialRaw : mask(serialRaw));
                } else {
                    authVisible = !authVisible;
                    target.setText(authVisible ? authRaw : mask(authRaw));
                }
            });
            value.setOnLongClickListener(v -> {
                String raw = (target == serialView) ? serialRaw : authRaw;
                copyIfAny(raw);
                return true;
            });
        } else {
            value.setOnClickListener(v -> copyIfAny(target.getText().toString()));
            value.setOnLongClickListener(v -> {
                copyIfAny(target.getText().toString());
                return true;
            });
        }

        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return value;
    }

    private void copyIfAny(String text) {
        if (text == null || text.isEmpty()) return;
        copy(text);
        toast(getString(R.string.devinfo_copied));
    }

    private void loadInfo() {
        DeviceSession s = MainActivity.getStaticSessionFor("");
        // 设备名称 / MAC：来自当前连接设备
        String name = MainActivity.getStaticName();
        nameView.setText(na(name));
        addrView.setText(na(MainActivity.getStaticMac()));

        // AuthKey：来自当前会话
        authRaw = s == null ? "" : s.getAuthKeyHex();
        authVisible = false;
        authView.setText(authRaw.isEmpty() ? getString(R.string.devinfo_unknown) : mask(authRaw));

        if (s == null || !s.isAuthed()) {
            modelView.setText(R.string.devinfo_no_device);
            fwView.setText(R.string.devinfo_no_device);
            batteryView.setText(R.string.devinfo_no_device);
            storageView.setText(R.string.devinfo_no_device);
            serialView.setText(R.string.devinfo_no_device);
            serialRaw = "";
            return;
        }

        // 型号 / 固件 / 序列号 + 电量 + 存储空间：异步查询
        new Thread(() -> {
            final Wear.DeviceInfo info = s.queryDeviceInfo(8000);
            final int battery = s.queryBatteryInfo(8000);
            final Wear.StorageInfo storage = s.queryStorageInfo(8000);
            main.post(() -> {
                if (info != null) {
                    modelView.setText(na(info.model));
                    fwView.setText(na(info.firmwareVersion));
                    serialRaw = info.serialNumber == null ? "" : info.serialNumber.trim();
                    serialVisible = false;
                    serialView.setText(serialRaw.isEmpty()
                            ? getString(R.string.devinfo_unknown) : mask(serialRaw));
                } else {
                    modelView.setText(R.string.devinfo_unknown);
                    fwView.setText(R.string.devinfo_unknown);
                    serialView.setText(R.string.devinfo_unknown);
                    serialRaw = "";
                }
                batteryView.setText(battery >= 0
                        ? battery + "%" : getString(R.string.devinfo_unknown));
                if (storage != null && storage.total > 0) {
                    int pct = (int) (storage.used * 100 / storage.total);
                    if (pct < 0) pct = 0;
                    if (pct > 100) pct = 100;
                    storageView.setText(getString(R.string.devquery_storage_result,
                            fmtSize(storage.used), fmtSize(storage.total), pct));
                } else {
                    storageView.setText(R.string.devinfo_unknown);
                }
            });
        }, "devinfo-query").start();
    }

    /** 字节数转可读容量（与设备查询页保持一致）。 */
    private String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private String na(String v) {
        return v == null || v.trim().isEmpty()
                ? getString(R.string.devinfo_unknown) : v.trim();
    }

    /** 遮蔽为等长星号（过长截断，避免撑破布局）。 */
    private String mask(String raw) {
        if (raw == null || raw.isEmpty()) return getString(R.string.devinfo_unknown);
        int n = Math.min(raw.length(), 24);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append('*');
        return sb.toString();
    }

    private void copy(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("SimpleFetchDroid", text));
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}

package cn.b4qaq.simplefetchdroid.ui;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.store.Prefs;
import cn.b4qaq.simplefetchdroid.theme.ThemeManager;

/**
 * 通知同步管理页（v1.5.194 新增）：
 *  - 总开关：是否把手机通知推送到手表
 *  - 通知使用权：授权状态 + 跳转系统设置
 *  - 应用白名单：勾选允许转发的 App（带搜索）
 * 策略与转发逻辑见 NotificationForwarder。倾斜几何毛玻璃风格，无底部导航栏。
 */
public class NotificationSyncActivity extends BaseActivity {

    private Prefs prefs;
    private boolean oblique;

    private Switch enableSwitch;
    private TextView permissionValue;
    private TextView appsCount;
    private Switch showSystemSwitch;
    private TextView noDeviceHint;
    private EditText searchBox;
    private LinearLayout appListBox;

    private final Set<String> selected = new HashSet<>();
    private List<AppEntry> allApps = new ArrayList<>();

    private static class AppEntry {
        final String pkg;
        final String label;
        final boolean system;
        AppEntry(String pkg, String label, boolean system) {
            this.pkg = pkg; this.label = label; this.system = system;
        }
    }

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

        // 顶栏
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(pad, dp(14), pad, dp(6));
        ImageButton back = new ImageButton(this);
        back.setBackground(null);
        back.setImageResource(R.drawable.ic_arrow_back);
        back.setColorFilter(inkColor());
        back.setPadding(0, 0, dp(8), 0);
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView topLabel = new TextView(this);
        topLabel.setText(R.string.notif_back_label);
        topLabel.setTextSize(14);
        topLabel.setTextColor(inkColor());
        top.addView(topLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 大标题
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(pad, dp(14), pad, dp(10));
        View bar = new View(this);
        bar.setBackgroundColor(getColor(R.color.md_primary));
        titleRow.addView(bar, new LinearLayout.LayoutParams(dp(5), dp(28)));
        TextView title = new TextView(this);
        title.setText(R.string.notif_title);
        title.setTextSize(24);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(inkColor());
        title.setPadding(dp(12), 0, 0, 0);
        titleRow.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView intro = new TextView(this);
        intro.setText(R.string.notif_intro);
        intro.setTextSize(12);
        intro.setTextColor(dimColor());
        intro.setPadding(pad, 0, pad, dp(6));
        root.addView(intro, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 卡片1：同步设置
        LinearLayout card1 = new LinearLayout(this);
        card1.setOrientation(LinearLayout.VERTICAL);
        styleCard(card1);
        root.addView(card1, cardLp(pad));
        cardHeader(card1, R.string.notif_group_settings);

        enableSwitch = new Switch(this);
        enableSwitch.setText(R.string.notif_enable);
        enableSwitch.setTextColor(inkColor());
        enableSwitch.setChecked(prefs.isNotificationSyncEnabled());
        enableSwitch.setOnCheckedChangeListener((btn, on) -> {
            prefs.setNotificationSyncEnabled(on);
            if (on && !hasNotificationAccess()) {
                toast(getString(R.string.notif_permission_hint));
            }
            refreshDeviceHint();
        });
        card1.addView(enableSwitch, rowLp());

        // 授权行：点击跳转系统通知使用权设置
        LinearLayout permRow = clickableRow(R.string.notif_permission, v ->
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        permissionValue = new TextView(this);
        permRow.addView(permissionValue, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card1.addView(permRow, rowLp());

        // 开发者模式专用：发送测试通知（验证协议链路）
        if (prefs.isDeveloperModeEnabled()) {
            LinearLayout testRow = clickableRow(R.string.notif_test_title, v -> sendTestNotification());
            card1.addView(testRow, rowLp());
        }

        noDeviceHint = new TextView(this);
        noDeviceHint.setTextSize(11);
        noDeviceHint.setTextColor(dimColor());
        card1.addView(noDeviceHint, rowLp());

        // 卡片2：应用白名单
        LinearLayout card2 = new LinearLayout(this);
        card2.setOrientation(LinearLayout.VERTICAL);
        styleCard(card2);
        root.addView(card2, cardLp(pad));
        cardHeader(card2, R.string.notif_group_apps);

        appsCount = new TextView(this);
        appsCount.setTextSize(11);
        appsCount.setTextColor(dimColor());
        card2.addView(appsCount, rowLp());

        // 选择模式按钮行：一键全选所有应用 / 自选
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setPadding(0, dp(4), 0, dp(4));
        TextView selectAllBtn = modeButton(R.string.notif_select_all);
        selectAllBtn.setOnClickListener(v -> selectAllApps());
        TextView customBtn = modeButton(R.string.notif_custom_select);
        customBtn.setOnClickListener(v -> customSelect());
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        modeRow.addView(selectAllBtn, mbLp);
        LinearLayout.LayoutParams mbLp2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mbLp2.leftMargin = dp(8);
        modeRow.addView(customBtn, mbLp2);
        card2.addView(modeRow, rowLp());

        // 显示系统应用开关（默认关闭）
        showSystemSwitch = new Switch(this);
        showSystemSwitch.setText(R.string.notif_show_system);
        showSystemSwitch.setTextColor(inkColor());
        showSystemSwitch.setChecked(prefs.isNotificationShowSystemApps());
        showSystemSwitch.setOnCheckedChangeListener((btn, on) -> {
            prefs.setNotificationShowSystemApps(on);
            renderApps(searchBox == null ? "" : searchBox.getText().toString());
        });
        card2.addView(showSystemSwitch, rowLp());

        searchBox = new EditText(this);
        searchBox.setHint(R.string.notif_search_hint);
        searchBox.setTextColor(inkColor());
        searchBox.setHintTextColor(dimColor());
        searchBox.setSingleLine(true);
        searchBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        card2.addView(searchBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        appListBox = new LinearLayout(this);
        appListBox.setOrientation(LinearLayout.VERTICAL);
        card2.addView(appListBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                renderApps(s == null ? "" : s.toString());
            }
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setFitsSystemWindows(true);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applyPageBackground(scroll);
        setContentView(scroll);

        selected.addAll(prefs.getNotificationApps());
        allApps = loadInstalledApps();
        refreshPermission();
        refreshDeviceHint();
        renderApps("");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (wantsForcedNight(prefs) != forcedNightAtCreate) {
            recreate();
            return;
        }
        refreshPermission();
        refreshDeviceHint();
    }

    private void refreshPermission() {
        boolean granted = hasNotificationAccess();
        permissionValue.setText(granted
                ? R.string.notif_permission_granted : R.string.notif_permission_denied);
        permissionValue.setTextColor(granted
                ? getColor(R.color.md_primary) : getColor(R.color.md_error));
    }

    private void refreshDeviceHint() {
        boolean ok = MainActivity.getStaticSession() != null
                && MainActivity.getStaticSession().isAuthed();
        noDeviceHint.setVisibility(ok ? View.GONE : View.VISIBLE);
        noDeviceHint.setText(R.string.notif_no_device);
    }

    /** 开发者模式：发送一条测试通知到当前设备，验证协议链路。 */
    private void sendTestNotification() {
        cn.b4qaq.simplefetchdroid.device.DeviceSession session = MainActivity.getStaticSession();
        if (session == null || !session.isAuthed()) {
            toast(getString(R.string.notif_test_fail));
            return;
        }
        String key = "sfd-test-" + System.currentTimeMillis();
        boolean ok = session.pushNotification(key, getPackageName(),
                getString(R.string.notif_test_app),
                getString(R.string.notif_test_title),
                getString(R.string.notif_test_body),
                System.currentTimeMillis());
        toast(getString(ok ? R.string.notif_test_sent : R.string.notif_test_fail));
    }

    private boolean hasNotificationAccess() {
        try {
            String pkg = getPackageName();
            String flat = Settings.Secure.getString(getContentResolver(),
                    "enabled_notification_listeners");
            return flat != null && flat.contains(pkg);
        } catch (Throwable t) {
            return false;
        }
    }

    private List<AppEntry> loadInstalledApps() {
        List<AppEntry> result = new ArrayList<>();
        try {
            PackageManager pm = getPackageManager();
            // getInstalledPackages 返回设备上全部已安装包（含用户应用）。
            // 需在 Manifest 声明 QUERY_ALL_PACKAGES，否则 Android 11+ 只返回有限可见应用。
            List<PackageInfo> packages = pm.getInstalledPackages(0);
            Set<String> seen = new HashSet<>();
            for (PackageInfo pi : packages) {
                String pkg = pi.packageName;
                if (pkg == null || pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                ApplicationInfo info = pi.applicationInfo;
                boolean system = info != null
                        && (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                String label = pkg;
                if (info != null) {
                    try {
                        CharSequence l = pm.getApplicationLabel(info);
                        if (l != null && l.length() > 0) label = l.toString();
                    } catch (Exception ignored) {}
                }
                result.add(new AppEntry(pkg, label, system));
            }
        } catch (Throwable ignored) {}
        // 用户应用排在前面，其次按名称排序
        Collections.sort(result, (a, b) -> {
            if (a.system != b.system) return a.system ? 1 : -1;
            return a.label.compareToIgnoreCase(b.label);
        });
        return result;
    }

    /** 生成「一键全选 / 自选」按钮样式的 TextView。 */
    private TextView modeButton(int labelRes) {
        TextView t = new TextView(this);
        t.setText(labelRes);
        t.setTextSize(12);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(inkColor());
        t.setPadding(dp(8), dp(10), dp(8), dp(10));
        if (oblique) {
            t.setBackground(new CutCornerDrawable(
                    getColor(R.color.oblique_panel_frost),
                    getColor(R.color.md_primary), dp(1), dp(8)));
        } else {
            t.setBackgroundResource(R.drawable.card_bg);
        }
        return t;
    }

    /** 一键全选当前可见的应用（含搜索过滤；默认不含系统应用）。 */
    private void selectAllApps() {
        boolean showSystem = prefs.isNotificationShowSystemApps();
        String q = searchBox == null ? "" : searchBox.getText().toString().trim().toLowerCase();
        int n = 0;
        for (AppEntry app : allApps) {
            if (app.system && !showSystem) continue;
            if (!q.isEmpty() && !app.label.toLowerCase().contains(q)
                    && !app.pkg.toLowerCase().contains(q)) continue;
            selected.add(app.pkg);
            n++;
        }
        prefs.setNotificationApps(new HashSet<>(selected));
        renderApps(searchBox == null ? "" : searchBox.getText().toString());
        toast(getString(R.string.notif_select_all_done, n));
    }

    /** 自选：清空当前选择，由用户逐个开关。 */
    private void customSelect() {
        selected.clear();
        prefs.setNotificationApps(new HashSet<>(selected));
        renderApps(searchBox == null ? "" : searchBox.getText().toString());
        toast(getString(R.string.notif_custom_hint));
    }

    private void renderApps(String query) {
        appListBox.removeAllViews();
        String q = query.trim().toLowerCase();
        int shown = 0;
        boolean showSystem = prefs.isNotificationShowSystemApps();
        for (AppEntry app : allApps) {
            if (app.system && !showSystem) continue;
            if (!q.isEmpty() && !app.label.toLowerCase().contains(q)
                    && !app.pkg.toLowerCase().contains(q)) continue;
            shown++;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(8), dp(4), dp(8));
            if (oblique) row.setBackgroundResource(R.drawable.devinfo_row_divider);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView name = new TextView(this);
            name.setText(app.system ? app.label + "  ·系统" : app.label);
            name.setTextSize(13);
            name.setTextColor(inkColor());
            info.addView(name);
            TextView pkgView = new TextView(this);
            pkgView.setText(app.pkg);
            pkgView.setTextSize(10);
            pkgView.setTextColor(dimColor());
            info.addView(pkgView);
            row.addView(info);

            final Switch cb = new Switch(this);
            cb.setChecked(selected.contains(app.pkg));
            cb.setOnCheckedChangeListener((btn, on) -> {
                if (on) selected.add(app.pkg); else selected.remove(app.pkg);
                prefs.setNotificationApps(new HashSet<>(selected));
                appsCount.setText(getString(R.string.notif_apps_count, selected.size()));
            });
            row.addView(cb, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            appListBox.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (shown == 0) {
            TextView empty = new TextView(this);
            empty.setText(R.string.notif_apps_empty);
            empty.setTextSize(11);
            empty.setTextColor(dimColor());
            empty.setPadding(dp(4), dp(10), dp(4), dp(10));
            appListBox.addView(empty);
        }
        appsCount.setText(getString(R.string.notif_apps_count, selected.size()));
    }

    // ---------- UI 辅助（与 DeviceInfoActivity 同风格）----------

    private LinearLayout clickableRow(int labelRes, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));
        if (oblique) row.setBackgroundResource(R.drawable.devinfo_row_divider);
        TextView label = new TextView(this);
        label.setText(labelRes);
        label.setTextSize(13);
        label.setTextColor(inkColor());
        label.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(label);
        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextSize(18);
        arrow.setTextColor(dimColor());
        row.addView(arrow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setOnClickListener(onClick);
        return row;
    }

    private LinearLayout.LayoutParams rowLp() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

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

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}

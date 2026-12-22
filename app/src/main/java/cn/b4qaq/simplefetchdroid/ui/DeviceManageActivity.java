package cn.b4qaq.simplefetchdroid.ui;

import android.app.AlertDialog;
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

import java.util.List;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.canopus.CanopusClient;
import cn.b4qaq.simplefetchdroid.canopus.CpcProtocol;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.proto.Wear;
import cn.b4qaq.simplefetchdroid.store.Prefs;
import cn.b4qaq.simplefetchdroid.theme.ThemeManager;

/**
 * 设备应用/表盘管理页（v1.5.191 新增）：
 * 读取已安装表盘与快应用列表；表盘可切换为当前、可删除；快应用可卸载。
 * 倾斜几何毛玻璃风格，无底部导航栏，背景铺满整屏。
 */
public class DeviceManageActivity extends BaseActivity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private boolean oblique;

    private LinearLayout wfListBox;
    private LinearLayout appListBox;
    private TextView wfStatus;
    private TextView appStatus;

    // 分类切换：0=表盘 1=应用 2=模块
    private LinearLayout wfCard;
    private LinearLayout appCard;
    private LinearLayout moduleCard;
    private TextView tabWatchface;
    private TextView tabApp;
    private TextView tabModule;
    private TextView moduleStatus;
    private LinearLayout moduleListBox;
    private int currentTab = 0;

    private List<Wear.WatchfaceItem> watchfaces;
    private List<Wear.AppItem> apps;
    private List<CpcProtocol.ModuleInfo> modules;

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

        // ===== 顶栏：返回 + 设备名 =====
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
        back.setOnClickListener(v -> finish());
        TextView topLabel = new TextView(this);
        topLabel.setText(R.string.devmanage_back_label);
        topLabel.setTextSize(14);
        topLabel.setTextColor(inkColor());
        top.addView(topLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView devCap = new TextView(this);
        String nm = MainActivity.getStaticName();
        devCap.setText(nm == null || nm.isEmpty() ? getString(R.string.devmanage_no_device) : nm);
        devCap.setTextSize(11);
        devCap.setTextColor(dimColor());
        devCap.setGravity(Gravity.END);
        top.addView(devCap, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 大标题：装饰条 + 应用/表盘管理 =====
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(pad, dp(10), pad, dp(8));
        View bar = new View(this);
        // 本页统一使用蓝色主题色（固定蓝 0xFF3D7DFE）
        bar.setBackgroundColor(getColor(R.color.md_primary));
        titleRow.addView(bar, new LinearLayout.LayoutParams(dp(5), dp(26)));
        TextView title = new TextView(this);
        title.setText(R.string.devmanage_title);
        title.setTextSize(22);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(inkColor());
        title.setPadding(dp(12), 0, 0, 0);
        titleRow.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 刷新按钮 =====
        TextView refresh = new TextView(this);
        refresh.setText(R.string.devmanage_refresh);
        refresh.setTextSize(13);
        refresh.setTextColor(accent());
        refresh.setPadding(dp(12), dp(8), dp(12), dp(8));
        refresh.setGravity(Gravity.END);
        root.addView(refresh, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        refresh.setOnClickListener(v -> loadAll());

        // ===== 分类 Tab：表盘 / 应用（切换只显示对应列表）=====
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(pad, dp(2), pad, dp(2));
        tabWatchface = categoryTab(R.string.devmanage_group_watchface);
        tabApp = categoryTab(R.string.devmanage_group_app);
        tabModule = categoryTab(R.string.devmanage_group_module);
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tabs.addView(tabWatchface, tabLp);
        LinearLayout.LayoutParams tabLp2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tabLp2.leftMargin = dp(8);
        tabs.addView(tabApp, tabLp2);
        LinearLayout.LayoutParams tabLp3 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tabLp3.leftMargin = dp(8);
        tabs.addView(tabModule, tabLp3);
        root.addView(tabs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tabWatchface.setOnClickListener(v -> selectTab(0));
        tabApp.setOnClickListener(v -> selectTab(1));
        tabModule.setOnClickListener(v -> selectTab(2));

        // ===== 卡片1：表盘管理 =====
        wfCard = new LinearLayout(this);
        wfCard.setOrientation(LinearLayout.VERTICAL);
        styleCard(wfCard);
        root.addView(wfCard, cardLp(pad));
        cardHeader(wfCard, R.string.devmanage_group_watchface);
        wfStatus = new TextView(this);
        wfStatus.setTextSize(11);
        wfStatus.setTextColor(dimColor());
        wfStatus.setPadding(dp(2), 0, dp(2), dp(6));
        wfCard.addView(wfStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wfListBox = new LinearLayout(this);
        wfListBox.setOrientation(LinearLayout.VERTICAL);
        wfCard.addView(wfListBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 卡片2：快应用管理 =====
        appCard = new LinearLayout(this);
        appCard.setOrientation(LinearLayout.VERTICAL);
        styleCard(appCard);
        root.addView(appCard, cardLp(pad));
        cardHeader(appCard, R.string.devmanage_group_app);
        appStatus = new TextView(this);
        appStatus.setTextSize(11);
        appStatus.setTextColor(dimColor());
        appStatus.setPadding(dp(2), 0, dp(2), dp(6));
        appCard.addView(appStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        appListBox = new LinearLayout(this);
        appListBox.setOrientation(LinearLayout.VERTICAL);
        appCard.addView(appListBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 卡片3：Canopus 模块管理 =====
        moduleCard = new LinearLayout(this);
        moduleCard.setOrientation(LinearLayout.VERTICAL);
        styleCard(moduleCard);
        root.addView(moduleCard, cardLp(pad));
        cardHeader(moduleCard, R.string.devmanage_group_module);
        moduleStatus = new TextView(this);
        moduleStatus.setTextSize(11);
        moduleStatus.setTextColor(dimColor());
        moduleStatus.setPadding(dp(2), 0, dp(2), dp(6));
        moduleCard.addView(moduleStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        moduleListBox = new LinearLayout(this);
        moduleListBox.setOrientation(LinearLayout.VERTICAL);
        moduleCard.addView(moduleListBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 背景挂全屏 ScrollView，铺满整屏 =====
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        // 防顶栏遮挡：与主页根布局一致，让内容避开系统状态栏/导航栏
        scroll.setFitsSystemWindows(true);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applyPageBackground(scroll);
        setContentView(scroll);

        selectTab(0); // 默认显示表盘分类
        loadAll();
    }

    /** 分类 Tab 按钮：选中蓝底白字，未选中暗底浅字。 */
    private TextView categoryTab(int labelRes) {
        TextView t = new TextView(this);
        t.setText(labelRes);
        t.setTextSize(13);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10), dp(9), dp(10), dp(9));
        return t;
    }

    /** 切换分类：只显示对应卡片，Tab 高亮同步。 */
    private void selectTab(int tab) {
        currentTab = tab;
        wfCard.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        appCard.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        moduleCard.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);
        styleTab(tabWatchface, tab == 0);
        styleTab(tabApp, tab == 1);
        styleTab(tabModule, tab == 2);
    }

    private void styleTab(TextView tab, boolean selected) {
        if (oblique) {
            tab.setBackground(new CutCornerDrawable(
                    selected ? getColor(R.color.md_primary) : getColor(R.color.oblique_panel2),
                    getColor(R.color.oblique_line), dp(1), dp(8)));
        } else {
            android.graphics.drawable.GradientDrawable d =
                    new android.graphics.drawable.GradientDrawable();
            d.setCornerRadius(dp(10));
            d.setColor(selected ? getColor(R.color.md_primary) : 0xFFE7F0FF);
            tab.setBackground(d);
        }
        tab.setTextColor(selected ? 0xFFFFFFFF : inkColor());
    }

    /** 后台加载表盘列表 + 应用列表。 */
    private void loadAll() {
        DeviceSession s = MainActivity.getStaticSessionFor("");
        if (s == null || !s.isAuthed()) {
            wfStatus.setText(R.string.devmanage_no_device);
            appStatus.setText(R.string.devmanage_no_device);
            moduleStatus.setText(R.string.devmanage_no_device);
            wfListBox.removeAllViews();
            appListBox.removeAllViews();
            moduleListBox.removeAllViews();
            return;
        }
        wfStatus.setText(R.string.devmanage_loading);
        appStatus.setText(R.string.devmanage_loading);
        moduleStatus.setText(R.string.devmanage_loading);
        new Thread(() -> {
            final List<Wear.WatchfaceItem> wfs = s.queryWatchfaceList(8000);
            final List<Wear.AppItem> aps = s.queryAppList(8000);
            // 模块列表：设备不支持 Canopus 时以 null 区分「不支持」与「空」
            java.util.List<CpcProtocol.ModuleInfo> modsTmp = null;
            try {
                if (s.canopusAvailable()) modsTmp = s.queryModules(8000);
            } catch (Exception e) {
                modsTmp = null;
            }
            final java.util.List<CpcProtocol.ModuleInfo> mods = modsTmp;
            main.post(() -> {
                watchfaces = wfs;
                apps = aps;
                modules = mods;
                renderWatchfaces();
                renderApps();
                renderModules();
            });
        }, "devmanage-load").start();
    }

    private void renderWatchfaces() {
        wfListBox.removeAllViews();
        if (watchfaces == null || watchfaces.isEmpty()) {
            wfStatus.setText(R.string.devmanage_wf_empty);
            return;
        }
        wfStatus.setText(getString(R.string.devmanage_count, watchfaces.size()));
        for (Wear.WatchfaceItem w : watchfaces) {
            String name = (w.name == null || w.name.isEmpty()) ? w.id : w.name;
            String sub = (w.id == null || w.id.isEmpty()) ? "" : "ID: " + w.id;
            boolean isCurrent = w.current;
            boolean canRemove = w.canRemove;
            View row = actionRow(name, sub,
                    isCurrent ? getString(R.string.devmanage_current) : getString(R.string.devmanage_set_current),
                    canRemove ? getString(R.string.devmanage_delete) : null,
                    v -> {
                        if (isCurrent) {
                            toast(getString(R.string.devmanage_already_current));
                            return;
                        }
                        confirm(getString(R.string.devmanage_set_confirm, name), () -> {
                            DeviceSession s = MainActivity.getStaticSessionFor("");
                            if (s == null || !s.isAuthed()) { toast(getString(R.string.devmanage_no_device)); return; }
                            boolean ok = s.setWatchface(w.id);
                            toast(getString(ok ? R.string.devmanage_set_ok : R.string.devmanage_fail));
                            if (ok) loadAll();
                        });
                    },
                    v -> {
                        confirm(getString(R.string.devmanage_delete_confirm, name), () -> {
                            DeviceSession s = MainActivity.getStaticSessionFor("");
                            if (s == null || !s.isAuthed()) { toast(getString(R.string.devmanage_no_device)); return; }
                            toast(getString(R.string.devmanage_working));
                            new Thread(() -> {
                                final boolean ok = s.removeWatchface(w.id, 8000);
                                main.post(() -> {
                                    toast(getString(ok ? R.string.devmanage_delete_ok : R.string.devmanage_fail));
                                    if (ok) loadAll();
                                });
                            }, "devmanage-rmwf").start();
                        });
                    });
            wfListBox.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void renderApps() {
        appListBox.removeAllViews();
        if (apps == null || apps.isEmpty()) {
            appStatus.setText(R.string.devmanage_app_empty);
            return;
        }
        appStatus.setText(getString(R.string.devmanage_count, apps.size()));
        for (Wear.AppItem a : apps) {
            String name = (a.appName == null || a.appName.isEmpty()) ? a.packageName : a.appName;
            String sub = a.packageName == null || a.packageName.isEmpty() ? "" : a.packageName;
            boolean canRemove = a.canRemove;
            View row = actionRow(name, sub, null,
                    canRemove ? getString(R.string.devmanage_uninstall) : null,
                    null,
                    v -> {
                        confirm(getString(R.string.devmanage_uninstall_confirm, name), () -> {
                            DeviceSession s = MainActivity.getStaticSessionFor("");
                            if (s == null || !s.isAuthed()) { toast(getString(R.string.devmanage_no_device)); return; }
                            boolean ok = s.uninstallQuickApp(a.packageName);
                            toast(getString(ok ? R.string.devmanage_uninstall_ok : R.string.devmanage_fail));
                            if (ok) loadAll();
                        });
                    });
            appListBox.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    /** 渲染 Canopus 模块列表：每行可启用/禁用、卸载。 */
    private void renderModules() {
        moduleListBox.removeAllViews();
        if (modules == null) {
            moduleStatus.setText(R.string.devmanage_module_unsupported);
            return;
        }
        if (modules.isEmpty()) {
            moduleStatus.setText(R.string.devmanage_module_empty);
            return;
        }
        moduleStatus.setText(getString(R.string.devmanage_count, modules.size()));
        for (CpcProtocol.ModuleInfo m : modules) {
            final String id = m.moduleId;
            final boolean enabled = m.isEnabled();
            String sub = getString(R.string.devmanage_module_status, m.version,
                    getString(enabled ? R.string.devmanage_module_enabled : R.string.devmanage_module_disabled));
            String primaryLabel = getString(enabled ? R.string.devmanage_module_disable : R.string.devmanage_module_enable);
            View row = actionRow(id, sub, primaryLabel,
                    getString(R.string.devmanage_uninstall),
                    v -> {
                        confirm(getString(enabled ? R.string.devmanage_module_disable_confirm
                                : R.string.devmanage_module_enable_confirm, id), () -> {
                            DeviceSession s = MainActivity.getStaticSessionFor("");
                            if (s == null || !s.canopusAvailable()) {
                                toast(getString(R.string.devmanage_module_unsupported));
                                return;
                            }
                            toast(getString(R.string.devmanage_module_working));
                            new Thread(() -> {
                                final boolean[] ok = {true};
                                try { s.setModuleEnabled(id, !enabled, 10000); }
                                catch (Exception e) { ok[0] = false; }
                                final boolean success = ok[0];
                                main.post(() -> {
                                    toast(getString(success ? (enabled ? R.string.devmanage_module_disable_ok
                                            : R.string.devmanage_module_enable_ok) : R.string.devmanage_fail));
                                    if (success) loadAll();
                                });
                            }, "devmanage-module-toggle").start();
                        });
                    },
                    v -> {
                        confirm(getString(R.string.devmanage_module_uninstall_confirm, id), () -> {
                            DeviceSession s = MainActivity.getStaticSessionFor("");
                            if (s == null || !s.canopusAvailable()) {
                                toast(getString(R.string.devmanage_module_unsupported));
                                return;
                            }
                            toast(getString(R.string.devmanage_module_working));
                            new Thread(() -> {
                                final boolean[] ok = {true};
                                try { s.removeModule(id, 10000); }
                                catch (Exception e) { ok[0] = false; }
                                final boolean success = ok[0];
                                main.post(() -> {
                                    toast(getString(success ? R.string.devmanage_module_uninstall_ok : R.string.devmanage_fail));
                                    if (success) loadAll();
                                });
                            }, "devmanage-module-remove").start();
                        });
                    });
            moduleListBox.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    /**
     * 一行：左侧名称+副标题，右侧最多两个操作按钮（主操作 / 删除操作）。
     */
    private View actionRow(String name, String sub, String primaryLabel,
                           String dangerLabel, View.OnClickListener primary,
                           View.OnClickListener danger) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        if (oblique) row.setBackgroundResource(R.drawable.devinfo_row_divider);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(13);
        t.setTextColor(inkColor());
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = new TextView(this);
            s.setText(sub);
            s.setTextSize(10);
            s.setTextColor(dimColor());
            texts.addView(s);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (primaryLabel != null && primary != null) {
            TextView b = pill(primaryLabel, false);
            b.setOnClickListener(primary);
            row.addView(b, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (dangerLabel != null && danger != null) {
            TextView b = pill(dangerLabel, true);
            b.setOnClickListener(danger);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(6);
            row.addView(b, lp);
        }
        return row;
    }

    private TextView pill(String label, boolean danger) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextSize(11);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setGravity(Gravity.CENTER);
        if (oblique) {
            b.setBackground(new CutCornerDrawable(
                    danger ? getColor(R.color.oblique_pink) : getColor(R.color.oblique_panel2),
                    getColor(R.color.oblique_line), dp(1), dp(6)));
            b.setTextColor(danger ? 0xFFFFFFFF : inkColor());
        } else {
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setCornerRadius(dp(12));
            d.setColor(danger ? 0xFFE5484D : 0xFFE7F0FF);
            b.setBackground(d);
            b.setTextColor(danger ? 0xFFFFFFFF : 0xFF3D7DFE);
        }
        return b;
    }

    private void confirm(String msg, Runnable onYes) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.devmanage_confirm_title)
                .setMessage(msg)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> onYes.run())
                .show();
    }

    // ==================== 样式工具 ====================

    private void applyPageBackground(android.view.View view) {
        if (!oblique) {
            view.setBackgroundColor(getColor(R.color.md_surface));
            return;
        }
        boolean customBg = ThemeManager.MODE_CUSTOM.equals(prefs.getThemeMode());
        if (customBg) ThemeManager.applyBackground(this, view);
        else view.setBackground(ThemeManager.createObliqueBackdrop(this));
    }

    private int accent() {
        // 蓝色主题色，两种主题统一使用固定蓝
        return getColor(R.color.md_primary);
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
        h.setPadding(0, dp(14), 0, dp(8));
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

    @Override
    protected void onResume() {
        super.onResume();
        if (wantsForcedNight(prefs) != forcedNightAtCreate) {
            recreate();
        }
    }
}

package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import cn.b4qaq.simplefetchdroid.BuildConfig;
import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.store.Prefs;
import cn.b4qaq.simplefetchdroid.theme.ThemeManager;

/**
 * 「设置」Tab 内嵌页控制器（由 MainActivity inflate 到 tab_content_host）。
 *
 * 逻辑与旧 SettingsActivity 一致，但不再持有独立窗口：
 *  - 状态栏 / 系统栏配色由 MainActivity.applySkin() 统一处理（四个 Tab 共享一个 Window）；
 *  - 主题风格切换通过 onThemeChanged 回调触发 MainActivity.recreate()；
 *  - 图片选择器 / 裁剪页的 onActivityResult 由 MainActivity 转发到本类；
 *  - 切换动画由 MainActivity.switchTab() 统一处理，不再有窗口转场。
 */
public class SettingsPage {

    /** 本应用开源仓库地址（用户指定）。 */
    private static final String APP_REPO =
            "https://github.com/xizoia/SimpleFetch-Android-app-SimpleFetchDroid";

    /** 「点击闪退」测试计数：连续点击满 3 次才真正触发崩溃。 */
    private int crashTestClicks = 0;

    /** 开发者署名连续点击计数（2 秒内有效），满 7 次解锁开发者模式开关。 */
    private int devTapCount = 0;
    private long devLastTap = 0L;
    private static final int DEV_UNLOCK_TAPS = 7;
    private static final long DEV_TAP_WINDOW_MS = 2000L;

    /** 自定义背景图选择器请求码。 */
    private static final int REQ_PICK_IMAGE = 1001;
    private static final int REQ_CROP = 1002;

    /** 使用的开源项目：{名称, 说明, 仓库地址}（仓库地址为空表示仅展示）。 */
    private static final String[][] PROJECTS = {
            {"SimpleFetch（B4QAQ）", "小米手环/手表互联协议，本应用桥接逻辑来源",
                    "https://github.com/B4QAQ/SimpleFetch-AstroBoxV2-Plugins"},
            {"AstroBox V2", "SimpleFetch 原 Rust 宿主，本应用移植来源", ""},
            {"Gadgetbridge", "V2 帧协议（SppPacketV2）参考实现",
                    "https://github.com/Freeyourgadget/Gadgetbridge"},
            {"Android Open Source Project", "Android 平台基础（AOSP）",
                    "https://source.android.com"},
            {"AuthKey 提取器", "提取器由该站点提供",
                    "https://ikun-cxkpro.top/miwear-auth/"},
    };

    private final Activity act;
    private final View root;
    private final Prefs prefs;
    private final Runnable onThemeChanged;
    /** 开发者模式开关变化时回调，用于即时刷新日志页 GET_DEVICEINFO 按钮可见性。 */
    private final Runnable onDeveloperModeChanged;
    /** 「快速绑定 MingChengAPI 账号」入口回调：由 MainActivity 弹出准备框开始读取。 */
    private final Runnable onBindRequested;
    /** 「应用」卡片回调：重载主页等页面，使主题/背景设置立即生效。 */
    private final Runnable onApplyRequested;
    private EditText etReconnectDelay;
    private EditText etReconnectMax;
    private EditText etSendDelay;

    public SettingsPage(Activity act, View root, Prefs prefs, Runnable onThemeChanged,
                        Runnable onDeveloperModeChanged, Runnable onBindRequested,
                        Runnable onApplyRequested) {
        this.act = act;
        this.root = root;
        this.prefs = prefs;
        this.onThemeChanged = onThemeChanged;
        this.onDeveloperModeChanged = onDeveloperModeChanged;
        this.onBindRequested = onBindRequested;
        this.onApplyRequested = onApplyRequested;

        TextView ver = root.findViewById(R.id.about_version);
        ver.setText("版本 v" + BuildConfig.VERSION_NAME + "（" + BuildConfig.VERSION_CODE + "）");

        root.findViewById(R.id.btn_open_source).setOnClickListener(v -> openUrl(APP_REPO));
        // 快速绑定入口常驻（即使主页入口已隐藏），点击后由 MainActivity 弹准备框开始读取
        View bindEntry = root.findViewById(R.id.bind_entry_card);
        if (bindEntry != null) {
            bindEntry.setOnClickListener(v -> {
                if (onBindRequested != null) onBindRequested.run();
            });
        }
        // 设备日志拉取入口（与 SF Next 同协议）
        View deviceLogEntry = root.findViewById(R.id.device_log_entry_card);
        if (deviceLogEntry != null) {
            deviceLogEntry.setOnClickListener(v ->
                    act.startActivity(new Intent(act, DeviceLogActivity.class)));
        }

        // 「应用」：重载主页等页面，使主题/背景设置立即生效（由 MainActivity recreate）
        View applyBtn = root.findViewById(R.id.btn_apply_theme);
        if (applyBtn != null) {
            applyBtn.setOnClickListener(v -> {
                if (onApplyRequested != null) onApplyRequested.run();
            });
        }

        // ===== 自动重连设备 =====
        android.widget.Switch swReconnect = root.findViewById(R.id.sw_auto_reconnect);
        swReconnect.setChecked(prefs.isAutoReconnectEnabled());
        swReconnect.setOnCheckedChangeListener((v, on) -> {
            prefs.setAutoReconnectEnabled(on);
            Toast.makeText(act,
                    on ? R.string.set_auto_reconnect_on : R.string.set_auto_reconnect_off,
                    Toast.LENGTH_SHORT).show();
        });

        // ===== 自动桥接最近应用 =====
        android.widget.Switch swAutoBridge = root.findViewById(R.id.sw_auto_bridge);
        swAutoBridge.setChecked(prefs.isAutoBridgeRecentEnabled());
        swAutoBridge.setOnCheckedChangeListener((v, on) -> {
            prefs.setAutoBridgeRecentEnabled(on);
            Toast.makeText(act,
                    on ? R.string.set_auto_bridge_on : R.string.set_auto_bridge_off,
                    Toast.LENGTH_SHORT).show();
        });

        // ===== 自定义重连参数（间隔秒 / 次数上限）=====
        etReconnectDelay = root.findViewById(R.id.et_reconnect_delay);
        etReconnectMax = root.findViewById(R.id.et_reconnect_max);
        etSendDelay = root.findViewById(R.id.et_send_delay);
        etReconnectDelay.setText(String.valueOf(prefs.getReconnectDelaySeconds()));
        etReconnectMax.setText(String.valueOf(prefs.getReconnectMax()));
        etSendDelay.setText(String.valueOf(prefs.getInstallSendDelayMs()));
        View.OnFocusChangeListener saveOnBlur = (v, hasFocus) -> {
            if (!hasFocus) saveReconnectParams();
        };
        etReconnectDelay.setOnFocusChangeListener(saveOnBlur);
        etReconnectMax.setOnFocusChangeListener(saveOnBlur);
        etSendDelay.setOnFocusChangeListener(saveOnBlur);

        // ===== 主题（纯色 / 自定义背景 + 模糊 + 压暗）=====
        setupUiStyle();
        setupTheme();

        // 滑杆数值与开关的强调色（固定蓝）
        int accent = 0xFF3D7DFE;
        TextView tvBlur = root.findViewById(R.id.tv_blur_value);
        TextView tvDim = root.findViewById(R.id.tv_dim_value);
        if (tvBlur != null) tvBlur.setTextColor(accent);
        if (tvDim != null) tvDim.setTextColor(accent);
        android.content.res.ColorStateList sl =
                android.content.res.ColorStateList.valueOf(accent);
        swReconnect.setThumbTintList(sl);
        swReconnect.setTrackTintList(sl);
        swAutoBridge.setThumbTintList(sl);
        swAutoBridge.setTrackTintList(sl);

        setupTransportMode();

        // 「点击闪退（测试）」：连续点击 3 次才触发崩溃，验证闪退日志是否被记录
        root.findViewById(R.id.btn_crash_test).setOnClickListener(v -> {
            crashTestClicks++;
            if (crashTestClicks >= 3) {
                crashTestClicks = 0;
                throw new RuntimeException("手动触发的崩溃测试（设置页「点击闪退」×3）");
            }
            Toast.makeText(act, "再点击 " + (3 - crashTestClicks) + " 次触发崩溃",
                    Toast.LENGTH_SHORT).show();
        });

        LinearLayout list = root.findViewById(R.id.project_list);
        for (String[] p : PROJECTS) {
            list.addView(buildProjectRow(p[0], p[1], p[2]));
        }

        // 关于页彩蛋：连续点击开发者署名解锁开发者模式开关
        setupDeveloperMode();

        // 页面自身换肤（系统栏由 MainActivity 统一设置）
        applySettingsTheme();
    }

    /** 连接传输方式：自动 / 优先 SPP / 仅 BLE。 */
    private void setupTransportMode() {
        final Button[] btns = {
                root.findViewById(R.id.btn_transport_auto),
                root.findViewById(R.id.btn_transport_spp),
                root.findViewById(R.id.btn_transport_ble)
        };
        final String[] modes = {"auto", "spp", "ble"};
        final int[] labels = {
                R.string.set_transport_auto, R.string.set_transport_spp, R.string.set_transport_ble
        };
        Runnable refresh = () -> {
            String cur = prefs.getTransportMode();
            for (int i = 0; i < btns.length; i++) {
                if (btns[i] != null) {
                    btns[i].setText((cur.equals(modes[i]) ? "✓ " : "") + act.getString(labels[i]));
                }
            }
        };
        for (int i = 0; i < btns.length; i++) {
            final String mode = modes[i];
            final int labelRes = labels[i];
            final Button btn = btns[i];
            if (btn != null) {
                btn.setOnClickListener(v -> {
                    prefs.setTransportMode(mode);
                    refresh.run();
                    Toast.makeText(act, "连接传输方式已设为：" + act.getString(labelRes)
                            + "（下次连接生效）", Toast.LENGTH_SHORT).show();
                });
            }
        }
        refresh.run();
    }

    /** 关于页连续点击「应用开发：小周」7 次（2 秒内）解锁开发者模式开关；状态持久化。 */
    private void setupDeveloperMode() {
        View devCard = root.findViewById(R.id.dev_mode_card);
        android.widget.Switch sw = root.findViewById(R.id.sw_developer_mode);
        View devLabel = root.findViewById(R.id.about_developer);
        if (devCard == null || sw == null || devLabel == null) return;

        if (prefs.isDeveloperModeUnlocked()) devCard.setVisibility(View.VISIBLE);
        sw.setChecked(prefs.isDeveloperModeEnabled());

        devLabel.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - devLastTap > DEV_TAP_WINDOW_MS) devTapCount = 0;
            devLastTap = now;
            if (prefs.isDeveloperModeUnlocked()) return;   // 已解锁，无需再计数
            devTapCount++;
            if (devTapCount >= DEV_UNLOCK_TAPS) {
                devTapCount = 0;
                prefs.setDeveloperModeUnlocked(true);
                devCard.setVisibility(View.VISIBLE);
                Toast.makeText(act, R.string.dev_mode_unlocked, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(act,
                        act.getString(R.string.dev_mode_unlock_hint, DEV_UNLOCK_TAPS - devTapCount),
                        Toast.LENGTH_SHORT).show();
            }
        });

        sw.setOnCheckedChangeListener((v, on) -> {
            prefs.setDeveloperModeEnabled(on);
            Toast.makeText(act, on ? R.string.dev_mode_on : R.string.dev_mode_off,
                    Toast.LENGTH_SHORT).show();
            if (onDeveloperModeChanged != null) onDeveloperModeChanged.run();
        });

        // 开关强调色（固定蓝），与其他开关一致
        android.content.res.ColorStateList sl =
                android.content.res.ColorStateList.valueOf(0xFF3D7DFE);
        sw.setThumbTintList(sl);
        sw.setTrackTintList(sl);
    }

    /** 构建一条可点击（有仓库地址时）的开源项目卡片。 */
    private View buildProjectRow(String name, String desc, final String url) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setBackgroundResource(R.drawable.card_bg);
        boolean clickable = url != null && !url.isEmpty();
        if (clickable) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> openUrl(url));
        }

        TextView t1 = new TextView(act);
        t1.setText(name);
        t1.setTextSize(14);
        t1.setTextColor(act.getColor(R.color.md_on_surface));
        row.addView(t1);

        TextView t2 = new TextView(act);
        t2.setText(desc);
        t2.setTextSize(12);
        t2.setTextColor(act.getColor(R.color.md_on_surface_variant));
        t2.setPadding(0, dp(4), 0, 0);
        row.addView(t2);

        if (clickable) {
            TextView t3 = new TextView(act);
            t3.setText(url);
            t3.setTextSize(11);
            t3.setTextColor(0xFF3D7DFE);
            t3.setPadding(0, dp(6), 0, 0);
            row.addView(t3);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    /** 设置页「主题」分区：纯色 / 自定义背景图（单选）+ 选图 + 模糊/压暗滑杆 + 实时预览。 */
    private void setupTheme() {
        android.widget.SeekBar seekBlur = root.findViewById(R.id.seek_blur);
        android.widget.SeekBar seekDim = root.findViewById(R.id.seek_dim);
        TextView tvBlur = root.findViewById(R.id.tv_blur_value);
        TextView tvDim = root.findViewById(R.id.tv_dim_value);

        seekBlur.setProgress(prefs.getThemeBlur());
        seekDim.setProgress(prefs.getThemeDim());
        tvBlur.setText(act.getString(R.string.set_theme_percent, prefs.getThemeBlur()));
        tvDim.setText(act.getString(R.string.set_theme_percent, prefs.getThemeDim()));

        View.OnClickListener pickImage = v -> openImagePicker();

        // 选择「纯色」：直接切换，隐藏自定义相关控件
        root.findViewById(R.id.opt_solid).setOnClickListener(v -> {
            prefs.setThemeMode(ThemeManager.MODE_SOLID);
            refreshThemeSelection();
            updateThemeVisibility();
            applyThemeLive();
        });

        // 选择「自定义背景图」：切到该模式；未选图则直接打开图片选择器
        View.OnClickListener onCustom = v -> {
            boolean hadImage = !prefs.getThemeImagePath().isEmpty();
            prefs.setThemeMode(ThemeManager.MODE_CUSTOM);
            refreshThemeSelection();
            if (!hadImage) {
                openImagePicker();
            }
            updateThemeVisibility();
            applyThemeLive();
        };
        root.findViewById(R.id.opt_custom).setOnClickListener(onCustom);
        root.findViewById(R.id.btn_pick_image).setOnClickListener(pickImage);

        seekBlur.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int p, boolean fromUser) {
                prefs.setThemeBlur(p);
                tvBlur.setText(act.getString(R.string.set_theme_percent, p));
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) { applyThemeLive(); }
        });

        seekDim.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int p, boolean fromUser) {
                prefs.setThemeDim(p);
                tvDim.setText(act.getString(R.string.set_theme_percent, p));
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) { applyThemeLive(); }
        });

        refreshThemeSelection();
        updateThemeVisibility();
        applyThemeLive();
    }

    /** 根据当前主题模式刷新两个选项的单选圆点。 */
    private void refreshThemeSelection() {
        boolean custom = prefs.getThemeMode().equals(ThemeManager.MODE_CUSTOM);
        updateRadioDot((ImageView) root.findViewById(R.id.opt_solid_radio), !custom);
        updateRadioDot((ImageView) root.findViewById(R.id.opt_custom_radio), custom);
    }

    /** 自定义模式下显示选图卡片与模糊/压暗滑杆；纯色模式隐藏。 */
    private void updateThemeVisibility() {
        boolean custom = prefs.getThemeMode().equals(ThemeManager.MODE_CUSTOM);
        int vis = custom ? View.VISIBLE : View.GONE;
        root.findViewById(R.id.theme_pick_card).setVisibility(vis);
        root.findViewById(R.id.theme_blur_card).setVisibility(vis);
        root.findViewById(R.id.theme_dim_card).setVisibility(vis);
        root.findViewById(R.id.theme_hint).setVisibility(vis);
        if (custom) loadPreview();
    }

    /** 将当前已选图片以缩略图形式展示于选图卡片。 */
    private void loadPreview() {
        ImageView preview = root.findViewById(R.id.theme_preview);
        String path = prefs.getThemeImagePath();
        if (path.isEmpty()) {
            preview.setImageDrawable(null);
            return;
        }
        Bitmap bmp = ThemeManager.decodeCustomBitmap(act, path, 200);
        if (bmp != null) preview.setImageBitmap(bmp);
        else preview.setImageDrawable(null);
    }

    /** 打开系统图片选择器（ACTION_OPEN_DOCUMENT），并请求持久读取授权。 */
    private void openImagePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            act.startActivityForResult(intent, REQ_PICK_IMAGE);
        } catch (Exception e) {
            Toast.makeText(act, R.string.set_theme_pick_hint, Toast.LENGTH_SHORT).show();
        }
    }

    /** MainActivity 转发图片选择 / 裁剪结果；返回 true 表示本页已消费。 */
    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_PICK_IMAGE && resultCode == Activity.RESULT_OK && data != null) {
            Uri uri = data.getData();
            Log.i("SFD.Theme", "onActivityResult: uri=" + uri);
            if (uri != null) {
                Intent it = new Intent(act, CropActivity.class);
                it.setData(uri);
                it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    act.startActivityForResult(it, REQ_CROP);
                } catch (Exception e) {
                    Toast.makeText(act, R.string.crop_failed, Toast.LENGTH_SHORT).show();
                }
            }
            return true;
        } else if (requestCode == REQ_CROP && resultCode == Activity.RESULT_OK && data != null) {
            String path = data.getStringExtra(CropActivity.EXTRA_PATH);
            Log.i("SFD.Theme", "onActivityResult(crop): path=" + path);
            if (path != null) {
                prefs.setThemeImagePath(path);
                prefs.setThemeMode(ThemeManager.MODE_CUSTOM);
                refreshThemeSelection();
                updateThemeVisibility();
                applyThemeLive();
                Toast.makeText(act, R.string.set_theme_applied, Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        return false;
    }

    /** 设置页「切换主题」分区：UI 风格单选（经典圆角 / 倾斜几何）。切换后重建 MainActivity。 */
    private void setupUiStyle() {
        refreshStyleSelection();
        root.findViewById(R.id.opt_style_classic).setOnClickListener(v -> {
            // 已是经典则无需提示；从倾斜几何切回经典需二次确认（经典 UI 显示问题较多）
            if (!prefs.isObliqueStyle()) return;
            new AlertDialog.Builder(act)
                    .setTitle(R.string.set_style_classic_warn_title)
                    .setMessage(R.string.set_style_classic_warn_msg)
                    .setPositiveButton(R.string.set_style_confirm, (d, w) -> {
                        prefs.setUiStyle(Prefs.UI_STYLE_CLASSIC);
                        refreshStyleSelection();
                        if (onThemeChanged != null) onThemeChanged.run();
                    })
                    .setNegativeButton(R.string.set_style_cancel, null)
                    .show();
        });
        root.findViewById(R.id.opt_style_oblique).setOnClickListener(v -> {
            prefs.setUiStyle(Prefs.UI_STYLE_OBLIQUE);
            refreshStyleSelection();
            if (onThemeChanged != null) onThemeChanged.run();
        });
    }

    /** 刷新「切换主题」选项的单选圆点。 */
    private void refreshStyleSelection() {
        boolean oblique = prefs.isObliqueStyle();
        updateRadioDot((ImageView) root.findViewById(R.id.opt_style_classic_radio), !oblique);
        updateRadioDot((ImageView) root.findViewById(R.id.opt_style_oblique_radio), oblique);
    }

    /**
     * 单选点：经典主题用圆形 radio_on/off 背景；倾斜几何用方形（选中实心蓝 / 未选中蓝色描边）。
     * 两套资源分别放在 background 与 imageDrawable，切换时必须清掉另一套避免叠加。
     */
    private void updateRadioDot(ImageView iv, boolean on) {
        if (iv == null) return;
        if (prefs.isObliqueStyle()) {
            iv.setBackgroundResource(0);
            android.graphics.drawable.GradientDrawable dot =
                    new android.graphics.drawable.GradientDrawable();
            dot.setCornerRadius(0f);
            if (on) dot.setColor(0xFF3D7DFE);
            else {
                dot.setColor(0x00000000);
                dot.setStroke(dp(2), 0xFF3D7DFE);
            }
            iv.setImageDrawable(dot);
        } else {
            iv.setImageDrawable(null);
            iv.setBackgroundResource(on ? R.drawable.radio_on : R.drawable.radio_off);
        }
    }

    /** 立即将当前主题应用到本页背景，并刷新状态提示。 */
    public void applyThemeLive() {
        boolean oblique = prefs.isObliqueStyle();
        boolean custom = prefs.getThemeMode().equals(ThemeManager.MODE_CUSTOM);
        if (custom) {
            ThemeManager.applyBackground(act, root);
        } else if (oblique) {
            root.setBackground(ThemeManager.createObliqueBackdrop(act));
        } else {
            root.setBackgroundColor(act.getColor(R.color.md_surface));
        }
        TextView hint = root.findViewById(R.id.theme_hint);
        if (!custom) {
            hint.setText(R.string.set_theme_solid);
        } else if (ThemeManager.hasCustomImage(act)) {
            hint.setText(R.string.set_theme_applied);
        } else {
            hint.setText(R.string.set_theme_pick_hint);
        }
    }

    /**
     * 倾斜几何同步到设置页：背景、卡片切角、按钮斜切、输入框、开关、单选点、
     * 滑杆、分隔线与文字配色全部按主页 applyObliqueSkin() 的同一套规则换肤。
     * 经典主题下不做处理（视图由 XML 原始状态呈现；主题切换由 MainActivity recreate）。
     * 系统栏配色由 MainActivity 统一处理。
     */
    public void applySettingsTheme() {
        if (!prefs.isObliqueStyle()) return;
        boolean custom = ThemeManager.MODE_CUSTOM.equals(prefs.getThemeMode());
        if (custom) {
            ThemeManager.applyBackground(act, root);
        } else {
            root.setBackground(ThemeManager.createObliqueBackdrop(act));
        }
        final int ink = act.getColor(R.color.oblique_ink);
        final int dim = act.getColor(R.color.oblique_dim);
        final int line = act.getColor(R.color.oblique_line);
        final int panel = act.getColor(R.color.oblique_panel_frost);
        final int panel2 = act.getColor(R.color.oblique_panel2_frost);
        final int accent = 0xFF3D7DFE;
        final int onAccent = act.getColor(R.color.oblique_on_accent);
        skinSettingsOblique(root.findViewById(R.id.settings_scroll),
                ink, dim, line, panel, panel2, accent, onAccent);
        // 状态提示在 applyThemeLive() 里会被改写文案，这里只保证颜色统一
        TextView hint = root.findViewById(R.id.theme_hint);
        if (hint != null) hint.setTextColor(dim);
    }

    /**
     * 递归把设置页内所有控件倾斜几何化；幂等，重复调用颜色/背景不会叠加。
     * 卡片 → 切角磨砂面板；按钮 → 斜切；输入框 → 斜切描边；开关 → 蓝色；
     * 单选点 → 方形（选中实心蓝，未选中蓝色描边）；滑杆 → 蓝色；文字 → ink/dim。
     */
    private void skinSettingsOblique(View v, int ink, int dim, int line,
                                     int panel, int panel2, int accent, int onAccent) {
        if (v == null) return;
        if (v instanceof ViewGroup) {
            if ("card".equals(v.getTag())) {
                v.setBackground(new CutCornerDrawable(panel, line, dp(1), dp(16)));
            }
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                skinSettingsOblique(g.getChildAt(i), ink, dim, line, panel, panel2, accent, onAccent);
            }
        }
        if (v instanceof android.widget.Switch) {
            android.widget.Switch s = (android.widget.Switch) v;
            s.setThumbTintList(android.content.res.ColorStateList.valueOf(accent));
            s.setTrackTintList(new android.content.res.ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{accent, 0x668E8EA6}));
        } else if (v instanceof EditText) {
            EditText e = (EditText) v;
            e.setBackground(new SlantDrawable(panel2, line, dp(1)));
            e.setTextColor(ink);
            e.setHintTextColor(dim);
            e.setHighlightColor(0x663D7DFE);
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.graphics.drawable.GradientDrawable cursor =
                        new android.graphics.drawable.GradientDrawable();
                cursor.setSize(Math.max(1, dp(2)), (int) e.getTextSize());
                cursor.setColor(accent);
                e.setTextCursorDrawable(cursor);
            }
        } else if (v instanceof Button) {
            Button b = (Button) v;
            boolean primary = b.getId() == R.id.btn_open_source;
            b.setBackground(new SlantDrawable(primary ? accent : panel2,
                    primary ? 0 : line, primary ? 0 : dp(1)));
            b.setTextColor(primary ? onAccent : ink);
            b.setAllCaps(false);
            b.setMinHeight(0);
            b.setPadding(dp(16), b.getPaddingTop(), dp(16), b.getPaddingBottom());
        } else if (v instanceof TextView) {
            TextView t = (TextView) v;
            int c = t.getCurrentTextColor();
            if (c == 0xFF1A1B1E || c == 0xFFF5F5F8) t.setTextColor(ink);
            else if (c == 0xFF5B5E66 || c == 0xFF8E8EA6) t.setTextColor(dim);
        } else if (v instanceof SeekBar) {
            SeekBar sb = (SeekBar) v;
            sb.setThumbTintList(android.content.res.ColorStateList.valueOf(accent));
            sb.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
        } else if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            int id = iv.getId();
            if (id == R.id.opt_style_classic_radio || id == R.id.opt_style_oblique_radio
                    || id == R.id.opt_solid_radio || id == R.id.opt_custom_radio) {
                // 单选点改为方形：选中实心蓝，未选中蓝色描边（与主页方形图标块一致）
                boolean on = id == R.id.opt_style_oblique_radio
                        ? prefs.isObliqueStyle()
                        : id == R.id.opt_style_classic_radio
                        ? !prefs.isObliqueStyle()
                        : id == R.id.opt_solid_radio
                        ? !ThemeManager.MODE_CUSTOM.equals(prefs.getThemeMode())
                        : ThemeManager.MODE_CUSTOM.equals(prefs.getThemeMode());
                updateRadioDot(iv, on);
            } else if (id == R.id.theme_preview) {
                iv.setBackground(new SlantDrawable(panel2, line, dp(1)));
            }
        } else if ("divider".equals(v.getTag())) {
            v.setBackgroundColor(line);
        }
    }

    /** 用系统浏览器打开外部链接；无浏览器时给出提示。 */
    private void openUrl(String url) {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(act, "无法打开浏览器: " + url, Toast.LENGTH_LONG).show();
        }
    }

    /** MainActivity.onPause 转发：退出前确保最新输入已落盘。 */
    public void onPause() {
        if (etReconnectDelay != null && etReconnectMax != null) {
            saveReconnectParams();
        }
    }

    private int dp(int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    /** 读取并保存重连参数（秒 / 次数）与发包延时（毫秒），超出合理范围则夹紧到默认。 */
    private void saveReconnectParams() {
        int delay = parseClamp(etReconnectDelay.getText().toString(), 1, 600,
                prefs.getReconnectDelaySeconds());
        int max = parseClamp(etReconnectMax.getText().toString(), 1, 50,
                prefs.getReconnectMax());
        prefs.setReconnectDelaySeconds(delay);
        prefs.setReconnectMax(max);
        etReconnectDelay.setText(String.valueOf(delay));
        etReconnectMax.setText(String.valueOf(max));
        if (etSendDelay != null) {
            int sendDelay = parseClamp(etSendDelay.getText().toString(), 0, 500,
                    prefs.getInstallSendDelayMs());
            prefs.setInstallSendDelayMs(sendDelay);
            etSendDelay.setText(String.valueOf(sendDelay));
        }
    }

    private static int parseClamp(String s, int min, int max, int fallback) {
        int v;
        try {
            v = Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
        if (v < min) return min;
        if (v > max) return max;
        return v;
    }
}

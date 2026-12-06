package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.Locale;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.store.Prefs;

/**
 * 「用户中心 · 设备绑定」全屏覆盖页控制器。
 *
 * 由结果弹窗底部的「前往 用户中心进行绑定」打开，应用内 WebView 加载
 * https://api.b4qaq.cn/user/devices（与「账号」Tab 共用 WebView Cookie，登录状态保留）。
 *
 * 底部「信息浮窗」默认收起、点击标题栏展开，展开后显示信息来源提示、「是否允许弹出键盘」
 * 开关、下一项指示与本次读取到的四项信息。点击任意一项通过注入的 FILL_JS 把该值填入网页中
 * 当前正在输入的文本框；填入或用户手动输入完成（change）后，脚本通知原生把「下一项」指针
 * 自动推进，并在允许键盘时自动 focus 网页里的下一个输入框。
 *
 * 开关关闭时填入后主动 blur 输入框并隐藏软键盘，避免键盘遮挡底部浮窗；开关状态持久化。
 *
 * 「一键绑定」页（/bind?deviceName=&deviceId=&onlyId=）URL 已带齐设备信息，因此隐藏底部信息
 * 浮窗并会话级强制允许键盘弹出；顶栏「我已完成」在两种绑定页通用，点击后由 MainActivity
 * 关闭页面并进入「绑定是否已完成」确认流程。
 */
public class BindWebPage {

    public static final String DEVICES_URL = "https://api.b4qaq.cn/user/devices";

    private static final int ACCENT = 0xFF3D7DFE;

    /**
     * 注入到页面的脚本：记住最后聚焦的输入框；提供 __sfdBindFill(value, allowKb) 填入入口；
     * 监听 change（输入完成）通知原生推进下一项，并在允许键盘时 focus 网页下一个输入框。
     * 填入期间用 __sfdBindFilling 标记跳过 change 回调，避免与原生侧的推进重复计数。
     */
    private static final String FILL_JS =
            "(function(){"
          + "if(window.__sfdBindInstalled)return;window.__sfdBindInstalled=true;"
          // 默认允许聚焦/弹键盘：一键绑定页不显示浮窗开关，必须保证网页输入框可正常聚焦
          + "if(window.__sfdBindAllowKb===undefined)window.__sfdBindAllowKb=true;"
          + "var last=null;"
          + "function editable(el){if(!el)return false;var t=(el.tagName||'').toUpperCase();"
          + "if(t==='INPUT'||t==='TEXTAREA')return !el.disabled&&!el.readOnly;"
          + "return el.isContentEditable===true;}"
          + "function active(){var el=document.activeElement;if(editable(el))return el;"
          + "try{if(el&&el.tagName==='IFRAME'){var a=el.contentDocument.activeElement;"
          + "if(editable(a))return a;}}catch(e){}"
          + "try{if(last&&editable(last)&&last.isConnected!==false)return last;}catch(e){}"
          + "return null;}"
          + "function focusNext(el){try{if(!window.__sfdBindAllowKb)return;"
          + "var a=document.querySelectorAll('input,textarea');"
          + "for(var i=0;i<a.length;i++){if(a[i]===el&&i+1<a.length&&editable(a[i+1])){"
          + "a[i+1].focus();return;}}}catch(e){}}"
          + "document.addEventListener('focusin',function(e){if(editable(e.target)){last=e.target;"
          + "try{if(!window.__sfdBindAllowKb){e.target.blur();}}catch(err){}}},true);"
          + "document.addEventListener('change',function(e){"
          + "if(!editable(e.target))return;"
          + "try{if(!window.__sfdBindFilling){SFDBind.onFieldDone();}}catch(err){}"
          + "focusNext(e.target);},true);"
          + "window.__sfdBindFill=function(v,allowKb){"
          + "window.__sfdBindAllowKb=!!allowKb;"
          + "var el=active();if(!el)return 'NO_INPUT';"
          + "window.__sfdBindFilling=true;"
          + "if(el.isContentEditable){el.textContent=v;}else{"
          + "var proto=(el.tagName==='TEXTAREA')?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
          + "try{var d=Object.getOwnPropertyDescriptor(proto,'value');"
          + "if(d&&d.set)d.set.call(el,v);else el.value=v;}catch(e){el.value=v;}}"
          + "el.dispatchEvent(new Event('input',{bubbles:true}));"
          + "el.dispatchEvent(new Event('change',{bubbles:true}));"
          + "window.__sfdBindFilling=false;"
          + "if(allowKb){try{el.focus();}catch(e){}}else{try{el.blur();}catch(e){}}"
          + "return 'OK';};"
          + "})();";

    private static final int OBLIQUE_BG = 0xFF0A1018;
    private static final int OBLIQUE_ICON = 0xFF7DA8FF;

    private final Activity act;
    private final View root;
    private final Runnable onClose;
    /** 顶栏「我已完成」回调：由 MainActivity 关闭绑定页并弹出完成确认框。 */
    private final Runnable onDone;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Prefs prefs;

    private WebView webView;
    private ProgressBar progress;
    private View topBar;
    private TextView title;
    private TextView urlText;
    private ImageButton closeBtn;
    private ImageButton refreshBtn;
    private TextView doneBtn;

    private View floatPanel;
    private View floatHeader;
    private View floatBody;
    private TextView floatTitle;
    private TextView floatCount;
    private TextView floatToggle;
    private TextView floatHint;
    private TextView floatSource;
    private TextView floatNext;
    private Switch keyboardSwitch;
    private LinearLayout floatRows;

    private final String[] labels = new String[4];
    private final String[] values = new String[4];
    /** 数据行在 floatRows 中的子 View 索引（前面插入了两个分类标题）。 */
    private final int[] rowChildIndex = new int[4];
    private String sourceDesc;
    /** 下一项待填索引：0..3 对应四项，4 表示已全部填入。 */
    private int nextIndex;
    private boolean allowKeyboard;
    private boolean oblique;
    private boolean expanded;
    private boolean loaded;
    /** 当前已加载的网页地址；一键绑定传入的 /bind 链接与已加载地址不同时会重新加载。 */
    private String loadedUrl;
    /**
     * 一键绑定页（/bind?...）模式：URL 已带齐设备信息，无需底部信息浮窗；
     * 同时会话级强制允许键盘弹出，不受浮窗「是否允许弹出键盘」开关影响。
     */
    private boolean oneKeyMode;
    private boolean destroyed;

    public BindWebPage(Activity act, View root, Runnable onClose, Runnable onDone) {
        this.act = act;
        this.root = root;
        this.onClose = onClose;
        this.onDone = onDone;
        this.prefs = new Prefs(act);

        webView = root.findViewById(R.id.bind_web_view);
        progress = root.findViewById(R.id.bind_web_progress);
        topBar = root.findViewById(R.id.bind_web_topbar);
        title = root.findViewById(R.id.bind_web_title);
        urlText = root.findViewById(R.id.bind_web_url);
        closeBtn = root.findViewById(R.id.bind_web_close);
        refreshBtn = root.findViewById(R.id.bind_web_refresh);
        doneBtn = root.findViewById(R.id.bind_web_done);

        floatPanel = root.findViewById(R.id.bind_float_panel);
        floatHeader = root.findViewById(R.id.bind_float_header);
        floatBody = root.findViewById(R.id.bind_float_body);
        floatTitle = root.findViewById(R.id.bind_float_title);
        floatCount = root.findViewById(R.id.bind_float_count);
        floatToggle = root.findViewById(R.id.bind_float_toggle);
        floatHint = root.findViewById(R.id.bind_float_hint);
        floatSource = root.findViewById(R.id.bind_float_source);
        floatNext = root.findViewById(R.id.bind_float_next);
        keyboardSwitch = root.findViewById(R.id.bind_float_keyboard_switch);
        floatRows = root.findViewById(R.id.bind_float_rows);

        labels[0] = act.getString(R.string.bind_label_product);
        labels[1] = act.getString(R.string.bind_label_device_id);
        labels[2] = act.getString(R.string.bind_label_serial);
        labels[3] = act.getString(R.string.bind_label_apikey);

        closeBtn.setOnClickListener(v -> { if (onClose != null) onClose.run(); });
        refreshBtn.setOnClickListener(v -> reload());
        doneBtn.setOnClickListener(v -> { if (onDone != null) onDone.run(); });
        floatHeader.setOnClickListener(v -> toggleExpand());

        allowKeyboard = prefs.isBindAllowKeyboard();
        keyboardSwitch.setChecked(allowKeyboard);
        ColorStateList accentTint = ColorStateList.valueOf(ACCENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            keyboardSwitch.setThumbTintList(accentTint);
            keyboardSwitch.setTrackTintList(accentTint);
        }
        keyboardSwitch.setOnCheckedChangeListener((v, on) -> {
            allowKeyboard = on;
            prefs.setBindAllowKeyboard(on);
            toast(act.getString(on ? R.string.bind_float_keyboard_on
                    : R.string.bind_float_keyboard_off));
            if (!on) hideKeyboard();
            syncAllowKeyboardToJs();
        });

        configureWebView();
        nextIndex = 0;
        buildRows();
        updateNextHint();
        updateToggleText();
    }

    /** JS → 原生桥：网页里输入完成（change）时把浮窗「下一项」指针自动推进。 */
    private static final class JsBridge {
        private final Handler main;
        private final Runnable onFieldDone;
        JsBridge(Handler main, Runnable onFieldDone) {
            this.main = main;
            this.onFieldDone = onFieldDone;
        }
        @JavascriptInterface
        public void onFieldDone() {
            main.post(onFieldDone);
        }
    }

    /**
     * 打开绑定页并更新浮窗数据；网页只在首次打开时加载，之后保留当前界面（不刷新）。
     * sourceDesc 为「应用名（包名）」来源描述，用于浮窗顶部的来源提示。
     */
    public void show(String product, String deviceId, String serial, String apiKey,
                     String sourceDesc) {
        show(product, deviceId, serial, apiKey, sourceDesc, DEVICES_URL);
    }

    /**
     * 打开绑定页并加载指定地址：常规「前往 用户中心」用 /user/devices，
     * 「一键绑定」用拼接好的 /bind?deviceName=&deviceId=&onlyId=。
     * 地址与当前已加载的不同（或尚未加载）时才会重新加载，否则保留当前网页。
     *
     * 一键绑定页：URL 已带齐设备信息，隐藏底部信息浮窗，并会话级强制允许键盘弹出；
     * 不改动浮窗「是否允许弹出键盘」开关的持久化值，切回用户中心页后自动恢复原设置。
     */
    public void show(String product, String deviceId, String serial, String apiKey,
                     String sourceDesc, String url) {
        if (destroyed) return;
        this.sourceDesc = sourceDesc;
        String target = (url == null || url.isEmpty()) ? DEVICES_URL : url;
        oneKeyMode = !DEVICES_URL.equals(target);
        nextIndex = 0;
        setData(product, deviceId, serial, apiKey);
        updateNextHint();
        floatSource.setText(act.getString(R.string.bind_float_source,
                sourceDesc == null || sourceDesc.isEmpty()
                        ? act.getString(R.string.bind_source_unknown) : sourceDesc));
        // 一键绑定页不显示设备信息浮窗；用户中心页正常显示（可展开 / 收起）
        floatPanel.setVisibility(oneKeyMode ? View.GONE : View.VISIBLE);
        if (oneKeyMode) {
            expanded = false;
            floatBody.setVisibility(View.GONE);
            updateToggleText();
        }
        root.setVisibility(View.VISIBLE);
        root.bringToFront();
        if (!loaded || !target.equals(loadedUrl)) {
            loaded = true;
            loadedUrl = target;
            progress.setVisibility(View.VISIBLE);
            webView.loadUrl(target);
        }
        syncAllowKeyboardToJs();
    }

    /**
     * 是否允许网页输入框聚焦 / 弹出键盘：
     * 一键绑定页恒为 true（无浮窗开关可操作），用户中心页跟随浮窗开关。
     */
    private boolean isKeyboardAllowed() {
        return oneKeyMode || allowKeyboard;
    }

    /** 关闭绑定页（由 MainActivity 统一处理返回键与状态）。 */
    public void hide() {
        if (root != null) root.setVisibility(View.GONE);
        hideKeyboard();
    }

    /** 更新本次读取到的四项信息并重建浮窗行。 */
    public void setData(String product, String deviceId, String serial, String apiKey) {
        values[0] = product;
        values[1] = deviceId;
        values[2] = serial;
        values[3] = apiKey;
        buildRows();
    }

    /**
     * 动态生成信息行，与读取结果弹窗一致按分类分组：
     * 分类一 · 使用设备信息激活 → 设备名 / 设备标识 / 设备序列号；
     * 分类二 · 使用APIKEY激活 → APIKEY。点击整行即尝试填入网页当前输入框。
     */
    private void buildRows() {
        if (floatRows == null) return;
        floatRows.removeAllViews();
        int count = 0;
        int child = 0;
        // 分类一标题
        floatRows.addView(groupHeader(act.getString(R.string.bind_group1)));
        child++;
        for (int i = 0; i < 3; i++) {
            child = addRow(i, child);
            if (values[i] != null && !values[i].isEmpty()) count++;
        }
        // 分类二标题
        floatRows.addView(groupHeader(act.getString(R.string.bind_group2)));
        child++;
        child = addRow(3, child);
        if (values[3] != null && !values[3].isEmpty()) count++;
        floatCount.setText(act.getString(R.string.bind_float_count, count));
        applyRowTheme();
    }

    /** 添加一条数据行并记录其在 floatRows 中的子 View 索引。 */
    private int addRow(int i, int child) {
        View row = LayoutInflater.from(act)
                .inflate(R.layout.bind_float_row, floatRows, false);
        TextView label = row.findViewById(R.id.bind_float_row_label);
        TextView value = row.findViewById(R.id.bind_float_row_value);
        label.setText(labels[i]);
        final String v = values[i];
        value.setText(v == null ? act.getString(R.string.bind_not_found) : v);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) row.getLayoutParams();
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);
        final String labelText = labels[i];
        row.setOnClickListener(x -> fill(labelText, v));
        floatRows.addView(row);
        rowChildIndex[i] = child;
        return child + 1;
    }

    /** 分类分组标题：固定蓝色，与读取结果弹窗一致。 */
    private TextView groupHeader(String text) {
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextSize(11.5f);
        tv.setTypeface(tv.getTypeface(), Typeface.BOLD);
        tv.setTextColor(ACCENT);
        tv.setTag("group_header");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(2);
        lp.bottomMargin = dp(5);
        tv.setLayoutParams(lp);
        return tv;
    }

    /** 展开 / 收起浮窗。 */
    private void toggleExpand() {
        expanded = !expanded;
        floatBody.setVisibility(expanded ? View.VISIBLE : View.GONE);
        updateToggleText();
    }

    private void updateToggleText() {
        floatToggle.setText(act.getString(expanded
                ? R.string.bind_float_collapse : R.string.bind_float_expand)
                + (expanded ? " ▴" : " ▾"));
    }

    /** 输入完一项（填入成功或网页里手动输入完成）后自动推进到下一项并高亮。 */
    private void advanceNext() {
        if (destroyed || root.getVisibility() != View.VISIBLE) return;
        if (nextIndex < 4) nextIndex++;
        updateNextHint();
        applyRowTheme();
        // 一键绑定页无浮窗，键盘完全交给网页输入框自己管理，原生侧不主动拉起
        if (!oneKeyMode && isKeyboardAllowed()) showKeyboard();
    }

    private void updateNextHint() {
        if (floatNext == null) return;
        floatNext.setText(nextIndex < 4
                ? act.getString(R.string.bind_float_next, labels[nextIndex])
                : act.getString(R.string.bind_float_next_done));
    }

    /**
     * 把一项信息填入网页中当前正在输入的文本框。
     * 每次点击都先幂等注入 FILL_JS，保证 SPA 重新渲染或页面刚跳转后依然可用。
     * 开关关闭时填入后隐藏软键盘；填入成功即自动推进「下一项」。
     */
    private void fill(String label, String value) {
        if (destroyed || webView == null) return;
        if (value == null || value.isEmpty()) {
            toast(act.getString(R.string.bind_fill_no_value));
            return;
        }
        final String kb = isKeyboardAllowed() ? "true" : "false";
        final String expr = "window.__sfdBindAllowKb=" + kb + ";"
                + "(window.__sfdBindFill ? window.__sfdBindFill("
                + JSONObject.quote(value) + "," + kb + ") : 'NO_SCRIPT')";
        // 先幂等安装脚本，再在其回调里执行填入，确保 SPA 重新渲染后也能立即生效
        webView.evaluateJavascript(FILL_JS, s ->
                webView.evaluateJavascript(expr, result -> {
                    if (result != null && result.contains("OK")) {
                        toast(act.getString(R.string.bind_fill_done, label));
                        if (isKeyboardAllowed()) showKeyboard(); else hideKeyboard();
                        advanceNext();
                    } else {
                        toast(act.getString(R.string.bind_fill_no_input));
                    }
                }));
    }

    /** 关闭键盘：开关关闭时填入后调用，避免软键盘遮挡底部浮窗。 */
    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager)
                    act.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && webView != null) {
                imm.hideSoftInputFromWindow(webView.getWindowToken(), 0);
            }
        } catch (Exception ignored) { }
    }

    /**
     * 弹出键盘：开关开启时，填入或自动跳到下一项后调用。
     * JS 里的 focus() 在 WebView 失去焦点（刚点了原生浮窗）后不会自动弹出软键盘，
     * 必须由原生侧 requestFocus + showSoftInput 才能可靠拉起。
     */
    private void showKeyboard() {
        if (destroyed || webView == null) return;
        main.postDelayed(() -> {
            try {
                InputMethodManager imm = (InputMethodManager)
                        act.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null && webView != null && !destroyed) {
                    webView.requestFocus();
                    imm.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT);
                }
            } catch (Exception ignored) { }
        }, 120);
    }

    /**
     * 把键盘状态同步给页面脚本（focusin 时据此决定是否 blur 输入框）。
     * 一键绑定页强制同步 true，保证网页输入框可正常聚焦并弹出键盘。
     * 注意：evaluateJavascript 需在 UI 线程调用。
     */
    private void syncAllowKeyboardToJs() {
        if (destroyed || webView == null || !loaded) return;
        webView.evaluateJavascript(
                "window.__sfdBindAllowKb=" + (isKeyboardAllowed() ? "true" : "false") + ";", null);
    }

    /** 返回键：网页可回退时先回退网页，返回 true 表示已消费。 */
    public boolean onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
    }

    /** 顶部刷新按钮：主动重新加载网页。 */
    public void reload() {
        if (destroyed || webView == null) return;
        toast(act.getString(R.string.bind_web_reloading));
        progress.setVisibility(View.VISIBLE);
        webView.reload();
    }

    /** 两套主题换肤：经典圆角白卡 / 倾斜几何不透明深色斜切面板。 */
    public void applyTheme(boolean oblique) {
        this.oblique = oblique;
        int bg = oblique ? OBLIQUE_BG : act.getColor(R.color.md_surface);
        root.setBackgroundColor(bg);
        topBar.setBackgroundColor(bg);
        title.setTextColor(oblique ? 0xFFFFFFFF : act.getColor(R.color.md_on_surface));
        urlText.setTextColor(oblique ? 0xFF8E9AB2 : act.getColor(R.color.md_on_surface_variant));
        if (webView != null) webView.setBackgroundColor(bg);
        int icon = oblique ? OBLIQUE_ICON : act.getColor(R.color.md_primary);
        closeBtn.setImageTintList(ColorStateList.valueOf(icon));
        refreshBtn.setImageTintList(ColorStateList.valueOf(icon));
        doneBtn.setTextColor(icon);

        int ink = oblique ? act.getColor(R.color.oblique_ink) : act.getColor(R.color.md_on_surface);
        int dim = oblique ? act.getColor(R.color.oblique_dim) : act.getColor(R.color.md_on_surface_variant);
        if (oblique) {
            floatPanel.setBackground(new CutCornerDrawable(
                    act.getColor(R.color.oblique_panel), act.getColor(R.color.oblique_line),
                    dp(1), dp(16)));
        } else {
            floatPanel.setBackgroundResource(R.drawable.bind_float_bg);
        }
        floatTitle.setTextColor(ink);
        floatCount.setTextColor(dim);
        floatToggle.setTextColor(oblique ? OBLIQUE_ICON : act.getColor(R.color.md_primary));
        floatHint.setTextColor(dim);
        floatSource.setTextColor(oblique ? OBLIQUE_ICON : act.getColor(R.color.md_primary));
        floatNext.setTextColor(oblique ? OBLIQUE_ICON : act.getColor(R.color.md_primary));
        keyboardSwitch.setTextColor(ink);
        applyRowTheme();
    }

    /** 对动态生成的行应用当前主题；分类标题固定蓝色，「下一项」所在行高亮。 */
    private void applyRowTheme() {
        if (floatRows == null) return;
        for (int c = 0; c < floatRows.getChildCount(); c++) {
            View row = floatRows.getChildAt(c);
            if ("group_header".equals(row.getTag())) {
                ((TextView) row).setTextColor(ACCENT);
                continue;
            }
            int i = -1;
            for (int k = 0; k < 4; k++) {
                if (rowChildIndex[k] == c) { i = k; break; }
            }
            if (i < 0) continue;
            TextView label = row.findViewById(R.id.bind_float_row_label);
            TextView value = row.findViewById(R.id.bind_float_row_value);
            TextView action = row.findViewById(R.id.bind_float_row_action);
            boolean isNext = (i == nextIndex);
            action.setText(act.getString(isNext
                    ? R.string.bind_float_row_next : R.string.bind_float_fill));
            if (oblique) {
                row.setBackground(new SlantDrawable(
                        act.getColor(R.color.oblique_panel2),
                        isNext ? ACCENT : act.getColor(R.color.oblique_line), dp(1)));
                label.setTextColor(act.getColor(R.color.oblique_dim));
                value.setTextColor(act.getColor(R.color.oblique_ink));
                action.setTextColor(OBLIQUE_ICON);
            } else {
                row.setBackgroundResource(isNext
                        ? R.drawable.bind_option_bg_sel : R.drawable.bind_row_bg);
                label.setTextColor(act.getColor(R.color.md_on_surface_variant));
                value.setTextColor(act.getColor(R.color.md_on_surface));
                action.setTextColor(act.getColor(R.color.md_primary));
            }
        }
    }

    private void configureWebView() {
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setSaveFormData(false);
        ws.setUserAgentString("Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        webView.addJavascriptInterface(new JsBridge(main, this::advanceNext), "SFDBind");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;   // 站内链接一律留在 WebView 内
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progress.setVisibility(View.GONE);
                // 页面加载完成后安装填入脚本（同源白名单，避免注入到第三方页面）
                if (trusted(url) && !destroyed) {
                    webView.evaluateJavascript(FILL_JS, null);
                    syncAllowKeyboardToJs();
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode,
                                        String description, String failingUrl) {
                progress.setVisibility(View.GONE);
                toast(act.getString(R.string.bind_web_load_fail));
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progress.getVisibility() == View.VISIBLE) {
                    progress.setProgress(newProgress);
                }
            }
        });
    }

    /** 只对 b4qaq.cn 的 https 页面注入填入脚本。 */
    private boolean trusted(String url) {
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost();
            if (host == null) return false;
            String h = host.toLowerCase(Locale.ROOT);
            return "https".equalsIgnoreCase(u.getScheme())
                    && (h.equals("api.b4qaq.cn") || h.endsWith(".b4qaq.cn"));
        } catch (Exception e) {
            return false;
        }
    }

    private void toast(String s) {
        main.post(() -> Toast.makeText(act, s, Toast.LENGTH_SHORT).show());
    }

    private int dp(int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    /** Activity 真正销毁时释放 WebView。 */
    public void destroy() {
        destroyed = true;
        main.removeCallbacksAndMessages(null);
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
    }
}

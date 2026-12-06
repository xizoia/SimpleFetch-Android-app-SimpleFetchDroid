package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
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
 * 「账号」Tab 内嵌页控制器（不再是独立 Activity）。
 *
 * WebView 实例常驻（切走仅 View.GONE），离开再回来不会重新加载页面，因此登录状态与
 * Cookie 始终保留。快速绑定的「一键绑定」与「前往 用户中心进行绑定」不再打开新的覆盖
 * 页面，而是由 {@link #openBindFlow} 切到本 Tab 并在同一个 WebView 内加载 /bind?... 或
 * /user/devices —— 在网页里登录后 Cookie 不会再出现「绑定页与账号页不同步」的问题。
 *
 * 顶栏网址栏实时显示当前所在网址：onPageStarted / doUpdateVisitedHistory / onPageFinished
 * 都会同步实际 URL（含网页内链接跳转与 SPA pushState）；左上角「主页」按当前实际网址判断，
 * 非 /user/overview 才加载网站首页，已在首页则不刷新。顶栏新增「隐藏底栏」开关，开启后
 * 由 MainActivity 隐藏全局底部 Tab 栏，切出本 Tab 自动恢复，避免失去导航。
 *
 * 左上角按钮由「切回 App 首页 Tab」改为返回网页首页 https://api.b4qaq.cn/user/overview；
 * 顶栏「我已完成」与顶部信息浮窗默认隐藏，仅在绑定流程中显示（一键绑定页不显示浮窗）。
 * 浮窗紧贴在顶栏下方：底部 Tab 栏是覆盖整个内容区的全局浮层，浮窗放底部会被遮挡无法
 * 点击，故运行时按顶栏实测高度设置 topMargin。点击「我已完成」会先让网页返回网站首页
 * /user/overview 并结束绑定流程，再由回调弹出「绑定是否已完成」确认框。
 *
 * 邮箱 / 密码记忆与自动填入逻辑不变：注入 JS 用原生 setter 赋值并派发 input / change
 * 事件（兼容 React / Vue 受控组件），SPA 延迟渲染时 3 次重试；用户输入经
 * SFDAccount.onCredentials 回传，Java 侧校验来源域名后写入应用私有 SharedPreferences。
 */
public class AccountPage {

    public static final String ACCOUNT_URL = "https://api.b4qaq.cn/user/overview";
    public static final String DEVICES_URL = "https://api.b4qaq.cn/user/devices";

    private static final int ACCENT = 0xFF3D7DFE;
    private static final int OBLIQUE_BG = 0xFF0A1018;
    private static final int OBLIQUE_ICON = 0xFF7DA8FF;

    /** 注入到页面的脚本：安装事件监听、提供 __sfdFill 填充入口。 */
    private static final String AUTOFILL_JS =
            "(function(){"
          + "if(window.__sfdInstalled)return;window.__sfdInstalled=true;"
          + "var ER=/email|mail|user(name)?|account/i,PR=/pass(word)?|pwd|secret/i;"
          + "function key(el){return [(el.name||''),(el.id||''),(el.autocomplete||''),(el.placeholder||''),(el.getAttribute('aria-label')||'')].join(' ');}"
          + "function isE(el){var t=(el.type||'').toLowerCase();return t==='email'||(t!=='password'&&ER.test(key(el)));}"
          + "function isP(el){return (el.type||'').toLowerCase()==='password'||PR.test(key(el));}"
          + "function all(){var r=Array.prototype.slice.call(document.querySelectorAll('input'));"
          + "try{var fs=document.querySelectorAll('iframe');for(var j=0;j<fs.length;j++){try{var d=fs[j].contentDocument;if(d)r=r.concat(Array.prototype.slice.call(d.querySelectorAll('input')));}catch(e){}}}catch(e){}return r;}"
          + "function pick(){var a=all(),e=null,p=null;for(var i=0;i<a.length;i++){if(!e&&isE(a[i]))e=a[i];if(!p&&isP(a[i]))p=a[i];}return{e:e,p:p};}"
          + "function set(el,v){if(!el||!v)return;try{var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');if(d&&d.set)d.set.call(el,v);else el.value=v;}catch(e){el.value=v;}"
          + "el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));}"
          + "window.__sfdFill=function(em,pw){var q=pick();if(q.e&&em)set(q.e,em);if(q.p&&pw)set(q.p,pw);return !!(q.e||q.p);};"
          + "function report(){var q=pick();if(window.SFDAccount&&window.SFDAccount.onCredentials)window.SFDAccount.onCredentials(q.e?q.e.value:'',q.p?q.p.value:'');}"
          + "function h(ev){var t=ev.target;if(t&&t.tagName==='INPUT'&&(isE(t)||isP(t)))report();}"
          + "document.addEventListener('input',h,true);document.addEventListener('change',h,true);"
          + "document.addEventListener('submit',report,true);window.addEventListener('beforeunload',report,true);"
          + "})();";

    /**
     * 绑定流程专用：记住最后聚焦的输入框；提供 __sfdBindFill(value, allowKb) 填入入口；
     * 监听 change（输入完成）通知原生推进下一项，并在允许键盘时 focus 网页下一个输入框。
     * 只在「前往 用户中心」绑定流程（显示信息浮窗时）注入，一键绑定页不注入，
     * 网页输入框因此完全由浏览器自己管理、键盘可正常弹出。
     */
    private static final String FILL_JS =
            "(function(){"
          + "if(window.__sfdBindInstalled)return;window.__sfdBindInstalled=true;"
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

    private final Activity act;
    private final View root;
    private final Prefs prefs;
    /** 顶栏「我已完成」回调：由 MainActivity 弹「绑定是否已完成」确认框。 */
    private final Runnable onDone;
    /** 顶栏「隐藏底栏」开关变化回调：由 MainActivity 按当前 Tab 同步全局底栏显隐。 */
    private final Runnable onBottomBarToggle;
    private final Handler main = new Handler(Looper.getMainLooper());

    private WebView webView;
    private final ProgressBar progress;
    private final View topBar;
    private final TextView title;
    private final TextView urlHint;
    private final ImageButton homeBtn;
    private final ImageButton refreshBtn;
    private final TextView doneBtn;
    private final Switch hideBarSwitch;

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
    private int nextIndex;
    private boolean allowKeyboard;
    private boolean oblique;
    private boolean expanded;
    /** 顶栏「隐藏底栏」开关：仅账号页生效，切出账号 Tab 由 MainActivity 自动恢复底栏。 */
    private boolean bottomBarHidden;
    /** 是否处于绑定流程中：决定「我已完成」与信息浮窗是否显示。 */
    private boolean bindActive;
    /** 一键绑定页：URL 已带齐设备信息，不显示信息浮窗。 */
    private boolean oneKeyMode;
    private String loadedUrl;
    private boolean destroyed = false;

    public AccountPage(Activity act, View root, Prefs prefs, Runnable onDone,
                       Runnable onBottomBarToggle) {
        this.act = act;
        this.root = root;
        this.prefs = prefs;
        this.onDone = onDone;
        this.onBottomBarToggle = onBottomBarToggle;

        webView = root.findViewById(R.id.account_web);
        progress = root.findViewById(R.id.account_progress);
        topBar = root.findViewById(R.id.account_top_bar);
        title = root.findViewById(R.id.account_title);
        urlHint = root.findViewById(R.id.account_url_hint);
        homeBtn = root.findViewById(R.id.account_home_btn);
        refreshBtn = root.findViewById(R.id.account_refresh_btn);
        doneBtn = root.findViewById(R.id.account_done_btn);
        hideBarSwitch = root.findViewById(R.id.account_hide_bar_switch);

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

        // 左上角：返回网页首页 /user/overview（不再切回 App 首页 Tab）
        homeBtn.setOnClickListener(v -> goWebHome());
        refreshBtn.setOnClickListener(v -> reload());
        // 顶栏「我已完成」：先把网页带回网站首页 /user/overview 并结束绑定流程，
        // 再由 MainActivity 弹「绑定是否已完成」确认框（尚未完成可重新回到绑定页继续）。
        doneBtn.setOnClickListener(v -> {
            goWebHome();
            if (onDone != null) onDone.run();
        });
        floatHeader.setOnClickListener(v -> toggleExpand());

        // 信息浮窗精确贴在顶栏下方：底部 Tab 栏是覆盖整个内容区的全局浮层，
        // 浮窗放底部会被遮挡无法点击；顶栏高度随设备/主题变化，故布局完成后实测。
        alignFloatPanelBelowTopBar();

        allowKeyboard = prefs.isBindAllowKeyboard();
        keyboardSwitch.setChecked(allowKeyboard);
        ColorStateList accentTint = ColorStateList.valueOf(ACCENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            keyboardSwitch.setThumbTintList(accentTint);
            keyboardSwitch.setTrackTintList(accentTint);
            hideBarSwitch.setThumbTintList(accentTint);
            hideBarSwitch.setTrackTintList(accentTint);
        }
        keyboardSwitch.setOnCheckedChangeListener((v, on) -> {
            allowKeyboard = on;
            prefs.setBindAllowKeyboard(on);
            toast(act.getString(on ? R.string.bind_float_keyboard_on
                    : R.string.bind_float_keyboard_off));
            if (!on) hideKeyboard();
            syncAllowKeyboardToJs();
        });

        // 顶栏「隐藏底栏」：开关状态仅账号页生效，由 MainActivity 统一同步全局底栏显隐
        hideBarSwitch.setOnCheckedChangeListener((v, on) -> {
            bottomBarHidden = on;
            toast(act.getString(on ? R.string.account_hide_bar_on
                    : R.string.account_hide_bar_off));
            if (onBottomBarToggle != null) onBottomBarToggle.run();
        });

        configureWebView();
        buildRows();
        updateNextHint();
        updateToggleText();
        // 只在页面实例首次创建时加载一次；切 Tab / 从别的 Tab 回来都不会重新加载
        loadedUrl = ACCOUNT_URL;
        urlHint.setText(displayUrl(ACCOUNT_URL));
        webView.loadUrl(ACCOUNT_URL);
    }

    /**
     * 信息浮窗对齐到顶栏正下方（FrameLayout 顶部浮层）。
     * 底部 Tab 栏是覆盖整个 Tab 内容区的全局浮层，浮窗放在底部会被它遮住、无法点击；
     * 顶栏高度由 ?android:attr/actionBarSize 决定，随设备/主题变化，故在布局完成后实测，
     * 精确设置 topMargin = 顶栏高度 + 进度条余量，避免 XML 里的兜底值出现偏移。
     */
    private void alignFloatPanelBelowTopBar() {
        topBar.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (destroyed || floatPanel == null) return;
                        int h = topBar.getHeight();
                        if (h <= 0) return;   // 账号页尚未显示，等下一次布局
                        try {
                            FrameLayout.LayoutParams lp =
                                    (FrameLayout.LayoutParams) floatPanel.getLayoutParams();
                            lp.gravity = Gravity.TOP;
                            lp.topMargin = h + dp(4);   // 顶栏 + 3dp 进度条余量
                            lp.bottomMargin = 0;
                            floatPanel.setLayoutParams(lp);
                            topBar.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        } catch (Exception ignored) { }
                    }
                });
    }

    /** JS → 原生桥：网页里输入完成（change）时把浮窗「下一项」指针自动推进。 */
    private static final class BindJsBridge {
        private final Handler main;
        private final Runnable onFieldDone;
        BindJsBridge(Handler main, Runnable onFieldDone) {
            this.main = main;
            this.onFieldDone = onFieldDone;
        }
        @JavascriptInterface
        public void onFieldDone() {
            main.post(onFieldDone);
        }
    }

    // ==================== 网页导航 ====================

    /** 顶栏网址栏显示用的短地址：去掉 https:// 前缀。 */
    private String displayUrl(String url) {
        return url == null ? "" : url.replaceFirst("^https?://", "");
    }

    /**
     * 网址栏「实时」跟随当前所在网址：页面开始加载、SPA pushState（doUpdateVisitedHistory）、
     * 加载完成都会同步，网页内点链接跳转后顶栏也会立即变成新地址。
     * 同时把实际地址写回 loadedUrl，让「地址相同才不重新加载」的判断基于真实所在页。
     */
    private void syncUrlHint(String url) {
        if (destroyed || urlHint == null) return;
        if (url == null || !url.startsWith("http")) return;   // 忽略 about:blank 等
        loadedUrl = url;
        urlHint.setText(displayUrl(url));
    }

    /**
     * 当前实际网址是否就是干净的网站首页 /user/overview（仅允许末尾多一个斜杠）。
     * 带 query / fragment / hash 路由都视为「非主页」，点主页按钮会重新加载默认首页。
     */
    private boolean isWebHome(String url) {
        if (url == null) return false;
        String u = url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u.equalsIgnoreCase(ACCOUNT_URL);
    }

    /**
     * 在当前 WebView 中加载指定地址；与当前实际所在地址相同则保留当前网页界面（不刷新）。
     * 快速绑定入口与「返回网页首页」都走这里，登录 Cookie 天然共用。
     */
    private void loadUrl(String url) {
        if (destroyed || webView == null) return;
        String target = (url == null || url.isEmpty()) ? ACCOUNT_URL : url;
        urlHint.setText(displayUrl(target));
        if (!target.equals(loadedUrl)) {
            loadedUrl = target;
            progress.setVisibility(View.VISIBLE);
            webView.loadUrl(target);
        }
    }

    /**
     * 左上角按钮 / 「我已完成」：结束绑定流程，并在当前网址不是网站首页时
     * 返回 https://api.b4qaq.cn/user/overview；已在首页则只同步显示、不刷新网页。
     */
    public void goWebHome() {
        clearBindFlow();
        String cur = webView != null ? webView.getUrl() : null;
        if (isWebHome(cur)) {
            loadedUrl = ACCOUNT_URL;
            urlHint.setText(displayUrl(cur));
            return;
        }
        loadUrl(ACCOUNT_URL);
    }

    /** 顶栏「隐藏底栏」开关状态；MainActivity 据此同步全局底栏。 */
    public boolean isBottomBarHidden() {
        return bottomBarHidden;
    }

    /**
     * 由快速绑定的结果弹窗调用：进入绑定流程，在本 WebView 加载 /bind?... 或 /user/devices，
     * 并按需显示顶栏「我已完成」与顶部信息浮窗。
     */
    public void openBindFlow(String product, String deviceId, String serial, String apiKey,
                             String sourceDesc, String url, boolean oneKey) {
        if (destroyed) return;
        bindActive = true;
        oneKeyMode = oneKey;
        nextIndex = 0;
        setData(product, deviceId, serial, apiKey);
        updateNextHint();
        floatSource.setText(act.getString(R.string.bind_float_source,
                sourceDesc == null || sourceDesc.isEmpty()
                        ? act.getString(R.string.bind_source_unknown) : sourceDesc));
        doneBtn.setVisibility(View.VISIBLE);
        // 一键绑定页不显示设备信息浮窗；用户中心页正常显示（可展开 / 收起）
        floatPanel.setVisibility(oneKey ? View.GONE : View.VISIBLE);
        if (oneKey) {
            expanded = false;
            floatBody.setVisibility(View.GONE);
            updateToggleText();
        }
        loadUrl(url);
        syncAllowKeyboardToJs();
    }

    /** 结束绑定流程：隐藏「我已完成」与信息浮窗，网页保持当前界面不变。 */
    public void clearBindFlow() {
        if (destroyed) return;
        bindActive = false;
        oneKeyMode = false;
        doneBtn.setVisibility(View.GONE);
        floatPanel.setVisibility(View.GONE);
        expanded = false;
        floatBody.setVisibility(View.GONE);
        updateToggleText();
        hideKeyboard();
    }

    // ==================== 信息浮窗 ====================

    /** 更新本次读取到的四项信息并重建浮窗行。 */
    public void setData(String product, String deviceId, String serial, String apiKey) {
        values[0] = product;
        values[1] = deviceId;
        values[2] = serial;
        values[3] = apiKey;
        buildRows();
    }

    /** 动态生成信息行，与读取结果弹窗一致按分类分组。 */
    private void buildRows() {
        if (floatRows == null) return;
        floatRows.removeAllViews();
        int count = 0;
        int child = 0;
        floatRows.addView(groupHeader(act.getString(R.string.bind_group1)));
        child++;
        for (int i = 0; i < 3; i++) {
            child = addRow(i, child);
            if (values[i] != null && !values[i].isEmpty()) count++;
        }
        floatRows.addView(groupHeader(act.getString(R.string.bind_group2)));
        child++;
        child = addRow(3, child);
        if (values[3] != null && !values[3].isEmpty()) count++;
        floatCount.setText(act.getString(R.string.bind_float_count, count));
        applyRowTheme();
    }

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

    /** 输入完一项后自动推进到下一项并高亮。 */
    private void advanceNext() {
        if (destroyed || !bindActive || floatPanel.getVisibility() != View.VISIBLE) return;
        if (nextIndex < 4) nextIndex++;
        updateNextHint();
        applyRowTheme();
        if (isKeyboardAllowed()) showKeyboard();
    }

    private void updateNextHint() {
        if (floatNext == null) return;
        floatNext.setText(nextIndex < 4
                ? act.getString(R.string.bind_float_next, labels[nextIndex])
                : act.getString(R.string.bind_float_next_done));
    }

    private boolean isKeyboardAllowed() {
        return oneKeyMode || allowKeyboard;
    }

    /** 把一项信息填入网页中当前正在输入的文本框。 */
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

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager)
                    act.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && webView != null) {
                imm.hideSoftInputFromWindow(webView.getWindowToken(), 0);
            }
        } catch (Exception ignored) { }
    }

    /** 原生侧 requestFocus + showSoftInput 才能可靠拉起软键盘。 */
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

    /** 把键盘开关状态同步给页面脚本（focusin 时据此决定是否 blur 输入框）。 */
    private void syncAllowKeyboardToJs() {
        if (destroyed || webView == null) return;
        webView.evaluateJavascript(
                "window.__sfdBindAllowKb=" + (isKeyboardAllowed() ? "true" : "false") + ";", null);
    }

    // ==================== 主题 / 生命周期 ====================

    /** 倾斜几何（强制暗色）下把标题栏、网页底色与信息浮窗切为深色；经典圆角保持布局里的浅色。 */
    public void applyTheme(boolean oblique) {
        this.oblique = oblique;
        int bg = oblique ? OBLIQUE_BG : act.getColor(R.color.md_surface);
        root.setBackgroundColor(bg);
        topBar.setBackgroundColor(bg);
        title.setTextColor(oblique ? 0xFFFFFFFF : act.getColor(R.color.md_on_surface));
        urlHint.setTextColor(oblique ? 0xFF8E9AB2 : act.getColor(R.color.md_on_surface_variant));
        if (webView != null) webView.setBackgroundColor(bg);
        int icon = oblique ? OBLIQUE_ICON : act.getColor(R.color.md_primary);
        homeBtn.setImageTintList(ColorStateList.valueOf(icon));
        refreshBtn.setImageTintList(ColorStateList.valueOf(icon));
        doneBtn.setTextColor(icon);
        hideBarSwitch.setTextColor(oblique ? 0xFF8E9AB2
                : act.getColor(R.color.md_on_surface_variant));
        ColorStateList barTint = ColorStateList.valueOf(oblique ? OBLIQUE_ICON : ACCENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            hideBarSwitch.setThumbTintList(barTint);
            hideBarSwitch.setTrackTintList(barTint);
        }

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

    /** 顶部刷新按钮：主动重新加载当前网页（这是唯一会触发刷新的入口）。 */
    public void reload() {
        if (destroyed || webView == null) return;
        Toast.makeText(act, R.string.account_reloading, Toast.LENGTH_SHORT).show();
        webView.reload();
    }

    /** 返回键：网页可回退时先回退网页，返回 true 表示已消费。 */
    public boolean onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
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
        ws.setSaveFormData(false);   // 关闭系统表单自动填充提示，避免与本地注入冲突
        ws.setUserAgentString("Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        // JS → Java：页面回传邮箱 / 密码（仅白名单域生效）
        webView.addJavascriptInterface(new CredentialsBridge(), "SFDAccount");
        // 绑定流程：网页输入完成通知原生推进「下一项」
        webView.addJavascriptInterface(new BindJsBridge(main, this::advanceNext), "SFDBind");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;   // 站内链接一律留在 WebView 内
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                syncUrlHint(url);          // 网址栏实时跟随当前所在网址
                progress.setVisibility(View.VISIBLE);
                progress.setProgress(0);
            }

            /** SPA（history.pushState / hash 变化）不触发 onPageStarted，这里补一次同步。 */
            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                syncUrlHint(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                syncUrlHint(url);
                progress.setVisibility(View.GONE);
                if (trusted(url)) injectAutofill();
                // 仅在显示信息浮窗的绑定流程中注入填入脚本；一键绑定页不注入，键盘完全交给网页
                if (bindActive && !oneKeyMode && trusted(url)) {
                    webView.evaluateJavascript(FILL_JS, null);
                    syncAllowKeyboardToJs();
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode,
                                        String description, String failingUrl) {
                progress.setVisibility(View.GONE);
                Toast.makeText(act, R.string.account_load_fail, Toast.LENGTH_SHORT).show();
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

    /** 注入脚本并填入已保存的邮箱 / 密码；SPA 延迟渲染时做几次重试。 */
    private void injectAutofill() {
        if (destroyed || webView == null) return;
        String email = prefs.getAccountEmail();
        String pass = prefs.getAccountPassword();
        webView.evaluateJavascript(AUTOFILL_JS, null);
        final String fill = "window.__sfdFill&&window.__sfdFill("
                + JSONObject.quote(email) + "," + JSONObject.quote(pass) + ")";
        webView.evaluateJavascript(fill, null);
        for (int delay : new int[]{400, 1200, 2400}) {
            main.postDelayed(() -> {
                if (!destroyed && webView != null) {
                    webView.evaluateJavascript(fill, null);
                }
            }, delay);
        }
    }

    /** 只对 b4qaq.cn 的 https 页面注入 / 记忆凭据。 */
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

    /** 暴露给页面的 JS 接口；回调发生在 WebView 的 JavaBridge 线程，统一 post 到主线程。 */
    public final class CredentialsBridge {
        @JavascriptInterface
        public void onCredentials(String email, String password) {
            main.post(() -> {
                if (destroyed || webView == null) return;
                if (!trusted(webView.getUrl())) return;
                if (email != null && !email.isEmpty()) prefs.setAccountEmail(email);
                if (password != null && !password.isEmpty()) prefs.setAccountPassword(password);
            });
        }
    }

    private void toast(String s) {
        main.post(() -> Toast.makeText(act, s, Toast.LENGTH_SHORT).show());
    }

    private int dp(int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    /** MainActivity 真正销毁时释放 WebView。切 Tab 不会调用。 */
    public void destroy() {
        destroyed = true;
        main.removeCallbacksAndMessages(null);
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
    }
}

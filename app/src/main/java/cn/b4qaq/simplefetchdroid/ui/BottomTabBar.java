package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import cn.b4qaq.simplefetchdroid.R;

/**
 * 底部多选项 Tab 栏控制器（MainActivity / SettingsActivity / AccountActivity 共用）。
 *
 * 4 个 Tab：首页 / 请求&日志 / 账号 / 设置。
 * 倾斜几何：直角（方形）半透明磨砂面板 + 顶部渐变高光线 + 方形圆角选中块（与经典一致）；
 * 经典圆角：白色圆角玻璃面板 + 淡蓝圆角选中块。
 */
public class BottomTabBar {

    public static final int TAB_HOME = 0;
    public static final int TAB_REQUESTS_LOGS = 1;
    public static final int TAB_ACCOUNT = 2;
    public static final int TAB_SETTINGS = 3;
    public static final int TAB_COUNT = 4;

    public interface OnTabSelected {
        void onSelect(int index);
    }

    private static final int ACCENT = 0xFF3D7DFE;

    private final Activity act;
    private final View shell;
    private final View bar;
    private final View indicator;
    private final View topLine;
    private final ViewGroup[] tabs = new ViewGroup[TAB_COUNT];
    private final ImageView[] icons = new ImageView[TAB_COUNT];
    private final TextView[] labels = new TextView[TAB_COUNT];

    private OnTabSelected listener;
    private boolean oblique;
    private int current = TAB_HOME;

    public BottomTabBar(Activity act) {
        this.act = act;
        shell = act.findViewById(R.id.bottom_tab_shell);
        bar = act.findViewById(R.id.bottom_bar);
        indicator = act.findViewById(R.id.bb_indicator);
        topLine = act.findViewById(R.id.bb_top_line);

        int[] tabIds = {R.id.tab_home, R.id.tab_requests, R.id.tab_account, R.id.tab_settings};
        int[] iconIds = {R.id.tab_home_icon, R.id.tab_requests_icon,
                R.id.tab_account_icon, R.id.tab_settings_icon};
        int[] labelIds = {R.id.tab_home_label, R.id.tab_requests_label,
                R.id.tab_account_label, R.id.tab_settings_label};
        for (int i = 0; i < TAB_COUNT; i++) {
            tabs[i] = (ViewGroup) act.findViewById(tabIds[i]);
            icons[i] = (ImageView) act.findViewById(iconIds[i]);
            labels[i] = (TextView) act.findViewById(labelIds[i]);
            final int idx = i;
            tabs[i].setOnClickListener(v -> {
                if (listener != null) listener.onSelect(idx);
            });
        }
    }

    public void setOnTabSelected(OnTabSelected l) {
        listener = l;
    }

    public int getCurrent() {
        return current;
    }

    public void setVisible(boolean visible) {
        shell.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** 选中某个 Tab：更新图标/文字颜色，并把高亮块滑动到对应位置。 */
    public void select(int idx, boolean animate) {
        if (idx < 0 || idx >= TAB_COUNT) return;
        current = idx;
        updateColors();
        moveIndicator(idx, animate);
    }

    /** 按当前 UI 风格整体换肤；主题切换后由各页面在 onCreate / onResume 调用。 */
    public void skin(boolean isOblique) {
        oblique = isOblique;
        // 底部栏改为「高透明度黑底」：淡黑衬底但对内容遮挡很轻，背后主页依旧清晰透出。
        // 外层仅极淡黑渐隐（12%→0），面板为 30% 不透明的黑（70% 透明），不使用任何蓝色。
        shell.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0x1F000000, 0x00000000}));
        GradientDrawable panel = new GradientDrawable();
        panel.setColor(0x4D000000);
        panel.setCornerRadius(oblique ? 0 : dp(16));
        panel.setStroke(0, 0x00000000);
        bar.setBackground(panel);
        topLine.setBackground(null);
        // 选中块保留极淡的中性白色反馈（不含蓝），仅用于区分当前 Tab，
        // 两种主题一致：弱白填充 + 更淡白描边，避免与透明底板形成割裂。
        GradientDrawable ind = new GradientDrawable();
        ind.setColor(0x1AFFFFFF);
        ind.setCornerRadius(dp(12));
        ind.setStroke(Math.max(1, dp(1)), 0x33FFFFFF);
        indicator.setBackground(ind);
        updateColors();
        moveIndicator(current, false);
    }

    private void updateColors() {
        int activeText = oblique ? 0xFFFFFFFF : ACCENT;
        int idleText = oblique ? 0xFF8E8EA6 : 0xFF8A8F9C;
        int activeIcon = oblique ? 0xFFFFFFFF : ACCENT;
        int idleIcon = idleText;
        for (int i = 0; i < TAB_COUNT; i++) {
            boolean on = (i == current);
            icons[i].setImageTintList(ColorStateList.valueOf(on ? activeIcon : idleIcon));
            labels[i].setTextColor(on ? activeText : idleText);
        }
    }

    /**
     * 面板宽度按 Tab 数等分，高亮块按 index 平移（布局完成后再计算，避免取到 0）。
     * 高亮块四周留 gap 边距，避免贴到面板描边造成视觉「超出」。
     */
    private void moveIndicator(int idx, boolean animate) {
        bar.post(() -> {
            int w = bar.getWidth();
            if (w <= 0) return;
            int tabW = w / TAB_COUNT;
            int gap = dp(4);
            ViewGroup.LayoutParams lp = indicator.getLayoutParams();
            int targetW = tabW - gap * 2;
            if (lp.width != targetW) {
                lp.width = targetW;
                indicator.setLayoutParams(lp);
            }
            float target = idx * tabW + gap;
            if (animate) {
                indicator.animate().translationX(target).setDuration(360).start();
            } else {
                indicator.animate().cancel();
                indicator.setTranslationX(target);
            }
        });
    }

    /**
     * 兼容路由：四个 Tab 现在全部内嵌在 MainActivity，任何外部页（旧入口 Activity）
     * 点底栏都统一回到 MainActivity 并切到目标 Tab，由 switchTab 执行滑动动画。
     */
    public static void route(Activity act, int idx, int currentTab) {
        if (idx == currentTab) return;
        Intent i = new Intent(act, MainActivity.class);
        i.putExtra(MainActivity.EXTRA_TAB, idx);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        act.startActivity(i);
        act.finish();
    }

    private int dp(int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }
}

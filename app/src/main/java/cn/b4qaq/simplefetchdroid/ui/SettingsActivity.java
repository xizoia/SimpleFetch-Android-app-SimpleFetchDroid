package cn.b4qaq.simplefetchdroid.ui;

import android.content.Intent;
import android.os.Bundle;

/**
 * 兼容入口：自 v1.5.114 起「设置」已内嵌进 MainActivity 的第 4 个 Tab，
 * 这里只把旧入口（外部 Intent / 历史快捷方式）转发到主页并选中设置 Tab。
 * 真正的设置逻辑在 {@link SettingsPage}。
 */
public class SettingsActivity extends BaseActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra(MainActivity.EXTRA_TAB, BottomTabBar.TAB_SETTINGS);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }
}

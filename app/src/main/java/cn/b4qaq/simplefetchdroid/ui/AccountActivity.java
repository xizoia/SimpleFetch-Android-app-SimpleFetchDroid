package cn.b4qaq.simplefetchdroid.ui;

import android.content.Intent;
import android.os.Bundle;

/**
 * 兼容入口：自 v1.5.114 起「账号」已内嵌进 MainActivity 的第 3 个 Tab，
 * 这里只把旧入口转发到主页并选中账号 Tab。
 * 真正的网页与自动填入逻辑在 {@link AccountPage}。
 */
public class AccountActivity extends BaseActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra(MainActivity.EXTRA_TAB, BottomTabBar.TAB_ACCOUNT);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }
}

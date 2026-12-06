package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;

import cn.b4qaq.simplefetchdroid.store.Prefs;

/**
 * 所有页面基类：倾斜几何主题下「强制暗色模式 UI」。
 * <p>
 * 倾斜几何本身是深色设计，但仅靠手动换色无法影响系统级控件（输入法键盘、
 * 文字光标、选中高亮、滚动条 / 过度滚动光晕、弹窗默认文字色等）。这里在
 * Activity 创建最早阶段把 Configuration.uiMode 固定为 NIGHT_YES，使
 * values-night 资源全面生效，系统与应用控件统一走暗色。
 * <p>
 * 经典圆角主题不做任何干预，仍然跟随系统深浅（保持原有行为）。
 */
public class BaseActivity extends Activity {

    /** 本 Activity 创建时，是否由倾斜几何强制切到了夜间配置。供 onResume 检测主题变化后重建。 */
    protected boolean forcedNightAtCreate;

    @Override
    protected void attachBaseContext(Context base) {
        forcedNightAtCreate = false;
        try {
            if (new Prefs(base).isObliqueStyle()) {
                Configuration cfg = new Configuration(base.getResources().getConfiguration());
                cfg.uiMode = (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                        | Configuration.UI_MODE_NIGHT_YES;
                forcedNightAtCreate = true;
                super.attachBaseContext(base.createConfigurationContext(cfg));
                return;
            }
        } catch (Throwable ignored) {
            // 读取偏好异常时退回原 Context，绝不影响启动
            forcedNightAtCreate = false;
        }
        super.attachBaseContext(base);
    }

    /** 当前主题是否要求强制夜间（倾斜几何）。 */
    protected boolean wantsForcedNight(Prefs prefs) {
        return prefs != null && prefs.isObliqueStyle();
    }
}

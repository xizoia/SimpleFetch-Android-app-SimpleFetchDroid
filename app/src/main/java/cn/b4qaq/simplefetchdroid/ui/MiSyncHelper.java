package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.misync.MiAccountSync;
import cn.b4qaq.simplefetchdroid.misync.MiTwoFactorActivity;
import cn.b4qaq.simplefetchdroid.store.Prefs;

/**
 * 小米账号同步 AuthKey（自 SF Next 移植，原生 View 版）：
 * 登录小米账号（米家 / 运动健康）→ 拉取账号下绑定设备列表（MAC / authKey / 固件版本）
 * → 按 MAC 匹配写入本地 AuthKey，免去手动抓日志提取。
 * 二次验证由独立全屏页 {@link MiTwoFactorActivity} 承载，结果经
 * {@link #onTwoFactorResult} 回传后自动续登（与 OronBox 一致）。
 */
public final class MiSyncHelper {

    /** MainActivity.onActivityResult 中用于识别二次验证回传的 requestCode。 */
    public static final int REQUEST_TWO_FACTOR = 4101;

    private final Activity activity;
    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final boolean dark;

    private Dialog dialog;
    private LinearLayout body;
    private MiAccountSync.Token token;
    private List<MiAccountSync.CloudDevice> devices;
    private String appliedHint = "";
    private String error = "";
    private boolean busy = false;
    private String pendingTwoFactorDeviceId = "";
    private MiAccountSync.Region pendingTwoFactorRegion = MiAccountSync.Region.CN;
    private final String[] regionLabels = new String[MiAccountSync.Region.values().length];
    private int regionIndex = 0;

    // 明暗主题色
    private final int bg, surface, field, onSurface, onVariant, primary, errorColor;

    public MiSyncHelper(Activity activity) {
        this.activity = activity;
        this.prefs = new Prefs(activity);
        this.dark = (activity.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        this.token = MiAccountSync.INSTANCE.loadToken(activity);
        if (dark) {
            bg = 0xFF111214; surface = 0xFF1B1D21; field = 0xFF26282D;
            onSurface = 0xFFECEEF2; onVariant = 0xFF9AA0A6;
            primary = 0xFF7AA8FF; errorColor = 0xFFE5484D;
        } else {
            bg = 0xFFF7F8FA; surface = 0xFFFFFFFF; field = 0xFFEFF1F4;
            onSurface = 0xFF1F2329; onVariant = 0xFF6B7280;
            primary = 0xFF3D7DFE; errorColor = 0xFFE5484D;
        }
        for (int i = 0; i < MiAccountSync.Region.values().length; i++) {
            regionLabels[i] = MiAccountSync.Region.values()[i].getLabel();
        }
    }

    /** 弹出同步对话框（老 SF 主界面「从小米账号同步 AuthKey」入口）。 */
    public void show() {
        if (dialog != null && dialog.isShowing()) return;
        float density = activity.getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bgShape = new GradientDrawable();
        bgShape.setColor(bg);
        bgShape.setCornerRadius(24 * density);
        root.setBackground(bgShape);
        root.setPadding(pad, pad, pad, (int) (16 * density));

        TextView title = new TextView(activity);
        title.setText("小米账号同步 AuthKey");
        title.setTextColor(onSurface);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(true);
        body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollLp.topMargin = (int) (10 * density);
        root.addView(scroll, scrollLp);

        dialog = new Dialog(activity, R.style.AppTheme_Dialog_MD3);
        dialog.setContentView(root);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d -> { /* 保留结果，无需处理 */ });
        render();
        dialog.show();

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int maxWidth = (int) Math.min(
                    activity.getResources().getDisplayMetrics().widthPixels * 0.92f,
                    460f * density);
            w.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 二次验证全屏页回传：MainActivity.onActivityResult 中调用。 */
    public void onTwoFactorResult(Intent data) {
        if (data == null) return;
        String cookie = data.getStringExtra(MiTwoFactorActivity.EXTRA_COOKIE);
        if (cookie == null || cookie.isEmpty()) return;
        String userId = "", passToken = "", cUserId = "";
        for (String pair : cookie.split(";")) {
            int i = pair.indexOf('=');
            if (i <= 0) continue;
            String k = pair.substring(0, i).trim();
            String v = pair.substring(i + 1).trim();
            if ("userId".equals(k)) userId = v;
            else if ("passToken".equals(k)) passToken = v;
            else if ("cUserId".equals(k)) cUserId = v;
        }
        final String fu = userId, fp = passToken, fc = cUserId;
        final String devId = pendingTwoFactorDeviceId;
        final MiAccountSync.Region reg = pendingTwoFactorRegion;
        busy = true; error = "";
        render();
        Thread t = new Thread(() -> {
            try {
                MiAccountSync.Token tk = callContinue(fu, fp, fc, devId, reg);
                MiAccountSync.INSTANCE.saveToken(activity, tk);
                main.post(() -> {
                    busy = false;
                    token = tk;
                    devices = null;
                    error = "";
                    render();
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                main.post(() -> { busy = false; error = msg; render(); });
            }
        });
        t.setName("mi-2fa-continue");
        t.start();
    }

    // ==================== UI 构建 ====================

    private void render() {
        if (body == null) return;
        body.removeAllViews();
        float density = activity.getResources().getDisplayMetrics().density;
        int pad = (int) (16 * density);
        LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);

        if (token == null) {
            TextView desc = new TextView(activity);
            desc.setText("使用小米账号（米家 / 运动健康）登录，自动拉取账号下手表的 AuthKey 并按 MAC 匹配写入，无需手动提取。");
            desc.setTextColor(onVariant);
            desc.setTextSize(13);
            body.addView(desc, fill);

            final EditText user = new EditText(activity);
            user.setHint("账号 / 手机号 / 邮箱");
            applyFieldStyle(user);
            user.setText("");
            body.addView(labeled(user, "小米账号", density), fill);

            final EditText pass = new EditText(activity);
            pass.setHint("密码");
            applyFieldStyle(pass);
            pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            body.addView(labeled(pass, "密码", density), fill);

            TextView regionText = new TextView(activity);
            regionText.setText("区域：" + regionLabels[regionIndex] + " ▾（点击选择）");
            regionText.setTextColor(primary);
            regionText.setTextSize(13);
            regionText.setPadding(0, (int) (10 * density), 0, 0);
            regionText.setOnClickListener(v -> new AlertDialog.Builder(activity, R.style.AppTheme_Dialog_MD3)
                    .setTitle("选择登录区域")
                    .setSingleChoiceItems(regionLabels, regionIndex, (picker, which) -> {
                        regionIndex = which;
                        regionText.setText("区域：" + regionLabels[regionIndex] + " ▾（点击选择）");
                        picker.dismiss();
                    })
                    .setNegativeButton("取消", null)
                    .show());
            body.addView(regionText, fill);

            LinearLayout btnRow = new LinearLayout(activity);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.END);
            Button loginBtn = new Button(activity);
            loginBtn.setText("登录");
            loginBtn.setTextColor(primary);
            loginBtn.setBackgroundResource(android.R.color.transparent);
            loginBtn.setEnabled(!busy);
            loginBtn.setOnClickListener(v -> {
                String u = user.getText().toString().trim();
                String pw = pass.getText().toString().trim();
                if (u.isEmpty() || pw.isEmpty()) return;
                startLogin(u, pw, MiAccountSync.Region.values()[regionIndex]);
            });
            Button cancelBtn = new Button(activity);
            cancelBtn.setText("取消");
            cancelBtn.setTextColor(onVariant);
            cancelBtn.setBackgroundResource(android.R.color.transparent);
            cancelBtn.setOnClickListener(v -> dismiss());
            btnRow.addView(cancelBtn, rowBtnParams());
            btnRow.addView(loginBtn, rowBtnParams());
            body.addView(btnRow, fill);
        } else {
            TextView loginInfo = new TextView(activity);
            loginInfo.setText("已登录：" + (token.getUserId().isEmpty() ? "用户" : token.getUserId())
                    + " · " + token.getRegion().getLabel());
            loginInfo.setTextColor(primary);
            loginInfo.setTextSize(13);
            body.addView(loginInfo, fill);

            if (!appliedHint.isEmpty()) {
                TextView hint = new TextView(activity);
                hint.setText(appliedHint);
                hint.setTextColor(onVariant);
                hint.setTextSize(13);
                hint.setPadding(0, (int) (6 * density), 0, 0);
                body.addView(hint, fill);
            }
            if (!error.isEmpty()) {
                TextView err = new TextView(activity);
                err.setText(error);
                err.setTextColor(errorColor);
                err.setTextSize(13);
                err.setPadding(0, (int) (6 * density), 0, 0);
                body.addView(err, fill);
            }

            if (devices == null) {
                TextView st = new TextView(activity);
                st.setText(busy ? "正在拉取设备列表…" : "尚未拉取设备列表");
                st.setTextColor(onVariant);
                st.setTextSize(13);
                st.setPadding(0, (int) (10 * density), 0, 0);
                body.addView(st, fill);
            } else if (devices.isEmpty()) {
                TextView st = new TextView(activity);
                st.setText("账号下没有绑定设备");
                st.setTextColor(onVariant);
                st.setTextSize(13);
                st.setPadding(0, (int) (10 * density), 0, 0);
                body.addView(st, fill);
            } else {
                for (MiAccountSync.CloudDevice d : devices) {
                    body.addView(deviceRow(d, density), fill);
                }
            }

            LinearLayout btnRow = new LinearLayout(activity);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.END);
            Button logoutBtn = new Button(activity);
            logoutBtn.setText("退出登录");
            logoutBtn.setTextColor(onVariant);
            logoutBtn.setBackgroundResource(android.R.color.transparent);
            logoutBtn.setEnabled(!busy);
            logoutBtn.setOnClickListener(v -> {
                MiAccountSync.INSTANCE.clearToken(activity);
                token = null; devices = null; error = ""; appliedHint = "";
                render();
            });
            Button fetchBtn = new Button(activity);
            fetchBtn.setText(busy ? "拉取中…" : "拉取设备列表");
            fetchBtn.setTextColor(primary);
            fetchBtn.setTypeface(Typeface.DEFAULT_BOLD);
            fetchBtn.setBackgroundResource(android.R.color.transparent);
            fetchBtn.setEnabled(!busy);
            fetchBtn.setOnClickListener(v -> fetchDevices());
            Button closeBtn = new Button(activity);
            closeBtn.setText("关闭");
            closeBtn.setTextColor(onVariant);
            closeBtn.setBackgroundResource(android.R.color.transparent);
            closeBtn.setOnClickListener(v -> dismiss());
            btnRow.addView(logoutBtn, rowBtnParams());
            btnRow.addView(closeBtn, rowBtnParams());
            btnRow.addView(fetchBtn, rowBtnParams());
            body.addView(btnRow, fill);
        }

        // 错误行（登录态也显示）
        if (token == null && !error.isEmpty()) {
            TextView err = new TextView(activity);
            err.setText(error);
            err.setTextColor(errorColor);
            err.setTextSize(13);
            err.setPadding(0, (int) (6 * density), 0, 0);
            body.addView(err, 0, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    /** 设备行卡片：名称 + 型号·MAC·固件 + 状态，点击按 MAC 写入 AuthKey。 */
    private View deviceRow(MiAccountSync.CloudDevice d, float density) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(field);
        shape.setCornerRadius(12 * density);
        row.setBackground(shape);
        int hp = (int) (14 * density), vp = (int) (10 * density);
        row.setPadding(hp, vp, hp, vp);

        TextView name = new TextView(activity);
        String n = d.getName().isEmpty() ? (d.getModel().isEmpty() ? "未知设备" : d.getModel()) : d.getName();
        name.setText(n);
        name.setTextColor(onSurface);
        name.setTextSize(14);
        row.addView(name, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        String savedKey = (d.isCompleteMac() && d.getHasAuthKey())
                ? prefs.getAuthKey(d.getMac().trim().toUpperCase()) : "";
        String suffix = !d.getHasAuthKey() ? " · 无 AuthKey"
                : (!savedKey.isEmpty() ? " · 已保存" : " · 点击写入 AuthKey");
        TextView info = new TextView(activity);
        info.setText(joinParts(d) + suffix);
        info.setTextColor(onVariant);
        info.setTextSize(12);
        info.setPadding(0, (int) (2 * density), 0, 0);
        row.addView(info, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (d.getHasAuthKey()) {
            row.setOnClickListener(v -> {
                if (!d.isCompleteMac()) {
                    Toast.makeText(activity, "该设备 MAC 被打码，无法按地址写入", Toast.LENGTH_LONG).show();
                    return;
                }
                String mac = d.getMac().trim().toUpperCase();
                prefs.saveAuthKey(mac, d.getAuthKey().trim());
                Toast.makeText(activity, "已写入 " + n + "（" + mac + "）", Toast.LENGTH_SHORT).show();
                appliedHint = "最近写入：" + n + " · " + mac;
                render();
            });
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (8 * density);
        row.setLayoutParams(lp);
        return row;
    }

    private static String joinParts(MiAccountSync.CloudDevice d) {
        StringBuilder sb = new StringBuilder();
        String[] parts = { d.getModel(), d.getMac(), d.getFirmwareVersion() };
        boolean first = true;
        for (String s : parts) {
            if (s == null || s.isEmpty()) continue;
            if (!first) sb.append(" · ");
            sb.append(s);
            first = false;
        }
        return sb.toString();
    }

    /** 输入框统一风格：圆角填充背景 + 内边距。 */
    private void applyFieldStyle(EditText et) {
        float density = activity.getResources().getDisplayMetrics().density;
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(field);
        shape.setCornerRadius(12 * density);
        et.setBackground(shape);
        et.setTextColor(onSurface);
        et.setHintTextColor(onVariant);
        et.setTextSize(14);
        et.setPadding((int) (14 * density), (int) (12 * density),
                (int) (14 * density), (int) (12 * density));
    }

    /** 带标签的输入框容器。 */
    private View labeled(EditText field2, String label, float density) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView l = new TextView(activity);
        l.setText(label);
        l.setTextColor(onVariant);
        l.setTextSize(12);
        l.setPadding(0, (int) (12 * density), 0, (int) (4 * density));
        box.addView(l, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(field2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private LinearLayout.LayoutParams rowBtnParams() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    // ==================== 业务流程 ====================

    // Kotlin 方法不声明受检异常，Java 端 catch 其自定义异常类需借助声明 throws 的包装
    private MiAccountSync.Token callLogin(String user, String pass, MiAccountSync.Region region) throws Exception {
        return MiAccountSync.INSTANCE.login(user, pass, region);
    }

    private MiAccountSync.Token callContinue(String userId, String passToken, String cUserId,
                                             String deviceId, MiAccountSync.Region region) throws Exception {
        return MiAccountSync.INSTANCE.loginAfterTwoFactor(userId, passToken, cUserId, deviceId, region);
    }

    private java.util.List<MiAccountSync.CloudDevice> callFetch(MiAccountSync.Token t) throws Exception {
        return MiAccountSync.INSTANCE.fetchBoundDevices(t);
    }

    private void startLogin(final String user, final String pass, final MiAccountSync.Region region) {
        busy = true; error = "";
        render();
        Thread t = new Thread(() -> {
            try {
                MiAccountSync.Token tk = callLogin(user, pass, region);
                MiAccountSync.INSTANCE.saveToken(activity, tk);
                main.post(() -> {
                    busy = false;
                    token = tk;
                    devices = null;
                    error = "";
                    render();
                });
            } catch (MiAccountSync.TwoFactorRequired e) {
                pendingTwoFactorDeviceId = e.getDeviceId();
                pendingTwoFactorRegion = e.getRegion();
                final Intent intent = MiTwoFactorActivity.Companion.createIntent(activity, e.getUrl());
                main.post(() -> {
                    busy = false;
                    activity.startActivityForResult(intent, REQUEST_TWO_FACTOR);
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                main.post(() -> { busy = false; error = msg; render(); });
            }
        });
        t.setName("mi-login");
        t.start();
    }

    private void fetchDevices() {
        if (token == null) return;
        busy = true; error = "";
        render();
        Thread t = new Thread(() -> {
            List<MiAccountSync.CloudDevice> list = null;
            String err = "";
            try {
                list = callFetch(token);
            } catch (MiAccountSync.SessionExpired e) {
                MiAccountSync.INSTANCE.clearToken(activity);
                main.post(() -> { token = null; });
                err = "登录已过期，请重新登录";
            } catch (Exception e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final List<MiAccountSync.CloudDevice> flist = list;
            final String ferr = err;
            main.post(() -> {
                busy = false;
                devices = flist;
                error = ferr;
                render();
            });
        });
        t.setName("mi-fetch");
        t.start();
    }

    private void dismiss() {
        if (dialog != null) {
            try { dialog.dismiss(); } catch (Exception ignored) { }
            dialog = null;
        }
    }
}

package cn.b4qaq.simplefetchdroid.store;

import android.content.Context;
import android.content.SharedPreferences;

/** 设备 AuthKey 与请求统计的持久化。 */
public final class Prefs {

    private final SharedPreferences sp;

    public Prefs(Context context) {
        this.sp = context.getSharedPreferences("sfd_prefs", Context.MODE_PRIVATE);
    }

    /** 按设备 MAC 保存 AuthKey（32 位 hex）。 */
    public void saveAuthKey(String mac, String key) {
        sp.edit().putString("key_" + mac, key.trim()).apply();
    }

    public String getAuthKey(String mac) {
        return sp.getString("key_" + mac, "").trim();
    }

    /** 保存设备名称（与 AuthKey 同生命周期，供「已配对设备」展示去重合并）。 */
    public void saveDeviceName(String mac, String name) {
        sp.edit().putString("name_" + mac, name == null ? "" : name.trim()).apply();
    }

    public String getDeviceName(String mac) {
        return sp.getString("name_" + mac, "").trim();
    }


    /**
     * 连接传输方式：auto（已系统配对优先 SPP，否则 BLE，BLE 失败自动回退 SPP）、
     * spp（优先 SPP，含系统配对）、ble（仅 BLE GATT）。默认 auto。
     */
    public void setTransportMode(String mode) {
        sp.edit().putString("transport_mode", mode == null ? "auto" : mode).apply();
    }

    public String getTransportMode() {
        String m = sp.getString("transport_mode", "auto");
        return (m == null || (!m.equals("auto") && !m.equals("spp") && !m.equals("ble"))) ? "auto" : m;
    }

    /** 自动重连设备：设备意外断开后自动重新发起连接（最多 3 次）。 */
    public void setAutoReconnectEnabled(boolean on) {
        sp.edit().putBoolean("auto_reconnect", on).apply();
    }

    public boolean isAutoReconnectEnabled() {
        return sp.getBoolean("auto_reconnect", false);
    }

    /** 自动重连间隔（秒），默认 10 秒。 */
    public void setReconnectDelaySeconds(int sec) {
        sp.edit().putInt("reconnect_delay_sec", sec).apply();
    }

    public int getReconnectDelaySeconds() {
        return sp.getInt("reconnect_delay_sec", 10);
    }

    /** 自动重连次数上限，默认 3 次。 */
    public void setReconnectMax(int n) {
        sp.edit().putInt("reconnect_max", n).apply();
    }

    public int getReconnectMax() {
        return sp.getInt("reconnect_max", 3);
    }

    /** 安装发包延时（毫秒）：每发一个分片后等待的时长，默认 10ms，0 表示不延时。 */
    public void setInstallSendDelayMs(int ms) {
        sp.edit().putInt("install_send_delay_ms", ms).apply();
    }

    public int getInstallSendDelayMs() {
        return sp.getInt("install_send_delay_ms", 10);
    }

    /** 自动桥接最近应用：设备上线时自动桥接最近使用过的快应用。 */
    public void setAutoBridgeRecentEnabled(boolean on) {
        sp.edit().putBoolean("auto_bridge_recent", on).apply();
    }

    // ============ 切换主题：UI 风格（经典圆角 / 倾斜几何） ============

    /** UI 风格·经典圆角（原 HyperOS / MIUIX 观感，显示问题较多，不推荐）。 */
    public static final String UI_STYLE_CLASSIC = "classic";
    /** UI 风格·倾斜几何（Oblique UI：深色基底 + 切角卡片 + 斜切按钮 + 四色强调，默认主 UI）。 */
    public static final String UI_STYLE_OBLIQUE = "oblique";

    /** UI 风格：oblique=倾斜几何（默认主 UI），classic=经典圆角。 */
    public void setUiStyle(String style) {
        sp.edit().putString("ui_style", style == null ? UI_STYLE_OBLIQUE : style).apply();
    }

    public String getUiStyle() {
        // 未设置过时默认倾斜几何（主 UI）；老用户若已保存 classic 则尊重其选择
        return sp.getString("ui_style", UI_STYLE_OBLIQUE);
    }

    /** 当前是否为「倾斜几何」风格。 */
    public boolean isObliqueStyle() {
        return UI_STYLE_OBLIQUE.equals(getUiStyle());
    }

    public boolean isAutoBridgeRecentEnabled() {
        return sp.getBoolean("auto_bridge_recent", false);
    }

    // ============ 主题：纯色 / 自定义背景图 ============
    // 默认使用纯色（当前版本主题）。

    /** 主题模式：solid=纯色（默认），custom=自定义背景图（用户选择图片）。默认 solid。 */
    public void setThemeMode(String mode) {
        sp.edit().putString("theme_mode", mode).apply();
    }

    public String getThemeMode() {
        return sp.getString("theme_mode", "solid");
    }

    /** 自定义背景图的内部存储路径（已复制到应用私有目录，无需依赖外部 URI 授权）。未选时为 ""。 */
    public void setThemeImagePath(String p) {
        sp.edit().putString("theme_image_path", p == null ? "" : p).apply();
    }

    public String getThemeImagePath() {
        return sp.getString("theme_image_path", "");
    }

    /** 背景模糊强度 0~100，默认 50（仅在自定义背景下生效）。 */
    public void setThemeBlur(int v) {
        sp.edit().putInt("theme_blur", clamp(v, 0, 100)).apply();
    }

    public int getThemeBlur() {
        return clamp(sp.getInt("theme_blur", 50), 0, 100);
    }

    /** 背景压暗强度 0~100，默认 30（仅在自定义背景下生效）。 */
    public void setThemeDim(int v) {
        sp.edit().putInt("theme_dim", clamp(v, 0, 100)).apply();
    }

    public int getThemeDim() {
        return clamp(sp.getInt("theme_dim", 30), 0, 100);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    public java.util.Set<String> getSavedDeviceMacs() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("key_") && k.length() > 4) {
                out.add(k.substring(4));
            }
        }
        return out;
    }

    /** 记住最近一次成功连接的设备（快速重连）。 */
    public void saveLastDevice(String mac, String name) {
        sp.edit().putString("last_mac", mac)
                .putString("last_name", name == null ? "" : name)
                .apply();
    }

    public String getLastDeviceMac() {
        return sp.getString("last_mac", "");
    }

    public String getLastDeviceName() {
        return sp.getString("last_name", "");
    }

    public void addStats(long total, long ok, long fail) {
        sp.edit()
                .putLong("stat_total", sp.getLong("stat_total", 0) + total)
                .putLong("stat_ok", sp.getLong("stat_ok", 0) + ok)
                .putLong("stat_fail", sp.getLong("stat_fail", 0) + fail)
                .apply();
    }

    public long[] getStats() {
        return new long[]{
                sp.getLong("stat_total", 0),
                sp.getLong("stat_ok", 0),
                sp.getLong("stat_fail", 0),
        };
    }

    /** 最近成功桥接的应用（JSON 数组，每项 {pkg, name}，最多 4 条，新在前）。 */
    public void saveRecentApps(org.json.JSONArray arr) {
        sp.edit().putString("recent_apps", arr.toString()).apply();
    }

    public org.json.JSONArray getRecentApps() {
        String s = sp.getString("recent_apps", "");
        if (s.isEmpty()) return new org.json.JSONArray();
        try {
            return new org.json.JSONArray(s);
        } catch (Exception e) {
            return new org.json.JSONArray();
        }
    }

    // ============ 账号页：邮箱 / 密码记住并自动填入 ============
    // 仅存于本应用私有 SharedPreferences（MODE_PRIVATE），不上传、不写入日志。

    public void setAccountEmail(String email) {
        if (email == null) return;
        sp.edit().putString("account_email", email).apply();
    }

    public String getAccountEmail() {
        return sp.getString("account_email", "");
    }

    public void setAccountPassword(String password) {
        if (password == null) return;
        sp.edit().putString("account_password", password).apply();
    }

    public String getAccountPassword() {
        return sp.getString("account_password", "");
    }

    // ============ 开发者模式（关于页连续点击署名解锁） ============
    // unlocked 表示是否已解锁过：解锁后开关卡片常驻可见，关闭开关也不会重新隐藏。

    public void setDeveloperModeUnlocked(boolean on) {
        sp.edit().putBoolean("developer_mode_unlocked", on).apply();
    }

    public boolean isDeveloperModeUnlocked() {
        return sp.getBoolean("developer_mode_unlocked", false);
    }

    public void setDeveloperModeEnabled(boolean on) {
        sp.edit().putBoolean("developer_mode", on).apply();
    }

    public boolean isDeveloperModeEnabled() {
        return sp.getBoolean("developer_mode", false);
    }

    // ============ 快速绑定：主页入口隐藏 / 浮窗键盘开关 ============

    /** 用户在「绑定是否已完成」中点了「已完成，并隐藏该选项」后置 true，主页入口卡片不再显示。 */
    public void setBindEntryHidden(boolean on) {
        sp.edit().putBoolean("bind_entry_hidden", on).apply();
    }

    public boolean isBindEntryHidden() {
        return sp.getBoolean("bind_entry_hidden", false);
    }

    /** 绑定页底部信息浮窗「是否允许弹出键盘」开关，默认关闭（避免键盘遮挡浮窗）。 */
    public void setBindAllowKeyboard(boolean on) {
        sp.edit().putBoolean("bind_allow_keyboard", on).apply();
    }

    public boolean isBindAllowKeyboard() {
        return sp.getBoolean("bind_allow_keyboard", false);
    }

    // ============ Eternal 天气同步器设置 ============

    /** 记住上一次同步设置（城市 + 天数）：下次点开始同步时沿用上次的选择。 */
    public void setEternalRememberSync(boolean on) {
        sp.edit().putBoolean("eternal_remember_sync", on).apply();
    }

    public boolean isEternalRememberSync() {
        return sp.getBoolean("eternal_remember_sync", false);
    }

    /** 检测到天气应用（Eternal 快应用）打开时自动连接同步器并同步天气。 */
    public void setEternalAutoSyncOnAppOpen(boolean on) {
        sp.edit().putBoolean("eternal_auto_sync_app_open", on).apply();
    }

    public boolean isEternalAutoSyncOnAppOpen() {
        return sp.getBoolean("eternal_auto_sync_app_open", false);
    }

    /** 上一次同步的城市索引（逗号分隔，如 "0,2,5"）。 */
    public void setEternalLastSyncCities(String csv) {
        sp.edit().putString("eternal_last_sync_cities", csv == null ? "" : csv).apply();
    }

    public String getEternalLastSyncCities() {
        return sp.getString("eternal_last_sync_cities", "");
    }

    /** 上一次同步的天数。 */
    public void setEternalLastSyncDays(int days) {
        sp.edit().putInt("eternal_last_sync_days", days).apply();
    }

    public int getEternalLastSyncDays() {
        return sp.getInt("eternal_last_sync_days", 7);
    }

    // ============ Eternal 背景图：失败任务断点续传 ============

    /**
     * 记住一个失败的背景任务（支持批量队列整体恢复）。
     * @param path 源图绝对路径（删除任务可为空）
     * @param names 目标背景名完整队列
     * @param nameIdx 当前队列项索引（从该项开始续传）
     * @param next 当前项要续传的块索引
     * @param total 每项总块数
     * @param op "upload"=上传队列 / "delete"=删除队列
     */
    public void setEternalBgFailTask(String path, java.util.List<String> names, int nameIdx,
                                     int next, int total, String op) {
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("path", path == null ? "" : path);
            org.json.JSONArray arr = new org.json.JSONArray();
            if (names != null) {
                for (String n : names) arr.put(n == null ? "" : n);
            }
            o.put("names", arr);
            o.put("nameIdx", nameIdx);
            o.put("next", next);
            o.put("total", total);
            o.put("op", op == null ? "upload" : op);
            sp.edit().putString("eternal_bg_fail_task", o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** 读取失败任务；无任务返回 null。 */
    public org.json.JSONObject getEternalBgFailTask() {
        String s = sp.getString("eternal_bg_fail_task", "");
        if (s.isEmpty()) return null;
        try {
            return new org.json.JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    public void clearEternalBgFailTask() {
        sp.edit().remove("eternal_bg_fail_task").apply();
    }

    // ============ 通知同步（手机通知 → 手表）============

    /** 通知同步总开关（默认关闭，需用户显式开启并授予通知使用权）。 */
    public void setNotificationSyncEnabled(boolean on) {
        sp.edit().putBoolean("notif_sync_enabled", on).apply();
    }

    public boolean isNotificationSyncEnabled() {
        return sp.getBoolean("notif_sync_enabled", false);
    }

    /** 允许转发的 App 白名单（包名集合）。 */
    public void setNotificationApps(java.util.Set<String> packages) {
        sp.edit().putStringSet("notif_sync_apps", packages).apply();
    }

    public java.util.Set<String> getNotificationApps() {
        java.util.Set<String> def = new java.util.HashSet<>();
        return sp.getStringSet("notif_sync_apps", def);
    }

    public boolean isNotificationAppAllowed(String pkg) {
        if (pkg == null) return false;
        return getNotificationApps().contains(pkg);
    }

    /** 应用白名单是否显示系统应用（默认不显示）。 */
    public void setNotificationShowSystemApps(boolean on) {
        sp.edit().putBoolean("notif_show_system_apps", on).apply();
    }

    public boolean isNotificationShowSystemApps() {
        return sp.getBoolean("notif_show_system_apps", false);
    }
}

package cn.b4qaq.simplefetchdroid.service;

import android.app.Notification;
import android.os.Build;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * 手机通知监听服务（通知同步入口）。
 * 用户在系统「通知使用权」授权后，系统把其它 App 的通知投递到 onNotificationPosted/Removed。
 * 服务仅做字段提取与过滤，真正的白名单/去重/下发交给 NotificationForwarder。
 *
 * v1.5.197 加固：
 *  - 补全文本字段（TITLE_BIG / TEXT_LINES / SUB_TEXT / INFO_TEXT / EXTRA_TEXT），
 *    解决部分 IM（微信/QQ 等）只填其中某些字段导致取到空内容被丢弃。
 *  - 放宽 ongoing / group summary 过滤：改为「有可显示文本即转发」，
 *    避免把某些常驻/汇总类但仍有正文的通知误杀（这会造成间歇性不生效）。
 *  - onListenerConnected/Disconnected 打日志，服务被系统重连时可见。
 *
 * 参考 OronBox PhoneNotificationListener.kt（AGPL-3.0 附加署名条款）。
 */
public class PhoneNotificationListener extends NotificationListenerService {

    private static final String TAG = "NotifSync";

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Log.i(TAG, "通知监听服务已连接（onListenerConnected）");
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        Log.w(TAG, "通知监听服务断开（onListenerDisconnected）");
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        emit(sbn, false);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        emit(sbn, true);
    }

    private void emit(StatusBarNotification sbn, boolean removed) {
        try {
            if (sbn == null) return;
            // 不转发自身通知，避免回环
            String pkg = sbn.getPackageName();
            if (pkg == null || pkg.equals(getPackageName())) return;

            String key = sbn.getKey();
            String appName = loadAppLabel(pkg);

            if (removed) {
                Log.d(TAG, "收到移除事件 " + pkg);
                NotificationForwarder.get(this).onEvent(new NotificationForwarder.Event(
                        key, pkg, appName, null, null, sbn.getPostTime(), true));
                return;
            }

            Notification notification = sbn.getNotification();
            if (notification == null) return;

            // 提取文本：覆盖主流 IM 常用的多种字段，取第一个非空
            String title = "";
            String body = "";
            if (notification.extras != null) {
                title = firstNonEmpty(
                        cs(notification.extras.getCharSequence(Notification.EXTRA_TITLE)),
                        cs(notification.extras.getCharSequence(Notification.EXTRA_TITLE_BIG)));
                body = firstNonEmpty(
                        cs(notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)),
                        cs(notification.extras.getCharSequence(Notification.EXTRA_TEXT)),
                        cs(notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)),
                        cs(notification.extras.getCharSequence(Notification.EXTRA_INFO_TEXT)),
                        joinLines(notification.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)));
            }

            // v1.5.197：不再因 ongoing / group summary 一刀切丢弃。
            // 只要能取到可显示文本就转发，交由转发器按白名单/去重处理。
            if (title.trim().isEmpty() && body.trim().isEmpty()) {
                Log.d(TAG, "跳过：无可用文本 " + pkg
                        + "（ongoing=" + sbn.isOngoing() + "）");
                return;
            }

            NotificationForwarder.get(this).onEvent(new NotificationForwarder.Event(
                    key, pkg, appName,
                    title.substring(0, Math.min(title.length(), 256)),
                    body.substring(0, Math.min(body.length(), 2048)),
                    sbn.getPostTime(), false));
        } catch (Throwable t) {
            // 通知回调抛异常会影响系统服务绑定，统一吞掉但留日志
            Log.w(TAG, "emit 异常: " + t);
        }
    }

    /** 取第一个非空字符串。 */
    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v;
        }
        return "";
    }

    private static String cs(CharSequence c) {
        return c == null ? "" : c.toString();
    }

    /** 聊天消息多行文本（微信/QQ 常用 EXTRA_TEXT_LINES）拼成一段。 */
    private static String joinLines(CharSequence[] lines) {
        if (lines == null || lines.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (CharSequence line : lines) {
            if (line == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    private String loadAppLabel(String pkg) {
        if (pkg == null) return "";
        try {
            android.content.pm.ApplicationInfo info =
                    getPackageManager().getApplicationInfo(pkg, 0);
            CharSequence label = getPackageManager().getApplicationLabel(info);
            return label == null ? pkg : label.toString();
        } catch (Exception e) {
            return pkg;
        }
    }
}

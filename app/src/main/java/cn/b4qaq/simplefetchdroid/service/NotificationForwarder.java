package cn.b4qaq.simplefetchdroid.service;

import android.content.Context;
import android.util.Log;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.store.Prefs;
import cn.b4qaq.simplefetchdroid.ui.MainActivity;

/**
 * 手机通知转发器：把系统通知转成正向 protobuf 下发到当前已认证设备。
 * 协议与策略参考 OronBox（AGPL-3.0 附加署名条款）：
 *  - 仅转发白名单内 App 的通知
 *  - 同一 key 标题+正文未变则去重不重发
 *  - 移除通知仅当之前确实转发过
 *  - 已发缓存上限 128 条
 *
 * v1.5.197 间歇性失效加固：
 *  - 全链路 NotifSync 日志（可在日志页看到每步丢弃原因）
 *  - 去重条目带时间戳，超过 TTL 自动过期，避免 removed 回调丢失导致永久去重
 *  - 会话缺失/未认证时打明确日志，定位进程回收场景
 *
 * 单例，进程内常驻；由 NotificationListenerService 在收到系统通知时投递事件。
 */
public final class NotificationForwarder {

    private static final String TAG = "NotifSync";
    private static final int CACHE_LIMIT = 128;
    /** 去重条目存活时间：5 分钟后过期，即使 removed 回调丢失也不会永久吞掉新通知。 */
    private static final long DEDUP_TTL_MS = 5 * 60 * 1000L;

    public static final class Event {
        public final String key;
        public final String pkg;
        public final String appName;
        public final String title;
        public final String body;
        public final long timestampMs;
        public final boolean removed;

        public Event(String key, String pkg, String appName, String title,
                     String body, long timestampMs, boolean removed) {
            this.key = key;
            this.pkg = pkg;
            this.appName = appName;
            this.title = title;
            this.body = body;
            this.timestampMs = timestampMs;
            this.removed = removed;
        }
    }

    private static volatile NotificationForwarder instance;

    public static NotificationForwarder get(Context appContext) {
        if (instance == null) {
            synchronized (NotificationForwarder.class) {
                if (instance == null) instance = new NotificationForwarder(appContext);
            }
        }
        return instance;
    }

    private static final class SentEntry {
        final String signature;
        final long atMs;
        SentEntry(String signature, long atMs) {
            this.signature = signature;
            this.atMs = atMs;
        }
    }

    private final Context appContext;
    // key -> 条目（签名 + 记录时间），保留插入顺序便于淘汰最旧
    private final LinkedHashMap<String, SentEntry> sent = new LinkedHashMap<>();

    private NotificationForwarder(Context appContext) {
        this.appContext = appContext.getApplicationContext();
    }

    /** 用户切换设备/断开连接时清空去重缓存，避免残留提示。 */
    public void reset() {
        synchronized (sent) { sent.clear(); }
        Log.i(TAG, "去重缓存已清空（设备切换/断开）");
    }

    /** 由通知监听服务调用（可在任意线程）。 */
    public void onEvent(Event event) {
        if (event == null || event.key == null || event.pkg == null) {
            Log.w(TAG, "丢弃：事件字段不完整");
            return;
        }
        Prefs prefs = new Prefs(appContext);
        if (!prefs.isNotificationSyncEnabled()) {
            Log.d(TAG, "丢弃：总开关关闭 " + event.pkg);
            return;
        }

        DeviceSession session = MainActivity.getStaticSession();
        if (session == null) {
            Log.w(TAG, "丢弃：无活动会话（进程可能被回收/设备未连接）" + event.pkg);
            return;
        }
        if (!session.isAuthed()) {
            Log.w(TAG, "丢弃：会话未认证 " + event.pkg);
            return;
        }
        if (!prefs.isNotificationAppAllowed(event.pkg)) {
            Log.d(TAG, "丢弃：应用不在白名单 " + event.pkg);
            return;
        }

        String title = safe(event.title);
        String body = safe(event.body);
        String signature = title + "\u0000" + body;
        long now = System.currentTimeMillis();

        if (event.removed) {
            boolean existed;
            synchronized (sent) { existed = sent.containsKey(event.key); }
            if (!existed) {
                Log.d(TAG, "移除跳过：此前未转发过 " + event.pkg + " / " + event.key);
                return;
            }
            boolean ok = session.removeNotification(event.key, event.pkg);
            synchronized (sent) { sent.remove(event.key); }
            Log.i(TAG, "已移除 " + event.pkg + " ok=" + ok);
            return;
        }

        // 空内容过滤（group summary/ongoing 的服务侧过滤已放宽）
        if (title.trim().isEmpty() && body.trim().isEmpty()) {
            Log.d(TAG, "丢弃：内容为空 " + event.pkg);
            return;
        }

        synchronized (sent) {
            SentEntry prev = sent.get(event.key);
            if (prev != null && prev.signature.equals(signature)
                    && (now - prev.atMs) < DEDUP_TTL_MS) {
                Log.d(TAG, "去重跳过：内容未变 " + event.pkg + " / " + title);
                return;
            }
        }

        boolean ok = session.pushNotification(event.key, event.pkg, event.appName,
                event.title, event.body, event.timestampMs);
        if (ok) {
            synchronized (sent) {
                // 清理过期条目：removed 回调丢失也不导致永久去重
                Iterator<Map.Entry<String, SentEntry>> it = sent.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, SentEntry> e = it.next();
                    if (now - e.getValue().atMs > DEDUP_TTL_MS) it.remove();
                }
                while (sent.size() >= CACHE_LIMIT && !sent.containsKey(event.key)) {
                    String oldest = sent.keySet().iterator().next();
                    sent.remove(oldest);
                }
                sent.put(event.key, new SentEntry(signature, now));
            }
            Log.i(TAG, "已推送 " + event.pkg + " / " + title
                    + "（设备=" + MainActivity.getStaticMac() + "）");
        } else {
            Log.w(TAG, "下发失败 " + event.pkg + " / " + title);
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}

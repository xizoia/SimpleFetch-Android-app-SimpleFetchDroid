package cn.b4qaq.simplefetchdroid.device;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;

import cn.b4qaq.simplefetchdroid.proto.Wear;

/**
 * 从手环拉取设备日志归档（Oronbox 协议移植）：
 * 1. 在 CH_PROTOBUF 发送 WearPacket{type=SYSTEM, id=80(REPORT_DATA), system.reportData=DEVICE_LOG}；
 * 2. 手环经 CH_DATA(2, MASS) 反向推送 ReverseMassPacket 分片；
 * 3. 按 1..totalPart 拼装，末包 4 字节小端 CRC32 校验 header + 全部数据。
 *
 * 回调均切回主线程，调用方无需自行切线程。
 */
public final class DeviceLogPull {
    private static final String TAG = "DeviceLogPull";
    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long TOTAL_TIMEOUT_MS = 10 * 60 * 1000L;
    private static final long INACTIVITY_TIMEOUT_MS = 30 * 1000L;
    /** 等待首次应答总超时（配合重传，超过即判定设备不响应该请求） */
    private static final long FIRST_RESPONSE_TIMEOUT_MS = 120 * 1000L;
    /** 与 OronBox waiting_transfer 阶段一致 */
    private static final long STREAM_START_TIMEOUT_MS = 60 * 1000L;
    /** OronBox SAR 层有自动重传；Next 无 SAR 重传，这里按同样节奏补发导出请求 */
    private static final long RETRY_INTERVAL_MS = 10 * 1000L;
    private static final int MAX_RETRIES = 4;

    public interface Callback {
        void onProgress(double progress, String fileName, int currentPart, int totalParts);
        void onComplete(byte[] archive, String fileName);
        void onError(String message);
        /** 阶段变化通知（应答、等待传输等），可选实现 */
        default void onStage(String stage) {}
    }

    private static boolean active;
    private static Callback callback;
    private static final Map<Integer, byte[]> parts = new HashMap<>();
    private static byte[] header;
    private static String fileName = "";
    private static int totalPart;
    private static int curPart;
    private static long startedMs;
    private static long lastActivityMs;
    private static boolean transferStarted;
    private static boolean reportAcked;
    private static DeviceSession session;
    private static int retryCount;
    private static long lastRetryMs;
    private static final StringBuilder rxDiag = new StringBuilder();
    private static ScheduledExecutorService watchdog;

    private DeviceLogPull() {}

    /** 发起拉取。已在进行中返回 false。 */
    public static boolean start(final DeviceSession session, final Callback cb) {
        synchronized (LOCK) {
            if (active) return false;
            if (session == null || !session.isAuthed()) {
                postError(cb, "设备未连接或未认证，无法拉取日志");
                return false;
            }
            resetLocked();
            active = true;
            callback = cb;
            DeviceLogPull.session = session;
            startedMs = System.currentTimeMillis();
            lastActivityMs = startedMs;
            lastRetryMs = startedMs;
        }
        // 先注册接收器，再发导出请求（部分固件先推流后应答）
        if (!sendRequest()) return false;
        watchdog = Executors.newSingleThreadScheduledExecutor();
        watchdog.scheduleAtFixedRate(DeviceLogPull::checkTimeout, 1, 1, TimeUnit.SECONDS);
        Log.i(TAG, "已发送 ReportData(DEVICE_LOG) 导出请求");
        return true;
    }

    private static boolean sendRequest() {
        DeviceSession s;
        synchronized (LOCK) { s = session; }
        if (s == null || !s.isAuthed()) {
            fail("设备未连接或未认证，无法拉取日志");
            return false;
        }
        try {
            s.sendEncryptedIfAuthed(Wear.buildRequestDeviceLogExport());
        } catch (Exception e) {
            fail("发送日志导出请求失败: " + e.getMessage());
            return false;
        }
        return true;
    }

    public static boolean isActive() {
        synchronized (LOCK) { return active; }
    }

    public static void cancel() {
        synchronized (LOCK) {
            if (!active) return;
        }
        fail("已取消拉取设备日志");
    }

    /** DeviceSession.handleProtobuf 收到 System(id=81).report_data_result 时调用。 */
    public static void onReportResult(int status) {
        Callback cb;
        synchronized (LOCK) {
            if (!active || status < 0) return;
            lastActivityMs = System.currentTimeMillis();
            if (status == Wear.REPORT_DATA_STATUS_URL_DIRECT) {
                failLocked("设备要求通过链接直接下载日志，当前暂不支持");
                return;
            }
            if (status != Wear.REPORT_DATA_STATUS_SUCCESS) {
                failLocked("设备拒绝导出日志（状态码 " + status + "）");
                return;
            }
            reportAcked = true;
            cb = callback;
            Log.i(TAG, "设备已应答日志导出请求（SUCCESS），等待反向 MASS 传输");
        }
        if (cb != null) MAIN.post(() -> cb.onStage("设备已应答，等待开始传输…"));
    }

    /** DeviceSession.handleProtobuf 记录收到的 PB 包摘要，用于超时诊断。 */
    public static void onRxDiag(String line) {
        synchronized (LOCK) {
            if (!active || line == null) return;
            if (rxDiag.length() > 0) rxDiag.append(" | ");
            rxDiag.append(line);
            if (rxDiag.length() > 600) rxDiag.delete(0, rxDiag.length() - 600);
        }
    }

    /** DeviceSession.onData 收到 CH_DATA(MASS) 载荷时调用。 */
    public static void onMassPayload(byte[] packet) {
        Callback cb;
        synchronized (LOCK) {
            if (!active) return;
            cb = callback;
            try {
                if (parts.isEmpty() && (packet == null || packet.length < 12 || packet[0] != 0)) {
                    return; // 不是反向 MASS 首包，忽略
                }
                if (packet.length < 12) throw new IllegalArgumentException("反向 MASS 包过短");
                int total = (packet[2] & 0xff) | ((packet[3] & 0xff) << 8);
                int cur = (packet[4] & 0xff) | ((packet[5] & 0xff) << 8);
                if (total <= 0 || cur <= 0 || cur > total) {
                    throw new IllegalArgumentException("无效分片序号 cur=" + cur + " total=" + total);
                }
                int skipOffset;
                if (totalPart == 0) {
                    int len = packet[6] & 0xff;
                    if (7 + len + 5 > packet.length) {
                        throw new IllegalArgumentException("反向 MASS 文件名长度异常");
                    }
                    fileName = new String(packet, 7, len, StandardCharsets.UTF_8)
                            .replace("\0", "").trim();
                    header = new byte[7 + len + 5 - 6];
                    System.arraycopy(packet, 6, header, 0, header.length);
                    skipOffset = 7 + len + 5;
                } else {
                    if (total != totalPart) {
                        throw new IllegalArgumentException("总包数变化 " + total + " != " + totalPart);
                    }
                    skipOffset = 6;
                }
                transferStarted = true;
                lastActivityMs = System.currentTimeMillis();
                if (cur == total) {
                    if (packet.length < skipOffset + 4) {
                        throw new IllegalArgumentException("末包缺少 CRC32");
                    }
                    parts.put(cur, copyOfRange(packet, skipOffset, packet.length - 4));
                    byte[] data = assembleLocked();
                    CRC32 crc = new CRC32();
                    crc.update(header);
                    crc.update(data);
                    long expected = crc.getValue();
                    long actual = (packet[packet.length - 4] & 0xffL)
                            | ((packet[packet.length - 3] & 0xffL) << 8)
                            | ((packet[packet.length - 2] & 0xffL) << 16)
                            | ((packet[packet.length - 1] & 0xffL) << 24);
                    if (expected != actual) {
                        throw new IllegalArgumentException("CRC32 校验失败 " + actual + " != " + expected);
                    }
                    totalPart = total;
                    curPart++;
                    final byte[] done = data;
                    final String name = fileName.isEmpty() ? "device-log.tar.gz" : fileName;
                    final int doneParts = curPart, allParts = totalPart;
                    finishLocked();
                    if (cb != null) MAIN.post(() -> cb.onProgress(1.0, name, doneParts, allParts));
                    if (cb != null) MAIN.post(() -> cb.onComplete(done, name));
                    return;
                }
                parts.put(cur, copyOfRange(packet, skipOffset, packet.length));
                totalPart = total;
                curPart++;
                final double p = Math.min(0.99, curPart / (double) totalPart);
                final String fn = fileName;
                final int c = curPart, t = totalPart;
                if (cb != null) MAIN.post(() -> cb.onProgress(p, fn, c, t));
            } catch (Exception e) {
                Log.w(TAG, "反向 MASS 接收失败: " + e.getMessage());
                failLocked("日志传输失败: " + e.getMessage());
            }
        }
    }

    /** 设备断开时调用，立即解除等待。 */
    public static void onDisconnected() {
        synchronized (LOCK) {
            if (!active) return;
        }
        fail("设备已断开，日志拉取中止");
    }

    private static void checkTimeout() {
        Callback cb;
        synchronized (LOCK) {
            if (!active) return;
            long now = System.currentTimeMillis();
            if (now - startedMs > TOTAL_TIMEOUT_MS) {
                failLocked("日志拉取超过 10 分钟，已中止");
                return;
            }
            if (transferStarted) {
                if (now - lastActivityMs > INACTIVITY_TIMEOUT_MS) {
                    failLocked("传输超时（30 秒无数据）");
                }
                return;
            }
            if (reportAcked) {
                if (now - lastActivityMs > STREAM_START_TIMEOUT_MS) {
                    failLocked("设备已应答，但 60 秒内未开始传输日志");
                }
                return;
            }
            // 未应答且未开流：按 SAR 重传节奏补发导出请求，避免单帧丢失导致一直等待
            if (retryCount < MAX_RETRIES && now - lastRetryMs >= RETRY_INTERVAL_MS) {
                DeviceSession s = session;
                if (s != null && s.isAuthed()) {
                    try {
                        s.sendEncryptedIfAuthed(Wear.buildRequestDeviceLogExport());
                        retryCount++;
                        lastRetryMs = now;
                        lastActivityMs = now;
                        final int tries = retryCount;
                        cb = callback;
                        if (cb != null) MAIN.post(() -> cb.onStage(
                                "设备暂未应答，已重发导出请求（" + tries + "/" + MAX_RETRIES + "）…"));
                        Log.i(TAG, "重发 ReportData(DEVICE_LOG) 请求 " + tries + "/" + MAX_RETRIES);
                    } catch (Exception e) {
                        failLocked("重发导出请求失败: " + e.getMessage());
                        return;
                    }
                }
            }
            if (now - startedMs > FIRST_RESPONSE_TIMEOUT_MS) {
                String diag = rxDiag.length() == 0
                        ? "期间未收到任何 PB 应答"
                        : "期间收到 PB 包: " + rxDiag;
                failLocked("等待设备应答超时（" + (FIRST_RESPONSE_TIMEOUT_MS / 1000)
                        + " 秒，已重发 " + retryCount + " 次）；" + diag);
            }
        }
    }

    private static byte[] assembleLocked() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 1; i <= totalPart; i++) {
            byte[] b = parts.get(i);
            if (b == null) throw new IllegalStateException("缺少第 " + i + " 个分片");
            out.write(b, 0, b.length);
        }
        return out.toByteArray();
    }

    private static byte[] copyOfRange(byte[] src, int from, int to) {
        byte[] out = new byte[to - from];
        System.arraycopy(src, from, out, 0, out.length);
        return out;
    }

    private static void finishLocked() {
        active = false;
        callback = null;
        ScheduledExecutorService w = watchdog;
        watchdog = null;
        if (w != null) w.shutdownNow();
        parts.clear();
        header = null;
        fileName = "";
        totalPart = 0;
        curPart = 0;
        transferStarted = false;
        reportAcked = false;
        session = null;
        retryCount = 0;
        lastRetryMs = 0;
        rxDiag.setLength(0);
    }

    private static void resetLocked() {
        finishLocked();
    }

    private static void fail(String msg) {
        Callback cb;
        synchronized (LOCK) {
            if (!active) return;
            cb = callback;
            finishLocked();
        }
        Log.w(TAG, msg);
        postError(cb, msg);
    }

    private static void failLocked(String msg) {
        Callback cb = callback;
        finishLocked();
        Log.w(TAG, msg);
        postError(cb, msg);
    }

    private static void postError(Callback cb, String msg) {
        if (cb != null) MAIN.post(() -> cb.onError(msg));
    }
}

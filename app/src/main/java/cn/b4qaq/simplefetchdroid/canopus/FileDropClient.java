package cn.b4qaq.simplefetchdroid.canopus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import cn.b4qaq.simplefetchdroid.canopus.CpcProtocol.ConnectMessage;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;

/**
 * file_drop 线协议客户端 —— 移植自 AstroBox file_drop 插件（src/lib.rs）。
 * <p>
 * 通过 CanopusConnect（{@code sendConnect("file_drop", binary)}）把文件分块发到手环
 * 已安装的 file_drop 模块，落盘到 /data/Filetransfer/。手环端模块需已安装并激活。
 * <p>
 * <b>线协议 v2</b>（与手环端 src/file_drop.c 字节级一致，12B 帧头，小端序）：
 * <pre>
 *   off 0  magic  = 0x46 ('F')
 *   off 1  version= 1
 *   off 2  type   = 1=START 2=DATA 3=END 4=ABORT 5=QUERY 6=DELETE
 *   off 3  flags  = bit0=RELIABLE（可靠模式），极速模式填 0
 *   off 4  seq    = uint16 LE（DATA 从 0 递增，手环校验）
 *   off 6  total  = uint16 LE（DATA 帧总数，手环忽略）
 *   off 8  size   = uint32 LE（文件总字节数）
 *   off 12 payload
 * </pre>
 * 手环→手机回执（同样 12B 头，通过 connect event 的 binary 到达）：
 * <pre>
 *   0x80 STATUS : phase@12 u8 | expect@13 u16 | received@15 u32 | file_size@19 u32 | total@23 u16 | name
 *   0x81 NACK   : expect@12 u16（请求从该帧重发）
 * </pre>
 * <p>
 * <b>可靠模式</b>（默认）：QUERY 断点→从 expect_seq 续发（不重发 START）→ DATA 按速度档位
 * 分批并发投递 → 收 NACK 回退重发 → END → 等 STATUS(DONE) 才报成功，超时报 unconfirmed 不谎报。
 * <b>极速模式</b>（v1 兼容）：START → DATA 滑动窗口并发 → END，不等回执。
 */
public final class FileDropClient {

    private FileDropClient() {}

    public static final String MODULE_ID = "file_drop";
    private static final byte MAGIC = 0x46;   // 'F'
    private static final byte VERSION = 1;
    private static final int T_START = 1, T_DATA = 2, T_END = 3, T_ABORT = 4;
    private static final int T_QUERY = 5, T_DELETE = 6;
    private static final int ACK_STATUS = 0x80, ACK_NACK = 0x81;
    private static final int FLAG_RELIABLE = 0x01;
    private static final int HDR_LEN = 12;
    private static final int CHUNK = 480 - HDR_LEN; // 468 B/帧
    private static final int MAX_DATA_FRAMES = 0xffff;

    /** 约 29 MiB 上限（seq/total 为 uint16，65535 帧 × 468B ≈ 29.25 MiB，前端按 30MiB 限制）。 */
    public static final int MAX_FILE_SIZE = MAX_DATA_FRAMES * CHUNK;
    /** 窗口上限：32（与设备环深上限同量级）。 */
    private static final int MAX_WINDOW = 32;
    /** 旧 Supervisor 不报告环深时的默认在途窗口（AstroBox core 默认值）。 */
    private static final int DEFAULT_WINDOW = 3;

    // ---------- 速度档位（与插件 batch_for_speed 对齐） ----------
    public static final int SPEED_SLOW = 0, SPEED_MEDIUM = 1, SPEED_FAST = 2;
    public static final int DEFAULT_SPEED = SPEED_FAST;
    private static int batchForSpeed(int speed) {
        if (speed == SPEED_SLOW) return 1;
        if (speed == SPEED_FAST) return 32;
        return 4; // MEDIUM 及未知值
    }

    // 回执阶段（与手环 STATUS payload 对齐）
    private static final int PHASE_IDLE = 0, PHASE_RECEIVING = 1, PHASE_DONE = 2, PHASE_ERROR = 3;

    /** 回执状态：由 connect listener 更新，由发送线程读取。 */
    private static final class RxState {
        long seqno = 0;          // 回执代数，每收到一条回执 +1
        int phase = PHASE_IDLE;
        int expect = 0;          // 最近 STATUS/NACK 的 expect_seq
        long received = 0;
        long fileSize = 0;
        boolean nackPending = false;
        int nackSeq = 0;
    }

    /** 解析出的单条回执。 */
    private static final class Ack {
        int type;
        int phase;
        int expect;
        long received;
        long fileSize;
        boolean isNack;
    }

    public interface Progress {
        /**
         * phase: idle/sending/resume/retry/unconfirmed/done/aborted/error。
         * sentBytes/totalBytes 用于进度条；detail 为该阶段的中文说明（可为空）。
         */
        void onProgress(String phase, int sentBytes, int totalBytes, int sentFrames, int totalFrames, String detail);
    }

    // ==================== 组帧 / 解析 ====================

    private static byte[] frame(int type, int flags, int seq, int total, long fileSize, byte[] payload) {
        ByteBuffer buf = ByteBuffer.allocate(HDR_LEN + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.put(MAGIC);
        buf.put(VERSION);
        buf.put((byte) type);
        buf.put((byte) flags);
        buf.putShort((short) seq);
        buf.putShort((short) total);
        buf.putInt((int) fileSize);
        buf.put(payload);
        return buf.array();
    }

    private static int u16(byte[] b, int o) {
        return ((b[o] & 0xff) | ((b[o + 1] & 0xff) << 8));
    }

    private static long u32(byte[] b, int o) {
        return ((b[o] & 0xffL) | ((b[o + 1] & 0xffL) << 8)
                | ((b[o + 2] & 0xffL) << 16) | ((b[o + 3] & 0xffL) << 24));
    }

    private static Ack parseAck(byte[] b) {
        if (b == null || b.length < HDR_LEN + 2 || b[0] != MAGIC || b[1] != VERSION) return null;
        Ack a = new Ack();
        a.type = b[2] & 0xff;
        if (a.type == ACK_STATUS) {
            if (b.length < HDR_LEN + 11) return null; // 1+2+4+4
            a.phase = b[HDR_LEN] & 0xff;
            a.expect = u16(b, HDR_LEN + 1);
            a.received = u32(b, HDR_LEN + 3);
            a.fileSize = u32(b, HDR_LEN + 7);
            a.isNack = false;
            return a;
        }
        if (a.type == ACK_NACK) {
            if (b.length < HDR_LEN + 2) return null;
            a.expect = u16(b, HDR_LEN);
            a.isNack = true;
            return a;
        }
        return null;
    }

    /** 把一条回执应用到状态（线程安全）。 */
    private static void applyAck(RxState rx, Ack a) {
        synchronized (rx) {
            rx.seqno++;
            if (a.isNack) {
                rx.nackPending = true;
                rx.nackSeq = a.expect;
                rx.expect = a.expect;
            } else {
                rx.phase = a.phase;
                rx.expect = a.expect;
                rx.received = a.received;
                rx.fileSize = a.fileSize;
            }
        }
    }

    /** 非阻塞收割队列里所有回执，返回是否收到过新回执。 */
    private static boolean drainAcks(RxState rx, BlockingQueue<byte[]> q) {
        byte[] f;
        boolean any = false;
        while ((f = q.poll()) != null) {
            Ack a = parseAck(f);
            if (a != null) { applyAck(rx, a); any = true; }
        }
        return any;
    }

    /** 等待回执代数变化（相当于插件 wait_gen）。返回是否等到新回执。 */
    private static boolean waitGen(RxState rx, BlockingQueue<byte[]> q, long g0, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) { drainAcks(rx, q); return rx.seqno != g0; }
            try {
                byte[] f = q.poll(remain, TimeUnit.MILLISECONDS);
                if (f == null) return rx.seqno != g0;
                Ack a = parseAck(f);
                if (a != null) applyAck(rx, a);
                if (rx.seqno != g0) return true;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return rx.seqno != g0;
            }
        }
    }

    /** 文件名净化：与手环端一致，只保留 A-Za-z0-9._-，去掉开头 '.'，最长 63 字节。 */
    public static String sanitizeName(String name) {
        if (name == null || name.isEmpty()) return "file";
        StringBuilder out = new StringBuilder(Math.min(name.length(), 63));
        for (int i = 0; i < name.length() && out.length() < 63; i++) {
            char c = name.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-') {
                out.append(c);
            }
        }
        while (out.length() > 0 && out.charAt(0) == '.') out.deleteCharAt(0);
        if (out.length() == 0) out.append("file");
        return out.toString();
    }

    private static byte[] namePayload(String clean) {
        byte[] nb = clean.getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[nb.length + 1];
        System.arraycopy(nb, 0, p, 0, nb.length);
        p[nb.length] = 0;
        return p;
    }

    private static void report(Progress cb, String phase, int sentBytes, int totalBytes,
                               int sentFrames, int totalFrames, String detail) {
        if (cb != null) cb.onProgress(phase, sentBytes, totalBytes, sentFrames, totalFrames, detail);
    }

    private static RuntimeException unwrap(Throwable t) {
        Throwable cur = t;
        while (cur instanceof CompletionException && cur.getCause() != null) cur = cur.getCause();
        if (cur instanceof CanopusClient.CanopusException) return (CanopusClient.CanopusException) cur;
        if (cur instanceof RuntimeException) return (RuntimeException) cur;
        return new CanopusClient.CanopusException("file_drop_send_fail", String.valueOf(cur.getMessage()));
    }

    private static void requireSession(DeviceSession session) {
        if (session == null || !session.canopusAvailable()) {
            throw new CanopusClient.CanopusException("no_device", "设备未连接或未就绪 Canopus");
        }
    }

    // ==================== 发送（v1 极速兼容重载） ====================

    /** v1 极速模式：不等回执，保持旧行为。 */
    public static void send(DeviceSession session, String name, byte[] data,
                            long timeoutMs, AtomicBoolean abort, Progress cb) {
        send(session, name, data, timeoutMs, abort, false, DEFAULT_SPEED, cb);
    }

    // ==================== 发送（v2 可靠 + 速度档位） ====================

    /**
     * 发送整个文件（必须在主线程之外调用）。
     *
     * @param reliable true=可靠模式（QUERY 断点/续传/NACK 重传/完成确认），false=极速模式（v1 行为）
     * @param speed    速度档位 {@link #SPEED_SLOW}/{@link #SPEED_MEDIUM}/{@link #SPEED_FAST}
     */
    public static void send(DeviceSession session, String name, byte[] data,
                            long timeoutMs, AtomicBoolean abort, boolean reliable, int speed, Progress cb) {
        requireSession(session);
        final String clean = sanitizeName(name);
        final int size = data.length;
        if (size > MAX_FILE_SIZE) {
            throw new CanopusClient.CanopusException("file_drop_too_big",
                    "文件超过上限 " + (MAX_FILE_SIZE / 1024 / 1024) + " MiB");
        }
        final int total = size == 0 ? 0 : (size + CHUNK - 1) / CHUNK;
        final int totalU16 = total & 0xffff;
        final int sizeU32 = size;
        final CanopusClient c = session.canopusClient();
        final int flags = reliable ? FLAG_RELIABLE : 0;

        // 窗口：设备 QUERY_DEVICE +84 报告的请求环深；再按速度档位收窄。
        int slots = c.queryRequestSlots(timeoutMs);
        int deviceWindow = slots > 0 ? Math.min(Math.max(slots, 1), MAX_WINDOW) : DEFAULT_WINDOW;
        final int window = reliable ? Math.min(deviceWindow, batchForSpeed(speed)) : deviceWindow;

        final RxState rx = new RxState();
        final BlockingQueue<byte[]> ackQueue = new LinkedBlockingQueue<>();
        final Consumer<ConnectMessage> listener = msg -> {
            if (MODULE_ID.equals(msg.module) && !msg.isText && msg.payload != null) {
                ackQueue.offer(msg.payload);
            }
        };
        c.addConnectListener(listener);

        try {
            // listen 触发 core 放宽在途窗口；必须在第一帧前完成。
            c.setConnectListening(MODULE_ID, true, timeoutMs);

            int startSeq = 0;
            boolean sessionReady = false;

            // 1) 可靠模式：QUERY 断点。若手环仍在接收同名同大小文件 → 从 expect 续发。
            if (reliable) {
                long g0 = rx.seqno;
                c.sendConnect(MODULE_ID,
                        frame(T_QUERY, FLAG_RELIABLE, 0, 0, 0, namePayload(clean)), false, timeoutMs);
                if (waitGen(rx, ackQueue, g0, Math.min(timeoutMs, 1500))) {
                    synchronized (rx) {
                        if (rx.phase == PHASE_RECEIVING && rx.fileSize == sizeU32
                                && rx.expect <= total && rx.expect > 0) {
                            startSeq = rx.expect;
                            sessionReady = true;
                        }
                    }
                    if (sessionReady) {
                        report(cb, "resume", Math.min(startSeq * CHUNK, size), size,
                                startSeq, total, "检测到断点，从第 " + startSeq + " 帧续传");
                    }
                }
            }

            // 2) START：若复用现有会话则不发（否则 TRUNC 覆盖断点）。
            if (!sessionReady) {
                c.sendConnect(MODULE_ID,
                        frame(T_START, flags, 0, totalU16, sizeU32, namePayload(clean)), false, timeoutMs);
            }
            report(cb, "sending", Math.min(startSeq * CHUNK, size), size, startSeq, total,
                    reliable ? "可靠模式 · 窗口 " + window : "极速模式 · 窗口 " + window);

            int attempts = 0;
            boolean unconfirmed = false;
            Map<Integer, CompletableFuture<Void>> inFlight = new LinkedHashMap<>();

            outer:
            while (true) {
                int done = startSeq;

                // 3) DATA：从 done 起分批并发投递（按 seq 顺序创建 future，core 保序入队）。
                while (done < total) {
                    if (abort != null && abort.get()) {
                        for (CompletableFuture<Void> f : inFlight.values()) {
                            try { f.join(); } catch (RuntimeException ignored) {}
                        }
                        c.sendConnect(MODULE_ID, frame(T_ABORT, flags, 0, totalU16, sizeU32, new byte[0]),
                                false, timeoutMs);
                        report(cb, "aborted", Math.min(done * CHUNK, size), size, done, total, "已中止");
                        return;
                    }

                    // 可靠模式：收 NACK → 回退到 expect_seq 重发。
                    if (reliable) {
                        drainAcks(rx, ackQueue);
                        boolean rollback = false;
                        int ns = 0;
                        synchronized (rx) {
                            if (rx.nackPending) {
                                ns = rx.nackSeq;
                                rx.nackPending = false;
                                if (ns < done && ns < total) rollback = true;
                            }
                        }
                        if (rollback) {
                            report(cb, "retry", Math.min(ns * CHUNK, size), size, ns, total,
                                    "手环请求从第 " + ns + " 帧重发");
                            done = ns;
                            continue;
                        }
                    }

                    inFlight.clear();
                    int batchEnd = Math.min(done + window, total);
                    for (int i = done; i < batchEnd; i++) {
                        int s = i * CHUNK;
                        int e = Math.min(s + CHUNK, size);
                        byte[] piece = new byte[e - s];
                        System.arraycopy(data, s, piece, 0, piece.length);
                        inFlight.put(i, c.sendConnectAsync(MODULE_ID,
                                frame(T_DATA, flags, i, totalU16, sizeU32, piece), false, timeoutMs));
                    }
                    try {
                        CompletableFuture<?>[] arr = inFlight.values().toArray(new CompletableFuture<?>[0]);
                        CompletableFuture.allOf(arr).join();
                    } catch (CompletionException ce) {
                        throw unwrap(ce);
                    }
                    for (CompletableFuture<Void> f : inFlight.values()) {
                        try { f.join(); } catch (CompletionException ce) { throw unwrap(ce); }
                    }
                    done = batchEnd;
                    int sentB = Math.min(done * CHUNK, size);
                    report(cb, "sending", sentB, size, done, total, null);
                    // 让宿主有机会处理回执（NACK/STATUS）。
                    if (reliable) drainAcks(rx, ackQueue);
                }

                // 4) END：所有 DATA 已投递，单独发收尾。
                long g0 = rx.seqno;
                c.sendConnect(MODULE_ID, frame(T_END, flags, 0, totalU16, sizeU32, new byte[0]),
                        false, timeoutMs);
                attempts++;

                if (!reliable) break; // v1：发完即报成功

                // 5) 可靠模式：等最终 STATUS 确认。
                if (!waitGen(rx, ackQueue, g0, Math.min(timeoutMs, 2500))) {
                    report(cb, "unconfirmed", size, size, total, total,
                            "已发送完毕，但未收到手环确认；请到手环查看文件是否完整");
                    unconfirmed = true;
                    break;
                }
                int phase, expect;
                synchronized (rx) { phase = rx.phase; expect = rx.expect; }
                if (phase == PHASE_DONE) {
                    break;
                } else if (phase == PHASE_RECEIVING && expect < total && attempts < 5) {
                    // END 触发补齐：从 expect 补发缺失帧后再次 END。
                    report(cb, "retry", Math.min(expect * CHUNK, size), size, expect, total,
                            "补齐缺失帧，从第 " + expect + " 帧重发");
                    startSeq = expect;
                    synchronized (rx) { rx.nackPending = false; }
                    continue outer;
                } else if (phase == PHASE_ERROR) {
                    throw new CanopusClient.CanopusException("file_drop_device_error",
                            "手环报告错误（expect_seq=" + expect + "）");
                } else {
                    break;
                }
            }

            if (!unconfirmed) {
                report(cb, "done", size, size, total, total,
                        "已发送完毕，请在手环 /data/Filetransfer/ 查看");
            }
        } catch (CompletionException ce) {
            throw unwrap(ce);
        } finally {
            c.removeConnectListener(listener);
            try { c.setConnectListening(MODULE_ID, false, timeoutMs); }
            catch (RuntimeException ignored) {}
        }
    }

    // ==================== 删除手环上的文件（v2） ====================

    /**
     * 删除手环 /data/Filetransfer/ 下已保存的文件。
     *
     * @return 中文结果说明（成功/失败），不抛异常（UI 直接展示）
     */
    public static String delete(DeviceSession session, String name, long timeoutMs, boolean reliable) {
        requireSession(session);
        final String clean = sanitizeName(name);
        final CanopusClient c = session.canopusClient();
        final int flags = reliable ? FLAG_RELIABLE : 0;

        final RxState rx = new RxState();
        final BlockingQueue<byte[]> ackQueue = new LinkedBlockingQueue<>();
        final Consumer<ConnectMessage> listener = msg -> {
            if (MODULE_ID.equals(msg.module) && !msg.isText && msg.payload != null) {
                ackQueue.offer(msg.payload);
            }
        };
        c.addConnectListener(listener);
        try {
            c.setConnectListening(MODULE_ID, true, timeoutMs);
            long g0 = rx.seqno;
            c.sendConnect(MODULE_ID,
                    frame(T_DELETE, flags, 0, 0, 0, namePayload(clean)), false, timeoutMs);
            if (reliable && waitGen(rx, ackQueue, g0, Math.min(timeoutMs, 2000))) {
                int phase;
                synchronized (rx) { phase = rx.phase; }
                if (phase == PHASE_ERROR) {
                    return "删除失败：手环报告错误（文件 " + clean + "）";
                }
            }
            return "已请求删除：" + clean + "（NOTFOUND 视为幂等成功）";
        } catch (CompletionException ce) {
            throw unwrap(ce);
        } finally {
            c.removeConnectListener(listener);
            try { c.setConnectListening(MODULE_ID, false, timeoutMs); }
            catch (RuntimeException ignored) {}
        }
    }
}

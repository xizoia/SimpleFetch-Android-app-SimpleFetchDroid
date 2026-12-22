package cn.b4qaq.simplefetchdroid.canopus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import cn.b4qaq.simplefetchdroid.crypto.CryptoUtil;
import cn.b4qaq.simplefetchdroid.frame.V2Frame;

import static cn.b4qaq.simplefetchdroid.canopus.CpcProtocol.*;

/**
 * Canopus(CPC2) 客户端：请求-响应配对 + 模块查询/启停/卸载 + 暂存滑窗安装 + Corona 资源包。
 * <p>
 * 底层走 V2Frame TYPE_DATA + 完整字节通道 0x43，AES-CTR 加密（key 作 IV），
 * 与 OronBox XiaomiCanopusSystem 完全同构。收发由宿主（DeviceSession）注入：
 * {@code sendFrame} 发出 L1 帧，{@code onFrame} 喂入收到的已解密 CPC2 帧。
 */
public final class CanopusClient {

    /** 逻辑异常：带上 codes，便于 UI 本地化。 */
    public static final class CanopusException extends RuntimeException {
        public final String code;
        public CanopusException(String code, String message) { super(message); this.code = code; }
        public CanopusException(String code, String message, Throwable cause) { super(message, cause); this.code = code; }
    }

    public interface Logger { void log(String line); }

    private final java.util.function.Consumer<byte[]> sendL1;
    private final byte[] encKey;
    private final byte[] decKey;
    private final AtomicInteger seqCounter;
    private final Logger logger;
    private final AtomicInteger nextRequestId = new AtomicInteger(1);
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final List<java.util.function.Consumer<ConnectMessage>> connectListeners = new ArrayList<>();
    private volatile boolean disposed = false;

    private static final class Pending {
        final int command;
        final CompletableFuture<CpcResponse> future = new CompletableFuture<>();
        Pending(int command) { this.command = command; }
    }

    public CanopusClient(java.util.function.Consumer<byte[]> sendL1,
                         byte[] encKey, byte[] decKey,
                         AtomicInteger seqCounter, Logger logger) {
        this.sendL1 = sendL1;
        this.encKey = encKey;
        this.decKey = decKey;
        this.seqCounter = seqCounter;
        this.logger = logger;
    }

    public void addConnectListener(java.util.function.Consumer<ConnectMessage> l) {
        synchronized (connectListeners) { connectListeners.add(l); }
    }

    /** 移除 CanopusConnect 消息监听（与 addConnectListener 成对使用，避免会话间 listener 累积）。 */
    public void removeConnectListener(java.util.function.Consumer<ConnectMessage> l) {
        synchronized (connectListeners) { connectListeners.remove(l); }
    }

    public void dispose() {
        disposed = true;
        for (Pending p : pending.values()) {
            if (!p.future.isDone()) p.future.completeExceptionally(new CanopusException("canopus_disposed", "Canopus disposed"));
        }
        pending.clear();
    }

    private void log(String s) { if (logger != null) logger.log("Canopus: " + s); }

    // ==================== 收包分发（由 DeviceSession 调用） ====================

    /** 喂入一条已解密的 CPC2 帧（L2 payload）。 */
    public void onFrame(byte[] frame) {
        if (disposed) return;
        try {
            if (isConnectEvent(frame)) {
                ConnectMessage msg = parseConnectEvent(frame);
                if (msg != null) {
                    synchronized (connectListeners) {
                        for (java.util.function.Consumer<ConnectMessage> l : connectListeners) l.accept(msg);
                    }
                }
                return;
            }
            CpcResponse resp = decodeResponse(frame);
            Pending p = pending.get(resp.requestId);
            if (p == null) return;
            if (resp.opcode != p.command) {
                p.future.completeExceptionally(new CanopusException("canopus_invalid_response",
                        "opcode mismatch: expected " + p.command + " got " + resp.opcode));
                return;
            }
            p.future.complete(resp);
        } catch (Exception e) {
            log("解析回包失败: " + e.getMessage());
        }
    }

    /** 底层发送一条 CPC2 帧：AES-CTR 加密 → 完整字节通道 0x43 的 L1 帧。 */
    private void sendFrame(byte[] cpcFrame) {
        byte[] encrypted = CryptoUtil.aesCtr(encKey, cpcFrame, true);
        byte[] l1 = V2Frame.encodeDataEncryptedFullChannel(seqCounter.getAndIncrement(), V2Frame.CH_CANOPUS, encrypted);
        sendL1.accept(l1);
    }

    /** 请求-响应：发 CPC2 帧并等待同 requestId 的响应。 */
    private CpcResponse request(int command, byte[] payload, long timeoutMs) {
        if (disposed) throw new CanopusException("canopus_disposed", "Canopus disposed");
        int requestId = nextRequestId.getAndIncrement();
        if (requestId == 0) requestId = nextRequestId.getAndIncrement();
        Pending p = new Pending(command);
        pending.put(requestId, p);
        try {
            sendFrame(encodeRequest(command, requestId, payload));
            return p.future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.remove(requestId);
            throw new CanopusException("canopus_timeout", "Canopus did not respond (opcode " + command + ")");
        } catch (InterruptedException e) {
            pending.remove(requestId);
            Thread.currentThread().interrupt();
            throw new CanopusException("canopus_interrupted", "Interrupted");
        } catch (java.util.concurrent.ExecutionException e) {
            pending.remove(requestId);
            Throwable cause = e.getCause();
            if (cause instanceof CanopusException) throw (CanopusException) cause;
            throw new CanopusException("canopus_error", String.valueOf(cause == null ? e.getMessage() : cause.getMessage()));
        } finally {
            pending.remove(requestId);
        }
    }

    private void requireCompleted(CpcResponse r, int command, boolean allowReboot) {
        if (allowReboot && r.result == RESULT_REBOOT_REQUIRED) return;
        if (r.result != RESULT_COMPLETED) {
            throw new CanopusException("canopus_command_rejected",
                    "Canopus command " + command + " returned " + resultName(r.result));
        }
    }

    // ==================== 查询 / 启停 / 卸载 ====================

    public DeviceInfo queryDeviceInfo(long timeoutMs) {
        CpcResponse r = request(CMD_QUERY_DEVICE, new byte[0], timeoutMs);
        requireCompleted(r, CMD_QUERY_DEVICE, false);
        try { return parseDeviceInfo(r.payload); }
        catch (FormatException e) { throw new CanopusException("canopus_invalid_response", e.getMessage()); }
    }

    /** 查询单个槽位；空槽(disallowed+空 payload)返回 null。 */
    public ModuleInfo queryModule(int slot, long timeoutMs) {
        CpcResponse r = request(CMD_QUERY_MODULE, u32(slot), timeoutMs);
        if (r.result == RESULT_DISALLOWED && r.payload.length == 0) return null;
        requireCompleted(r, CMD_QUERY_MODULE, false);
        try {
            ModuleInfo m = parseModuleInfo(r.payload);
            if (m.slot != slot || m.state == 0) {
                throw new FormatException("query returned a different or empty module slot");
            }
            return m;
        } catch (FormatException e) {
            throw new CanopusException("canopus_invalid_response", e.getMessage());
        }
    }

    public List<ModuleInfo> listModules(DeviceInfo info, long timeoutMs) {
        if (info == null) info = queryDeviceInfo(timeoutMs);
        List<ModuleInfo> modules = new ArrayList<>();
        for (int slot = 0; slot < 16; slot++) {
            if (modules.size() >= info.moduleCount) break;
            ModuleInfo m = queryModule(slot, timeoutMs);
            if (m != null) modules.add(m);
        }
        if (modules.size() != info.moduleCount) {
            throw new CanopusException("canopus_module_list_incomplete",
                    "Canopus returned an incomplete module list. Try again");
        }
        return modules;
    }

    public void setModuleEnabled(String moduleId, boolean enabled, long timeoutMs) {
        int cmd = enabled ? CMD_ENABLE : CMD_DISABLE;
        CpcResponse r = request(cmd, moduleIdPayload(moduleId), timeoutMs);
        requireCompleted(r, cmd, true);
    }

    public void removeModule(String moduleId, long timeoutMs) {
        CpcResponse r = request(CMD_REMOVE, moduleIdPayload(moduleId), timeoutMs);
        requireCompleted(r, CMD_REMOVE, true);
    }

    // ==================== CanopusConnect（Corona 资源包双向通道） ====================

    /** 连接消息负载：[kind][moduleIdLen][moduleId utf8][bytes]。 */
    private byte[] connectPayload(String module, int kind, byte[] bytes) {
        if (!isValidModuleId(module)) throw new CanopusException("canopus_invalid_module", "Invalid module id");
        if (bytes.length > 480) throw new CanopusException("canopus_payload_too_big", "Connect payload exceeds 480 bytes");
        byte[] id = module.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[2 + id.length + bytes.length];
        out[0] = (byte) kind;
        out[1] = (byte) id.length;
        System.arraycopy(id, 0, out, 2, id.length);
        System.arraycopy(bytes, 0, out, 2 + id.length, bytes.length);
        return out;
    }

    private final Map<String, Boolean> activeConnectModules = new ConcurrentHashMap<>();

    public void setConnectListening(String module, boolean enabled, long timeoutMs) {
        if (enabled == activeConnectModules.containsKey(module)) return;
        CpcResponse r = request(CMD_SET_CONNECT_LISTENING,
                connectPayload(module, enabled ? 1 : 0, new byte[0]), timeoutMs);
        requireConnectCompleted(r, module);
        if (enabled) activeConnectModules.put(module, true);
        else activeConnectModules.remove(module);
    }

    public void sendConnect(String module, byte[] bytes, boolean isText, long timeoutMs) {
        if (!activeConnectModules.containsKey(module)) {
            setConnectListening(module, true, timeoutMs);
        }
        CpcResponse r = request(CMD_SEND_CONNECT, connectPayload(module, isText ? 1 : 2, bytes), timeoutMs);
        requireConnectCompleted(r, module);
    }

    /**
     * 异步版 sendConnect：帧在调用线程按序写出（BLE 有序），但立即返回 future 不等回执。
     * 供 file_drop 并发窗口投递使用——多个 future 在途时按 requestId 配对回包。
     * 调用前应已 {@link #setConnectListening(String, boolean, long)}(module,true) 以放宽窗口。
     */
    public CompletableFuture<Void> sendConnectAsync(String module, byte[] bytes,
                                                     boolean isText, long timeoutMs) {
        CompletableFuture<CpcResponse> f = requestAsync(CMD_SEND_CONNECT,
                connectPayload(module, isText ? 1 : 2, bytes), timeoutMs);
        return f.thenAccept(r -> requireConnectCompleted(r, module));
    }

    /**
     * 查询设备报告的 L2 请求环深（QUERY_DEVICE +84，即插件 learn_window() 读的字段）。
     * 旧 Supervisor 不报告时返回 0，调用方按默认值处理。
     */
    public int queryRequestSlots(long timeoutMs) {
        try { return queryDeviceInfo(timeoutMs).requestSlots; }
        catch (RuntimeException e) { log("读取环深失败: " + e.getMessage()); return 0; }
    }

    private void requireConnectCompleted(CpcResponse r, String module) {
        if (r.result == RESULT_COMPLETED) return;
        int status = r.payload.length > 0 ? (r.payload[0] & 0xff) : -1;
        String code, msg;
        if (status < 0) { code = "canopus_connect_unsupported"; msg = "CanopusConnect not supported"; }
        else if (r.result == RESULT_DISALLOWED && status == 1) { code = "canopus_module_not_installed"; msg = "Module " + module + " not installed"; }
        else if (r.result == RESULT_DISALLOWED && status == 2) { code = "canopus_module_not_listening"; msg = "Module " + module + " not listening"; }
        else if (r.result == RESULT_DISALLOWED && status == 3) { code = "canopus_listener_limit"; msg = "Listener limit reached"; }
        else { code = "canopus_command_rejected"; msg = "CanopusConnect returned " + resultName(r.result); }
        throw new CanopusException(code, msg);
    }

    // ==================== 模块安装（暂存滑窗写） ====================

    /** 安装 Canopus 模块包（tar）。onProgress 0..1；返回是否 rebootRequired。 */
    public boolean install(CanopusPackageParser.Package pkg, Progress onProgress, long timeoutMs) {
        if (onProgress != null) onProgress.onProgress(0);

        DeviceInfo info = queryDeviceInfo(10000);
        String targetId = info.targetId;
        if (targetId == null || targetId.isEmpty()) {
            throw new CanopusException("canopus_target_missing", "Canopus did not provide a target ID");
        }
        // 用设备报告的 targetId 重新解析（包内 artifact 必须匹配）
        CanopusPackageParser.Package resolved = pkg;
        if (!targetId.equals(pkg.targetId)) {
            // 调用方一般已按 targetId 解析；这里兜底不强行重解析，避免重复读包
            log("targetId 不一致: pkg=" + pkg.targetId + " dev=" + targetId);
        }

        int availableSlots = (info.requestSlots != 0 ? info.requestSlots : 4) - 1;
        if (availableSlots < 1) {
            throw new CanopusException("canopus_invalid_response", "Canopus Supervisor has no staging request slots");
        }
        int windowSize = Math.min(availableSlots, 8);

        requireCompleted(request(CMD_STAGE_BEGIN, resolved.receipt, timeoutMs), CMD_STAGE_BEGIN, false);
        try {
            long total = resolved.artifact.length;
            for (CanopusPackageParser.Resource r : resolved.resources) total += r.data.length;
            final long[] transferred = {0};

            writeChunks(CMD_STAGE_WRITE, resolved.artifact, windowSize, total, transferred, onProgress, timeoutMs);
            requireCompleted(request(CMD_STAGE_FINISH, new byte[0], timeoutMs), CMD_STAGE_FINISH, false);

            for (CanopusPackageParser.Resource r : resolved.resources) {
                requireCompleted(request(CMD_STAGE_RES_BEGIN, resourceBeginPayload(r), timeoutMs), CMD_STAGE_RES_BEGIN, false);
                writeChunks(CMD_STAGE_RES_WRITE, r.data, windowSize, total, transferred, onProgress, timeoutMs);
                requireCompleted(request(CMD_STAGE_RES_FINISH, new byte[0], timeoutMs), CMD_STAGE_RES_FINISH, false);
            }

            CpcResponse r = request(CMD_INSTALL, moduleIdPayload(resolved.moduleId), 30000);
            if (r.result != RESULT_COMPLETED && r.result != RESULT_REBOOT_REQUIRED) {
                throw new CanopusException("canopus_command_rejected", "Canopus install returned " + resultName(r.result));
            }
            if (onProgress != null) onProgress.onProgress(1);
            return r.result == RESULT_REBOOT_REQUIRED;
        } catch (RuntimeException e) {
            try { request(CMD_STAGE_ABORT, new byte[0], 5000); }
            catch (RuntimeException ignored) { log("stageAbort 失败"); }
            throw e;
        }
    }

    /** 滑窗流水线写：对照 OronBox writeChunks。设备回 written offset，disallowed 时回收在途块重发。 */
    private void writeChunks(int command, byte[] data, int windowSize, long total,
                             long[] transferred, Progress onProgress, long timeoutMs) {
        if (data.length == 0) return;
        int deviceWritten = 0;
        int nextSendOffset = 0;
        int stalledRetries = 0;

        // 在途：offset -> (future, end)
        Map<Integer, InFlight> inFlight = new java.util.HashMap<>();
        try {
            while (deviceWritten < data.length) {
                while (inFlight.size() < windowSize && nextSendOffset < data.length) {
                    int offset = nextSendOffset;
                    int end = Math.min(offset + CHUNK_SIZE, data.length);
                    byte[] payload = ByteBuffer.allocate(4 + (end - offset)).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(offset).put(data, offset, end - offset).array();
                    CompletableFuture<CpcResponse> fut = requestAsync(command, payload, timeoutMs);
                    inFlight.put(offset, new InFlight(fut, end));
                    nextSendOffset = end;
                }

                // 等任意一个完成
                CompletableFuture<?>[] futures = new CompletableFuture<?>[inFlight.size()];
                int i = 0;
                for (InFlight inf : inFlight.values()) futures[i++] = inf.future;
                CompletableFuture.anyOf(futures).join();

                boolean disallowed = false;
                // 处理已完成项
                for (java.util.Iterator<Map.Entry<Integer, InFlight>> it = inFlight.entrySet().iterator(); it.hasNext();) {
                    Map.Entry<Integer, InFlight> e = it.next();
                    InFlight inf = e.getValue();
                    if (!inf.future.isDone()) continue;
                    CpcResponse resp;
                    try { resp = inf.future.join(); }
                    catch (Exception ex) { it.remove(); continue; }
                    it.remove();
                    boolean dis = resp.result == RESULT_DISALLOWED;
                    if (dis || resp.result == RESULT_COMPLETED) {
                        if (resp.payload.length >= 4) {
                            int written = readU32(resp.payload, 0);
                            if (written > nextSendOffset) {
                                throw new CanopusException("canopus_invalid_response", "acknowledged unsent data");
                            }
                            if (written > deviceWritten) deviceWritten = written;
                        } else if (!dis) {
                            if (inf.end > deviceWritten) deviceWritten = inf.end;
                        }
                    } else {
                        requireCompleted(resp, command, false);
                    }
                    if (dis) disallowed = true;
                }
                if (disallowed) {
                    deviceWritten = drainAll(inFlight, command, deviceWritten, nextSendOffset);
                    inFlight.clear();
                }

                if (onProgress != null && deviceWritten > 0) {
                    onProgress.onProgress(0.97 * (transferred[0] + deviceWritten) / Math.max(1, total));
                }
                if (deviceWritten < data.length &&
                        (disallowed || (inFlight.isEmpty() && nextSendOffset == data.length))) {
                    if (++stalledRetries > 3) {
                        throw new CanopusException("canopus_command_rejected",
                                "Canopus staging made no progress (opcode " + command + ", offset " + deviceWritten + ")");
                    }
                    nextSendOffset = deviceWritten;
                } else {
                    stalledRetries = 0;
                }
            }
            transferred[0] += data.length;
            if (onProgress != null) onProgress.onProgress(0.97 * transferred[0] / Math.max(1, total));
        } finally {
            // 清理仍在途的 future
            for (InFlight inf : inFlight.values()) inf.future.cancel(true);
        }
    }

    private int drainAll(Map<Integer, InFlight> inFlight, int command, int deviceWritten, int nextSendOffset) {
        for (InFlight inf : inFlight.values()) {
            CpcResponse reply;
            try { reply = inf.future.join(); }
            catch (Exception ex) { continue; }
            if (reply.result != RESULT_DISALLOWED) requireCompleted(reply, command, false);
            if (reply.payload.length >= 4) {
                int written = readU32(reply.payload, 0);
                if (written > nextSendOffset) throw new CanopusException("canopus_invalid_response", "acknowledged unsent data");
                if (written > deviceWritten) deviceWritten = written;
            } else if (reply.result == RESULT_COMPLETED) {
                if (inf.end > deviceWritten) deviceWritten = inf.end;
            }
        }
        return deviceWritten;
    }

    private static final class InFlight {
        final CompletableFuture<CpcResponse> future;
        final int end;
        InFlight(CompletableFuture<CpcResponse> future, int end) { this.future = future; this.end = end; }
    }

    /** 异步版本的 request（供滑窗并发用）。 */
    private CompletableFuture<CpcResponse> requestAsync(int command, byte[] payload, long timeoutMs) {
        int rid = nextRequestId.getAndIncrement();
        if (rid == 0) rid = nextRequestId.getAndIncrement();
        final int requestId = rid;
        Pending p = new Pending(command);
        pending.put(requestId, p);
        CompletableFuture<CpcResponse> out = new CompletableFuture<>();
        // 超时调度
        SCHEDULER.schedule(() -> {
            if (!p.future.isDone()) {
                pending.remove(requestId);
                p.future.completeExceptionally(new CanopusException("canopus_timeout", "Staging chunk timeout"));
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);
        // 桥接 p.future -> out，并清理
        p.future.whenComplete((r, err) -> {
            pending.remove(requestId);
            if (err != null) out.completeExceptionally(err);
            else out.complete(r);
        });
        try {
            sendFrame(encodeRequest(command, requestId, payload));
        } catch (Exception e) {
            pending.remove(requestId);
            p.future.completeExceptionally(e);
        }
        return out;
    }

    private static final java.util.concurrent.ScheduledExecutorService SCHEDULER =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "canopus-timeout"); t.setDaemon(true); return t;
            });

    private static byte[] resourceBeginPayload(CanopusPackageParser.Resource r) {
        byte[] name = r.name.getBytes(StandardCharsets.UTF_8);
        if (name.length == 0 || name.length > 255) {
            throw new CanopusException("canopus_invalid_resource", "Invalid resource name: " + r.name);
        }
        ByteBuffer buf = ByteBuffer.allocate(1 + name.length + 4 + 32).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) name.length).put(name).putInt(r.data.length).put(r.sha256);
        return buf.array();
    }

    // ==================== Corona 资源包安装（CanopusConnect 会话） ====================

    /**
     * 安装 Corona 资源包（zip）。移植自 OronBox CoronaInstallSession。
     * 通过 CanopusConnect 的 "corona" 模块双向通道传输：HELLO→OPEN→DATA(批量+ACK)→FINISH→QUERY 轮询。
     */
    public boolean installResourcePack(byte[] zip, Progress onProgress) {
        final String module = "corona";
        final int TIMEOUT = 8000;
        final int HELLO = 1, OPEN = 2, DATA = 3, QUERY = 4, FINISH = 5, CANCEL = 6;
        final int PHASE_RECEIVING = 1, PHASE_VERIFYING = 2, PHASE_INSTALLING = 3, PHASE_INSTALLED = 4;
        final int total = zip.length;
        byte[] digest = sha256(zip);

        java.util.concurrent.BlockingQueue<byte[]> frames = new java.util.concurrent.LinkedBlockingQueue<>();
        java.util.function.Consumer<ConnectMessage> listener = msg -> {
            if (module.equals(msg.module) && !msg.isText) frames.offer(msg.payload);
        };
        addConnectListener(listener);

        try {
            setConnectListening(module, true, 5000);
            frames.clear();
            if (onProgress != null) onProgress.onProgress(0);

            final int[] seqRef = {0};

            // ---- HELLO ----
            CoronaResponse hello = coronaExchange(module, frames, seqRef, HELLO, 0, 0,
                    new byte[]{1, 0}, TIMEOUT);
            ByteBuffer caps = ByteBuffer.wrap(hello.payload).order(ByteOrder.LITTLE_ENDIAN);
            if (hello.payload.length != 20 || (caps.getShort(0) & 0xffff) != 1) {
                throw new CanopusException("canopus_corona_hello", "Invalid Corona HELLO response");
            }
            final int chunk = caps.getShort(2) & 0xffff;
            final long maxTotal = Integer.toUnsignedLong(caps.getInt(8));
            if (chunk == 0 || chunk > 468 || total > maxTotal) {
                throw new CanopusException("canopus_corona_limit", "Resource pack exceeds device limits");
            }
            final int defWindow = caps.get(5) & 0xff;
            final int defAckEvery = caps.get(6) & 0xff;

            // ---- OPEN ----
            byte[] openPayload = new byte[40];
            System.arraycopy(digest, 0, openPayload, 0, 32);
            byte[] nonce = CryptoUtil.randomBytes(8);
            System.arraycopy(nonce, 0, openPayload, 32, 8);
            CoronaResponse opened = coronaExchange(module, frames, seqRef, OPEN, 0, total,
                    openPayload, TIMEOUT);
            final int token = opened.token;
            if (token == 0) throw new CanopusException("canopus_corona_token", "Missing Corona transfer token");

            CoronaProgress progress = CoronaProgress.read(opened, total, defWindow, defAckEvery);
            coronaReport(progress, total, onProgress);

            // ---- DATA：批量发送 + 等 ACK（seq 恒为 0，对照 OronBox） ----
            while (progress.phase == PHASE_RECEIVING && progress.offset < total) {
                int sent = progress.offset;
                int batch = Math.max(1, progress.ackEvery);
                for (int i = 0; i < batch && sent < total; i++) {
                    int end = Math.min(sent + chunk, total);
                    byte[] piece = Arrays.copyOfRange(zip, sent, end);
                    sendConnect(module, encodeCorona(DATA, 0, token, sent, piece), false, 5000);
                    sent = end;
                }
                long deadline = System.currentTimeMillis() + TIMEOUT;
                do {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) throw new CanopusException("canopus_corona_timeout", "Corona ACK timeout");
                    byte[] f = frames.poll(remain, TimeUnit.MILLISECONDS);
                    if (f == null) throw new CanopusException("canopus_corona_timeout", "Corona ACK timeout");
                    CoronaResponse ack = parseCoronaResponse(f, DATA, 0, token);
                    if (ack != null) {
                        CoronaProgress next = CoronaProgress.read(ack, sent, progress.window, progress.ackEvery);
                        if (next.offset >= progress.offset) progress = next;
                        coronaReport(progress, total, onProgress);
                    }
                } while (progress.phase == PHASE_RECEIVING && progress.offset < sent);
            }

            if (progress.phase == PHASE_RECEIVING) {
                CoronaResponse fin = coronaExchange(module, frames, seqRef, FINISH, token, 0,
                        new byte[0], TIMEOUT);
                progress = CoronaProgress.read(fin, total, progress.window, progress.ackEvery);
                coronaReport(progress, total, onProgress);
            }

            // ---- VERIFYING / INSTALLING：QUERY 轮询最多 3 分钟 ----
            long applyDeadline = System.currentTimeMillis() + 3 * 60 * 1000L;
            while (progress.phase == PHASE_VERIFYING || progress.phase == PHASE_INSTALLING) {
                if (System.currentTimeMillis() >= applyDeadline) {
                    throw new CanopusException("canopus_corona_timeout", "Corona installation timed out");
                }
                try { Thread.sleep(1000); }
                catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                CoronaResponse q = coronaExchange(module, frames, seqRef, QUERY, token, 0,
                        new byte[0], TIMEOUT);
                progress = CoronaProgress.read(q, total, progress.window, progress.ackEvery);
                coronaReport(progress, total, onProgress);
            }
            if (progress.phase != PHASE_INSTALLED) {
                throw new CanopusException("canopus_corona_phase", "Corona install ended in phase " + progress.phase);
            }
            if (onProgress != null) onProgress.onProgress(1);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CanopusException("canopus_interrupted", "Interrupted");
        } finally {
            synchronized (connectListeners) { connectListeners.remove(listener); }
            try { setConnectListening(module, false, 3000); }
            catch (RuntimeException ignored) {}
        }
    }

    /** 发送一条 Corona 控制帧并等待匹配响应（op|0x80 + seq + token）。 */
    private CoronaResponse coronaExchange(String module, java.util.concurrent.BlockingQueue<byte[]> frames,
                                          int[] seqRef, int op, int token, int arg, byte[] payload,
                                          int timeoutMs) throws InterruptedException {
        int seq = seqRef[0] = (seqRef[0] % 0xffff) + 1;
        sendConnect(module, encodeCorona(op, seq, token, arg, payload), false, 5000);
        Integer expectedToken = (op == 2) ? null : token; // OPEN 的响应 token 由设备分配
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) throw new CanopusException("canopus_corona_timeout", "Corona response timed out");
            byte[] f = frames.poll(remain, TimeUnit.MILLISECONDS);
            if (f == null) throw new CanopusException("canopus_corona_timeout", "Corona response timed out");
            CoronaResponse resp = parseCoronaResponse(f, op, seq, expectedToken);
            if (resp != null) return resp;
        }
    }

    private static byte[] encodeCorona(int op, int seq, int token, int arg, byte[] payload) {
        ByteBuffer buf = ByteBuffer.allocate(12 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) op).putShort((short) seq).putInt(token).putInt(arg).put(payload);
        return buf.array();
    }

    private static CoronaResponse parseCoronaResponse(byte[] frame, int op, int seq, Integer token) {
        if (frame.length < 12 || (frame[0] & 0xff) != (op | 0x80)) return null;
        ByteBuffer h = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        int responseToken = h.getInt(4);
        int responseSeq = h.getShort(2) & 0xffff;
        if (responseSeq != seq || (token != null && responseToken != token)) return null;
        int status = frame[1] & 0xff;
        if (status != 0) throw new CanopusException("canopus_corona_rejected", "Corona rejected (code " + status + ")");
        byte[] payload = Arrays.copyOfRange(frame, 12, frame.length);
        return new CoronaResponse(responseToken, h.getInt(8), payload);
    }

    private static byte[] sha256(byte[] data) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new CanopusException("canopus_sha256", "SHA-256 unavailable");
        }
    }

    private static final class CoronaResponse {
        final int token; final int arg; final byte[] payload;
        CoronaResponse(int token, int arg, byte[] payload) { this.token = token; this.arg = arg; this.payload = payload; }
    }

    private static final class CoronaProgress {
        final int offset; final int window; final int ackEvery; final int phase;
        CoronaProgress(int offset, int window, int ackEvery, int phase) {
            this.offset = offset; this.window = window; this.ackEvery = ackEvery; this.phase = phase;
        }
        static CoronaProgress read(CoronaResponse r, int sent, int defWindow, int defAckEvery) {
            if (r.payload.length != 8) throw new CanopusException("canopus_corona_progress", "Invalid Corona progress");
            ByteBuffer p = ByteBuffer.wrap(r.payload).order(ByteOrder.LITTLE_ENDIAN);
            int reported = p.getInt(0);
            if (r.arg > sent || reported > r.arg) throw new CanopusException("canopus_corona_progress", "Invalid Corona progress offset");
            int phase = p.get(6) & 0xff;
            int detail = p.get(7) & 0xff;
            if (phase == 5 || phase == 6) throw new CanopusException("canopus_corona_rejected", "Corona rejected (code " + detail + ")");
            int window = (p.get(4) & 0xff) == 0 ? defWindow : (p.get(4) & 0xff);
            int ackEvery = (p.get(5) & 0xff) == 0 ? defAckEvery : (p.get(5) & 0xff);
            if (phase == 1 && (window > 64 || ackEvery < 1 || ackEvery > window)) {
                throw new CanopusException("canopus_corona_progress", "Invalid Corona window");
            }
            return new CoronaProgress(r.arg, window, ackEvery, phase);
        }
    }

    private static void coronaReport(CoronaProgress p, int total, Progress cb) {
        if (cb == null) return;
        double v = p.phase == 4 ? 1.0 : Math.min(p.offset / (double) Math.max(1, total), 0.99);
        cb.onProgress(v);
    }

    // ==================== 进度回调 ====================

    public interface Progress { void onProgress(double value); }
}

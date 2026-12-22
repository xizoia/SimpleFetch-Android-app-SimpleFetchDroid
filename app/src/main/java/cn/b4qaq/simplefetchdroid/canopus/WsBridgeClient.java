package cn.b4qaq.simplefetchdroid.canopus;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import cn.b4qaq.simplefetchdroid.device.DeviceSession;

/**
 * ws_bridge 协议层 —— 移植自 AstroBox ws_bridge_astrobox 插件（src/lib.rs）。
 * <p>
 * 手机连真实 WebSocket 服务器，收到消息后按 UTF-8 字符边界安全切分成 ≤472B 片段，
 * 组帧后经 CanopusConnect 发给手环 {@code ws_display} 模块内存重组上屏（无落盘）。
 * <p>
 * 线协议（手机→手环，connect BINARY，每帧 ≤480B，8B 头，小端序）：
 * <pre>
 *   off 0  magic  = 0x57 ('W')
 *   off 1  version= 1
 *   off 2  seq    = u16 LE（本条消息内从 0 递增）
 *   off 4  total  = u16 LE（本条消息总帧数；=0 为"清空显示"控制帧）
 *   off 6  len    = u16 LE（本帧 payload 字节数，≤472）
 *   off 8  payload（UTF-8 文本片段）
 * </pre>
 * 手环按 seq 顺序拼接，收齐 total 帧后上屏 + notify 弹窗；seq 失序/坏 magic 丢弃。
 */
public final class WsBridgeClient {

    public static final String MODULE_ID = "ws_display";
    private static final byte MAGIC = 0x57;   // 'W'
    private static final byte VERSION = 1;
    private static final int HDR_LEN = 8;
    private static final int PAYLOAD_MAX = 480 - HDR_LEN; // 472

    /** 一次拉取的状态结果。 */
    public static final class PollResult {
        /** connected / message / no_message / closed / error / idle。 */
        public final String phase;
        public final String message;
        public final int frames;
        public final int bytes;
        PollResult(String phase, String message, int frames, int bytes) {
            this.phase = phase; this.message = message; this.frames = frames; this.bytes = bytes;
        }
        static PollResult of(String phase, String msg) { return new PollResult(phase, msg, 0, 0); }
    }

    private final DeviceSession session;
    private WsClient ws;
    private String addr = "";
    private String module = MODULE_ID;
    private String url = "";
    private volatile boolean listening = false;

    public WsBridgeClient(DeviceSession session) {
        this.session = session;
    }

    private void requireCanopus() {
        if (session == null || !session.canopusAvailable()) {
            throw new CanopusClient.CanopusException("no_device", "设备未连接或未就绪 Canopus");
        }
    }

    /** 是否已连接 WebSocket。 */
    public boolean isConnected() { return ws != null && !ws.isClosed(); }

    public String currentUrl() { return url; }
    public String currentModule() { return module; }

    /**
     * 设置目标手环 MAC 与模块 ID。
     * 未连接 WS 时（本地发送测试 / 清空显示）也需指定目标，避免误判为「未选设备」。
     */
    public void setTarget(String addr, String module) {
        this.addr = addr == null ? "" : addr;
        if (module != null && !module.isEmpty()) this.module = module;
    }

    /**
     * 连接 WebSocket 服务器（先关掉已有连接）。
     *
     * @param url       ws:// 或 wss://
     * @param addr      目标手环 MAC（可为空：只收不上屏）
     * @param module    手环模块 ID（默认 ws_display）
     * @param timeoutMs 连接/握手超时
     */
    public PollResult connect(String url, String addr, String module, int timeoutMs) {
        if (url == null || (!url.startsWith("ws://") && !url.startsWith("wss://"))) {
            return PollResult.of("error", "URL 必须是 ws:// 或 wss://");
        }
        disconnect();
        try {
            WsClient client = WsClient.connect(url, timeoutMs);
            this.ws = client;
            this.addr = addr == null ? "" : addr;
            this.module = (module == null || module.isEmpty()) ? MODULE_ID : module;
            this.url = url;
            // listen 触发设备放宽在途窗口（失败不影响发送，best-effort）
            if (!this.addr.isEmpty()) {
                try {
                    session.canopusClient().setConnectListening(this.module, true, timeoutMs);
                    listening = true;
                } catch (RuntimeException ignored) {}
            }
            return PollResult.of("connected", "已连接 " + url);
        } catch (IOException e) {
            return PollResult.of("error", "连接失败: " + e.getMessage());
        }
    }

    /**
     * 拉取一条 WS 消息并转发到手环（与插件 pollWs 语义一致）。
     *
     * @param timeoutMs 拉取超时；超时返回 no_message
     */
    public PollResult pollOnce(long timeoutMs) {
        if (!isConnected()) return PollResult.of("idle", "未连接");
        try {
            WsClient.Message msg = ws.receive(timeoutMs);
            if (msg == null) return PollResult.of("no_message", "等待消息…");
            if (ws.isClosed()) {
                return PollResult.of("closed", "连接已关闭");
            }
            String text = msg.text ? msg.asText()
                    : new String(msg.data, java.nio.charset.StandardCharsets.UTF_8);
            String preview = text.length() <= 40 ? text : text.substring(0, 40);
            if (addr.isEmpty()) {
                return PollResult.of("message", "收到(未选设备): " + preview);
            }
            requireCanopus();
            int frames = forwardToWatch(text, timeoutMs);
            return new PollResult("message", "已上屏: " + preview, frames, text.length());
        } catch (IOException e) {
            if (ws != null && ws.isClosed()) return PollResult.of("closed", "连接关闭: " + e.getMessage());
            return PollResult.of("error", "接收失败: " + e.getMessage());
        } catch (CanopusClient.CanopusException e) {
            return PollResult.of("error", "转发失败: " + e.getMessage());
        }
    }

    /** 发送一条文本消息到手环上屏（本地测试用，不经过 WS 服务器）。 */
    public PollResult sendLocal(String text, long timeoutMs) {
        try {
            requireCanopus();
            int frames = forwardToWatch(text, timeoutMs);
            String preview = text.length() <= 40 ? text : text.substring(0, 40);
            return new PollResult("message", "已上屏: " + preview, frames, text.length());
        } catch (CanopusClient.CanopusException e) {
            return PollResult.of("error", "转发失败: " + e.getMessage());
        }
    }

    /** 发 total=0 控制帧清空手环显示。 */
    public PollResult clearDisplay(long timeoutMs) {
        try {
            requireCanopus();
            byte[] f = frame(0, 0, new byte[0]);
            session.canopusClient().sendConnect(module, f, false, timeoutMs);
            return PollResult.of("idle", "已清空手环显示");
        } catch (CanopusClient.CanopusException e) {
            return PollResult.of("error", "清空失败: " + e.getMessage());
        }
    }

    /** 断开并释放资源。 */
    public void disconnect() {
        if (ws != null) {
            try { ws.close(); } catch (IOException ignored) {}
            ws = null;
        }
        if (listening) {
            try { session.canopusClient().setConnectListening(module, false, 3000); }
            catch (RuntimeException ignored) {}
            listening = false;
        }
        url = "";
    }

    // ==================== 协议内部 ====================

    /** 把一条文本按 UTF-8 字符边界切成 ≤472 字节的片段（不切断多字节字符）。 */
    static List<byte[]> splitUtf8(String text, int max) {
        List<byte[]> out = new ArrayList<>();
        byte[] all = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        // 逐字符切，保证不在多字节中间断开
        java.io.ByteArrayOutputStream cur = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int chars = Character.charCount(cp);
            String s = text.substring(i, i + chars);
            byte[] cb = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (cur.size() + cb.length > max && cur.size() > 0) {
                out.add(cur.toByteArray());
                cur.reset();
            }
            cur.write(cb, 0, cb.length);
            i += chars;
        }
        if (cur.size() > 0) out.add(cur.toByteArray());
        if (out.isEmpty()) out.add(new byte[0]);
        return out;
    }

    /** 组一帧：8B 头 + payload。 */
    private static byte[] frame(int seq, int total, byte[] payload) {
        ByteBuffer buf = ByteBuffer.allocate(HDR_LEN + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.put(MAGIC);
        buf.put(VERSION);
        buf.putShort((short) seq);
        buf.putShort((short) total);
        buf.putShort((short) payload.length);
        buf.put(payload);
        return buf.array();
    }

    /** 分帧推给手环模块，返回帧数。 */
    private int forwardToWatch(String text, long timeoutMs) {
        List<byte[]> chunks = splitUtf8(text, PAYLOAD_MAX);
        int total = chunks.size();
        if (total > 0xffff) throw new CanopusClient.CanopusException("ws_bridge_too_long", "消息过长");
        // 确保 listen 已开（可能 connect 时 addr 为空后来才设置，或 listen 失败过）
        if (!listening) {
            try {
                session.canopusClient().setConnectListening(module, true, timeoutMs);
                listening = true;
            } catch (RuntimeException ignored) {}
        }
        for (int i = 0; i < total; i++) {
            byte[] f = frame(i, total, chunks.get(i));
            session.canopusClient().sendConnect(module, f, false, timeoutMs);
        }
        return total;
    }
}

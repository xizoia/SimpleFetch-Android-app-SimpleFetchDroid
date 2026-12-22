package cn.b4qaq.simplefetchdroid.canopus;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 极简 WebSocket 客户端（RFC 6455 子集），供 ws_bridge 插件移植使用。
 * <p>
 * 无第三方依赖、无 AndroidX：{@code java.net.Socket} + 手写握手/帧编解码。
 * 支持 {@code ws://} 与 {@code wss://}（后者用系统默认 SSLSocketFactory + 主机名校验，
 * 与插件「宿主根证书校验」语义一致）。
 * <ul>
 *   <li>客户端发送帧强制掩码（RFC 6455 要求）；服务端帧不掩码。</li>
 *   <li>处理 text(0x1)/binary(0x2)/close(0x8)/ping(0x9)/pong(0xA) 与 continuation 分片。</li>
 *   <li>{@link #receive(long)} 拉取一条完整消息，超时返回 null（与插件 pollWs 语义一致）。</li>
 * </ul>
 * 线程模型：单线程使用（连接、收、发、关闭都在同一工作线程），非线程安全。
 */
public final class WsClient implements Closeable {

    public static final class Message {
        /** true=文本，false=二进制。 */
        public final boolean text;
        public final byte[] data;
        Message(boolean text, byte[] data) { this.text = text; this.data = data; }
        public String asText() { return new String(data, java.nio.charset.StandardCharsets.UTF_8); }
    }

    public static final class WsException extends IOException {
        public WsException(String m) { super(m); }
        public WsException(String m, Throwable c) { super(m, c); }
    }

    private static final byte OP_CONT = 0x0, OP_TEXT = 0x1, OP_BINARY = 0x2;
    private static final byte OP_CLOSE = 0x8, OP_PING = 0x9, OP_PONG = 0xA;

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final SecureRandom rnd = new SecureRandom();
    private volatile boolean closed = false;

    // 分片重组状态
    private int fragOpcode = -1;
    private java.io.ByteArrayOutputStream fragBuf;

    private WsClient(Socket socket, InputStream in, OutputStream out) {
        this.socket = socket;
        this.in = in;
        this.out = out;
    }

    /**
     * 建立连接并完成 HTTP Upgrade 握手。
     *
     * @param url       ws:// 或 wss:// 地址
     * @param timeoutMs 连接与握手超时
     */
    public static WsClient connect(String url, int timeoutMs) throws IOException {
        if (url == null || (!url.startsWith("ws://") && !url.startsWith("wss://"))) {
            throw new WsException("URL 必须是 ws:// 或 wss://");
        }
        URI uri;
        try { uri = new URI(url); }
        catch (Exception e) { throw new WsException("URL 解析失败: " + e.getMessage(), e); }

        boolean secure = "wss".equalsIgnoreCase(uri.getScheme());
        String host = uri.getHost();
        if (host == null || host.isEmpty()) throw new WsException("URL 缺少主机名");
        int port = uri.getPort();
        if (port < 0) port = secure ? 443 : 80;
        String rawPath = uri.getRawPath();
        if (rawPath == null || rawPath.isEmpty()) rawPath = "/";
        if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
            rawPath += "?" + uri.getRawQuery();
        }

        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(host, port), timeoutMs);
            raw.setSoTimeout(timeoutMs);
            Socket sock = raw;
            if (secure) {
                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket ssl = (SSLSocket) factory.createSocket(raw, host, port, true);
                ssl.setSoTimeout(timeoutMs);
                ssl.startHandshake();
                sock = ssl;
            }

            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = new BufferedOutputStream(sock.getOutputStream());

            byte[] keyBytes = new byte[16];
            new SecureRandom().nextBytes(keyBytes);
            String key = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

            StringBuilder req = new StringBuilder();
            req.append("GET ").append(rawPath).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host);
            if ((secure && port != 443) || (!secure && port != 80)) req.append(':').append(port);
            req.append("\r\n");
            req.append("Upgrade: websocket\r\n");
            req.append("Connection: Upgrade\r\n");
            req.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
            req.append("Sec-WebSocket-Version: 13\r\n");
            req.append("User-Agent: SimpleFetchDroid-WSBridge/1.0\r\n");
            req.append("\r\n");
            out.write(req.toString().getBytes("UTF-8"));
            out.flush();

            // 读握手响应头（最多 64KB，直到 \r\n\r\n）
            byte[] head = readHttpHeaders(in);
            String resp = new String(head, "ISO-8859-1");
            String firstLine = resp.split("\r\n", 2)[0];
            if (!firstLine.contains(" 101")) {
                throw new WsException("WebSocket 握手失败: " + firstLine.trim());
            }
            String expected = wsAccept(key);
            if (!resp.contains(expected)) {
                throw new WsException("WebSocket 握手校验失败（Sec-WebSocket-Accept 不匹配）");
            }
            return new WsClient(sock, in, out);
        } catch (IOException | RuntimeException e) {
            try { raw.close(); } catch (IOException ignored) {}
            if (e instanceof WsException) throw (WsException) e;
            throw new WsException("连接失败: " + e.getMessage(), e);
        }
    }

    private static byte[] readHttpHeaders(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        int b;
        int marker = 0; // 匹配 \r\n\r\n
        while ((b = in.read()) != -1) {
            bos.write(b);
            if (b == '\r') marker = 1;
            else if (b == '\n') {
                if (marker == 1) marker = 2;
                else if (marker == 2) marker = 3;
                else marker = 0;
            } else marker = 0;
            if (marker == 3 && bos.size() >= 4) break;
            if (bos.size() > 65536) throw new WsException("握手响应头过大");
        }
        if (marker != 3) throw new WsException("握手响应头不完整");
        return bos.toByteArray();
    }

    private static String wsAccept(String key) throws WsException {
        String magic = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
        try {
            byte[] sha1 = java.security.MessageDigest.getInstance("SHA-1")
                    .digest((key + magic).getBytes("ISO-8859-1"));
            return Base64.encodeToString(sha1, Base64.NO_WRAP);
        } catch (Exception e) {
            throw new WsException("SHA-1 不可用", e);
        }
    }

    /** 发送文本帧。 */
    public void sendText(String text) throws IOException {
        if (closed) throw new WsException("连接已关闭");
        sendFrame(OP_TEXT, text.getBytes("UTF-8"));
    }

    /** 发送二进制帧。 */
    public void sendBinary(byte[] data) throws IOException {
        if (closed) throw new WsException("连接已关闭");
        sendFrame(OP_BINARY, data);
    }

    /** 发送 ping（保活）。 */
    public void sendPing() throws IOException {
        if (closed) throw new WsException("连接已关闭");
        sendFrame(OP_PING, new byte[0]);
    }

    private void sendFrame(byte opcode, byte[] payload) throws IOException {
        int len = payload.length;
        int headerLen;
        if (len <= 125) headerLen = 2;
        else if (len <= 0xffff) headerLen = 4;
        else headerLen = 10;
        byte[] frame = new byte[headerLen + 4 + len]; // +4 掩码
        frame[0] = (byte) (0x80 | (opcode & 0x0f));    // FIN + opcode
        int idx;
        if (len <= 125) { frame[1] = (byte) (0x80 | len); idx = 2; }
        else if (len <= 0xffff) {
            frame[1] = (byte) (0x80 | 126);
            frame[2] = (byte) (len >>> 8); frame[3] = (byte) len;
            idx = 4;
        } else {
            frame[1] = (byte) (0x80 | 127);
            for (int i = 0; i < 8; i++) frame[2 + i] = (byte) (len >>> (56 - 8 * i));
            idx = 10;
        }
        byte[] mask = new byte[4];
        rnd.nextBytes(mask);
        System.arraycopy(mask, 0, frame, idx, 4);
        for (int i = 0; i < len; i++) frame[idx + 4 + i] = (byte) (payload[i] ^ mask[i & 3]);
        out.write(frame);
        out.flush();
    }

    /**
     * 拉取一条完整消息（自动重组分片、自动回 pong、跳过 ping/pong）。
     *
     * @param timeoutMs 读取超时；超时返回 null
     * @return 消息，或 null（超时/无数据）
     */
    public Message receive(long timeoutMs) throws IOException {
        if (closed) throw new WsException("连接已关闭");
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) return null;
            try {
                socket.setSoTimeout((int) Math.max(1, Math.min(remain, Integer.MAX_VALUE)));
            } catch (Exception ignored) {}
            Frame f = readFrame();
            if (f == null) return null;

            switch (f.opcode) {
                case OP_PING:
                    sendPongSilently(f.payload);
                    break;
                case OP_PONG:
                    break; // 保活回执，忽略
                case OP_CLOSE:
                    closed = true;
                    return new Message(false, new byte[0]); // 以空消息表示关闭，phase 由调用方判断
                case OP_CONT:
                    if (fragOpcode < 0) throw new WsException("收到无起始的 continuation 帧");
                    if (fragBuf == null) fragBuf = new java.io.ByteArrayOutputStream();
                    fragBuf.write(f.payload);
                    if (f.fin) {
                        byte[] all = fragBuf.toByteArray();
                        int op = fragOpcode;
                        fragOpcode = -1; fragBuf = null;
                        return new Message(op == OP_TEXT, all);
                    }
                    break;
                case OP_TEXT:
                case OP_BINARY:
                    if (!f.fin) {
                        fragOpcode = f.opcode;
                        fragBuf = new java.io.ByteArrayOutputStream();
                        fragBuf.write(f.payload);
                        break;
                    }
                    return new Message(f.opcode == OP_TEXT, f.payload);
                default:
                    throw new WsException("未知 WebSocket 操作码: " + f.opcode);
            }
        }
    }

    /** 是否已收到 close 帧或已主动关闭。 */
    public boolean isClosed() { return closed; }

    private void sendPongSilently(byte[] payload) {
        try { sendFrame(OP_PONG, payload == null ? new byte[0] : payload); }
        catch (IOException ignored) {}
    }

    private static final class Frame {
        int opcode;
        boolean fin;
        byte[] payload;
    }

    private Frame readFrame() throws IOException {
        int b0 = in.read();
        if (b0 < 0) { closed = true; return null; }
        int b1 = in.read();
        if (b1 < 0) throw new WsException("WebSocket 帧头不完整");
        Frame f = new Frame();
        f.fin = (b0 & 0x80) != 0;
        f.opcode = b0 & 0x0f;
        boolean masked = (b1 & 0x80) != 0;
        long len = b1 & 0x7f;
        if (len == 126) {
            int hi = in.read(), lo = in.read();
            if (hi < 0 || lo < 0) throw new WsException("WebSocket 扩展长度不完整");
            len = ((hi & 0xffL) << 8) | (lo & 0xffL);
        } else if (len == 127) {
            byte[] lb = new byte[8];
            readFully(lb, 0, 8);
            len = 0;
            for (int i = 0; i < 8; i++) len |= (lb[i] & 0xffL) << (56 - 8 * i);
        }
        if (len > 16L * 1024 * 1024) throw new WsException("WebSocket 帧过大（>16MiB）");
        byte[] mask = null;
        if (masked) { mask = new byte[4]; readFully(mask, 0, 4); }
        byte[] payload = new byte[(int) len];
        readFully(payload, 0, payload.length);
        if (masked) {
            for (int i = 0; i < payload.length; i++) payload[i] = (byte) (payload[i] ^ mask[i & 3]);
        }
        f.payload = payload;
        return f;
    }

    private void readFully(byte[] buf, int off, int len) throws IOException {
        int read = 0;
        while (read < len) {
            int n = in.read(buf, off + read, len - read);
            if (n < 0) throw new WsException("WebSocket 数据提前结束");
            read += n;
        }
    }

    @Override
    public void close() throws IOException {
        if (closed && socket.isClosed()) return;
        closed = true;
        try {
            // 尽力发一个 close 帧（ignore 错误）
            byte[] frame = new byte[2 + 4 + 2];
            frame[0] = (byte) (0x80 | OP_CLOSE);
            frame[1] = (byte) (0x80 | 2);
            byte[] mask = new byte[4]; rnd.nextBytes(mask);
            System.arraycopy(mask, 0, frame, 2, 4);
            frame[6] = (byte) (1000 >>> 8); frame[7] = (byte) 1000;
            frame[6] ^= mask[0]; frame[7] ^= mask[1];
            out.write(frame); out.flush();
        } catch (IOException ignored) {}
        try { socket.close(); } finally { closed = true; }
    }
}

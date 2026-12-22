package cn.b4qaq.simplefetchdroid.canopus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Canopus CPC2 协议：36 字节帧头编解码 + 数据模型。
 * <p>
 * 移植自 OronBox {@code device/xiaomi/systems/canopus_system.dart}：
 * magic=0x43504332 ("2CPC" LE)，headerSize=36，abi=2/0，小端。
 * 请求帧 opcode=1，响应帧 opcode=2；帧内 command 为业务操作码，requestId 一一配对。
 * 本类只负责纯字节层，收发/配对/业务在 {@link CanopusClient}。
 */
public final class CpcProtocol {

    private CpcProtocol() {}

    public static final int MAGIC = 0x43504332;
    public static final int HEADER_SIZE = 36;
    public static final int ABI_MAJOR = 2;
    public static final int ABI_MINOR = 0;
    public static final int MAX_PAYLOAD = 512;
    public static final int CHUNK_SIZE = MAX_PAYLOAD - 4; // 508

    // ===== 业务 opcode =====
    public static final int CMD_INSTALL = 2;
    public static final int CMD_ENABLE = 3;
    public static final int CMD_DISABLE = 4;
    public static final int CMD_REMOVE = 5;
    public static final int CMD_QUERY_MODULE = 8;
    public static final int CMD_QUERY_DEVICE = 9;
    public static final int CMD_STAGE_BEGIN = 15;
    public static final int CMD_STAGE_WRITE = 16;
    public static final int CMD_STAGE_FINISH = 17;
    public static final int CMD_STAGE_ABORT = 18;
    public static final int CMD_SEND_CONNECT = 19;
    public static final int CMD_SET_CONNECT_LISTENING = 20;
    public static final int CMD_STAGE_RES_BEGIN = 26;
    public static final int CMD_STAGE_RES_WRITE = 27;
    public static final int CMD_STAGE_RES_FINISH = 28;

    // ===== 结果码 =====
    public static final int RESULT_REJECTED = 1;
    public static final int RESULT_ACCEPTED = 2;
    public static final int RESULT_QUEUED = 3;
    public static final int RESULT_RUNNING = 4;
    public static final int RESULT_COMPLETED = 5;
    public static final int RESULT_FAILED = 6;
    public static final int RESULT_DISALLOWED = 7;
    public static final int RESULT_REBOOT_REQUIRED = 8;

    public static String resultName(int r) {
        switch (r) {
            case RESULT_REJECTED: return "rejected";
            case RESULT_ACCEPTED: return "accepted";
            case RESULT_QUEUED: return "queued";
            case RESULT_RUNNING: return "running";
            case RESULT_COMPLETED: return "completed";
            case RESULT_FAILED: return "failed";
            case RESULT_DISALLOWED: return "disallowed";
            case RESULT_REBOOT_REQUIRED: return "rebootRequired";
            default: return "unknown(" + r + ")";
        }
    }

    /** 编码请求帧。返回完整 CPC2 帧（含头）。 */
    public static byte[] encodeRequest(int command, int requestId, byte[] payload) {
        if (payload.length > MAX_PAYLOAD) {
            throw new IllegalArgumentException("CPC2 payload too large: " + payload.length);
        }
        byte[] out = new byte[HEADER_SIZE + payload.length];
        ByteBuffer d = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        d.putInt(MAGIC);
        d.putShort((short) HEADER_SIZE);
        d.putShort((short) 1); // type=request
        d.putShort((short) ABI_MAJOR);
        d.putShort((short) ABI_MINOR);
        d.putInt(out.length);
        d.putInt(command);
        d.putInt(requestId);
        d.putInt(0);
        d.putInt(0);
        d.putInt(payload.length);
        System.arraycopy(payload, 0, out, HEADER_SIZE, payload.length);
        return out;
    }

    /** 解码响应帧。 */
    public static CpcResponse decodeResponse(byte[] frame) {
        if (frame.length < HEADER_SIZE) throw new FormatException("CPC2 response too short");
        ByteBuffer d = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        if (d.getInt() != MAGIC) throw new FormatException("Invalid CPC2 magic");
        int headerSize = d.getShort() & 0xffff;
        if (headerSize < HEADER_SIZE) throw new FormatException("Invalid CPC2 header size");
        if ((d.getShort() & 0xffff) != 2) throw new FormatException("Invalid CPC2 response type");
        if ((d.getShort() & 0xffff) != ABI_MAJOR) throw new FormatException("Invalid CPC2 abi major");
        if ((d.getShort() & 0xffff) > ABI_MINOR) throw new FormatException("Invalid CPC2 abi minor");
        int totalLen = d.getInt();
        if (totalLen != frame.length) throw new FormatException("Invalid CPC2 total length");
        int opcode = d.getInt();
        int requestId = d.getInt();
        d.getInt(); // reserved
        int result = d.getInt();
        int payloadLen = d.getInt();
        if (payloadLen > MAX_PAYLOAD || headerSize + payloadLen != frame.length) {
            throw new FormatException("Invalid CPC2 payload length");
        }
        byte[] payload = Arrays.copyOfRange(frame, headerSize, frame.length);
        return new CpcResponse(opcode, requestId, result, payload);
    }

    /** u32 小端。 */
    public static byte[] u32(int value) {
        byte[] out = new byte[4];
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(value);
        return out;
    }

    public static int readU32(byte[] data, int offset) {
        return ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    /** moduleId 负载：utf8 + 结尾 0。 */
    public static byte[] moduleIdPayload(String moduleId) {
        byte[] id = moduleId.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[id.length + 1];
        System.arraycopy(id, 0, out, 0, id.length);
        return out;
    }

    /** 判断是否为 CanopusConnect 事件帧（不参与 requestId 配对）。 */
    public static boolean isConnectEvent(byte[] frame) {
        if (frame.length < HEADER_SIZE) return false;
        ByteBuffer d = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        try {
            if (d.getInt() != MAGIC) return false;
            d.getShort(); // headerSize
            if ((d.getShort() & 0xffff) != 3) return false; // type=3 event
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 解析 CanopusConnect 事件，返回消息；非事件返回 null。 */
    public static ConnectMessage parseConnectEvent(byte[] frame) {
        if (!isConnectEvent(frame)) return null;
        ByteBuffer h = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        int headerSize = h.getShort(4) & 0xffff;
        h.position(8);
        int abiMajor = h.getShort() & 0xffff;
        int abiMinor = h.getShort() & 0xffff;
        if (abiMajor != ABI_MAJOR || abiMinor > ABI_MINOR) {
            throw new FormatException("Invalid CanopusConnect event abi");
        }
        int totalLen = h.getInt();
        int cmd = h.getInt();
        int field20 = h.getInt();
        if (cmd != 21 || field20 != 0 || totalLen != frame.length) {
            throw new FormatException("Invalid CanopusConnect event header");
        }
        int offset = headerSize;
        int length = readU32(frame, 32);
        if (offset < HEADER_SIZE || length < 3 || offset + length != frame.length) {
            throw new FormatException("Invalid CanopusConnect event length");
        }
        int kind = frame[offset] & 0xff;
        int idLen = frame[offset + 1] & 0xff;
        if (idLen < 1 || idLen > 16 || idLen + 2 > length) {
            throw new FormatException("Invalid CanopusConnect module length");
        }
        String module = new String(frame, offset + 2, idLen, StandardCharsets.UTF_8);
        byte[] data = Arrays.copyOfRange(frame, offset + 2 + idLen, frame.length);
        return new ConnectMessage(module, data, kind == 1);
    }

    /** 校验 moduleId：小写字母开头，≤16，仅 [a-z0-9_]。 */
    public static boolean isValidModuleId(String id) {
        if (id == null || id.isEmpty()) return false;
        byte[] b = id.getBytes(StandardCharsets.UTF_8);
        if (b.length < 1 || b.length > 16) return false;
        int first = b[0] & 0xff;
        if (first < 0x61 || first > 0x7a) return false;
        for (byte value : b) {
            int c = value & 0xff;
            boolean lower = c >= 0x61 && c <= 0x7a;
            boolean digit = c >= 0x30 && c <= 0x39;
            boolean underscore = c == 0x5f;
            if (!lower && !digit && !underscore) return false;
        }
        return true;
    }

    // ==================== 数据模型 ====================

    public static final class CpcResponse {
        public final int opcode;
        public final int requestId;
        public final int result;
        public final byte[] payload;

        CpcResponse(int opcode, int requestId, int result, byte[] payload) {
            this.opcode = opcode;
            this.requestId = requestId;
            this.result = result;
            this.payload = payload;
        }
    }

    public static final class ConnectMessage {
        public final String module;
        public final byte[] payload;
        public final boolean isText;

        ConnectMessage(String module, byte[] payload, boolean isText) {
            this.module = module;
            this.payload = payload;
            this.isText = isText;
        }
    }

    public static final class DeviceInfo {
        public int frameworkRevision;
        public boolean safeMode;
        public int moduleCount;
        public int safeModeReason;
        public int errorCode;
        public int flags;
        public int scanSummary;
        public String targetId;
        public int requestSlots;
    }

    public static final class ModuleInfo {
        public int slot;
        public String moduleId;
        public int version;
        public int state;
        public int lifecycleClass;
        public int flags;
        public int activationError;

        public boolean isEnabled() {
            return state == 5 || state == 6 || state == 7 || state == 8 || state == 9 || state == 13;
        }
    }

    /** 解析 queryDevice 响应 payload → DeviceInfo（对照 OronBox parseDeviceInfo）。 */
    public static DeviceInfo parseDeviceInfo(byte[] p) {
        if (p.length < 36) throw new FormatException("Payload too short for device info");
        int magic = readU32(p, 0);
        if (magic != 0x43514431 && magic != 0x31445143) {
            throw new FormatException("Invalid Canopus device info magic");
        }
        int size = readU32(p, 4);
        if (size < 36 || size != p.length || (size > 36 && size < 84)) {
            throw new FormatException("Invalid Canopus device info size");
        }
        DeviceInfo info = new DeviceInfo();
        if (size >= 84) {
            byte[] fixed = Arrays.copyOfRange(p, 36, 84);
            int end = indexOfZero(fixed);
            if (end <= 0 || !allZeroFrom(fixed, end)) {
                throw new FormatException("Canopus device did not report target_id");
            }
            info.targetId = new String(fixed, 0, end, StandardCharsets.UTF_8);
        }
        info.frameworkRevision = readU32(p, 8);
        info.safeMode = readU32(p, 12) != 0;
        info.moduleCount = readU32(p, 16);
        info.safeModeReason = readU32(p, 20);
        info.errorCode = readU32(p, 24);
        info.flags = readU32(p, 28);
        info.scanSummary = readU32(p, 32);
        if (p.length >= 88) {
            int slots = readU32(p, 84);
            info.requestSlots = slots != 0 ? slots : 0;
        }
        return info;
    }

    /** 解析 queryModule 响应 payload → ModuleInfo（对照 OronBox parseModuleInfo）。 */
    public static ModuleInfo parseModuleInfo(byte[] p) {
        if (p.length < 64) throw new FormatException("Payload too short for module info: " + p.length);
        int magic = readU32(p, 0);
        if (magic != 0x43514D31 && magic != 0x314D5143) {
            throw new FormatException("Invalid CQM1 magic");
        }
        int size = readU32(p, 4);
        if (size < 64 || size != p.length) throw new FormatException("Invalid module info size");
        ModuleInfo m = new ModuleInfo();
        m.slot = readU32(p, 8);
        m.state = readU32(p, 12);
        m.lifecycleClass = readU32(p, 16);
        m.version = readU32(p, 20);
        m.flags = readU32(p, 24);
        byte[] fixed = Arrays.copyOfRange(p, 28, 60);
        int end = indexOfZero(fixed);
        if (end <= 0 || !allZeroFrom(fixed, end)) {
            throw new FormatException("Invalid Canopus module identity padding");
        }
        m.moduleId = new String(fixed, 0, end, StandardCharsets.UTF_8);
        if (!isValidModuleId(m.moduleId)) throw new FormatException("Invalid Canopus module identity");
        m.activationError = readU32(p, 60);
        return m;
    }

    private static int indexOfZero(byte[] b) {
        for (int i = 0; i < b.length; i++) if (b[i] == 0) return i;
        return -1;
    }

    private static boolean allZeroFrom(byte[] b, int start) {
        for (int i = start; i < b.length; i++) if (b[i] != 0) return false;
        return true;
    }

    public static class FormatException extends RuntimeException {
        public FormatException(String m) { super(m); }
    }
}

package cn.b4qaq.simplefetchdroid.proto;

import java.util.ArrayList;
import java.util.List;

import cn.b4qaq.simplefetchdroid.crypto.CryptoUtil;
import cn.b4qaq.simplefetchdroid.install.InstallConsts;

/**
 * 小米 V5 WearPacket 协议消息构建与解析（proto: wear.proto / wear_account.proto / wear_thirdparty_app.proto）。
 */
public final class Wear {

    private Wear() {}

    // ===== WearPacket.Type =====
    public static final int T_ACCOUNT = 1;
    public static final int T_THIRDPARTY_APP = 20;

    // ===== Account.AccountId =====
    public static final int AID_AUTH_VERIFY = 26;
    public static final int AID_AUTH_CONFIRM = 27;

    // ===== ThirdpartyAppID =====
    public static final int APP_GET_INSTALLED_LIST = 0;
    public static final int APP_REMOVE_APP = 3;
    public static final int APP_LAUNCH_APP = 4;
    public static final int APP_SYNC_PHONE_APP_STATUS = 7;
    public static final int APP_SEND_PHONE_MESSAGE = 8;

    // ===== PhoneAppStatus.Status =====
    public static final int APP_STATUS_CONNECTED = 1;

    // ===== CompanionDevice.DeviceType =====
    public static final int DEVICE_TYPE_IOS = 1;   // AstroBox 在 BLE 下用 IOS 规避额外校验
    public static final int DEVICE_TYPE_ANDROID = 0;

    // ==================== 构建器 ====================

    /** 认证第 1 步：Account(id=26).Auth.AppVerify{app_random} */
    public static byte[] buildAuthStep1(byte[] appRandom16) {
        byte[] appVerify = new ProtoWriter()
                .writeBytesField(1, appRandom16)
                .toBytes();
        byte[] account = new ProtoWriter()
                .writeBytesField(30, appVerify) // account.payload.auth_app_verify
                .toBytes();
        return wearPacket(T_ACCOUNT, AID_AUTH_VERIFY, 3, account);
    }

    /**
     * 认证第 2 步：Account(id=27).Auth.AppConfirm{app_sign, encrypt_companion_device}
     *
     * @param encKey            16B 加密密钥（来自 kdf_miwear 展开 [16..32)）
     * @param encNonce          4B 加密 nonce（[36..40)）
     * @param appSign           HMAC(enc_key, phoneNonce||watchNonce) 32B
     * @param deviceName        伴侣设备名称
     */
    public static byte[] buildAuthStep2(byte[] encKey, byte[] encNonce, byte[] appSign,
                                        String deviceName, int deviceType) {
        byte[] companion = new ProtoWriter()
                .writeVarintFieldAlways(1, deviceType)
                .writeStringField(3, deviceName)
                .writeVarintField(4, 0xffff_ffffL) // app_capability
                .toBytes();

        // CCM nonce = encNonce(4B) || counter(8B 全零)
        byte[] ccmNonce = new byte[12];
        System.arraycopy(encNonce, 0, ccmNonce, 0, 4);
        byte[] encryptedDevice = CryptoUtil.aesCcmEncrypt(encKey, ccmNonce, companion);

        byte[] appConfirm = new ProtoWriter()
                .writeBytesField(1, appSign)
                .writeBytesField(2, encryptedDevice)
                .toBytes();
        byte[] account = new ProtoWriter()
                .writeBytesField(32, appConfirm) // account.payload.auth_app_confirm
                .toBytes();
        return wearPacket(T_ACCOUNT, AID_AUTH_CONFIRM, 3, account);
    }

    /** 请求快应用安装列表：ThirdpartyApp(id=0)，payload 为空。 */
    public static byte[] buildGetAppList() {
        return wearPacket(T_THIRDPARTY_APP, APP_GET_INSTALLED_LIST, -1, null);
    }

    /** 启动快应用：ThirdpartyApp(id=4).LaunchInfo{basic_info, uri} */
    public static byte[] buildLaunchApp(String pkg, byte[] fingerprint, String uri) {
        byte[] basic = basicInfo(pkg, fingerprint);
        byte[] launchInfo = new ProtoWriter()
                .writeBytesField(1, basic)
                .writeStringField(2, uri)
                .toBytes();
        byte[] tp = new ProtoWriter()
                .writeBytesField(6, launchInfo)
                .toBytes();
        return wearPacket(T_THIRDPARTY_APP, APP_LAUNCH_APP, 22, tp);
    }

    /** 发送互联消息：ThirdpartyApp(id=8).MessageContent{basic_info, content} */
    public static byte[] buildSendPhoneMessage(String pkg, byte[] fingerprint, byte[] content) {
        byte[] messageContent = new ProtoWriter()
                .writeBytesField(1, basicInfo(pkg, fingerprint))
                .writeBytesField(2, content)
                .toBytes();
        byte[] tp = new ProtoWriter()
                .writeBytesField(9, messageContent)
                .toBytes();
        return wearPacket(T_THIRDPARTY_APP, APP_SEND_PHONE_MESSAGE, 22, tp);
    }

    /** 同步手机端 App 状态：ThirdpartyApp(id=7).PhoneAppStatus{basic_info, status} */
    public static byte[] buildSyncPhoneAppStatus(String pkg, byte[] fingerprint, int status) {
        byte[] statusMsg = new ProtoWriter()
                .writeBytesField(1, basicInfo(pkg, fingerprint))
                .writeVarintFieldAlways(2, status)
                .toBytes();
        byte[] tp = new ProtoWriter()
                .writeBytesField(8, statusMsg)
                .toBytes();
        return wearPacket(T_THIRDPARTY_APP, APP_SYNC_PHONE_APP_STATUS, 22, tp);
    }

    private static byte[] basicInfo(String pkg, byte[] fingerprint) {
        return new ProtoWriter()
                .writeStringField(1, pkg)
                .writeBytesField(2, fingerprint == null ? new byte[0] : fingerprint)
                .toBytes();
    }

    private static byte[] wearPacket(int type, int id, int payloadField, byte[] payload) {
        ProtoWriter w = new ProtoWriter()
                .writeVarintFieldAlways(1, type)
                .writeVarintFieldAlways(2, id);
        if (payloadField > 0 && payload != null) {
            w.writeBytesField(payloadField, payload);
        }
        return w.toBytes();
    }

    // ==================== 安装构建器（快应用 / 表盘 / Mass）====================

    /**
     * 安装准备请求（快应用）：WearPacket{type=20, id=1,
     * payload(22)=ThirdpartyApp{InstallRequest(2)=Request{package_name,version_code,package_size}}}
     * 字段号已按 AstroBox 开源 proto 校准（v1.5.38）。
     */
    public static byte[] buildPrepareInstallApp(String packageName, long versionCode, long packageSize) {
        byte[] request = new ProtoWriter()
                .writeStringField(InstallConsts.F_PKG_NAME, packageName)
                .writeVarintFieldAlways(InstallConsts.F_VERSION_CODE, versionCode)
                .writeVarintFieldAlways(InstallConsts.F_PACKAGE_SIZE, packageSize)
                .toBytes();
        byte[] installRequest = new ProtoWriter()
                .writeBytesField(InstallConsts.F_INSTALL_REQUEST, request)
                .toBytes();
        return wearPacket(InstallConsts.T_THIRDPARTY_APP, InstallConsts.AID_PREPARE_INSTALL,
                InstallConsts.PAYLOAD_FIELD_THIRDPARTY, installRequest);
    }

    /**
     * 安装准备请求（表盘）：WearPacket{type=4, id=4,
     * payload(6)=WatchFace{PrepareInfo(6)={id, size, version_code=65536}}}
     * 表盘类型/字段号已校准（v1.5.38/43）；id 传空串由设备从文件推断。
     */
    public static byte[] buildPrepareInstallWatchFace(long size) {
        byte[] prepareInfo = new ProtoWriter()
                .writeStringField(1, "")                                  // id（空串让设备推断）
                .writeVarintFieldAlways(2, size)                          // size
                .writeVarintFieldAlways(InstallConsts.F_WF_VERSION_CODE, 65536L)
                .toBytes();
        byte[] watchFace = new ProtoWriter()
                .writeBytesField(InstallConsts.WF_PREPARE_INFO, prepareInfo)
                .toBytes();
        return wearPacket(InstallConsts.T_WATCH_FACE, InstallConsts.WF_PREPARE_INSTALL,
                InstallConsts.PAYLOAD_FIELD_WATCH_FACE, watchFace);
    }

    /**
     * Mass 准备请求：WearPacket{type=22, id=0,
     * payload(24)=Mass{PrepareRequest(1)={data_type, md5, length}}}
     */
    public static byte[] buildMassPrepare(int dataType, byte[] md5, long length) {
        byte[] request = new ProtoWriter()
                .writeVarintFieldAlways(InstallConsts.F_MASS_DATA_TYPE, dataType)
                .writeBytesField(InstallConsts.F_MASS_MD5, md5)
                .writeVarintFieldAlways(InstallConsts.F_MASS_LENGTH, length)
                .toBytes();
        byte[] mass = new ProtoWriter()
                .writeBytesField(InstallConsts.F_MASS_PREPARE_REQUEST, request)
                .toBytes();
        return wearPacket(InstallConsts.T_MASS, InstallConsts.MASS_PREPARE_ID,
                InstallConsts.PAYLOAD_FIELD_MASS, mass);
    }

    // ==================== 解析 ====================

    /** 解析后的 WearPacket 顶层结构。 */
    public static class Packet {
        public int type;
        public int id;
        public byte[] payload; // oneof 原始 bytes（field tag 未解码）
        public int payloadField;
    }

    public static Packet parsePacket(byte[] bytes) {
        Packet p = new Packet();
        ProtoReader r = new ProtoReader(bytes);
        while (r.hasMore()) {
            int field = r.readTag();
            switch (field) {
                case 1: p.type = (int) r.readVarint(); break;
                case 2: p.id = (int) r.readVarint(); break;
                default:
                    if (r.lastWireType == 2) {
                        p.payload = r.readBytes();
                        p.payloadField = field;
                    } else {
                        r.skipValue();
                    }
                    break;
            }
        }
        return p;
    }

    // ===== Account 相关 =====

    public static class AuthDeviceVerify {
        public byte[] deviceRandom; // 16B
        public byte[] deviceSign;   // 32B
        public boolean confirmResult;
        public boolean isConfirm;   // true = AuthDeviceConfirm
    }

    /** 解析 Account oneof（field 31=auth_device_verify, 33=auth_device_confirm）。 */
    public static AuthDeviceVerify parseAccount(byte[] accountBytes) {
        AuthDeviceVerify out = new AuthDeviceVerify();
        ProtoReader r = new ProtoReader(accountBytes);
        while (r.hasMore()) {
            int field = r.readTag();
            if (r.lastWireType != 2) { r.skipValue(); continue; }
            byte[] msg = r.readBytes();
            ProtoReader inner = new ProtoReader(msg);
            switch (field) {
                case 31: { // auth_device_verify
                    while (inner.hasMore()) {
                        int f = inner.readTag();
                        if (f == 1 && inner.lastWireType == 2) out.deviceRandom = inner.readBytes();
                        else if (f == 2 && inner.lastWireType == 2) out.deviceSign = inner.readBytes();
                        else inner.skipValue();
                    }
                    break;
                }
                case 33: { // auth_device_confirm
                    out.isConfirm = true;
                    while (inner.hasMore()) {
                        int f = inner.readTag();
                        if (f == 1 && inner.lastWireType == 0) out.confirmResult = inner.readVarint() != 0;
                        else inner.skipValue();
                    }
                    break;
                }
                default: break;
            }
        }
        return out;
    }

    // ===== ThirdpartyApp 相关 =====

    public static class AppItem {
        public String packageName = "";
        public byte[] fingerprint = new byte[0];
        public long versionCode;
        public boolean canRemove;
        public String appName = "";
    }

    public static class Message {
        public String packageName = "";
        public byte[] fingerprint = new byte[0];
        public byte[] content = new byte[0];
    }

    /**
     * 解析 ThirdpartyApp oneof。
     * field 1 = app_item_list, 5 = basic_info, 8 = app_status, 9 = message_content
     */
    public static void parseThirdpartyApp(byte[] tpBytes, int packetId,
                                          ThirdpartyHandler handler) {
        ProtoReader r = new ProtoReader(tpBytes);
        while (r.hasMore()) {
            int field = r.readTag();
            if (r.lastWireType != 2) { r.skipValue(); continue; }
            byte[] msg = r.readBytes();
            switch (field) {
                case 1: { // app_item_list
                    if (packetId == APP_GET_INSTALLED_LIST) {
                        List<AppItem> items = new ArrayList<>();
                        ProtoReader list = new ProtoReader(msg);
                        while (list.hasMore()) {
                            int f = list.readTag();
                            if (f == 1 && list.lastWireType == 2) {
                                items.add(parseAppItem(list.readBytes()));
                            } else {
                                list.skipValue();
                            }
                        }
                        handler.onAppList(items);
                    }
                    break;
                }
                case 5: { // basic_info（快应用上线）
                    Message m = new Message();
                    parseBasicInfo(msg, m);
                    handler.onBasicInfo(m);
                    break;
                }
                case 8: { // app_status
                    Message m = new Message();
                    ProtoReader st = new ProtoReader(msg);
                    while (st.hasMore()) {
                        int f = st.readTag();
                        if (f == 1 && st.lastWireType == 2) parseBasicInfo(st.readBytes(), m);
                        else if (f == 2 && st.lastWireType == 0) {
                            // status enum，忽略
                            st.skipValue();
                        } else st.skipValue();
                    }
                    handler.onAppStatus(m);
                    break;
                }
                case 9: { // message_content
                    Message m = new Message();
                    ProtoReader mc = new ProtoReader(msg);
                    while (mc.hasMore()) {
                        int f = mc.readTag();
                        if (f == 1 && mc.lastWireType == 2) parseBasicInfo(mc.readBytes(), m);
                        else if (f == 2 && mc.lastWireType == 2) m.content = mc.readBytes();
                        else mc.skipValue();
                    }
                    handler.onMessageContent(m);
                    break;
                }
                case 3: { // install_response（准备状态）
                    ProtoReader ir = new ProtoReader(msg);
                    while (ir.hasMore()) {
                        int f = ir.readTag();
                        if (f == InstallConsts.F_PREPARE_STATUS && ir.lastWireType == 0) {
                            handler.onPrepareStatus((int) ir.readVarint());
                        } else ir.skipValue();
                    }
                    break;
                }
                case 4: { // install_result（安装结果，成功码 0）
                    ProtoReader ir = new ProtoReader(msg);
                    while (ir.hasMore()) {
                        int f = ir.readTag();
                        if (f == 1 && ir.lastWireType == 0) {
                            handler.onInstallResult((int) ir.readVarint());
                        } else ir.skipValue();
                    }
                    break;
                }
                default: break;
            }
        }
    }

    private static AppItem parseAppItem(byte[] bytes) {
        AppItem item = new AppItem();
        ProtoReader r = new ProtoReader(bytes);
        while (r.hasMore()) {
            int field = r.readTag();
            switch (field) {
                case 1: item.packageName = r.readString(); break;
                case 2: item.fingerprint = r.readBytes(); break;
                case 3: item.versionCode = r.readVarint(); break;
                case 4: item.canRemove = r.readVarint() != 0; break;
                case 5: item.appName = r.readString(); break;
                default: r.skipValue(); break;
            }
        }
        return item;
    }

    private static void parseBasicInfo(byte[] bytes, Message into) {
        ProtoReader r = new ProtoReader(bytes);
        while (r.hasMore()) {
            int field = r.readTag();
            if (field == 1 && r.lastWireType == 2) into.packageName = r.readString();
            else if (field == 2 && r.lastWireType == 2) into.fingerprint = r.readBytes();
            else r.skipValue();
        }
    }

    public interface ThirdpartyHandler {
        void onAppList(List<AppItem> items);
        void onBasicInfo(Message basicInfo);
        void onAppStatus(Message status);
        void onMessageContent(Message message);
        /** 安装准备状态（默认空实现，安装外的调用方不受影响）。 */
        default void onPrepareStatus(int status) {}
        /** 安装结果码（成功=0，默认空实现）。 */
        default void onInstallResult(int code) {}
    }

    // ==================== 表盘 / Mass 解析（安装流程）====================

    /** 解析 WatchFace 准备状态：payload field 5 直接是枚举（v1.5.43 校准）。返回 -1 表示未找到。 */
    public static int parseWatchFacePrepareStatus(byte[] watchFaceBytes) {
        ProtoReader r = new ProtoReader(watchFaceBytes);
        while (r.hasMore()) {
            int f = r.readTag();
            if (f == InstallConsts.F_WF_PREPARE_STATUS && r.lastWireType == 0) return (int) r.readVarint();
            r.skipValue();
        }
        return -1;
    }

    /** 解析 WatchFace 安装结果：payload field 7 → 子消息 field 2 code（成功码 2，v1.5.43 校准）。返回 -1 未找到。 */
    public static int parseWatchFaceInstallResult(byte[] watchFaceBytes) {
        ProtoReader r = new ProtoReader(watchFaceBytes);
        while (r.hasMore()) {
            int f = r.readTag();
            if (f == InstallConsts.F_WF_RESULT && r.lastWireType == 2) {
                byte[] result = r.readBytes();
                ProtoReader ir = new ProtoReader(result);
                while (ir.hasMore()) {
                    int ff = ir.readTag();
                    if (ff == InstallConsts.F_WF_RESULT_CODE && ir.lastWireType == 0) return (int) ir.readVarint();
                    ir.skipValue();
                }
            } else r.skipValue();
        }
        return -1;
    }

    /**
     * 解析 Mass 准备响应中的 expected_slice_length。返回 -1 未找到。
     *
     * <p>v1.5.143 真机 hex 校准。设备实际回包（type=22,id=0,payloadField=24）：
     * <pre>
     *   Mass (payload) {
     *     field2 (PrepareResponse, oneof bytes) {
     *       field1 = md5 (16B bytes)
     *       field2 = 0
     *       field4 = 0
     *       field5 = 4096   ← expected_slice_length
     *     }
     *   }
     * </pre>
     * field1 是 md5（bytes），不是分片长度；v1.5.142 误按 field1 解析故仍超时。
     * 这里按 F_EXPECTED_SLICE_LENGTH(=5) 找 varint，先扫当前层、再递归 oneof 子消息。
     */
    public static int parseExpectedSliceLength(byte[] massBytes) {
        int direct = parseSliceField(massBytes);
        if (direct > 0) return direct;
        return parseSliceNested(massBytes, 3);
    }

    /** 在当前层找 F_EXPECTED_SLICE_LENGTH 的 varint。 */
    private static int parseSliceField(byte[] bytes) {
        try {
            ProtoReader r = new ProtoReader(bytes);
            while (r.hasMore()) {
                int f = r.readTag();
                if (f == InstallConsts.F_EXPECTED_SLICE_LENGTH && r.lastWireType == 0) {
                    int v = (int) r.readVarint();
                    if (v > 0) return v;
                } else r.skipValue();
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    /** 递归进入 bytes 子消息找 field varint（兼容 oneof 包装层）。 */
    private static int parseSliceNested(byte[] bytes, int depth) {
        if (depth <= 0) return -1;
        try {
            ProtoReader r = new ProtoReader(bytes);
            while (r.hasMore()) {
                int f = r.readTag();
                if (r.lastWireType == 2) {
                    byte[] sub = r.readBytes();
                    int v = parseSliceField(sub);
                    if (v > 0) return v;
                    v = parseSliceNested(sub, depth - 1);
                    if (v > 0) return v;
                } else r.skipValue();
            }
        } catch (Exception ignored) {
        }
        return -1;
    }
}

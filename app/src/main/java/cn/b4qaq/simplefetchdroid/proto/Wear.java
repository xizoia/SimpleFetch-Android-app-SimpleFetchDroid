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
    public static final int T_SYSTEM = 2;          // System（存储信息/设备信息）
    public static final int T_WATCH_FACE = 4;      // WatchFace（表盘列表/安装）
    public static final int T_NOTIFICATION = 7;    // Notification（手机通知同步）
    public static final int T_THIRDPARTY_APP = 20;

    // ===== Notification.NotificationID + oneof payload field =====
    public static final int NOTIFY_ADD = 0;        // ADD_NOTIFY
    public static final int NOTIFY_REMOVE = 1;     // REMOVE_NOTIFY
    public static final int F_NOTIFICATION_DATA = 1;       // Notification.data (NotifyData)
    public static final int F_NOTIFICATION_ID = 2;         // Notification.id (NotifyId)
    // NotifyData fields（proto: wear_notification.proto）
    public static final int F_ND_APP_ID = 1;
    public static final int F_ND_APP_NAME = 2;
    public static final int F_ND_TITLE = 3;
    public static final int F_ND_SUB_TITLE = 4;
    public static final int F_ND_TEXT = 5;
    public static final int F_ND_DATE = 6;
    public static final int F_ND_UID = 7;
    public static final int F_ND_APP_GROUP = 9;
    public static final int F_ND_CALL_NUMBER = 10;
    public static final int F_ND_SUPPORT_REPLY = 11;
    public static final int F_ND_KEY = 12;
    public static final int F_ND_SUPPORT_OPEN = 13;
    // NotifyId fields
    public static final int F_NI_UID = 1;
    public static final int F_NI_APP_ID = 2;
    public static final int F_NI_APP_GROUP = 3;
    public static final int F_NI_KEY = 4;

    // ===== System.SystemID =====
    public static final int SYS_GET_DEVICE_STATUS = 1;    // System.GetDeviceStatus（电量）
    public static final int SYS_GET_DEVICE_INFO = 2;      // System.GetDeviceInfo
    public static final int SYS_GET_STORAGE_INFO = 62;
    public static final int SYS_REPORT_DATA = 80;             // System.REPORT_DATA（请求导出设备日志）
    public static final int SYS_REPORT_DATA_RESULT = 81;      // System.REPORT_DATA_RESULT（导出应答）
    // System oneof payload field
    public static final int F_SYSTEM_DEVICE_STATUS = 2;   // System.device_status
    public static final int F_SYSTEM_DEVICE_INFO = 3;     // System.device_info
    public static final int F_SYSTEM_STORAGE_INFO = 44;   // System.storage_info
    public static final int F_SYSTEM_REPORT_DATA = 50;    // System.report_data
    public static final int F_SYSTEM_REPORT_DATA_RESULT = 51; // System.report_data_result
    // WearPacket oneof payload field
    public static final int F_PAYLOAD_SYSTEM = 4;         // WearPacket.system
    // ReportData / ReportData.Result
    public static final int F_REPORT_DATA_TYPE = 1;
    public static final int F_REPORT_DATA_STATUS = 2;
    public static final int REPORT_DATA_TYPE_DEVICE_LOG = 1;
    public static final int REPORT_DATA_TYPE_DUMP_LOG = 3;
    public static final int REPORT_DATA_STATUS_SUCCESS = 0;
    public static final int REPORT_DATA_STATUS_URL_DIRECT = 2;
    // StorageInfo fields
    public static final int F_STORAGE_USED = 1;           // uint64
    public static final int F_STORAGE_TOTAL = 2;          // uint64

    // ===== WatchFace.WatchFaceID =====
    public static final int WF_GET_INSTALLED_LIST = 0;
    public static final int WF_SET_WATCH_FACE = 1;        // 切换当前表盘（单向）
    public static final int WF_REMOVE_WATCH_FACE = 2;     // 删除表盘（应答 success）
    // WatchFace oneof payload field
    public static final int F_WF_ID = 2;                  // WatchFace.id (string)
    public static final int F_WF_SUCCESS = 4;             // WatchFace.success (bool，删除应答)
    public static final int F_WF_WATCH_FACE_LIST = 1;     // WatchFace.watch_face_list
    // WatchFaceItem.List field
    public static final int F_WFL_LIST = 1;               // repeated WatchFaceItem
    // WatchFaceItem fields
    public static final int F_WFI_ID = 1;                 // string
    public static final int F_WFI_NAME = 2;               // string
    public static final int F_WFI_IS_CURRENT = 3;         // bool
    public static final int F_WFI_CAN_REMOVE = 4;         // bool
    public static final int F_WFI_VERSION_CODE = 5;       // uint64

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

    /** 请求手环导出设备日志：WearPacket{type=2(SYSTEM), id=80(REPORT_DATA),
     *  system(field4)=System{report_data(field50)=ReportData{type(field1)=DEVICE_LOG(1)}}}。
     *  导出数据随后由设备经 CH_DATA(2, 即 MASS) 反向推送。 */
    public static byte[] buildRequestDeviceLogExport() {
        byte[] reportData = new ProtoWriter()
                .writeVarintFieldAlways(F_REPORT_DATA_TYPE, REPORT_DATA_TYPE_DEVICE_LOG)
                .toBytes();
        byte[] system = new ProtoWriter()
                .writeBytesField(F_SYSTEM_REPORT_DATA, reportData)
                .toBytes();
        return wearPacket(T_SYSTEM, SYS_REPORT_DATA, F_PAYLOAD_SYSTEM, system);
    }

    /** 解析 System.report_data_result（ReportData.Result）的 status；非日志类型返回 -1。 */
    public static int parseReportDataResultStatus(byte[] systemBytes) {
        if (systemBytes == null) return -1;
        byte[] result = null;
        ProtoReader sr = new ProtoReader(systemBytes);
        while (sr.hasMore()) {
            int num = sr.readTag();
            if (num == F_SYSTEM_REPORT_DATA_RESULT && sr.lastWireType == 2) {
                result = sr.readBytes();
                break;
            }
            sr.skipValue();
        }
        if (result == null) return -1;
        int type = -1, status = -1;
        ProtoReader r = new ProtoReader(result);
        while (r.hasMore()) {
            int num = r.readTag();
            if (num == F_REPORT_DATA_TYPE && r.lastWireType == 0) type = (int) r.readVarint();
            else if (num == F_REPORT_DATA_STATUS && r.lastWireType == 0) status = (int) r.readVarint();
            else r.skipValue();
        }
        // System.report_data_result 只用于报告导出结果；部分固件省略 type 字段（默认 0），
        // 因此只要求存在该子消息即可，不强制 type 值。
        return status;
    }

    /** 已安装表盘列表：WearPacket{type=4, id=0, watch_face(field6)=WatchFace{}}。 */
    public static byte[] buildGetWatchfaceList() {
        return wearPacket(T_WATCH_FACE, WF_GET_INSTALLED_LIST, 6, new byte[0]);
    }

    /**
     * 切换当前表盘：WearPacket{type=4, id=1, watch_face(field6)=WatchFace{id(field2)=表盘ID}}。
     * 单向发送，不等应答（与 OronBox setWatchface 一致）。
     */
    public static byte[] buildSetWatchface(String watchfaceId) {
        byte[] wf = new ProtoWriter()
                .writeStringField(F_WF_ID, watchfaceId == null ? "" : watchfaceId)
                .toBytes();
        return wearPacket(T_WATCH_FACE, WF_SET_WATCH_FACE, 6, wf);
    }

    /**
     * 删除表盘：WearPacket{type=4, id=2, watch_face(field6)=WatchFace{id(field2)=表盘ID}}。
     * 应答为 WatchFace.success(field4)，由 parseWatchfaceRemoveSuccess 解析。
     */
    public static byte[] buildRemoveWatchface(String watchfaceId) {
        byte[] wf = new ProtoWriter()
                .writeStringField(F_WF_ID, watchfaceId == null ? "" : watchfaceId)
                .toBytes();
        return wearPacket(T_WATCH_FACE, WF_REMOVE_WATCH_FACE, 6, wf);
    }

    /**
     * 卸载快应用：WearPacket{type=20, id=3, thirdparty_app(field22)=ThirdpartyApp{basic_info(field5)=BasicInfo}}。
     * 单向发送（与 OronBox uninstallApp 一致）。packageName/fingerprint 来自已安装列表。
     */
    public static byte[] buildUninstallQuickApp(String pkg, byte[] fingerprint) {
        byte[] basic = basicInfo(pkg, fingerprint);
        byte[] tp = new ProtoWriter()
                .writeBytesField(5, basic)   // ThirdpartyApp.basic_info
                .toBytes();
        return wearPacket(T_THIRDPARTY_APP, APP_REMOVE_APP, 22, tp);
    }

    /** 设备状态（电量）：WearPacket{type=2, id=1, system(field4)=System{}}。 */
    public static byte[] buildGetDeviceStatus() {
        return wearPacket(T_SYSTEM, SYS_GET_DEVICE_STATUS, 4, new byte[0]);
    }

    /** 设备信息：WearPacket{type=2, id=2, system(field4)=System{}}。 */
    public static byte[] buildGetDeviceInfo() {
        return wearPacket(T_SYSTEM, SYS_GET_DEVICE_INFO, 4, new byte[0]);
    }

    /** 存储信息：WearPacket{type=2, id=62, system(field4)=System{}}。 */
    public static byte[] buildGetStorageInfo() {
        return wearPacket(T_SYSTEM, SYS_GET_STORAGE_INFO, 4, new byte[0]);
    }

    // ==================== 通知同步（手机通知 → 手表）====================
    // 协议来源：OronBox wear_notification.proto（AGPL-3.0 附加署名条款）
    // WearPacket{type=7, id=0/1, notification(field9)=Notification{data|id}}

    /** 稳定 uid：sha256("phone:"+key) 前 4 字节小端，保证同一通知跨 posted/removed 一致。 */
    public static int notifyUid(String key) {
        return (int) notifyUidUnsigned(key, 0L);
    }

    /**
     * 生成 uint32 通知 uid（以无符号 long 返回，范围 0..0xFFFFFFFF）。
     *
     * v1.5.200 关键修复：uid 只由 key 决定会导致同一会话/同一条通知更新时 uid 恒定，
     * 设备端（第三方同步器）把相同 uid 的 ADD 包当成"同一条通知的更新"而不重新提醒，
     * 表现为"应用消息收不到、测试消息（key 带时间戳每次不同）能收到"。
     * 这里加入 salt：调用方传入递增盐值，使同一 key 的每次推送都得到全新 uid，
     * 设备端即当作新通知正常提醒。盐为 0 时退化为旧行为（兼容 REMOVE 兜底）。
     */
    public static long notifyUidUnsigned(String key, long salt) {
        if (key == null) key = "";
        String src = "phone:" + key + (salt != 0L ? ("#" + salt) : "");
        byte[] digest;
        try {
            digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(src.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            digest = src.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        return ((digest[0] & 0xffL)
                | ((digest[1] & 0xffL) << 8)
                | ((digest[2] & 0xffL) << 16)
                | ((digest[3] & 0xffL) << 24)) & 0xFFFFFFFFL;
    }

    private static String notifyDate(java.util.Calendar c) {
        java.text.DecimalFormat df = new java.text.DecimalFormat("00");
        return String.valueOf(c.get(java.util.Calendar.YEAR))
                + df.format(c.get(java.util.Calendar.MONTH) + 1)
                + df.format(c.get(java.util.Calendar.DAY_OF_MONTH)) + "T"
                + df.format(c.get(java.util.Calendar.HOUR_OF_DAY))
                + df.format(c.get(java.util.Calendar.MINUTE))
                + df.format(c.get(java.util.Calendar.SECOND));
    }

    private static String nn(String s) {
        return s == null ? "" : s;
    }

    /**
     * 推送手机通知：WearPacket{type=7, id=0, notification.data=NotifyData}。
     * @param key 通知 key（用于生成稳定 uid 与移除匹配）
     * @param appId 包名 / app_id
     * @param appName 应用显示名
     * @param title 标题
     * @param body 正文
     * @param date 时间戳字符串（yyyyMMddTHHmmss）；为空则取当前时间
     */
    public static byte[] buildAddNotification(String key, String appId, String appName,
                                              String title, String body, String date, long uid) {
        // v1.5.200：uid 由调用方生成（每次推送都不同），解决同一 key 恒定 uid 导致设备端不提醒的问题。
        // uid 必须是 uint32 无符号值（0..0xFFFFFFFF），由 notifyUidUnsigned 保证。
        // v1.5.199：严格对齐 OronBox 手机通知路径 XiaomiPluginNotification.phone()。
        // 该路径构造的 NotifyId 只有 uid/appId/key，**不设 appGroup**；
        // 之前把整条通知 key（如 "0|com.tencent.mobileqq|123|null|0"）写进 app_group，
        // 设备端会当作通知分组 ID，导致通知被折叠/覆盖/不显示（表现为时有时无）。
        // 同时补上 support_reply=false / support_open=false（OronBox 均显式写 false）。
        byte[] data = new ProtoWriter()
                .writeStringField(F_ND_APP_ID, nn(appId))
                .writeStringField(F_ND_APP_NAME, nn(appName))
                .writeStringField(F_ND_TITLE, nn(title))
                .writeStringField(F_ND_SUB_TITLE, "")
                .writeStringField(F_ND_TEXT, nn(body))
                .writeStringField(F_ND_DATE, date == null || date.isEmpty()
                        ? notifyDate(java.util.Calendar.getInstance()) : date)
                .writeVarintFieldAlways(F_ND_UID, uid)
                .writeStringField(F_ND_CALL_NUMBER, "")
                .writeVarintFieldAlways(F_ND_SUPPORT_REPLY, 0)
                .writeVarintFieldAlways(F_ND_SUPPORT_OPEN, 0)
                .writeStringField(F_ND_KEY, nn(key))
                .toBytes();
        byte[] notification = new ProtoWriter()
                .writeBytesField(F_NOTIFICATION_DATA, data)
                .toBytes();
        return wearPacket(T_NOTIFICATION, NOTIFY_ADD, 9, notification);
    }

    /**
     * 移除手机通知：WearPacket{type=7, id=1, notification.id=NotifyId}。
     */
    public static byte[] buildRemoveNotification(String key, String appId, long uid) {
        // v1.5.200：uid 由调用方传入，必须与对应 ADD 包使用同一个 uid，才能精确移除。
        // v1.5.199：与 ADD 包一致，手机通知路径不写 app_group（对齐 OronBox phone()）。
        byte[] id = new ProtoWriter()
                .writeVarintFieldAlways(F_NI_UID, uid)
                .writeStringField(F_NI_APP_ID, nn(appId))
                .writeStringField(F_NI_KEY, nn(key))
                .toBytes();
        byte[] notification = new ProtoWriter()
                .writeBytesField(F_NOTIFICATION_ID, id)
                .toBytes();
        return wearPacket(T_NOTIFICATION, NOTIFY_REMOVE, 9, notification);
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

    // ==================== 存储信息 / 表盘列表 解析 ====================

    /** 设备电量（百分比）。 */
    public static class BatteryInfo {
        public int capacity;
    }

    /**
     * 解析 System.device_status（field2）中的电量：
     * System{ field2=DeviceStatus{ field1=Battery{ field1=capacity } } }
     */
    public static BatteryInfo parseDeviceStatus(byte[] systemBytes) {
        try {
            ProtoReader r = new ProtoReader(systemBytes);
            byte[] statusBytes = null;
            while (r.hasMore()) {
                int f = r.readTag();
                if (f == F_SYSTEM_DEVICE_STATUS && r.lastWireType == 2) {
                    statusBytes = r.readBytes();
                    break;
                } else r.skipValue();
            }
            if (statusBytes == null) statusBytes = systemBytes;
            ProtoReader s = new ProtoReader(statusBytes);
            byte[] batteryBytes = null;
            while (s.hasMore()) {
                int f = s.readTag();
                if (f == 1 && s.lastWireType == 2) { batteryBytes = s.readBytes(); break; }
                else s.skipValue();
            }
            if (batteryBytes == null) return null;
            BatteryInfo info = new BatteryInfo();
            ProtoReader b = new ProtoReader(batteryBytes);
            while (b.hasMore()) {
                int f = b.readTag();
                if (f == 1 && b.lastWireType == 0) info.capacity = (int) b.readVarint();
                else b.skipValue();
            }
            return info;
        } catch (Exception e) {
            return null;
        }
    }

    /** 设备信息：序列号/型号/固件/IMEI/内部产品标识。 */
    public static class DeviceInfo {
        public String serialNumber;
        public String firmwareVersion;
        public String imei;
        public String model;
        public String productDevice;
    }

    /**
     * 解析 System.device_info（field3）：
     * System{ field3 = DeviceInfo{ field1=serial, field2=fw, field3=imei, field4=model, field5=product } }
     * 兼容设备把 DeviceInfo 直接放在传入 bytes 当前层的情况。
     */
    public static DeviceInfo parseDeviceInfo(byte[] systemBytes) {
        try {
            ProtoReader r = new ProtoReader(systemBytes);
            while (r.hasMore()) {
                int f = r.readTag();
                if (f == F_SYSTEM_DEVICE_INFO && r.lastWireType == 2) {
                    return parseDeviceInfoFields(r.readBytes());
                } else r.skipValue();
            }
            // 兼容：传入的已经是 DeviceInfo 本身
            return parseDeviceInfoFields(systemBytes);
        } catch (Exception e) {
            return null;
        }
    }

    private static DeviceInfo parseDeviceInfoFields(byte[] bytes) {
        DeviceInfo info = new DeviceInfo();
        ProtoReader r = new ProtoReader(bytes);
        while (r.hasMore()) {
            int f = r.readTag();
            if (r.lastWireType != 2) { r.skipValue(); continue; }
            switch (f) {
                case 1: info.serialNumber = r.readString(); break;
                case 2: info.firmwareVersion = r.readString(); break;
                case 3: info.imei = r.readString(); break;
                case 4: info.model = r.readString(); break;
                case 5: info.productDevice = r.readString(); break;
                default: r.skipValue();
            }
        }
        return info;
    }

    /** 存储信息：used/total（字节）。参数 systemBytes 为 System oneof 的原始 payload。 */
    public static class StorageInfo {
        public long used;
        public long total;
    }

    /**
     * 解析 System.storage_info（field44）：
     * System{ field44 = StorageInfo{ field1=used, field2=total } }
     * 兼容设备把 StorageInfo 直接放在传入 bytes 当前层的情况。
     */
    public static StorageInfo parseStorageInfo(byte[] systemBytes) {
        try {
            ProtoReader r = new ProtoReader(systemBytes);
            while (r.hasMore()) {
                int f = r.readTag();
                if (f == F_SYSTEM_STORAGE_INFO && r.lastWireType == 2) {
                    return parseStorageInfoFields(r.readBytes());
                } else r.skipValue();
            }
            // 兼容：传入的已经是 StorageInfo 本身
            return parseStorageInfoFields(systemBytes);
        } catch (Exception e) {
            return null;
        }
    }

    private static StorageInfo parseStorageInfoFields(byte[] bytes) {
        StorageInfo info = new StorageInfo();
        ProtoReader r = new ProtoReader(bytes);
        while (r.hasMore()) {
            int f = r.readTag();
            if (f == F_STORAGE_USED && r.lastWireType == 0) info.used = r.readVarint();
            else if (f == F_STORAGE_TOTAL && r.lastWireType == 0) info.total = r.readVarint();
            else r.skipValue();
        }
        return info;
    }

    /**
     * 解析删除表盘应答：WatchFace.success(field4, bool)。
     * 入参为 WatchFace oneof 原始 payload。无 success 字段返回 null。
     */
    public static Boolean parseWatchfaceRemoveSuccess(byte[] watchFaceBytes) {
        if (watchFaceBytes == null) return null;
        ProtoReader r = new ProtoReader(watchFaceBytes);
        while (r.hasMore()) {
            int f = r.readTag();
            if (f == F_WF_SUCCESS && r.lastWireType == 0) {
                return r.readVarint() != 0;
            }
            r.skipValue();
        }
        return null;
    }

    /** 已安装表盘项。 */
    public static class WatchfaceItem {
        public String id;
        public String name;
        public boolean current;
        public boolean canRemove;
        public long versionCode;
    }

    /**
     * 解析表盘列表。入参 watchFaceBytes 为 WatchFace oneof 的原始 payload：
     * WatchFace{ field1=WatchFaceItem.List{ field1=repeated WatchFaceItem{...} } }
     */
    public static java.util.List<WatchfaceItem> parseWatchfaceList(byte[] watchFaceBytes) {
        java.util.List<WatchfaceItem> out = new java.util.ArrayList<>();
        try {
            ProtoReader wf = new ProtoReader(watchFaceBytes);
            byte[] listBytes = null;
            while (wf.hasMore()) {
                int f = wf.readTag();
                if (f == F_WF_WATCH_FACE_LIST && wf.lastWireType == 2) {
                    listBytes = wf.readBytes();
                    break;
                } else wf.skipValue();
            }
            if (listBytes == null) return out;
            ProtoReader lr = new ProtoReader(listBytes);
            while (lr.hasMore()) {
                int lf = lr.readTag();
                if (lf == F_WFL_LIST && lr.lastWireType == 2) {
                    WatchfaceItem item = parseWatchfaceItem(lr.readBytes());
                    if (item != null) out.add(item);
                } else lr.skipValue();
            }
        } catch (Exception e) {
            // 解析失败返回已解析部分
        }
        return out;
    }

    private static WatchfaceItem parseWatchfaceItem(byte[] bytes) {
        WatchfaceItem item = new WatchfaceItem();
        ProtoReader r = new ProtoReader(bytes);
        while (r.hasMore()) {
            int f = r.readTag();
            switch (f) {
                case F_WFI_ID:
                    if (r.lastWireType == 2) item.id = r.readString();
                    else r.skipValue();
                    break;
                case F_WFI_NAME:
                    if (r.lastWireType == 2) item.name = r.readString();
                    else r.skipValue();
                    break;
                case F_WFI_IS_CURRENT:
                    if (r.lastWireType == 0) item.current = r.readVarint() != 0;
                    else r.skipValue();
                    break;
                case F_WFI_CAN_REMOVE:
                    if (r.lastWireType == 0) item.canRemove = r.readVarint() != 0;
                    else r.skipValue();
                    break;
                case F_WFI_VERSION_CODE:
                    if (r.lastWireType == 0) item.versionCode = r.readVarint();
                    else r.skipValue();
                    break;
                default:
                    r.skipValue();
            }
        }
        return item;
    }
}

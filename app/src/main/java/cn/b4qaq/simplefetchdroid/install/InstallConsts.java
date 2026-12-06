package cn.b4qaq.simplefetchdroid.install;

/**
 * 安装协议常量（来自 AstroBox-NG-Module-Pb 开源 proto，字段号在 v1.5.36~43 多轮真机校准）。
 *
 * <p>WearPacket 顶层：type=20(ThirdpartyApp)/21(WatchFace)/22(Mass)，id=子操作，
 * payload 为 oneof bytes 字段。Mass 明文块走 V2Frame.CH_DATA=2。
 */
public final class InstallConsts {

    private InstallConsts() {}

    // ===== WearPacket.Type =====
    public static final int T_THIRDPARTY_APP = 20;
    public static final int T_WATCH_FACE = 4;    // 校准：watchface.rs（v1.5.38）
    public static final int T_MASS = 22;

    // ===== payload oneof 字段号（WearPacket 内 field number）=====
    public static final int PAYLOAD_FIELD_THIRDPARTY = 22;
    public static final int PAYLOAD_FIELD_WATCH_FACE = 6;   // 校准（v1.5.38）
    public static final int PAYLOAD_FIELD_MASS = 24;        // 校准：5→24（v1.5.38）

    // ===== ThirdpartyAppId =====
    public static final int AID_PREPARE_INSTALL = 1;        // PrepareInstallApp
    public static final int AID_REPORT_INSTALL = 2;         // ReportInstallResult

    // ===== WatchFace id =====
    public static final int WF_PREPARE_INSTALL = 4;         // 校准：1→4（v1.5.38）
    public static final int WF_REPORT_INSTALL = 5;          // 校准：2→5（v1.5.38）

    // ===== ThirdpartyApp.InstallRequest oneof field =====
    public static final int F_INSTALL_REQUEST = 2;          // InstallRequest（oneof）
    public static final int F_PKG_NAME = 1;                 // package_name
    public static final int F_VERSION_CODE = 2;             // version_code
    public static final int F_PACKAGE_SIZE = 3;             // package_size

    // ===== 响应字段 =====
    public static final int F_PREPARE_STATUS = 1;           // ThirdpartyApp.install_response.prepare_status
    public static final int F_WF_PREPARE_STATUS = 5;        // WatchFace payload field 5 直接枚举（v1.5.43）
    public static final int F_INSTALL_RESULT = 4;           // ThirdpartyApp.install_result（成功码 0）
    public static final int F_WF_RESULT = 7;                // WatchFace.payload install_result（v1.5.43）
    public static final int F_WF_RESULT_CODE = 2;           // install_result.install_status（成功码 2）

    // ===== WatchFace PrepareInfo =====
    public static final int WF_PREPARE_INFO = 6;            // 校准（v1.5.38）
    public static final int F_WF_VERSION_CODE = 3;          // version_code（固定 65536，v1.5.43）

    // ===== MassID + 字段 =====
    public static final int MASS_PREPARE_ID = 0;            // 校准：1→0（MassID.PREPARE=0，v1.5.38）
    public static final int F_MASS_PREPARE_REQUEST = 1;      // 校准：2→1（oneof，v1.5.38）
    public static final int F_MASS_DATA_TYPE = 1;           // MassPrepare.data_type
    public static final int F_MASS_MD5 = 2;                 // MassPrepare.md5
    public static final int F_MASS_LENGTH = 3;              // MassPrepare.length
    public static final int F_EXPECTED_SLICE_LENGTH = 5;    // 真机校准 v1.5.143：PrepareResponse.field5（field1 是 md5 bytes）

    // ===== MassDataType =====
    public static final int MASS_WATCHFACE = 16;
    public static final int MASS_FIRMWARE = 32;             // 不使用（本应用不装固件）
    public static final int MASS_THIRDPARTY_APP = 64;

    /**
     * 安装结果成功码。
     *
     * <p>快应用：code==0（INSTALL_SUCCESS）。
     * 表盘：真机校准——code==2 或 code==3 都表示表盘已在设备上（v1.5.150：真机装上了却报
     * code=3，说明 3 属 INSTALLED/重复安装一类的“已就位”成功语义，不能再判失败）。
     */
    public static boolean installSucceeded(int type, int code) {
        if (type == T_WATCH_FACE) return code == 2 || code == 3;
        return code == 0;
    }

    /** 安装结果码 → 可读说明，供日志展示。 */
    public static String installResultText(int type, int code) {
        if (type == T_WATCH_FACE) {
            switch (code) {
                case 2: return "安装成功（code=2）";
                case 3: return "已安装/重复安装，设备已有该表盘（code=3）";
                case 0: return "未知/默认结果（code=0）";
                case 1: return "安装失败（code=1）";
                default: return "其他结果（code=" + code + "）";
            }
        }
        return code == 0 ? "安装成功（code=0）"
                : code == 1 ? "安装失败（code=1）"
                : code == 2 ? "校验失败（code=2）" : "其他结果（code=" + code + "）";
    }

    /** PrepareStatus 数值 → 中文说明（文档 §3.2 + watchface/thirdparty 枚举）。 */
    public static String prepareStatusText(int status) {
        switch (status) {
            case 0: return "准备就绪（Ready）";
            case 1: return "设备繁忙，请重启设备后重试（Busy）";
            case 2: return "版本降级错误，表盘 ID 可能重复（Downgrade）";
            case 3: return "重复安装（Duplicated）";
            case 4: return "超出设备资源数量限制（ExceedQuantityLimit）";
            case 5: return "安装失败（Failed）";
            case 6: return "电量过低（LowBattery）";
            case 7: return "存储空间不足（LowStorage）";
            case 8: return "网络错误（NetworkError）";
            case 9: return "设备不支持该指令（OpNotSupport）";
            default: return "未知状态(" + status + ")";
        }
    }
}

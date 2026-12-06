package cn.b4qaq.simplefetchdroid.install;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import cn.b4qaq.simplefetchdroid.crypto.CryptoUtil;
import cn.b4qaq.simplefetchdroid.device.DeviceSession;
import cn.b4qaq.simplefetchdroid.proto.Wear;

/**
 * 资源安装编排：读文件 → 识别类型 → PrepareInstall → MassPrepare → Mass 传输 → 等安装结果。
 *
 * <p>快应用(.rpk/.bin[ZIP]) 与表盘(.face/.bin[非ZIP]) 共用流程；不安装固件。
 * 全程在调用方提供的后台线程执行，progress/log 回调切到 UI 线程由 InstallActivity 负责。
 */
public final class ResourceInstaller {

    private ResourceInstaller() {}

    public interface Callback {
        void log(String line);
        void progress(int percent);
        void done(boolean success, String message);
    }

    /** 识别结果：true=快应用，false=表盘。 */
    public static boolean isQuickApp(String name, byte[] data) {
        String n = name.toLowerCase();
        if (n.endsWith(".rpk")) return true;
        if (n.endsWith(".face")) return false;
        // .bin 或未知名：按内容识别，ZIP 头(PK)视为快应用
        return data.length >= 2 && data[0] == 'P' && data[1] == 'K';
    }

    /**
     * 执行安装。
     *
     * @param session  已认证的会话（内部会在后台线程调用其阻塞方法）
     * @param fileName 文件名（用于类型识别）
     * @param data     文件字节
     * @param callback    进度/日志/完成回调
     * @param abort       中止标志（可为 null）；置 true 时分片发送立即中断
     * @param sendDelayMs 分片间发包延时（毫秒，0 为不延时）
     */
    public static void install(DeviceSession session, String fileName, byte[] data,
                               Callback callback, AtomicBoolean abort, long sendDelayMs) {
        try {
            if (session == null || !session.isAuthed()) {
                callback.done(false, "未连接或未认证，请先连接设备并完成认证");
                return;
            }

            boolean quickApp = isQuickApp(fileName, data);
            String kind = quickApp ? "快应用" : "表盘";
            callback.log("检测到 " + fileName + " → " + kind + "（" + data.length + " 字节）");

            // 真实包名：.rpk 优先从 manifest.json 解析，兜底用清理后的文件名
            String packageName = quickApp ? resolvePackageName(fileName, data) : "";
            if (quickApp) callback.log("包名(package_name)=" + packageName);

            // 结果监听提前到传输之前（v1.5.39：避免结果包在传输期到达被丢弃）
            session.beginResultAwait();

            // 1) PrepareInstall
            byte[] preparePb = quickApp
                    ? Wear.buildPrepareInstallApp(packageName, 1L, data.length)
                    : Wear.buildPrepareInstallWatchFace(data.length);
            String[] diag = new String[1];
            int status = session.prepareInstall(preparePb,
                    quickApp ? InstallConsts.T_THIRDPARTY_APP : InstallConsts.T_WATCH_FACE,
                    quickApp ? InstallConsts.AID_PREPARE_INSTALL : InstallConsts.WF_PREPARE_INSTALL,
                    30000, diag);
            if (status < 0) {
                callback.done(false, "安装准备失败：" + (diag[0] == null ? "设备未响应" : diag[0]));
                return;
            }
            callback.log("准备状态=" + status + "（" + InstallConsts.prepareStatusText(status) + "）");
            if (status != 0) {
                callback.done(false, "设备未就绪：" + InstallConsts.prepareStatusText(status));
                return;
            }

            // 2) MassPrepare（拿 expected_slice_length）
            byte[] md5 = CryptoUtil.md5(data);
            byte[] massPb = Wear.buildMassPrepare(
                    quickApp ? InstallConsts.MASS_THIRDPARTY_APP : InstallConsts.MASS_WATCHFACE,
                    md5, data.length);
            // v1.5.142：15s→30s，与准备阶段超时对齐，避免设备较慢时误判超时
            int slice = session.massPrepare(massPb, 30000, diag);
            if (slice <= 0) {
                callback.done(false, "Mass 准备失败：" + (diag[0] == null ? "设备未响应" : diag[0]));
                return;
            }
            callback.log("Mass 分片长度=" + slice);

            // 3) Mass 传输：发送中只给一条汇总提示，进度只更新百分比，
            //    不再每片刷一行日志（避免数百行高频 setText 导致日志区显示异常）。
            callback.progress(5);
            final int[] totalRef = {0};
            callback.log("正在发送分片…");
            int parts = MassTransfer.send(data,
                    quickApp ? InstallConsts.MASS_THIRDPARTY_APP : InstallConsts.MASS_WATCHFACE,
                    slice,
                    session::sendMassBlock,
                    (cur, total) -> {
                        totalRef[0] = total;
                        int pct = 5 + (int) (85L * cur / Math.max(1, total));
                        callback.progress(pct); // 仅更新进度条/百分比，不打日志
                    },
                    abort, sendDelayMs);
            int expectedTotal = Math.max(totalRef[0], parts);
            // abort 置位且未覆盖全部片（或一片未发）才算中断；恰好发完仍视为正常完成
            boolean interrupted = abort != null && abort.get()
                    && !(totalRef[0] > 0 && parts >= totalRef[0]);
            if (interrupted) {
                // 用户停止导致分片中断：明确标记为错误/中断，并给出已发送数量
                callback.log("分片发送已中断，已发送 " + parts + "/" + expectedTotal + " 片（错误）");
                callback.done(false, "分片发送被中断：已发送 " + parts + "/" + expectedTotal + " 片");
                return;
            }
            callback.log("分片发送完成，共 " + parts + " 片，发送正常");

            // 4) 等设备回安装结果（快应用 30s / 表盘 20s）。
            //    v1.5.149：表盘同样会回安装结果码（F_WF_RESULT=7 / F_WF_RESULT_CODE=2），
            //    恢复结果识别，不再传完就当成完成。
            int resultType = quickApp ? InstallConsts.T_THIRDPARTY_APP : InstallConsts.T_WATCH_FACE;
            callback.progress(92);
            callback.log("文件已传输完成，等待设备确认安装结果…");
            int code = session.awaitInstallResult(quickApp ? 30000 : 20000, diag);
            if (code < 0) {
                // 传输完成但设备未回确认：不粗暴判失败，提示到设备自查
                callback.log("设备未回安装结果；" + (diag[0] == null ? "" : diag[0]));
                callback.done(false, "文件已传输完成，设备未回确认；请在设备上自查是否已安装。"
                        + (diag[0] == null ? "" : "\n" + diag[0]));
                return;
            }
            boolean ok = InstallConsts.installSucceeded(resultType, code);
            String resultText = InstallConsts.installResultText(resultType, code);
            callback.progress(100);
            callback.done(ok, (ok ? "✓ " : "✗ ") + resultText);
        } catch (Throwable t) {
            callback.done(false, "安装异常：" + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    /** 从 .rpk(zip) 内 manifest.json 解析 package 字段；失败则用文件名兜底。 */
    private static String resolvePackageName(String fileName, byte[] data) {
        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(data))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                String n = e.getName().toLowerCase();
                if (n.endsWith("manifest.json")) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int r;
                    while ((r = zis.read(buf)) > 0) bos.write(buf, 0, r);
                    String json = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                    String pkg = extractJsonString(json, "package");
                    if (pkg != null && !pkg.isEmpty()) return pkg;
                }
            }
        } catch (Exception ignored) {
        }
        // 兜底：去扩展名，保留合法包名字符
        String base = fileName.replaceAll("\\.[^.]+$", "");
        base = base.replaceAll("[^A-Za-z0-9_.]", "_");
        return base.isEmpty() ? "simplefetch.app" : base;
    }

    private static String extractJsonString(String json, String key) {
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) return null;
        i = json.indexOf(':', i + needle.length());
        if (i < 0) return null;
        int q1 = json.indexOf('"', i + 1);
        if (q1 < 0) return null;
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) return null;
        return json.substring(q1 + 1, q2);
    }
}

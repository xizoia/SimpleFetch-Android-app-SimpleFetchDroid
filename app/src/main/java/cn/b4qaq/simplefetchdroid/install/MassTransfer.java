package cn.b4qaq.simplefetchdroid.install;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.b4qaq.simplefetchdroid.crypto.CryptoUtil;

/**
 * Mass 大文件传输：把文件封装为 MassPacket（comp_data+data_type+md5+length+file_data+crc32），
 * 按设备期望分片长度切成块，每块加 blocks_num/resume_block 头，交 DeviceSession 经
 * CH_DATA 加密(AES-CTR)发送（v1.5.145 恢复 v1.5.43 正常版线格式）。
 *
 * <p>线格式见 astrobox-install-logic.md §6；blocks_num/resume_block 语义在 v1.5.40 真机校准。
 */
public final class MassTransfer {

    private MassTransfer() {}

    public interface ProgressCallback {
        void onProgress(int currentPart, int totalParts);
    }

    /** 发送回调：由调用方提供实际 BLE 发送（DeviceSession::sendMassBlock）。 */
    public interface BlockSender {
        void send(byte[] framedBlock);
    }

    /**
     * 封装 + 分片 + 发送整套流程。
     *
     * @param fileData         原始文件字节
     * @param dataType         MASS_WATCHFACE(16) / MASS_THIRDPARTY_APP(64)
     * @param expectedSliceLen 设备 prepare 响应里的 expected_slice_length（每片 body 最大长度）
     * @param sender           实际发送器
     * @param progress         进度回调（可为 null）
     * @param abort            中止标志（可为 null）；置 true 时立即停止后续分片，返回已发送数量
     * @param delayMs          每发一个分片后等待的毫秒数（0 表示不延时，用户可调，默认 10）
     * @return 实际发送的分片数
     */
    public static int send(byte[] fileData, int dataType, int expectedSliceLen,
                           BlockSender sender, ProgressCallback progress, AtomicBoolean abort,
                           long delayMs) {
        if (expectedSliceLen <= 6) throw new IllegalArgumentException("expected_slice_length 非法: " + expectedSliceLen);

        byte[] md5 = CryptoUtil.md5(fileData);
        byte[] packet = wrap(fileData, dataType, md5);
        // MiWearPacket Body = Channel(1)|Op(1)|blocks_num(2)|resume_block(2)|MassFragment
        int fragmentMax = expectedSliceLen - 6;
        int totalParts = (packet.length + fragmentMax - 1) / fragmentMax;
        if (totalParts <= 0) totalParts = 1;

        int sent = 0;
        int offset = 0;
        while (offset < packet.length) {
            // 用户停止安装：立即中断分片循环，返回已发送数量（由调用方判定为中断/错误）
            if (abort != null && abort.get()) break;
            int len = Math.min(fragmentMax, packet.length - offset);
            byte[] fragment = new byte[len];
            System.arraycopy(packet, offset, fragment, 0, len);

            ByteArrayOutputStream block = new ByteArrayOutputStream(6 + len);
            writeLe16(block, totalParts);      // blocks_num = 总片数（v1.5.40 校准）
            writeLe16(block, sent + 1);        // resume_block = 当前片序号，1-based（v1.5.40 校准）
            block.write(fragment, 0, len);

            // v1.5.145：恢复 v1.5.43 正常版——这里只传「裸块」
            // (blocks_num|resume_block|MassFragment)，由 DeviceSession 用 encKey 做
            // AES-CTR 加密并封装为 encodeDataEncrypted(CH_DATA) 帧。
            // 旧版错误地在此用 encodeDataPlain 发明文，设备期望加密 Mass 数据故丢弃。
            sender.send(block.toByteArray());
            sent++;
            offset += len;
            if (progress != null) progress.onProgress(sent, totalParts);

            // 分片间延时：放慢发包节奏，避免设备缓冲处理不过来（v1.5.150 用户可调，默认 10ms）。
            // 分段 sleep 以便停止时 abort 能快速中断，不必等满 delayMs。
            if (delayMs > 0 && offset < packet.length && !sleepWithAbort(delayMs, abort)) {
                break; // 延时中被中止
            }
        }
        return sent;
    }

    /** 分段睡眠，返回 false 表示期间被 abort 中止。 */
    private static boolean sleepWithAbort(long delayMs, AtomicBoolean abort) {
        long end = System.currentTimeMillis() + delayMs;
        while (System.currentTimeMillis() < end) {
            if (abort != null && abort.get()) return false;
            try {
                Thread.sleep(Math.min(5L, Math.max(1L, end - System.currentTimeMillis())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return abort == null || !abort.get();
    }

    /** MassPacket 内部封装：comp_data(1) + data_type(1) + md5(16) + length(4 LE) + file_data + crc32(4 LE)。 */
    private static byte[] wrap(byte[] fileData, int dataType, byte[] md5) {
        ByteArrayOutputStream w = new ByteArrayOutputStream(fileData.length + 26);
        w.write(0x00);                 // comp_data：不压缩
        w.write(dataType & 0xff);      // MassDataType
        w.write(md5, 0, 16);           // MD5
        writeLe32(w, fileData.length); // length（小端）
        w.write(fileData, 0, fileData.length);
        // crc32 对前面所有字节（comp_data..file_data），little-endian 写出
        byte[] head = w.toByteArray();
        writeLe32(w, CryptoUtil.crc32(head));
        return w.toByteArray();
    }

    private static void writeLe16(ByteArrayOutputStream w, int v) {
        w.write(v & 0xff);
        w.write((v >>> 8) & 0xff);
    }

    private static void writeLe32(ByteArrayOutputStream w, long v) {
        w.write((int) (v & 0xff));
        w.write((int) ((v >>> 8) & 0xff));
        w.write((int) ((v >>> 16) & 0xff));
        w.write((int) ((v >>> 24) & 0xff));
    }
}

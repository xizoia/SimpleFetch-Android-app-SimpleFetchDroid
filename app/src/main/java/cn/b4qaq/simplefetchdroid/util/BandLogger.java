package cn.b4qaq.simplefetchdroid.util;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 手环日志记录器：把与手环 / 手表的通信事件（连接、会话、认证、快应用列表、
 * 设备信息、SF 桥接的 HTTP 请求 / 响应、SSE、错误等）追加写入持久化文件，
 * 供「日志」页「读取手环日志」读取与保存。
 *
 * 写入在单线程后台执行，避免阻塞 UI；文件超过阈值时自动截断保留尾部，防止无限增长。
 */
public final class BandLogger {

    /** 单文件上限（约 1MB），超出后仅保留尾部。 */
    private static final long MAX_BYTES = 1024 * 1024;
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private BandLogger() {}

    /** 手环日志文件（外部私有，无需存储权限）。 */
    public static File file(Context ctx) {
        File dir = new File(ctx.getExternalFilesDir(null), "bandlog");
        dir.mkdirs();
        return new File(dir, "band_log.txt");
    }

    /** 记录一行手环日志（自动加时间戳，后台写入）。 */
    public static void record(Context ctx, String line) {
        if (line == null || line.isEmpty()) return;
        final String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        final File f = file(ctx);
        EXECUTOR.execute(() -> {
            try {
                if (f.length() > MAX_BYTES) trim(ctx);
                try (FileWriter w = new FileWriter(f, true)) {
                    w.write(ts + "  " + line + "\n");
                }
            } catch (IOException ignore) {
                // 日志记录失败不应影响主流程
            }
        });
    }

    /** 清空手环日志文件（仅清空持久化记录；后台写入，不抛异常）。 */
    public static void clear(Context ctx) {
        final File f = file(ctx);
        EXECUTOR.execute(() -> {
            try {
                try (FileWriter w = new FileWriter(f, false)) {
                    w.write("");
                }
            } catch (IOException ignore) {
                // 清空失败不应影响主流程
            }
        });
    }

    /** 读取手环日志全文（无记录返回空字符串）。 */
    public static String read(Context ctx) {
        File f = file(ctx);
        if (!f.exists() || f.length() == 0) return "";
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (IOException e) {
            return "读取失败: " + e.getMessage() + "\n";
        }
    }

    /** 超过上限时仅保留尾部（约 800KB）。 */
    private static void trim(Context ctx) throws IOException {
        File f = file(ctx);
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
                // 超过 800KB 后丢弃头部，只保留新内容
                if (sb.length() > 800 * 1024) {
                    sb.delete(0, sb.indexOf("\n") + 1);
                }
            }
            try (FileWriter w = new FileWriter(f, false)) {
                w.write(sb.toString());
            }
        }
    }
}

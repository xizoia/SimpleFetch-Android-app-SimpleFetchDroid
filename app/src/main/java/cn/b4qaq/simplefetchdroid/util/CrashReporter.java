package cn.b4qaq.simplefetchdroid.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 全局未捕获异常捕获器：进程内任意线程崩溃时，把堆栈 + 设备信息写入
 * {@code getExternalFilesDir(null)/crash/} 下带时间戳的文件，供「日志」页读取。
 * 写入后仍调用系统默认处理器，保证崩溃对话框 / 进程退出行为不变。
 */
public final class CrashReporter {

    private static volatile boolean installed = false;

    /** 记录「上次崩溃」摘要的私有偏好（与 Prefs 分离，避免污染业务配置）。 */
    private static final String PREF_NAME = "sfd_crash_state";
    private static final String KEY_LAST = "last_crash";
    private static final String KEY_REASON = "last_reason";

    private CrashReporter() {}

    /** 安装全局崩溃捕获（幂等，多次调用只生效一次）。 */
    public static void install(Context ctx) {
        if (installed) return;
        installed = true;
        final Thread.UncaughtExceptionHandler def = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                writeCrash(ctx, throwable);
            } catch (Throwable ignore) {
                // 写入失败不应影响崩溃流程
            }
            if (def != null) {
                def.uncaughtException(thread, throwable);
            } else {
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        });
    }

    /** 崩溃日志目录（外部私有，无需存储权限，用户可通过「日志」页读取 / 保存）。 */
    public static File crashDir(Context ctx) {
        File dir = new File(ctx.getExternalFilesDir(null), "crash");
        dir.mkdirs();
        return dir;
    }

    /** 删除全部闪退日志文件（供「日志」页「清空所有日志」调用）。 */
    public static void clearAll(Context ctx) {
        File dir = crashDir(ctx);
        File[] files = dir.listFiles((d, name) -> name.startsWith("crash_") && name.endsWith(".log"));
        if (files != null) {
            for (File f : files) {
                try { f.delete(); } catch (Exception ignored) {}
            }
        }
    }

    private static void writeCrash(Context ctx, Throwable e) throws Exception {
        File dir = crashDir(ctx);
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File file = new File(dir, "crash_" + ts + ".log");

        StringBuilder sb = new StringBuilder();
        sb.append("==== Crash @ ").append(ts).append(" ====\n");
        sb.append("App    : ").append(ctx.getPackageName()).append("\n");
        sb.append("Device : ").append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n");
        sb.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" / API ").append(Build.VERSION.SDK_INT).append('\n');
        sb.append("Thread : ").append(threadName(e)).append('\n');
        sb.append("Error  : ").append(e == null ? "null" : e.toString()).append("\n\n");
        sb.append("Stack:\n");
        if (e != null) {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            sb.append(sw);
        }
        sb.append("\n");

        try (FileWriter w = new FileWriter(file, true)) {
            w.write(sb.toString());
        }

        // 记录本次崩溃摘要，供下次启动弹「上次异常退出」提醒
        saveLastCrash(ctx, ts, e);
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    /** 崩溃时写入摘要（异常类型 + 位置），下次启动读取后清除。 */
    private static void saveLastCrash(Context ctx, String ts, Throwable e) {
        try {
            String type = e == null ? "未知异常" : e.getClass().getSimpleName();
            String msg = e == null ? "" : e.getMessage();
            String where = "";
            if (e != null && e.getStackTrace().length > 0) {
                StackTraceElement top = e.getStackTrace()[0];
                where = top.getClassName() + "." + top.getMethodName()
                        + "(" + top.getFileName() + ":" + top.getLineNumber() + ")";
            }
            StringBuilder reason = new StringBuilder();
            reason.append(type).append('\n');
            if (msg != null && !msg.isEmpty()) reason.append(msg).append('\n');
            if (!where.isEmpty()) reason.append("位置：").append(where);
            sp(ctx).edit()
                    .putString(KEY_LAST, "崩溃时间：" + ts + "\n" + reason)
                    .putString(KEY_REASON, type)
                    .commit();   // 崩溃流程必须用 commit 确保落盘
        } catch (Throwable ignore) {}
    }

    /** 读取并清除上次崩溃摘要；返回 null 表示上次正常运行退出。 */
    public static String consumeLastCrash(Context ctx) {
        SharedPreferences p = sp(ctx);
        String last = p.getString(KEY_LAST, null);
        if (last != null) {
            p.edit().remove(KEY_LAST).remove(KEY_REASON).apply();
        }
        return last;
    }

    /** 仅查询是否存在上次崩溃（不清除）。 */
    public static boolean hasLastCrash(Context ctx) {
        return sp(ctx).getString(KEY_LAST, null) != null;
    }

    private static String threadName(Throwable e) {
        if (e == null) return "?";
        for (StackTraceElement ste : e.getStackTrace()) {
            if (ste.getClassName().contains("Looper")
                    || ste.getClassName().contains("Handler")
                    || ste.getMethodName().equals("run")) {
                return "main/ui";
            }
        }
        return "thread";
    }
}

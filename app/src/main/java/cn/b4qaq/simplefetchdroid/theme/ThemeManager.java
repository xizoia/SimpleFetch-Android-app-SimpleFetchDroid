package cn.b4qaq.simplefetchdroid.theme;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import cn.b4qaq.simplefetchdroid.R;
import cn.b4qaq.simplefetchdroid.store.Prefs;

/**
 * 主题背景管理：根据设置将根视图背景设为「纯色」或「自定义背景图（用户选择的图片）」。
 *
 * <p>自定义背景流程：解码应用私有目录中的图片文件 → 按模糊强度降采样 → 栈模糊 → 叠加压暗半透明黑层
 * → 生成可平铺填充的 BitmapDrawable。任何一步失败（未选图/文件失效/内存不足）都返回 null，
 * 由 {@link #applyBackground} 回退到纯色（当前版本主题）。
 *
 * <p>图片在选中时已由设置页复制到应用私有目录（getFilesDir 下），因此读取时不依赖任何外部
 * URI 授权，跨 Activity / 重启后均可稳定读取。
 *
 * <p>性能：解码 + 模糊 + 压暗较重，若在 UI 线程执行会导致卡顿。因此 {@link #applyBackground}
 * 在缓存未命中时把工作丢到后台线程，生成完成后再切回主线程设置背景；同时保留以
 * mode:blur:dim:path:size:mtime 为键的缓存，图片与参数不变时不重复计算，且同步命中缓存时零开销。
 */
public final class ThemeManager {

    private static final String TAG = "SFD.Theme";

    public static final String MODE_SOLID = "solid";
    public static final String MODE_CUSTOM = "custom";

    /** 自定义背景工作分辨率（长边像素），兼顾模糊效果与性能。 */
    private static final int WORK_LONG_SIDE = 640;

    private static String sCacheKey;
    private static Drawable sCacheDrawable;

    /**
     * 返回缓存背景的一个独立副本。必须给每个 View 用副本而不是共享 sCacheDrawable 本身：
     * Drawable.setBackground() 会调用 drawable.setCallback(view)，多个 View 共享同一实例时，
     * 后设置的 View（如设置页 settingsView）会把先前 View（如主页 root）的 callback 顶掉，
     * 导致主页背景在切页后停止重绘、底栏半透明面板下露出 window 深色 → 底部黑条。
     * getConstantState().newDrawable() 共享同一 Bitmap（省内存），但各副本持有独立 callback/bounds。
     */
    private static Drawable newBgDrawable() {
        if (sCacheDrawable == null) return null;
        android.graphics.drawable.Drawable.ConstantState cs = sCacheDrawable.getConstantState();
        Drawable d = cs != null ? cs.newDrawable() : sCacheDrawable;
        // 继承原图的 bounds 与级别，避免新副本尺寸为 0 时首帧不绘制
        d.setBounds(sCacheDrawable.getBounds());
        d.setLevel(sCacheDrawable.getLevel());
        return d;
    }

    /** 正在后台生成中的 key -> 等待该背景就绪的视图列表（弱引用，避免泄漏）。 */
    private static final Map<String, List<WeakReference<View>>> sPending = new HashMap<>();
    private static final Object sLock = new Object();
    private static final Handler sMain = new Handler(Looper.getMainLooper());

    private ThemeManager() {}

    /**
     * 将主题背景应用到根视图。
     * <ul>
     *   <li>纯色模式或未选图：直接回退纯色（同步，无额外开销）。</li>
     *   <li>自定义图且命中缓存：同步应用，零开销、不闪烁。</li>
     *   <li>自定义图且未命中：后台线程生成，生成期间保持当前背景，完成后切回主线程设置（不卡顿）。</li>
     * </ul>
     */
    public static void applyBackground(Context ctx, View root) {
        if (root == null) return;
        Prefs p = new Prefs(ctx);
        String mode = p.getThemeMode();
        if (MODE_CUSTOM.equals(mode)) {
            String path = p.getThemeImagePath();
            if (!path.isEmpty()) {
                File f = new File(path);
                int blur = p.getThemeBlur(), dim = p.getThemeDim();
                String viewTag;
                try {
                    int vid = root.getId();
                    viewTag = (vid == android.view.View.NO_ID) ? "no-id"
                            : root.getResources().getResourceEntryName(vid);
                } catch (Exception ignored) {
                    // 动态生成或无效的 id 无法反查资源名，日志降级为十六进制，绝不影响页面
                    viewTag = "view#" + Integer.toHexString(root.getId());
                }
                Log.i(TAG, "applyBackground view=" + viewTag
                        + " mode=custom path=" + path
                        + " exists=" + f.exists() + " len=" + f.length()
                        + " blur=" + blur + " dim=" + dim);
                String key = buildKey(path, blur, dim);
                // 同步命中缓存：直接应用，避免任何额外计算
                synchronized (sLock) {
                    if (key.equals(sCacheKey) && sCacheDrawable != null) {
                        root.setBackground(newBgDrawable());
                        Log.i(TAG, "applyBackground: cache hit, applied");
                        return;
                    }
                }
                // 未命中：交给后台线程生成（保持当前背景，不闪纯色）
                requestAsync(ctx, root, path, blur, dim, key);
                return;
            }
            Log.i(TAG, "applyBackground: mode=custom but image path empty -> solid");
        } else {
            Log.i(TAG, "applyBackground: mode=" + mode + " -> solid");
        }
        root.setBackgroundColor(ctx.getResources().getColor(R.color.md_surface));
    }

    /** 提交一次后台生成任务；同一 key 只跑一个线程，其余视图登记为等待者。 */
    private static void requestAsync(Context ctx, View root, String path,
                                     int blur, int dim, String key) {
        synchronized (sLock) {
            List<WeakReference<View>> list = sPending.get(key);
            boolean first = (list == null);
            if (list == null) {
                list = new ArrayList<>();
                sPending.put(key, list);
            }
            list.add(new WeakReference<>(root));
            // 生成已完成（与后台线程的竞态）：直接应用并清理
            if (key.equals(sCacheKey) && sCacheDrawable != null) {
                root.setBackground(newBgDrawable());
                sPending.remove(key);
                return;
            }
            if (!first) return; // 已有线程在生成同一参数，仅登记等待
        }
        new Thread(() -> {
            Log.i(TAG, "bg thread: start building, key=" + key);
            Drawable d = buildCustom(ctx, path, blur, dim);
            Log.i(TAG, "bg thread: build finished, ok=" + (d != null));
            synchronized (sLock) {
                if (d != null) {
                    sCacheKey = key;
                    sCacheDrawable = d;
                }
                List<WeakReference<View>> waiting = sPending.remove(key);
                if (waiting != null && d != null) {
                    final Drawable fd = d;
                    sMain.post(() -> {
                        int n = 0;
                        for (WeakReference<View> wr : waiting) {
                            View v = wr.get();
                            if (v != null) {
                                // 每个 View 用独立副本，避免多 View 共享同一 Drawable 抢 callback
                                android.graphics.drawable.Drawable.ConstantState cs = fd.getConstantState();
                                v.setBackground(cs != null ? cs.newDrawable() : fd);
                                n++;
                            }
                        }
                        Log.i(TAG, "bg thread: applied async drawable to " + n + " view(s)");
                    });
                }
            }
        }, "theme-bg-gen").start();
    }

    /**
     * 当前是否正以自定义图片作为背景（已选图且文件存在）。供 UI 提示使用。
     */
    public static boolean hasCustomImage(Context ctx) {
        Prefs p = new Prefs(ctx);
        if (!MODE_CUSTOM.equals(p.getThemeMode())) return false;
        String path = p.getThemeImagePath();
        if (path.isEmpty()) return false;
        File f = new File(path);
        return f.exists() && f.length() > 0;
    }

    /**
     * 解码自定义背景图为缩略 Bitmap（不叠加模糊/压暗），用于设置页预览。失败返回 null。
     */
    public static Bitmap decodeCustomBitmap(Context ctx, String path, int maxDim) {
        if (path == null || path.isEmpty()) return null;
        try {
            return decodeFile(path, maxDim);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Drawable buildCustom(Context ctx, String path, int blur, int dim) {
        blur = clamp(blur, 0, 100);
        dim = clamp(dim, 0, 100);

        File f = new File(path);
        if (!f.exists() || f.length() <= 0) {
            Log.w(TAG, "buildCustom: file missing or empty: " + path);
            return null;
        }

        // 文件大小 + 修改时间纳入缓存键，图片被替换后立即失效重算
        String key = buildKey(path, blur, dim);
        synchronized (sLock) {
            if (key.equals(sCacheKey) && sCacheDrawable != null) {
                return sCacheDrawable;
            }
        }

        try {
            Bitmap bmp = decodeFile(path, WORK_LONG_SIDE);
            if (bmp == null) {
                Log.w(TAG, "buildCustom: decodeFile returned null");
                return null;
            }
            Log.i(TAG, "buildCustom: decoded " + bmp.getWidth() + "x" + bmp.getHeight());

            // 模糊越强，目标分辨率越低（配合放大形成更强模糊效果）
            float ratio = blur / 100f;
            int longSide = (int) (WORK_LONG_SIDE * (1f - ratio * 0.8f));
            longSide = clamp(longSide, 48, WORK_LONG_SIDE);
            bmp = scaleToLongSide(bmp, longSide);
            if (bmp == null) return null;

            if (blur > 0) {
                bmp = stackBlur(bmp, clamp((int) (ratio * 12), 1, 16));
            }
            if (dim > 0) {
                Canvas c = new Canvas(bmp);
                c.drawColor(Color.argb((int) (dim / 100f * 255), 0, 0, 0), PorterDuff.Mode.SRC_OVER);
            }

            BitmapDrawable dd = new BitmapDrawable(ctx.getResources(), bmp);
            dd.setGravity(Gravity.FILL);
            dd.setFilterBitmap(true);
            dd.setDither(true);

            synchronized (sLock) {
                sCacheKey = key;
                sCacheDrawable = dd;
            }
            return dd;
        } catch (Throwable t) {
            Log.w(TAG, "buildCustom failed", t);
            return null;
        }
    }

    /** 缓存键：参数 + 文件路径 + 文件大小 + 修改时间（替换图片即失效）。 */
    private static String buildKey(String path, int blur, int dim) {
        File f = new File(path);
        return "custom:" + blur + ":" + dim + ":" + path + ":" + f.length() + ":" + f.lastModified();
    }

    /** 从文件路径解码位图，按 maxDim 长边做 inSampleSize 降采样；失败返回 null。 */
    private static Bitmap decodeFile(String path, int maxDim) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            int ow = bounds.outWidth, oh = bounds.outHeight;
            if (ow <= 0 || oh <= 0) return null;

            int inSample = 1;
            while (Math.max(ow, oh) / (inSample * 2) > maxDim) inSample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = inSample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(path, opts);
        } catch (Throwable t) {
            Log.w(TAG, "decodeFile failed: " + path, t);
            return null;
        }
    }

    /** 等比缩放位图到指定长边；已满足则原样返回。 */
    private static Bitmap scaleToLongSide(Bitmap src, int longSide) {
        if (src == null) return null;
        int w = src.getWidth(), h = src.getHeight();
        int longSrc = Math.max(w, h);
        if (longSrc <= longSide) return src;
        float s = longSide / (float) longSrc;
        int nw = Math.max(1, Math.round(w * s));
        int nh = Math.max(1, Math.round(h * s));
        try {
            return Bitmap.createScaledBitmap(src, nw, nh, true);
        } catch (Throwable t) {
            return src;
        }
    }

    /**
     * 栈模糊（StackBlur，Mario Klingemann，公有领域）的 Java 移植：
     * 对小幅位图做高斯近似模糊，速度远快于逐像素卷积，适合做背景模糊。
     */
    private static Bitmap stackBlur(Bitmap src, int radius) {
        if (radius < 1) return src;
        Bitmap bitmap = src.copy(Bitmap.Config.ARGB_8888, true);
        if (bitmap == null) return src;
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        int[] pix = new int[w * h];
        bitmap.getPixels(pix, 0, w, 0, 0, w, h);

        int wm = w - 1;
        int hm = h - 1;
        int wh = w * h;
        int div = radius + radius + 1;
        int r1 = radius + 1;
        int[] vmin = new int[Math.max(w, h)];
        int divsum = (div + 1) >> 1;
        divsum *= divsum;
        int[] dv = new int[256 * divsum];
        for (int i = 0; i < 256 * divsum; i++) dv[i] = (i / divsum);

        int[][] stack = new int[div][3];
        int rsum, gsum, bsum, x, y, i, p, yp, yi, yw;
        int stackpointer, stackstart;
        int[] sir;
        int rbs;
        int routsum, goutsum, boutsum;
        int rinsum, ginsum, binsum;

        // ---------- 水平方向 ----------
        yw = 0;
        yi = 0;
        for (y = 0; y < h; y++) {
            rinsum = ginsum = binsum = routsum = goutsum = boutsum = rsum = gsum = bsum = 0;
            for (i = -radius; i <= radius; i++) {
                p = pix[yi + Math.min(wm, Math.max(i, 0))];
                sir = stack[i + radius];
                sir[0] = (p & 0xff0000) >> 16;
                sir[1] = (p & 0x00ff00) >> 8;
                sir[2] = (p & 0x0000ff);
                rbs = r1 - Math.abs(i);
                rsum += sir[0] * rbs;
                gsum += sir[1] * rbs;
                bsum += sir[2] * rbs;
                if (i > 0) {
                    rinsum += sir[0]; ginsum += sir[1]; binsum += sir[2];
                } else {
                    routsum += sir[0]; goutsum += sir[1]; boutsum += sir[2];
                }
            }
            stackpointer = radius;
            for (x = 0; x < w; x++) {
                pix[yi] = (0xff000000 & pix[yi]) | (dv[rsum] << 16) | (dv[gsum] << 8) | dv[bsum];
                rsum -= routsum;
                gsum -= goutsum;
                bsum -= boutsum;
                stackstart = stackpointer - radius + div;
                sir = stack[stackstart % div];
                routsum -= sir[0];
                goutsum -= sir[1];
                boutsum -= sir[2];
                if (y == 0) vmin[x] = Math.min(x + r1, wm);
                p = pix[yw + vmin[x]];
                sir[0] = (p & 0xff0000) >> 16;
                sir[1] = (p & 0x00ff00) >> 8;
                sir[2] = (p & 0x0000ff);
                rinsum += sir[0];
                ginsum += sir[1];
                binsum += sir[2];
                rsum += rinsum;
                gsum += ginsum;
                bsum += binsum;
                stackpointer = (stackpointer + 1) % div;
                sir = stack[stackpointer % div];
                routsum += sir[0];
                goutsum += sir[1];
                boutsum += sir[2];
                rinsum -= sir[0];
                ginsum -= sir[1];
                binsum -= sir[2];
                yi++;
            }
            yw += w;
        }

        // ---------- 垂直方向 ----------
        for (x = 0; x < w; x++) {
            rinsum = ginsum = binsum = routsum = goutsum = boutsum = rsum = gsum = bsum = 0;
            yp = -radius * w;
            for (i = -radius; i <= radius; i++) {
                yi = Math.max(0, yp) + x;
                sir = stack[i + radius];
                sir[0] = (pix[yi] & 0xff0000) >> 16;
                sir[1] = (pix[yi] & 0x00ff00) >> 8;
                sir[2] = (pix[yi] & 0x0000ff);
                rbs = r1 - Math.abs(i);
                rsum += sir[0] * rbs;
                gsum += sir[1] * rbs;
                bsum += sir[2] * rbs;
                if (i > 0) {
                    rinsum += sir[0]; ginsum += sir[1]; binsum += sir[2];
                } else {
                    routsum += sir[0]; goutsum += sir[1]; boutsum += sir[2];
                }
                if (i < hm) yp += w;
            }
            yi = x;
            stackpointer = radius;
            for (y = 0; y < h; y++) {
                pix[yi] = (0xff000000 & pix[yi]) | (dv[rsum] << 16) | (dv[gsum] << 8) | dv[bsum];
                rsum -= routsum;
                gsum -= goutsum;
                bsum -= boutsum;
                stackstart = stackpointer - radius + div;
                sir = stack[stackstart % div];
                routsum -= sir[0];
                goutsum -= sir[1];
                boutsum -= sir[2];
                if (x == 0) vmin[y] = Math.min(y + r1, hm) * w;
                p = x + vmin[y];
                sir[0] = (pix[p] & 0xff0000) >> 16;
                sir[1] = (pix[p] & 0x00ff00) >> 8;
                sir[2] = (pix[p] & 0x0000ff);
                rinsum += sir[0];
                ginsum += sir[1];
                binsum += sir[2];
                rsum += rinsum;
                gsum += ginsum;
                bsum += binsum;
                stackpointer = (stackpointer + 1) % div;
                sir = stack[stackpointer % div];
                routsum += sir[0];
                goutsum += sir[1];
                boutsum += sir[2];
                rinsum -= sir[0];
                ginsum -= sir[1];
                binsum -= sir[2];
                yi += w;
            }
        }

        bitmap.setPixels(pix, 0, w, 0, 0, w, h);
        return bitmap;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 倾斜几何纯色背板：深色对角渐变，模拟磨砂模糊背景（主页与设置页共用）。 */
    public static android.graphics.drawable.Drawable createObliqueBackdrop(android.content.Context ctx) {
        return new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF15151F, 0xFF0A0A0F});
    }
}

package cn.b4qaq.simplefetchdroid.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * 背景图裁剪视图：展示待裁剪图片，叠加可拖动/缩放的选框。
 * <ul>
 *   <li>拖动选框内部：移动选区；拖动四角：调整选区大小。</li>
 *   <li>ratio &gt; 0 时锁定宽高比（如屏幕比例），0 为自由比例。</li>
 *   <li>选区外半透明压暗，四角绘制 L 形手柄。</li>
 * </ul>
 */
public class CropView extends View {

    /** 四角编号。 */
    private static final int CORNER_TL = 0, CORNER_TR = 1, CORNER_BL = 2, CORNER_BR = 3;

    private Bitmap bmp;
    /** 宽高比 w/h；0 = 自由。 */
    private float ratio = 0f;

    private final RectF imageRect = new RectF(); // 图片适配后的绘制区域
    private final RectF crop = new RectF();      // 当前选区（视图坐标）

    private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float minSize = 80f;   // 选区最小边长（px）
    private float cornerHit = 48f; // 角手柄触摸半径（px）
    private float cornerLen = 24f; // 角手柄线长（px）

    private boolean moving = false;
    private int dragCorner = -1;
    private float lastX, lastY;

    public CropView(Context c) { this(c, null); }

    public CropView(Context c, AttributeSet a) {
        super(c, a);
        float d = c.getResources().getDisplayMetrics().density;
        minSize = 60 * d;
        cornerHit = 28 * d;
        cornerLen = 18 * d;

        dimPaint.setColor(0x99000000);
        framePaint.setStyle(Paint.Style.STROKE);
        framePaint.setStrokeWidth(2 * d);
        framePaint.setColor(0xFFFFFFFF);
        cornerPaint.setStyle(Paint.Style.STROKE);
        cornerPaint.setStrokeWidth(4 * d);
        cornerPaint.setColor(0xFFFFFFFF);
        cornerPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    /** 设置待裁剪图片与初始比例；视图尺寸未就绪时延后到 onSizeChanged 初始化。 */
    public void setBitmap(Bitmap b, float ratio) {
        bmp = b;
        this.ratio = ratio;
        init();
    }

    /** 切换比例（>0 锁定，0 自由），围绕选区中心调整。 */
    public void setRatio(float r) {
        ratio = r;
        if (bmp == null || imageRect.isEmpty()) return;
        if (ratio > 0) {
            float cx = crop.centerX(), cy = crop.centerY();
            float w = crop.width(), h = crop.height();
            if (w / ratio > h) w = h * ratio; else h = w / ratio;
            if (w > imageRect.width()) { w = imageRect.width(); h = w / ratio; }
            if (h > imageRect.height()) { h = imageRect.height(); w = h * ratio; }
            crop.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
            clampCrop();
        }
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        init();
    }

    /** 计算图片适配区域并初始化选区（最大内接、居中）。 */
    private void init() {
        if (bmp == null || getWidth() == 0 || getHeight() == 0) return;
        float s = Math.min(getWidth() / (float) bmp.getWidth(),
                getHeight() / (float) bmp.getHeight());
        float w = bmp.getWidth() * s, h = bmp.getHeight() * s;
        imageRect.set((getWidth() - w) / 2f, (getHeight() - h) / 2f,
                (getWidth() + w) / 2f, (getHeight() + h) / 2f);
        initCrop();
        invalidate();
    }

    private void initCrop() {
        float w = imageRect.width(), h = imageRect.height();
        if (ratio > 0) {
            if (w / ratio > h) w = h * ratio; else h = w / ratio;
        }
        crop.set(imageRect.centerX() - w / 2, imageRect.centerY() - h / 2,
                imageRect.centerX() + w / 2, imageRect.centerY() + h / 2);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bmp == null) return;
        canvas.drawBitmap(bmp, null, imageRect, null);

        // 选区外压暗：上下左右四块
        canvas.drawRect(0, 0, getWidth(), crop.top, dimPaint);
        canvas.drawRect(0, crop.bottom, getWidth(), getHeight(), dimPaint);
        canvas.drawRect(0, crop.top, crop.left, crop.bottom, dimPaint);
        canvas.drawRect(crop.right, crop.top, getWidth(), crop.bottom, dimPaint);

        canvas.drawRect(crop, framePaint);

        // 四角 L 形手柄
        float l = crop.left, t = crop.top, r = crop.right, b = crop.bottom, n = cornerLen;
        canvas.drawLine(l, t, l + n, t, cornerPaint);
        canvas.drawLine(l, t, l, t + n, cornerPaint);
        canvas.drawLine(r, t, r - n, t, cornerPaint);
        canvas.drawLine(r, t, r, t + n, cornerPaint);
        canvas.drawLine(l, b, l + n, b, cornerPaint);
        canvas.drawLine(l, b, l, b - n, cornerPaint);
        canvas.drawLine(r, b, r - n, b, cornerPaint);
        canvas.drawLine(r, b, r, b - n, cornerPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (bmp == null) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX();
                lastY = e.getY();
                dragCorner = hitCorner(lastX, lastY);
                moving = dragCorner < 0 && crop.contains(lastX, lastY);
                if (!moving && dragCorner < 0) {
                    // 点到选框边也允许移动
                    RectF expand = new RectF(crop);
                    expand.inset(-cornerHit, -cornerHit);
                    moving = expand.contains(lastX, lastY);
                }
                return moving || dragCorner >= 0;
            case MotionEvent.ACTION_MOVE:
                if (dragCorner >= 0) {
                    applyResize(e.getX(), e.getY());
                } else if (moving) {
                    crop.offset(e.getX() - lastX, e.getY() - lastY);
                    clampCrop();
                    invalidate();
                }
                lastX = e.getX();
                lastY = e.getY();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                moving = false;
                dragCorner = -1;
                return true;
            default:
                return false;
        }
    }

    private int hitCorner(float x, float y) {
        float[] xs = {crop.left, crop.right, crop.left, crop.right};
        float[] ys = {crop.top, crop.top, crop.bottom, crop.bottom};
        for (int i = 0; i < 4; i++) {
            float dx = x - xs[i], dy = y - ys[i];
            if (dx * dx + dy * dy <= cornerHit * cornerHit) return i;
        }
        return -1;
    }

    /** 拖动角手柄：对角为锚点缩放选区（比例锁定时同步宽高）。 */
    private void applyResize(float x, float y) {
        // 锚点 = 对角；anchorLeft/anchorTop 描述锚点位于选区左/上侧
        boolean anchorLeft = (dragCorner == CORNER_TR || dragCorner == CORNER_BR);
        boolean anchorTop = (dragCorner == CORNER_BL || dragCorner == CORNER_BR);
        float anchorX = anchorLeft ? crop.left : crop.right;
        float anchorY = anchorTop ? crop.top : crop.bottom;

        float nx = clamp(x, imageRect.left, imageRect.right);
        float ny = clamp(y, imageRect.top, imageRect.bottom);
        float w = Math.abs(nx - anchorX), h = Math.abs(ny - anchorY);

        if (ratio > 0) {
            if (w / ratio > h) h = w / ratio; else w = h * ratio;
            float maxW = Math.min(anchorX - imageRect.left, imageRect.right - anchorX);
            float maxH = Math.min(anchorY - imageRect.top, imageRect.bottom - anchorY);
            if (w > maxW) { w = maxW; h = w / ratio; }
            if (h > maxH) { h = maxH; w = h * ratio; }
        }
        if (w < minSize) { w = minSize; if (ratio > 0) h = w / ratio; }
        if (h < minSize) { h = minSize; if (ratio > 0) w = h * ratio; }

        float left = anchorLeft ? anchorX : anchorX - w;
        float top = anchorTop ? anchorY : anchorY - h;
        crop.set(left, top, left + w, top + h);
        clampCrop();
        invalidate();
    }

    private void clampCrop() {
        if (crop.left < imageRect.left) crop.offset(imageRect.left - crop.left, 0);
        if (crop.right > imageRect.right) crop.offset(imageRect.right - crop.right, 0);
        if (crop.top < imageRect.top) crop.offset(0, imageRect.top - crop.top);
        if (crop.bottom > imageRect.bottom) crop.offset(0, imageRect.bottom - crop.bottom);
    }

    /** 按当前选区从源图裁出 Bitmap（坐标映射回位图像素）。 */
    public Bitmap getCropBitmap() {
        if (bmp == null || crop.isEmpty() || imageRect.isEmpty()) return null;
        float s = bmp.getWidth() / imageRect.width();
        int x = Math.round((crop.left - imageRect.left) * s);
        int y = Math.round((crop.top - imageRect.top) * s);
        int w = Math.round(crop.width() * s);
        int h = Math.round(crop.height() * s);
        x = clamp(x, 0, bmp.getWidth() - 1);
        y = clamp(y, 0, bmp.getHeight() - 1);
        w = clamp(w, 1, bmp.getWidth() - x);
        h = clamp(h, 1, bmp.getHeight() - y);
        try {
            return Bitmap.createBitmap(bmp, x, y, w, h);
        } catch (Throwable t) {
            return null;
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}

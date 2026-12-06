package cn.b4qaq.simplefetchdroid.ui;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.animation.LinearInterpolator;

/**
 * 经典圆环加载动画：半透明底环 + 固定蓝主弧，主弧匀速旋转。
 * 用于开屏遮罩，替代原先的横向 Material 扭曲进度条。
 * 主色固定蓝 0xFF3D7DFE，不随主题色变化。
 */
public class RingProgressDrawable extends Drawable {

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final float strokeWidth;
    private final ValueAnimator animator;
    private int angle = 0;
    /** 主弧扫过的角度（度）。 */
    private static final int ARC_SWEEP = 90;

    public RingProgressDrawable(int mainColor, int trackColor, float strokeWidth) {
        this.strokeWidth = strokeWidth;

        track.setStyle(Paint.Style.STROKE);
        track.setColor(trackColor);
        track.setStrokeWidth(strokeWidth);

        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(mainColor);
        ring.setStrokeWidth(strokeWidth);
        ring.setStrokeCap(Paint.Cap.ROUND);

        animator = ValueAnimator.ofInt(0, 360);
        animator.setDuration(900);
        animator.setInterpolator(new LinearInterpolator());
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.addUpdateListener(animation -> {
            angle = (Integer) animation.getAnimatedValue();
            invalidateSelf();
        });
    }

    /** 固定蓝圆环的便捷构造：主色 0xFF3D7DFE，底环半透明白。 */
    public static RingProgressDrawable blue(float strokeWidth) {
        return new RingProgressDrawable(0xFF3D7DFE, 0x33FFFFFF, strokeWidth);
    }

    @Override
    public void draw(Canvas canvas) {
        android.graphics.Rect bounds = getBounds();
        float inset = strokeWidth / 2f;
        oval.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset);
        if (oval.width() <= 0 || oval.height() <= 0) return;
        canvas.drawArc(oval, 0, 360, false, track);
        canvas.drawArc(oval, angle, ARC_SWEEP, false, ring);
    }

    public void start() {
        if (!animator.isRunning()) animator.start();
    }

    public void stop() {
        animator.cancel();
    }

    @Override public void setAlpha(int alpha) {
        track.setAlpha(alpha);
        ring.setAlpha(alpha);
    }

    @Override public void setColorFilter(ColorFilter cf) {
        track.setColorFilter(cf);
        ring.setColorFilter(cf);
    }

    @Override public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}

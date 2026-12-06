package cn.b4qaq.simplefetchdroid.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 平行四边形（斜切）背景：暗色玻璃风格里「连接 / 断开」按钮的底。
 * 斜切角度固定，绘制时自动按高度换算水平偏移，避免随宽高比变化而歪斜失真。
 */
public class SlantDrawable extends Drawable {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    /** 斜切量系数：水平偏移 = 高度 × SKEW */
    private static final float SKEW = 0.30f;
    private final float strokeWidth;

    public SlantDrawable(int fillColor, int strokeColor, float strokeWidth) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(fillColor);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(strokeColor);
        this.strokeWidth = strokeWidth;
        stroke.setStrokeWidth(strokeWidth);
    }

    @Override
    public void draw(Canvas canvas) {
        rect.set(getBounds());
        float off = rect.height() * SKEW;
        float inset = strokeWidth / 2f;
        rect.inset(inset, inset);
        path.reset();
        path.moveTo(rect.left + off, rect.top);
        path.lineTo(rect.right, rect.top);
        path.lineTo(rect.right - off, rect.bottom);
        path.lineTo(rect.left, rect.bottom);
        path.close();
        canvas.drawPath(path, fill);
        if (strokeWidth > 0) canvas.drawPath(path, stroke);
    }

    @Override public void setAlpha(int alpha) {
        fill.setAlpha(alpha);
        stroke.setAlpha(alpha);
    }

    @Override public void setColorFilter(ColorFilter cf) {
        fill.setColorFilter(cf);
        stroke.setColorFilter(cf);
    }

    @Override public int getOpacity() {
        return Color.alpha(fill.getColor()) == 255 ? PixelFormat.OPAQUE : PixelFormat.TRANSLUCENT;
    }
}

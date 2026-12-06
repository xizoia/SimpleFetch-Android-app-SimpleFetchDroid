package cn.b4qaq.simplefetchdroid.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 切角矩形背景：右下角切去一个等腰直角三角形（对应设计稿的 clip-path 切角）。
 * 用于倾斜几何主题的卡片，营造几何切削的观感。支持描边。
 */
public class CutCornerDrawable extends Drawable {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final float cut;
    private final float sw;

    public CutCornerDrawable(int fillColor, int strokeColor, float strokeWidth, float cutPx) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(fillColor);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(strokeColor);
        stroke.setStrokeJoin(Paint.Join.MITER);
        stroke.setStrokeWidth(strokeWidth);
        this.cut = cutPx;
        this.sw = strokeWidth;
    }

    private void rebuild() {
        rect.set(getBounds());
        rect.inset(sw / 2f, sw / 2f);
        path.reset();
        path.moveTo(rect.left, rect.top);
        path.lineTo(rect.right, rect.top);
        path.lineTo(rect.right, rect.bottom - cut);
        path.lineTo(rect.right - cut, rect.bottom);
        path.lineTo(rect.left, rect.bottom);
        path.close();
    }

    @Override
    public void draw(Canvas canvas) {
        rebuild();
        canvas.drawPath(path, fill);
        if (sw > 0) canvas.drawPath(path, stroke);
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
        return PixelFormat.TRANSLUCENT;
    }
}

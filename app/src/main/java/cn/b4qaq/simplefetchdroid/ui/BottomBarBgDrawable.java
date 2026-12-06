package cn.b4qaq.simplefetchdroid.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 底部 Tab 栏面板背景：右上角 + 左下角双向切角（参考倾斜几何交互稿的 clip-path）。
 * 支持填充色与描边；倾斜几何主题专用，经典圆角主题用 GradientDrawable 圆角面板。
 */
public class BottomBarBgDrawable extends Drawable {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final float cut;
    private final float sw;

    public BottomBarBgDrawable(int fillColor, int strokeColor, float strokeWidth, float cutPx) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(fillColor);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(strokeColor);
        stroke.setStrokeJoin(Paint.Join.MITER);
        stroke.setStrokeWidth(strokeWidth);
        this.cut = cutPx;
        this.sw = strokeWidth;
    }

    @Override
    public void draw(Canvas canvas) {
        rect.set(getBounds());
        rect.inset(sw / 2f, sw / 2f);
        path.reset();
        path.moveTo(rect.left, rect.top);
        path.lineTo(rect.right - cut, rect.top);
        path.lineTo(rect.right, rect.top + cut);
        path.lineTo(rect.right, rect.bottom);
        path.lineTo(rect.left + cut, rect.bottom);
        path.lineTo(rect.left, rect.bottom - cut);
        path.close();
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

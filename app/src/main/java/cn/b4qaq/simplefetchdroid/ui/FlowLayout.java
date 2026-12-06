package cn.b4qaq.simplefetchdroid.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;

/**
 * 自动换行的流式布局容器：子 View 从左到右排列，超出可用宽度时自动换到下一行。
 * 用于承载数量不固定的按钮组（如 Eternal 天气同步器的城市/背景图按钮），
 * 避免横向 LinearLayout 在按钮过多时溢出屏幕被裁切。
 */
public class FlowLayout extends ViewGroup {

    public FlowLayout(Context context) {
        super(context);
    }

    public FlowLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public FlowLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int heightMode = MeasureSpec.getMode(heightMeasureSpec);
        int heightSize = MeasureSpec.getSize(heightMeasureSpec);

        int parentW = getPaddingLeft() + getPaddingRight();
        int maxW = widthMode == MeasureSpec.EXACTLY ? widthSize - parentW : Integer.MAX_VALUE;

        int lineW = 0;
        int lineH = 0;
        int totalW = 0;
        int totalH = 0;

        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            measureChild(child, widthMeasureSpec, heightMeasureSpec);
            LayoutParams lp = (LayoutParams) child.getLayoutParams();
            int cw = child.getMeasuredWidth();
            int ch = child.getMeasuredHeight();
            int need = lp.leftMargin + cw + lp.rightMargin;
            if (lineW > 0 && lineW + need > maxW) {
                totalW = Math.max(totalW, lineW);
                totalH += lineH;
                lineW = 0;
                lineH = 0;
            }
            lineW += need;
            lineH = Math.max(lineH, lp.topMargin + ch + lp.bottomMargin);
        }
        totalW = Math.max(totalW, lineW);
        totalH += lineH;

        int measuredW = widthMode == MeasureSpec.EXACTLY ? widthSize : totalW + parentW;
        int measuredH = heightMode == MeasureSpec.EXACTLY ? heightSize : totalH + getPaddingTop() + getPaddingBottom();
        setMeasuredDimension(measuredW, measuredH);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int left = getPaddingLeft();
        int top = getPaddingTop();
        int right = r - l - getPaddingRight();
        int x = left;
        int y = top;
        int lineH = 0;

        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            LayoutParams lp = (LayoutParams) child.getLayoutParams();
            int cw = child.getMeasuredWidth();
            int ch = child.getMeasuredHeight();
            if (x > left && x + lp.leftMargin + cw + lp.rightMargin > right) {
                x = left;
                y += lineH;
                lineH = 0;
            }
            int cx = x + lp.leftMargin;
            int cy = y + lp.topMargin;
            child.layout(cx, cy, cx + cw, cy + ch);
            x += lp.leftMargin + cw + lp.rightMargin;
            lineH = Math.max(lineH, lp.topMargin + ch + lp.bottomMargin);
        }
    }

    @Override
    public LayoutParams generateDefaultLayoutParams() {
        return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }

    @Override
    protected boolean checkLayoutParams(ViewGroup.LayoutParams p) {
        return p instanceof LayoutParams;
    }

    @Override
    public LayoutParams generateLayoutParams(ViewGroup.LayoutParams p) {
        if (p instanceof MarginLayoutParams) {
            LayoutParams lp = new LayoutParams(p.width, p.height);
            lp.setMargins(((MarginLayoutParams) p).leftMargin, ((MarginLayoutParams) p).topMargin,
                    ((MarginLayoutParams) p).rightMargin, ((MarginLayoutParams) p).bottomMargin);
            return lp;
        }
        return new LayoutParams(p.width, p.height);
    }

    @Override
    public LayoutParams generateLayoutParams(AttributeSet attrs) {
        return new LayoutParams(getContext(), attrs);
    }

    public static class LayoutParams extends MarginLayoutParams {
        public LayoutParams(Context c, AttributeSet attrs) {
            super(c, attrs);
        }

        public LayoutParams(int width, int height) {
            super(width, height);
        }
    }
}

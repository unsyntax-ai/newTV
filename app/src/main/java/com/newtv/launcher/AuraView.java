package com.newtv.launcher;

import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** A soft, blurred rounded rectangle of light. It sits behind the selected app and takes its shape. */
final class AuraView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float radius;

    AuraView(Context context, float blurPx) {
        super(context);
        paint.setMaskFilter(new BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL));
    }

    void setShape(float left, float top, float right, float bottom, float cornerRadius) {
        rect.set(left, top, right, bottom);
        radius = cornerRadius;
        invalidate();
    }

    void setColor(int argb) {
        paint.setColor(argb);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!rect.isEmpty() && (paint.getColor() >>> 24) > 0) {
            canvas.drawRoundRect(rect, radius, radius, paint);
        }
    }
}

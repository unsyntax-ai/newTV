package com.newtv.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;

/**
 * A soft, blurred rounded rectangle of light behind the selected app.
 *
 * The blur is drawn once into a small picture. Each frame that picture is stretched to the tile's size
 * with its soft corners kept intact (a nine-patch), which is far cheaper than blurring on every frame.
 */
final class AuraView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF target = new RectF();
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final Bitmap mask;
    private final int pad;    // room the blur needs around the shape, in pixels
    private final int piece;  // size of each fixed corner piece, in pixels
    private int color;

    AuraView(Context context, float blurPx, float cornerPx) {
        super(context);
        // The picture: a white rounded rectangle, blurred, with room around it for the blur.
        pad = Math.round(blurPx * 2f);
        int core = Math.round(cornerPx * 2f) + 8;
        int size = pad * 2 + core;
        piece = size / 2 - 1;
        mask = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setMaskFilter(new BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL));
        p.setColor(0xFFFFFFFF);
        new Canvas(mask).drawRoundRect(new RectF(pad, pad, pad + core, pad + core), cornerPx, cornerPx, p);
    }

    /** The light sits behind [left,top,right,bottom]; its soft edge spreads beyond it. */
    void setShape(float left, float top, float right, float bottom) {
        target.set(left, top, right, bottom);
        invalidate();
    }

    void setColor(int argb) {
        color = argb;
        paint.setColorFilter(new PorterDuffColorFilter(argb, PorterDuff.Mode.SRC_IN));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (target.isEmpty() || (color >>> 24) == 0) return;
        int s = mask.getWidth();
        float l = target.left - pad;
        float t = target.top - pad;
        float r = target.right + pad;
        float b = target.bottom + pad;
        float midW = Math.max(0f, (r - l) - 2 * piece);
        float midH = Math.max(0f, (b - t) - 2 * piece);
        // Slice the picture into a 3x3 grid: corners keep their size, edges and the centre stretch.
        int[] sx = {0, piece, s - piece, s};
        int[] sy = {0, piece, s - piece, s};
        float[] dx = {l, l + piece, l + piece + midW, l + 2 * piece + midW};
        float[] dy = {t, t + piece, t + piece + midH, t + 2 * piece + midH};
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                src.set(sx[i], sy[j], sx[i + 1], sy[j + 1]);
                dst.set(dx[i], dy[j], dx[i + 1], dy[j + 1]);
                canvas.drawBitmap(mask, src, dst, paint);
            }
        }
    }
}

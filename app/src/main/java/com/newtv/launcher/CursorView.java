package com.newtv.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** The pointer the admin moves from the panel. Drawn on top of the launcher, hidden when unused. */
final class CursorView extends View {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private final float unit;
    private float x, y;
    private final Runnable hide = () -> setVisibility(GONE);

    CursorView(Context context, float unit) {
        super(context);
        this.unit = unit;
        fill.setColor(0xFFFFFFFF);
        edge.setColor(0xFF000000);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f, 1.4f * unit));
        edge.setStrokeJoin(Paint.Join.ROUND);
        setVisibility(GONE);
        setFocusable(false);
        setClickable(false);
    }

    float x() { return x; }
    float y() { return y; }

    void moveBy(float dx, float dy) {
        x = Math.max(0, Math.min(getWidth() - 1, x + dx * unit));
        y = Math.max(0, Math.min(getHeight() - 1, y + dy * unit));
        if (getVisibility() != VISIBLE) {
            if (x == 0 && y == 0) { x = getWidth() / 2f; y = getHeight() / 2f; }
            setVisibility(VISIBLE);
        }
        removeCallbacks(hide);
        postDelayed(hide, 5_000);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float s = unit;
        arrow.reset();
        arrow.moveTo(x, y);
        arrow.lineTo(x, y + 20 * s);
        arrow.lineTo(x + 5 * s, y + 15.5f * s);
        arrow.lineTo(x + 9 * s, y + 23 * s);
        arrow.lineTo(x + 12 * s, y + 21.5f * s);
        arrow.lineTo(x + 8 * s, y + 14.5f * s);
        arrow.lineTo(x + 14 * s, y + 14.5f * s);
        arrow.close();
        canvas.drawPath(arrow, fill);
        canvas.drawPath(arrow, edge);
    }
}

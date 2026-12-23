package com.newtv.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.FrameLayout;

import java.util.List;

/**
 * The idle screen. The home canvas, with the buttons and apps gone, hung in a walnut frame that fits the
 * edge of the TV: off-white inside, the photos one after another in the left two thirds (same timing as
 * the home screen) and the round clock with the weather in the right third.
 *
 * It fades in slowly over the home screen and fades out the same way, so going in and out of idle never
 * snaps. The fade is driven by the clock, not by Android's animator scale, so it takes the same time on
 * every TV.
 */
final class FrameSaver extends FrameLayout {
    interface Source {
        List<Bitmap> photos();
    }

    private static final long STEP_MS = 13_000;   // the next photo starts as the last one begins to fade out
    private static final long LIFE_MS = 15_000;
    private static final long FADE_IN_MS = 2_000;
    private static final long FADE_OUT_MS = 1_000;
    private static final long FIRST_PHOTO_DELAY_MS = 1_200;   // the frame is up before the first photo arrives

    // Layout in units (screen = 960 x 540).
    private static final float SCREEN_W = 960, SCREEN_H = 540;
    private static final float BORDER = 14;
    private static final float BOX_W = 540, BOX_H = 330, DIAL = 230;
    private static final int PAPER = 0xFFEFEBE3;

    private static final class Shot {
        Bitmap bitmap;
        long start;
    }

    private final float unit;
    private final Source source;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint photoPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final ColorMatrix matrix = new ColorMatrix();
    private final RectF lane = new RectF();
    private Bitmap still;
    private Shot cur, prev;
    private long nextAt, fadeStart;
    private float fadeFrom;
    private int turn;
    private boolean running, leaving;

    private final Runnable fader = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long t = SystemClock.uptimeMillis() - fadeStart;
            if (leaving) {
                float k = Math.min(1f, t / (float) FADE_OUT_MS);
                setAlpha(fadeFrom * (1f - smooth(k)));
                if (k >= 1f) {
                    stop();
                    return;
                }
            } else {
                float k = Math.min(1f, t / (float) FADE_IN_MS);
                setAlpha(smooth(k));
                if (k >= 1f) return;
            }
            postOnAnimation(this);
        }
    };

    FrameSaver(Context context, float unit, Typeface regular, Typeface bold, Source source) {
        super(context);
        this.unit = unit;
        this.source = source;
        setWillNotDraw(false);
        setVisibility(GONE);
        setFocusable(false);

        float iw = SCREEN_W - 2 * BORDER;
        float clockCx = BORDER + iw * 5f / 6f;
        ClockView clock = new ClockView(context, unit, regular, bold);
        clock.setLight(true);
        LayoutParams lp = new LayoutParams(Math.round(DIAL * unit), Math.round(DIAL * unit), Gravity.TOP | Gravity.START);
        lp.leftMargin = Math.round((clockCx - DIAL / 2f) * unit);
        lp.topMargin = Math.round((SCREEN_H - DIAL) / 2f * unit);
        addView(clock, lp);
    }

    /** True from the moment it starts until a key asks it to go (the fade-out is not "active"). */
    boolean isActive() {
        return running && !leaving;
    }

    boolean isRunning() {
        return running;
    }

    void start() {
        List<Bitmap> photos = source.photos();
        if (photos == null || photos.isEmpty()) return;
        running = true;
        leaving = false;
        cur = prev = null;
        turn = 0;
        nextAt = SystemClock.uptimeMillis() + FIRST_PHOTO_DELAY_MS;
        fadeStart = SystemClock.uptimeMillis();
        setAlpha(0f);
        setVisibility(VISIBLE);
        removeCallbacks(fader);
        postOnAnimation(fader);
        invalidate();
    }

    /** Fade back to the home screen. */
    void dismiss() {
        if (!running || leaving) return;
        leaving = true;
        fadeFrom = getAlpha();
        fadeStart = SystemClock.uptimeMillis();
        removeCallbacks(fader);
        postOnAnimation(fader);
    }

    /** Gone at once (the app is leaving the screen). */
    void stop() {
        running = false;
        leaving = false;
        removeCallbacks(fader);
        setVisibility(GONE);
        setAlpha(1f);
        cur = prev = null;
        still = null;   // rebuilt next time; frees the memory while not shown
    }

    private static float smooth(float k) {
        return k * k * (3f - 2f * k);
    }

    // ---- the still part: frame and paper ---------------------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        still = null;
    }

    private void build() {
        int w = getWidth(), h = getHeight();
        still = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(still);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float b = BORDER * unit;

        // Off-white paper.
        c.drawColor(PAPER);
        // The paper sits a little back from the frame: a soft shade along the inside of the frame.
        float s = 22 * unit;
        p.setShader(new LinearGradient(0, b, 0, b + s, 0x26000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(b, b, w - b, b + s, p);
        p.setShader(new LinearGradient(b, 0, b + s, 0, 0x1C000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(b, b, b + s, h - b, p);
        p.setShader(new LinearGradient(w - b, 0, w - b - s, 0, 0x10000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(w - b - s, b, w - b, h - b, p);
        p.setShader(new LinearGradient(0, h - b, 0, h - b - s, 0x0C000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(b, h - b - s, w - b, h - b, p);

        // Walnut frame that fits the TV edge: lit top and left, shaded bottom and right.
        p.setShader(new LinearGradient(0, 0, 0, b, 0xFF8A6340, 0xFF5E4027, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, b, p);
        p.setShader(new LinearGradient(0, h - b, 0, h, 0xFF5A3C23, 0xFF3F2916, Shader.TileMode.CLAMP));
        c.drawRect(0, h - b, w, h, p);
        p.setShader(new LinearGradient(0, 0, b, 0, 0xFF7C5836, 0xFF5E4027, Shader.TileMode.CLAMP));
        c.drawRect(0, b, b, h - b, p);
        p.setShader(new LinearGradient(w - b, 0, w, 0, 0xFF5A3C23, 0xFF3F2916, Shader.TileMode.CLAMP));
        c.drawRect(w - b, b, w, h - b, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, 1.2f * unit));
        p.setColor(0x66000000);   // the lip where the frame meets the paper
        c.drawRect(b, b, w - b, h - b, p);
        p.setColor(0x55FFE2C0);   // a thin highlight on the frame's inner edge
        c.drawRect(b - 1.2f * unit, b - 1.2f * unit, w - b + 1.2f * unit, h - b + 1.2f * unit, p);

        // The photo lane: the left two thirds of the paper.
        float iw = SCREEN_W - 2 * BORDER;
        float cx = BORDER + iw / 3f;
        float bw = Math.min(BOX_W, iw * 2f / 3f - 40), bh = Math.min(BOX_H, SCREEN_H - 2 * BORDER - 60);
        lane.set((cx - bw / 2f) * unit, (SCREEN_H - bh) / 2f * unit, (cx + bw / 2f) * unit, (SCREEN_H + bh) / 2f * unit);
    }

    // ---- the moving part: the photos ---------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        if (!running) return;
        if (still == null) build();
        long now = SystemClock.uptimeMillis();
        List<Bitmap> photos = source.photos();
        if (photos == null || photos.isEmpty()) {
            stop();
            return;
        }
        if (now >= nextAt && !leaving) {
            prev = cur;
            Shot s = new Shot();
            s.bitmap = photos.get(turn % photos.size());
            s.start = now;
            cur = s;
            turn++;
            nextAt = now + STEP_MS;
        }

        canvas.drawBitmap(still, 0, 0, null);

        canvas.save();
        canvas.clipRect(lane.left - 24 * unit, lane.top - 24 * unit, lane.right + 24 * unit, lane.bottom + 24 * unit);
        if (prev != null) {
            if (progress(now, prev) >= 1f) prev = null;
            else drawShot(canvas, prev, now);
        }
        if (cur != null) drawShot(canvas, cur, now);
        canvas.restore();

        postInvalidateDelayed(33);
    }

    private float progress(long now, Shot s) {
        return Math.min(1f, (now - s.start) / (float) LIFE_MS);
    }

    private void drawShot(Canvas canvas, Shot s, long now) {
        float p = progress(now, s);
        float t = p * 15f;
        float alpha, colour;   // 1 s in, 9 s full colour, 3 s to black and white, 2 s out
        if (t < 1f) {
            alpha = smooth(t);
            colour = 1.25f;
        } else if (t < 10f) {
            alpha = 1f;
            colour = 1.25f;
        } else if (t < 13f) {
            float k = (t - 10f) / 3f;
            alpha = 1f - 0.3f * k;
            colour = 1.25f * (1f - k);
        } else {
            alpha = 0.7f * (1f - (t - 13f) / 2f);
            colour = 0f;
        }
        alpha = Math.max(0f, Math.min(1f, alpha));
        matrix.setSaturation(colour);
        photoPaint.setColorFilter(new ColorMatrixColorFilter(matrix));
        photoPaint.setAlpha(Math.round(255 * alpha));

        // The whole photo, as large as the lane allows and centred, with a very slow drift in size.
        Bitmap b = s.bitmap;
        float scale = Math.min(lane.width() / b.getWidth(), lane.height() / b.getHeight()) * (1f + 0.03f * p);
        float w = b.getWidth() * scale, h = b.getHeight() * scale;
        RectF dst = new RectF(lane.centerX() - w / 2f, lane.centerY() - h / 2f, lane.centerX() + w / 2f, lane.centerY() + h / 2f);

        // A soft shadow under the print so it rests on the paper (drawn outside the clip would be cut, so the
        // lane is the print's own box and the shadow is kept small).
        paint.setStyle(Paint.Style.FILL);
        for (int i = 1; i <= 3; i++) {
            float grow = i * 2.5f * unit;
            paint.setColor(((int) (0x12 * alpha) << 24) | 0x2A1E14);
            canvas.drawRoundRect(dst.left - grow, dst.top - grow + 4f * unit, dst.right + grow, dst.bottom + grow + 4f * unit,
                    grow + 2 * unit, grow + 2 * unit, paint);
        }
        canvas.drawBitmap(b, new Rect(0, 0, b.getWidth(), b.getHeight()), dst, photoPaint);
    }
}

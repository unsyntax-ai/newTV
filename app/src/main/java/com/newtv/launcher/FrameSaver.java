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

    private static final long STEP_MS = 15_500;   // the next photo appears 0.5 s after the last one has gone
    private static final long LIFE_MS = 15_000;
    private static final long FADE_IN_MS = 2_000;
    private static final long FADE_OUT_MS = 1_000;
    private static final long FIRST_PHOTO_DELAY_MS = 1_200;   // the frame is up before the first photo arrives

    // Layout in units (screen = 960 x 540).
    private static final float SCREEN_W = 960, SCREEN_H = 540;
    private static final float BORDER = 28;
    private static final float BOX_W = 540, BOX_H = 334, DIAL = 240;   // 540 / 334 = the golden ratio
    private static final int PAPER = 0xFFEFEBE3;

    private static final class Shot {
        Bitmap bitmap;
        long start;
        int average;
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
        float clockCx = BORDER + iw * (0.618f + 0.382f / 2f);   // golden split: photos 61.8%, clock 38.2%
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

        // Off-white paper, lit from the top left like a room with a window on that side.
        c.drawColor(PAPER);
        p.setShader(new android.graphics.RadialGradient(w * 0.3f, h * 0.2f, w * 0.8f, 0x30FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new android.graphics.RadialGradient(w / 2f, h / 2f, Math.max(w, h) * 0.7f, 0x00000000, 0x2A2A1E10, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        // The frame stands proud of the paper and throws a shadow onto it: long from the top and left
        // (the light side), short from the bottom and right.
        float st = 46 * unit, sl = 38 * unit, sb = 20 * unit, sr = 16 * unit;
        p.setShader(new LinearGradient(0, b, 0, b + st, 0x55000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(b, b, w - b, b + st, p);
        p.setShader(new LinearGradient(b, 0, b + sl, 0, 0x44000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(b, b, b + sl, h - b, p);
        p.setShader(new LinearGradient(w - b, 0, w - b - sr, 0, 0x26000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(w - b - sr, b, w - b, h - b, p);
        p.setShader(new LinearGradient(0, h - b, 0, h - b - sb, 0x1E000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(b, h - b - sb, w - b, h - b, p);
        p.setShader(null);

        // Walnut moulding with a real profile, outside in: rounded outer edge, flat face, a cove that
        // falls away towards the picture, and a thin bright lip. Top and left catch the light.
        float e0 = 0, e1 = 5 * unit, e2 = 16 * unit, e3 = 23 * unit, e4 = b;
        mitre(c, w, h, e0, e1, 0xFFA07446, 0xFF8E663C, 0xFF4A3019, 0xFF573920);   // outer bevel
        mitre(c, w, h, e1, e2, 0xFF7A5634, 0xFF6C4B2D, 0xFF4C331C, 0xFF553920);   // face
        mitre(c, w, h, e2, e3, 0xFF4B341E, 0xFF3F2B18, 0xFF765232, 0xFF6A4A2D);   // cove: lit on the far side
        mitre(c, w, h, e3, e4, 0xFFC9A06A, 0xFFB98F5C, 0xFF6A4A2D, 0xFF77543A);   // lip
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, 1.2f * unit));
        p.setColor(0x80000000);   // the dark gap where the lip meets the paper
        c.drawRect(b, b, w - b, h - b, p);
        p.setColor(0x33000000);   // and the frame's own edge against the room
        c.drawRect(0, 0, w, h, p);

        // The photo lane: the left two thirds of the paper.
        float iw = SCREEN_W - 2 * BORDER;
        float cx = BORDER + iw * 0.618f / 2f;
        float bw = Math.min(BOX_W, iw * 0.618f - 40), bh = Math.min(BOX_H, SCREEN_H - 2 * BORDER - 60);
        lane.set((cx - bw / 2f) * unit, (SCREEN_H - bh) / 2f * unit, (cx + bw / 2f) * unit, (SCREEN_H + bh) / 2f * unit);
    }

    /** One band of the moulding, from inset i0 to i1, as four mitred pieces with their own light. */
    private void mitre(Canvas c, int w, int h, float i0, float i1, int top, int left, int bottom, int right) {
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        android.graphics.Path path = new android.graphics.Path();
        float[][] pts = {
                {i0, i0, w - i0, i0, w - i1, i1, i1, i1},           // top
                {i0, i0, i1, i1, i1, h - i1, i0, h - i0},           // left
                {i0, h - i0, i1, h - i1, w - i1, h - i1, w - i0, h - i0},   // bottom
                {w - i0, i0, w - i0, h - i0, w - i1, h - i1, w - i1, i1}};  // right
        int[] cols = {top, left, bottom, right};
        for (int k = 0; k < 4; k++) {
            float[] v = pts[k];
            path.reset();
            path.moveTo(v[0], v[1]);
            for (int j = 2; j < 8; j += 2) path.lineTo(v[j], v[j + 1]);
            path.close();
            q.setColor(cols[k]);
            c.drawPath(path, q);
        }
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
            s.average = average(s.bitmap);
            cur = s;
            turn++;
            nextAt = now + STEP_MS;
        }

        canvas.drawBitmap(still, 0, 0, null);

        // Ambient light: the photo's own colours spill softly onto the paper around it.
        if (cur != null) glow(canvas, cur, now);
        if (prev != null) glow(canvas, prev, now);

        canvas.save();
        canvas.clipRect(lane.left - 24 * unit, lane.top - 24 * unit, lane.right + 24 * unit, lane.bottom + 24 * unit);
        if (prev != null) {
            if (progress(now, prev) >= 1f) prev = null;
            else drawShot(canvas, prev, now);
        }
        if (cur != null) drawShot(canvas, cur, now);
        canvas.restore();

        // Glass: a broad, faint reflection that drifts across the picture once every 20 seconds.
        float sweep = ((now % 20_000L) / 20_000f) * 2.4f - 0.7f;   // -0.7 .. 1.7 across the width
        float cx = getWidth() * sweep, band = getWidth() * 0.22f;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(cx - band, 0, cx + band, getHeight() * 0.45f,
                new int[]{0x00FFFFFF, 0x1CFFFFFF, 0x00FFFFFF}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        float bb = BORDER * unit;
        canvas.drawRect(bb, bb, getWidth() - bb, getHeight() - bb, paint);
        paint.setShader(null);

        postInvalidateDelayed(33);
    }

    private void glow(Canvas canvas, Shot s, long now) {
        float p = progress(now, s);
        float t = p * 15f;
        float a = t < 2f ? t / 2f : t < 11f ? 1f : t < 14f ? 1f - 0.4f * (t - 11f) / 3f : 0.6f * (1f - (t - 14f));
        a = Math.max(0f, Math.min(1f, a));
        float r = Math.max(lane.width(), lane.height()) * 0.78f;
        int rgb = s.average & 0x00FFFFFF;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new android.graphics.RadialGradient(lane.centerX(), lane.centerY() + 10 * unit, r,
                ((int) (0x46 * a) << 24) | rgb, rgb, Shader.TileMode.CLAMP));
        canvas.drawRect(lane.left - r, lane.top - r, lane.right + r, lane.bottom + r, paint);
        paint.setShader(null);
    }

    private static int average(Bitmap b) {
        try {
            Bitmap one = Bitmap.createScaledBitmap(b, 1, 1, true);
            int c = one.getPixel(0, 0);
            if (one != b) one.recycle();
            return c | 0xFF000000;
        } catch (Exception e) {
            return 0xFF8A7A66;
        }
    }

    private float progress(long now, Shot s) {
        return Math.min(1f, (now - s.start) / (float) LIFE_MS);
    }

    private void drawShot(Canvas canvas, Shot s, long now) {
        float p = progress(now, s);
        float t = p * 15f;
        float alpha, colour;   // 2 s in, 9 s full colour, 3 s to black and white, 1 s out
        if (t < 2f) {
            alpha = smooth(t / 2f);
            colour = 1.25f;
        } else if (t < 11f) {
            alpha = 1f;
            colour = 1.25f;
        } else if (t < 14f) {
            float k = (t - 11f) / 3f;
            alpha = 1f - 0.3f * k;
            colour = 1.25f * (1f - k);
        } else {
            alpha = 0.7f * (1f - (t - 14f));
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
        for (int i = 1; i <= 4; i++) {
            float grow = i * 2.5f * unit;
            paint.setColor(((int) (0x14 * alpha) << 24) | 0x2A1E14);
            canvas.drawRoundRect(dst.left - grow + 3f * unit, dst.top - grow + 7f * unit, dst.right + grow + 3f * unit, dst.bottom + grow + 7f * unit,
                    grow + 2 * unit, grow + 2 * unit, paint);
        }
        canvas.drawBitmap(b, new Rect(0, 0, b.getWidth(), b.getHeight()), dst, photoPaint);
    }
}

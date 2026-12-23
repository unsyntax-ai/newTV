package com.newtv.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.List;
import java.util.Random;

/**
 * The idle screen. Nothing but a framed picture on a softly lit wall, like a Frame TV: a walnut frame
 * with a cream mat, the same photos and the same timing as the home screen (1 s in, 9 s in full colour,
 * 3 s to black and white, 2 s out), and a faint glow on the wall that follows the photo's colours.
 * The wall, the frame and its shadow are drawn once; only the photo and the glow move.
 */
final class FrameSaver extends View {
    interface Source {
        List<Bitmap> photos();
    }

    private static final long STEP_MS = 13_000;   // the next photo starts as the last one begins to fade out
    private static final long LIFE_MS = 15_000;
    // Layout in units (screen = 960 x 540).
    private static final float FRAME_W = 680, FRAME_H = 420, FRAME_BORDER = 13, MAT = 36;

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
    private final Random random = new Random();
    private Bitmap wall, frame;
    private final RectF window = new RectF();
    private Shot cur, prev;
    private long nextAt;
    private int turn;
    private int glow = 0xFF3A2A20;
    private boolean running;

    FrameSaver(Context context, float unit, Source source) {
        super(context);
        this.unit = unit;
        this.source = source;
        setVisibility(GONE);
        setFocusable(false);
    }

    boolean isRunning() {
        return running;
    }

    void start() {
        List<Bitmap> photos = source.photos();
        if (photos == null || photos.isEmpty()) return;
        running = true;
        cur = prev = null;
        turn = 0;
        nextAt = 0;
        setVisibility(VISIBLE);
        invalidate();
    }

    void stop() {
        running = false;
        setVisibility(GONE);
        cur = prev = null;
        wall = frame = null;   // rebuilt next time; frees the memory while not shown
    }

    // ---- the still parts: wall and frame ----------------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        wall = frame = null;
    }

    private void build() {
        int w = getWidth(), h = getHeight();
        wall = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(wall);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Plaster wall: deep warm grey, lit from above like a lamp near the ceiling.
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF2A231E, 0xFF15110E, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w * 0.5f, h * 0.12f, w * 0.75f, 0x3CFFD9A8, 0x00FFD9A8, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        // A little grain so it reads as a wall, not a flat colour.
        Bitmap tile = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < 128; y++) {
            for (int x = 0; x < 128; x++) {
                int a = random.nextInt(15);
                tile.setPixel(x, y, random.nextBoolean() ? Color.argb(a, 255, 255, 255) : Color.argb(a + 4, 0, 0, 0));
            }
        }
        p.setShader(new android.graphics.BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        c.drawRect(0, 0, w, h, p);
        // Soft darkening towards the corners.
        p.setShader(new RadialGradient(w / 2f, h / 2f, Math.max(w, h) * 0.72f, 0x00000000, 0xB0000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        c = new Canvas(frame);
        float fw = FRAME_W * unit, fh = FRAME_H * unit;
        float fx = (w - fw) / 2f, fy = (h - fh) / 2f - 6 * unit;
        float b = FRAME_BORDER * unit;
        RectF outer = new RectF(fx, fy, fx + fw, fy + fh);
        // It hangs on the wall: a soft shadow below and to the sides.
        Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
        sh.setColor(0xFF000000);
        sh.setShadowLayer(36 * unit, 0, 16 * unit, 0xCC000000);
        c.drawRect(outer, sh);
        // Walnut frame with a lit top edge and a darker bottom edge.
        p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(fx, fy, fx, fy + fh, 0xFF7A5434, 0xFF3B2616, Shader.TileMode.CLAMP));
        c.drawRect(outer, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, 1.2f * unit));
        p.setColor(0x66FFE2C0);   // top and left catch the light
        c.drawLine(fx, fy, fx + fw, fy, p);
        c.drawLine(fx, fy, fx, fy + fh, p);
        p.setColor(0x66000000);   // bottom and right are in shade
        c.drawLine(fx, fy + fh, fx + fw, fy + fh, p);
        c.drawLine(fx + fw, fy, fx + fw, fy + fh, p);
        RectF lip = new RectF(fx + b - 2 * unit, fy + b - 2 * unit, fx + fw - b + 2 * unit, fy + fh - b + 2 * unit);
        p.setColor(0x99000000);   // the frame's inner lip
        c.drawRect(lip, p);
        // Cream mat.
        RectF mat = new RectF(fx + b, fy + b, fx + fw - b, fy + fh - b);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFEEE8DC);
        c.drawRect(mat, p);
        p.setShader(new LinearGradient(0, mat.top, 0, mat.bottom, 0x14FFFFFF, 0x14000000, Shader.TileMode.CLAMP));
        c.drawRect(mat, p);
        // The mat's bevelled opening.
        float m = MAT * unit;
        window.set(mat.left + m, mat.top + m, mat.right - m, mat.bottom - m);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, 2f * unit));
        p.setColor(0x33000000);
        c.drawRect(window.left - unit, window.top - unit, window.right + unit, window.bottom + unit, p);
        p.setStrokeWidth(Math.max(1f, unit));
        p.setColor(0xFFF7F3EA);
        c.drawRect(window.left - 2 * unit, window.top - 2 * unit, window.right + 2 * unit, window.bottom + 2 * unit, p);
        // The opening itself is dark until a photo shows.
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF0B0A09);
        c.drawRect(window, p);
    }

    // ---- the moving parts --------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        if (!running) return;
        if (wall == null || frame == null) build();
        long now = SystemClock.uptimeMillis();
        List<Bitmap> photos = source.photos();
        if (photos == null || photos.isEmpty()) {
            stop();
            return;
        }
        if (now >= nextAt) {
            prev = cur;
            Shot s = new Shot();
            s.bitmap = photos.get(turn % photos.size());
            s.start = now;
            s.average = average(s.bitmap);
            cur = s;
            turn++;
            nextAt = now + STEP_MS;
        }

        canvas.drawBitmap(wall, 0, 0, null);

        // A faint glow on the wall in the colours of the photo, like light spilling from the frame.
        float cp = cur == null ? 0f : progress(now, cur);
        int target = cur == null ? glow : cur.average;
        glow = mix(glow, target, 0.03f);
        float strength = cp < 0.7f ? 1f : Math.max(0f, 1f - (cp - 0.7f) / 0.3f) * 0.6f + 0.4f;
        paint.setShader(new RadialGradient(getWidth() / 2f, getHeight() / 2f - 6 * unit, getWidth() * 0.5f,
                (glow & 0x00FFFFFF) | ((int) (0x55 * strength) << 24), glow & 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
        paint.setShader(null);

        canvas.drawBitmap(frame, 0, 0, null);

        canvas.save();
        canvas.clipRect(window);
        if (prev != null) {
            if (progress(now, prev) >= 1f) prev = null;
            else drawShot(canvas, prev, now);
        }
        if (cur != null) drawShot(canvas, cur, now);
        canvas.restore();

        // Glass: a soft diagonal sheen across the opening.
        paint.setShader(new LinearGradient(window.left, window.top, window.right, window.bottom,
                new int[]{0x16FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x0AFFFFFF}, new float[]{0f, 0.35f, 0.7f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(window, paint);
        paint.setShader(null);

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
            alpha = t * t * (3f - 2f * t);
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
        matrix.setSaturation(colour);
        photoPaint.setColorFilter(new ColorMatrixColorFilter(matrix));
        photoPaint.setAlpha(Math.round(255 * Math.max(0f, Math.min(1f, alpha))));

        // The whole photo, centred in the opening, with a very slow drift in size.
        Bitmap b = s.bitmap;
        float scale = Math.min(window.width() / b.getWidth(), window.height() / b.getHeight()) * (1f + 0.03f * p);
        float w = b.getWidth() * scale, h = b.getHeight() * scale;
        RectF dst = new RectF(window.centerX() - w / 2f, window.centerY() - h / 2f, window.centerX() + w / 2f, window.centerY() + h / 2f);
        canvas.drawBitmap(b, new Rect(0, 0, b.getWidth(), b.getHeight()), dst, photoPaint);
    }

    private static int average(Bitmap b) {
        try {
            Bitmap one = Bitmap.createScaledBitmap(b, 1, 1, true);
            int c = one.getPixel(0, 0);
            if (one != b) one.recycle();
            return c | 0xFF000000;
        } catch (Exception e) {
            return 0xFF3A2A20;
        }
    }

    private static int mix(int a, int b, float k) {
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * k);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * k);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k);
        return Color.rgb(r, g, bl);
    }
}

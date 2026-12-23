package com.newtv.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;
import java.util.Locale;

/**
 * A round glass clock with the day, the date and the weather inside it.
 *
 * Weather comes from Open-Meteo (free, no account, HTTPS). Only the coordinates of the place set in
 * res/values/weather.xml are sent: no location permission, nothing about the TV or its owner. If the
 * TV is offline the clock keeps working and the weather part simply waits.
 */
final class ClockView extends View {
    private static final long WEATHER_EVERY_MS = 30 * 60_000L;
    private static final long WEATHER_RETRY_MS = 5 * 60_000L;

    private final float unit;
    private final Typeface regular, bold;
    private final String lat, lon, place;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private volatile String temperature = "";
    private volatile String condition = "";
    private final Typeface sansMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static volatile long busyUntil;

    /** Called on every key press: ease the clock's redraws for a moment. */
    static void noteInput() {
        busyUntil = System.currentTimeMillis() + 1500;
    }

    private int inkRgb = 0xFFFFFF;
    private boolean light;

    /** Dark ink for the off-white idle screen; the default is white ink for the dark home screen. */
    void setLight(boolean on) {
        light = on;
        face = null;
        inkRgb = on ? 0x2A2622 : 0xFFFFFF;
        invalidate();
    }

    private int ink(int alpha) {
        return (alpha << 24) | inkRgb;
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            invalidate();
            // The hands sweep; while someone is moving around the screen they step once a second, so the TV's
            // limited graphics power goes to the navigation animations instead.
            long now = System.currentTimeMillis();
            postDelayed(this, now < busyUntil ? 1000 - now % 1000 : 33);
        }
    };
    private final Runnable weather = this::fetchWeather;

    ClockView(Context context, float unit, Typeface regular, Typeface bold) {
        super(context);
        this.unit = unit;
        this.regular = regular;
        this.bold = bold;
        this.lat = context.getString(R.string.weather_lat).trim();
        this.lon = context.getString(R.string.weather_lon).trim();
        this.place = context.getString(R.string.weather_place).trim();
        setFocusable(false);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(tick);
        post(weather);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        removeCallbacks(weather);
        super.onDetachedFromWindow();
    }

    // ---- weather ----------------------------------------------------------------------------------

    private void fetchWeather() {
        removeCallbacks(weather);
        if (!lat.matches("-?[0-9]{1,2}(\\.[0-9]{1,5})?") || !lon.matches("-?[0-9]{1,3}(\\.[0-9]{1,5})?")) return;
        new Thread(() -> {
            boolean ok = false;
            HttpURLConnection c = null;
            try {
                URL url = new URL("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                        + "&current=temperature_2m,weather_code&timezone=auto");
                c = (HttpURLConnection) url.openConnection();
                c.setConnectTimeout(8_000);
                c.setReadTimeout(12_000);
                if (c.getResponseCode() == 200) {
                    StringBuilder sb = new StringBuilder();
                    try (InputStream in = c.getInputStream()) {
                        byte[] buf = new byte[2048];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            sb.append(new String(buf, 0, n, "UTF-8"));
                            if (sb.length() > 20_000) throw new Exception("too long");
                        }
                    }
                    JSONObject cur = new JSONObject(sb.toString()).getJSONObject("current");
                    double t = cur.getDouble("temperature_2m");
                    int code = cur.getInt("weather_code");
                    if (t > -90 && t < 70) {
                        temperature = Math.round(t) + "\u00B0";
                        condition = describe(code);
                        ok = true;
                    }
                }
            } catch (Exception ignored) {
                // Offline or a bad answer: try again later.
            } finally {
                if (c != null) c.disconnect();
            }
            final boolean done = ok;
            post(() -> {
                invalidate();
                postDelayed(weather, done ? WEATHER_EVERY_MS : WEATHER_RETRY_MS);
            });
        }).start();
    }

    private static String describe(int code) {
        if (code == 0) return "Clear";
        if (code == 1) return "Mostly clear";
        if (code == 2) return "Partly cloudy";
        if (code == 3) return "Cloudy";
        if (code == 45 || code == 48) return "Fog";
        if (code >= 51 && code <= 57) return "Drizzle";
        if (code >= 61 && code <= 67) return "Rain";
        if (code >= 71 && code <= 77) return "Snow";
        if (code >= 80 && code <= 82) return "Showers";
        if (code == 85 || code == 86) return "Snow showers";
        if (code >= 95) return "Thunderstorm";
        return "";
    }

    // ---- drawing ----------------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = Math.min(getWidth(), getHeight()) / 2f - 2 * unit;
        Calendar now = Calendar.getInstance();

        // The face and ticks never change: draw them once into a picture and reuse it every frame.
        if (face == null || face.getWidth() != getWidth() || face.getHeight() != getHeight()) {
            face = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
            drawFace(new Canvas(face), cx, cy, r);
        }
        canvas.drawBitmap(face, 0, 0, null);

        // Hands (behind the words).
        float s = now.get(Calendar.SECOND) + now.get(Calendar.MILLISECOND) / 1000f;
        float m = now.get(Calendar.MINUTE) + s / 60f;
        float h = now.get(Calendar.HOUR) + m / 60f;
        hand(canvas, cx, cy, h * 30f, r * 0.5f, 0f, 4.2f * unit, ink(0xFF));
        hand(canvas, cx, cy, m * 6f, r * 0.78f, 0f, 3f * unit, ink(0xFF));
        hand(canvas, cx, cy, s * 6f, r * 0.82f, r * 0.16f, 1.4f * unit, 0xFFFF453A);

        // Words: day and date above the centre, weather below.
        paint.setStyle(Paint.Style.FILL);
        
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(sansMedium);
        paint.setLetterSpacing(0.04f);
        paint.setColor(ink(0xCC));
        paint.setTextSize(10.5f * unit);
        canvas.drawText(now.getDisplayName(Calendar.DAY_OF_WEEK, Calendar.LONG, Locale.ENGLISH),
                cx, cy - r * 0.50f, paint);
        paint.setLetterSpacing(0.01f);
        paint.setColor(ink(0xFF));
        paint.setTextSize(16f * unit);
        canvas.drawText(now.get(Calendar.DAY_OF_MONTH) + " "
                + now.getDisplayName(Calendar.MONTH, Calendar.SHORT, Locale.ENGLISH),
                cx, cy - r * 0.28f, paint);

        paint.setLetterSpacing(0f);
        String t = temperature, c = condition;
        if (t.isEmpty()) {
            paint.setTypeface(regular);
            paint.setColor(ink(0x99));
            paint.setTextSize(10.5f * unit);
            canvas.drawText(place, cx, cy + r * 0.52f, paint);
        } else {
            paint.setTypeface(sansMedium);
            paint.setColor(ink(0xFF));
            paint.setTextSize(21f * unit);
            canvas.drawText(t, cx, cy + r * 0.50f, paint);
            paint.setTypeface(regular);
            paint.setColor(ink(0xCC));
            paint.setTextSize(10f * unit);
            canvas.drawText(c, cx, cy + r * 0.68f, paint);
        }
        paint.clearShadowLayer();
    }

    private Bitmap face;

    private void drawFace(Canvas canvas, float cx, float cy, float r) {
        paint.setShader(new RadialGradient(cx, cy - r * 0.35f, r * 1.25f, light ? 0xB3FFFFFF : 0x40FFFFFF, light ? 0x4DFFFFFF : 0x0DFFFFFF, Shader.TileMode.CLAMP));
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy, r, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, 1.5f * unit));
        paint.setColor(ink(light ? 0x40 : 0x66));
        canvas.drawCircle(cx, cy, r, paint);

        // Ticks.
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 60; i++) {
            boolean hour = i % 5 == 0;
            double a = Math.toRadians(i * 6);
            float from = r * (hour ? 0.84f : 0.9f), to = r * 0.95f;
            paint.setStrokeWidth(hour ? 2.2f * unit : 1f * unit);
            paint.setColor(hour ? ink(0xE6) : ink(0x55));
            canvas.drawLine(cx + (float) Math.sin(a) * from, cy - (float) Math.cos(a) * from,
                    cx + (float) Math.sin(a) * to, cy - (float) Math.cos(a) * to, paint);
        }

    }

    private static final int Color_WHITE = 0xFFFFFFFF;

    private void hand(Canvas canvas, float cx, float cy, float degrees, float length, float tail, float width, int color) {
        double a = Math.toRadians(degrees);
        float sx = (float) Math.sin(a), sy = -(float) Math.cos(a);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(width);
        paint.setColor(color);
        canvas.drawLine(cx - sx * tail, cy - sy * tail, cx + sx * length, cy + sy * length, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy, width * 1.5f, paint);
    }
}

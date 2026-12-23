package com.newtv.launcher;

import android.app.Activity;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Photo stars: three photos on screen at a time, each in a frame that follows the photo's own
 * shape (portrait or landscape). A new photo lights up every 3 seconds in one of three zones across
 * the canvas, brightest in colour, then dims to black and white and slowly fades away over 9 seconds,
 * so no two photos ever appear or disappear together. The photos come from the admin panel
 * (Supabase) when it is set up in res/values/supabase.xml, otherwise from the TV or a USB drive.
 * The TV only downloads: it never uploads anything.
 */
final class PhotoFrame extends FrameLayout {
    static final int WALL_W = 848;
    static final int WALL_H = 314;
    private static final int ZONES = 3;
    private static final int BOX_W = 250;   // largest frame, in layout units
    private static final int BOX_H = 290;
    private static final int LANDSCAPE_W = 380;   // landscape photos may be wider
    private static final int LANDSCAPE_H = 260;
    private static final long STEP_MS = 10_000;   // the next photo appears as the previous one starts turning black and white
    private static final long LIFE_MS = 15_000;   // 1 s fade in, 9 s full colour, 3 s to black and white, 2 s fade out
    private static final String LOCAL_PERMISSION = Build.VERSION.SDK_INT >= 33
            ? "android.permission.READ_MEDIA_IMAGES" : "android.permission.READ_EXTERNAL_STORAGE";
    private static final long RELIST_MS = 10 * 60_000L;   // look for new photos every 10 minutes
    private static final int MAX_PHOTOS = 9;               // the admin sets up to 9 canvas photos

    private final FrameLayout[] frames = new FrameLayout[ZONES];
    private final ImageView[] images = new ImageView[ZONES];
    private final android.animation.ValueAnimator[] lives = new android.animation.ValueAnimator[ZONES];
    private final TextView hint;
    private final float unit;
    private final String baseUrl;
    private final String anonKey;
    private final java.util.Random random = new java.util.Random();
    private List<Bitmap> bitmaps = new ArrayList<>();
    private int turn;
    private long loadedAt;
    private boolean loading;
    private final Runnable reload = this::load;
    private final Runnable step = this::lightNext;

    PhotoFrame(Context context, float unit, Typeface face) {
        super(context);
        this.unit = unit;
        String url = context.getString(R.string.supabase_url).trim();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.anonKey = context.getString(R.string.supabase_anon_key).trim();
        for (int i = 0; i < ZONES; i++) {
            FrameLayout frame = new FrameLayout(context);
            frame.setAlpha(0f);
            frame.setVisibility(INVISIBLE);
            frame.setClipToOutline(true);
            ImageView image = new ImageView(context);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            frame.addView(image, new LayoutParams(-1, -1));
            addView(frame, new LayoutParams(1, 1, Gravity.TOP | Gravity.START));
            frames[i] = frame;
            images[i] = image;
        }
        hint = new TextView(context);
        hint.setTextColor(0x99FFFFFF);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12 * unit);
        hint.setTypeface(face);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding((int) (16 * unit), 0, (int) (16 * unit), 0);
        addView(hint, new LayoutParams(-1, -1));
        setFocusable(false);
    }

    private boolean remote() {
        return baseUrl.startsWith("https://") && !anonKey.isEmpty();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        removeCallbacks(reload);
        removeCallbacks(step);
        if (!hasFocus) return;
        if (!bitmaps.isEmpty()) post(step);
        if (remote() || getContext().checkSelfPermission(LOCAL_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            hint.setText("");
            if (System.currentTimeMillis() - loadedAt > 60_000L) post(reload);
            return;
        }
        hint.setText("Allow photos to show your pictures here");
        // Ask once. After a "no" the home screen never asks again.
        SharedPreferences prefs = getContext().getSharedPreferences("photo_frame", Context.MODE_PRIVATE);
        if (!prefs.getBoolean("asked", false) && getContext() instanceof Activity) {
            prefs.edit().putBoolean("asked", true).apply();
            ((Activity) getContext()).requestPermissions(new String[]{LOCAL_PERMISSION}, 1);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(reload);
        removeCallbacks(step);
        for (android.animation.ValueAnimator a : lives) if (a != null) a.cancel();
        super.onDetachedFromWindow();
    }

    private void load() {
        if (loading) return;
        loading = true;
        removeCallbacks(reload);
        postDelayed(reload, RELIST_MS);
        new Thread(() -> {
            List<Bitmap> found = new ArrayList<>();
            String message = null;
            boolean failed = false;
            try {
                if (remote()) {
                    List<String> paths = fetchList();
                    pruneCache(paths);
                    for (String path : paths) {
                        File file = new File(cacheDir(), path.replace('/', '_'));
                        if (!file.exists()) download(baseUrl + "/storage/v1/object/public/media/" + Uri.encode(path, "/"), file);
                        Bitmap b = decodeFile(file);
                        if (b != null) found.add(b);
                    }
                    if (found.isEmpty()) message = "No photos yet. Add some in the admin panel.";
                } else {
                    found = localPhotos();
                    if (found.isEmpty()) message = "Plug in a USB drive with photos";
                }
            } catch (Exception ignored) {
                failed = true;   // no connection: keep what is showing and try again later
            }
            final List<Bitmap> shown = found;
            final String text = message;
            final boolean keep = failed && found.isEmpty();
            post(() -> {
                loading = false;
                if (keep) return;
                loadedAt = System.currentTimeMillis();
                hint.setText(text == null ? "" : text);
                boolean wasEmpty = bitmaps.isEmpty();
                bitmaps = shown;
                if (wasEmpty && !bitmaps.isEmpty()) {
                    removeCallbacks(step);
                    post(step);
                }
            });
        }).start();
    }

    /** Lights the next photo in the next zone, then schedules the one after it. */
    private void lightNext() {
        removeCallbacks(step);
        if (bitmaps.isEmpty()) return;
        postDelayed(step, STEP_MS);
        final int zone = turn % ZONES;
        Bitmap bitmap = bitmaps.get(turn % bitmaps.size());
        turn++;

        // The frame takes the photo's own shape. Landscape photos get a bigger box than portrait ones.
        float ratio = bitmap.getWidth() / (float) bitmap.getHeight();
        float w = ratio > 1.05f ? Math.min(LANDSCAPE_W, LANDSCAPE_H * ratio) : Math.min(BOX_W, BOX_H * ratio);
        float h = w / ratio;
        float zoneW = WALL_W / (float) ZONES;
        float x, y = random.nextFloat() * Math.max(0f, WALL_H - h);
        if (w <= zoneW) {
            x = zone * zoneW + random.nextFloat() * (zoneW - w);
        } else {   // wider than its zone: centre on the zone with a little drift, and stay on the wall
            float centre = zone * zoneW + zoneW / 2f + (random.nextFloat() - 0.5f) * 60f;
            x = Math.max(0f, Math.min(WALL_W - w, centre - w / 2f));
        }

        final FrameLayout frame = frames[zone];
        if (lives[zone] != null) lives[zone].cancel();
        LayoutParams lp = (LayoutParams) frame.getLayoutParams();
        lp.width = (int) (w * unit);
        lp.height = (int) (h * unit);
        lp.leftMargin = (int) (x * unit);
        lp.topMargin = (int) (y * unit);
        frame.setLayoutParams(lp);
        final float radius = 14 * unit;
        frame.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius); }
        });
        GradientDrawable rim = new GradientDrawable();
        rim.setColor(0);
        rim.setCornerRadius(radius);
        rim.setStroke(Math.max(1, (int) unit), 0x40FFFFFF);
        frame.setForeground(rim);
        images[zone].setImageBitmap(bitmap);
        frame.setAlpha(0f);
        frame.setVisibility(VISIBLE);

        final ImageView image = images[zone];
        android.animation.ValueAnimator life = android.animation.ValueAnimator.ofFloat(0f, 1f);
        // The TV may run animations slower or faster (Developer options). Undo that so the timing
        // here is real seconds.
        float animScale = android.provider.Settings.Global.getFloat(getContext().getContentResolver(),
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        life.setDuration(animScale > 0f ? Math.round(LIFE_MS / animScale) : LIFE_MS);
        life.setInterpolator(new LinearInterpolator());
        life.addUpdateListener(v -> {
            float p = (float) v.getAnimatedValue();
            // 1 s fade in, 9 s full bright colour, 3 s turning black and white, 2 s fade out.
            float t = p * 15f;
            float alpha, colour;
            if (t < 1f) { float k = t; alpha = k * k * (3f - 2f * k); colour = 1.3f; }
            else if (t < 10f) { alpha = 1f; colour = 1.3f; }
            else if (t < 13f) { float k = (t - 10f) / 3f; alpha = 1f - 0.3f * k; colour = 1.3f * (1f - k); }
            else { alpha = 0.7f * (1f - (t - 13f) / 2f); colour = 0f; }
            android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
            m.setSaturation(colour);
            image.setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
            frame.setAlpha(alpha);
            float scale = 1f + 0.06f * p;
            frame.setScaleX(scale);
            frame.setScaleY(scale);
        });
        life.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (lives[zone] == a) frame.setVisibility(INVISIBLE);
            }
        });
        lives[zone] = life;
        life.start();
    }
    // ---- photos from the admin panel -------------------------------------------------------------
    private List<String> fetchList() throws Exception {
        HttpURLConnection c = open(baseUrl + "/rest/v1/items?select=path&kind=eq.canvas&order=created_at.desc&limit=" + MAX_PHOTOS);
        try {
            if (c.getResponseCode() != 200) throw new Exception("list " + c.getResponseCode());
            StringBuilder sb = new StringBuilder();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            }
            JSONArray array = new JSONArray(sb.toString());
            List<String> paths = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                String p = o.optString("path", "");
                // Only the exact shape the admin panel creates is used, never anything that could point elsewhere.
                if (p.matches("canvas/[0-9a-f-]{36}\\.(jpg|png|webp)")) paths.add(p);
            }
            return paths;
        } finally {
            c.disconnect();
        }
    }

    private void download(String address, File target) throws Exception {
        HttpURLConnection c = open(address);
        File tmp = new File(target.getPath() + ".part");
        try {
            if (c.getResponseCode() != 200) throw new Exception("photo " + c.getResponseCode());
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 6_000_000) throw new Exception("too large");   // matches the 5 MB upload limit
                    out.write(buf, 0, n);
                }
            }
            if (!tmp.renameTo(target)) throw new Exception("rename");
        } finally {
            c.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }

    private HttpURLConnection open(String address) throws Exception {
        URL url = new URL(address);
        if (!"https".equals(url.getProtocol())) throw new Exception("https only");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(8_000);
        c.setReadTimeout(15_000);
        c.setRequestProperty("apikey", anonKey);
        c.setRequestProperty("Authorization", "Bearer " + anonKey);
        return c;
    }

    private File cacheDir() {
        File d = new File(getContext().getCacheDir(), "photos");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Photos deleted in the admin panel are removed from the TV too. */
    private void pruneCache(List<String> keep) {
        Set<String> names = new HashSet<>();
        for (String p : keep) names.add(p.replace('/', '_'));
        File[] files = cacheDir().listFiles();
        if (files == null) return;
        for (File f : files) if (!names.contains(f.getName())) f.delete();
    }

    // ---- photos from the TV or a USB drive ----------------------------------------------------

    private List<Bitmap> localPhotos() throws Exception {
        List<Bitmap> out = new ArrayList<>();
        if (getContext().checkSelfPermission(LOCAL_PERMISSION) != PackageManager.PERMISSION_GRANTED) return out;
        List<Long> ids = new ArrayList<>();
        try (Cursor c = getContext().getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media._ID}, null, null,
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            while (c != null && c.moveToNext() && ids.size() < MAX_PHOTOS) ids.add(c.getLong(0));
        }
        for (long id : ids) {
            Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, options);
            }
            options.inJustDecodeBounds = false;
            options.inSampleSize = sampleFor(options);
            try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
                Bitmap b = BitmapFactory.decodeStream(in, null, options);
                if (b != null) out.add(b);
            }
        }
        return out;
    }

    // ---- decoding -------------------------------------------------------------------------------
    private Bitmap decodeFile(File file) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = sampleFor(options);
        Bitmap b = BitmapFactory.decodeFile(file.getPath(), options);
        if (b == null) file.delete();   // a broken download is fetched again next time
        return b;
    }

    // Downsample so a large photo cannot exhaust the TV's memory.
    private static int sampleFor(BitmapFactory.Options options) {
        int sample = 1;
        while (options.outWidth / sample > 640 || options.outHeight / sample > 640) sample *= 2;
        return sample;
    }
}

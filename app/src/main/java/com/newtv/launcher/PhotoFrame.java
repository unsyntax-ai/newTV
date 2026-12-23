package com.newtv.launcher;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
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
import android.view.animation.AccelerateDecelerateInterpolator;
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
 * Photo wall: up to nine small frames scattered like a gallery wall. The photos come from the admin
 * panel (Supabase) when it is set up in res/values/supabase.xml, otherwise from the TV or a USB
 * drive. Each frame fades in on its own beat and then breathes slowly. Frames without a photo stay
 * as empty glass. The TV only downloads: it never uploads anything.
 */
final class PhotoFrame extends FrameLayout {
    static final int WALL_W = 848;
    static final int WALL_H = 314;
    // x, y, width, height of each frame, in layout units.
    private static final int[][] SLOTS = {
            {0, 30, 88, 170}, {95, 0, 88, 120}, {190, 110, 88, 190}, {285, 20, 88, 140}, {380, 90, 88, 200},
            {475, 0, 88, 160}, {570, 120, 88, 170}, {665, 40, 88, 130}, {760, 70, 88, 190}};
    private static final String LOCAL_PERMISSION = Build.VERSION.SDK_INT >= 33
            ? "android.permission.READ_MEDIA_IMAGES" : "android.permission.READ_EXTERNAL_STORAGE";
    private static final long RELIST_MS = 10 * 60_000L;   // look for new photos every 10 minutes
    private static final int MAX_PHOTOS = 9;               // the admin sets up to 9 canvas photos

    private final ImageView[] photos = new ImageView[MAX_PHOTOS];
    private final View[] slots = new View[MAX_PHOTOS];
    private final ObjectAnimator[] breathe = new ObjectAnimator[MAX_PHOTOS];
    private final TextView hint;
    private final float unit;
    private final String baseUrl;
    private final String anonKey;
    private static final long TURN_MS = 3_000;   // one photo in colour at a time
    private static final long TINT_MS = 900;     // how long the change of colour takes
    private final float[] colour = new float[MAX_PHOTOS];
    private int shownCount;
    private int active = -1;
    private final Runnable turn = this::nextColour;
    private long loadedAt;
    private boolean loading;
    private final Runnable reload = this::load;

    PhotoFrame(Context context, float unit, Typeface face) {
        super(context);
        this.unit = unit;
        String url = context.getString(R.string.supabase_url).trim();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.anonKey = context.getString(R.string.supabase_anon_key).trim();
        final float radius = 14 * unit;
        for (int i = 0; i < MAX_PHOTOS; i++) {
            FrameLayout slot = new FrameLayout(context);
            GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0x26FFFFFF, 0x0AFFFFFF});
            glass.setCornerRadius(radius);
            glass.setStroke(Math.max(1, (int) unit), 0x40FFFFFF);
            slot.setBackground(glass);
            slot.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius); }
            });
            slot.setClipToOutline(true);
            ImageView image = new ImageView(context);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setAlpha(0f);
            slot.addView(image, new LayoutParams(-1, -1));
            GradientDrawable rim = new GradientDrawable();
            rim.setColor(0);
            rim.setCornerRadius(radius);
            rim.setStroke(Math.max(1, (int) unit), 0x33FFFFFF);
            slot.setForeground(rim);
            int[] s = SLOTS[i];
            LayoutParams lp = new LayoutParams((int) (s[2] * unit), (int) (s[3] * unit), Gravity.TOP | Gravity.START);
            lp.leftMargin = (int) (s[0] * unit);
            lp.topMargin = (int) (s[1] * unit);
            addView(slot, lp);
            photos[i] = image;
            slots[i] = slot;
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
        removeCallbacks(turn);
        if (!hasFocus) return;
        if (shownCount > 0) postDelayed(turn, TURN_MS);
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
        removeCallbacks(turn);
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
                show(shown);
            });
        }).start();
    }

    /** Puts the photos into the frames, each fading in a beat after the one before. */
    private void show(List<Bitmap> bitmaps) {
        removeCallbacks(turn);
        shownCount = bitmaps.size();
        active = -1;
        for (int i = 0; i < MAX_PHOTOS; i++) {
            final ImageView image = photos[i];
            if (breathe[i] != null) { breathe[i].cancel(); breathe[i] = null; }
            if (i >= bitmaps.size()) {
                image.animate().alpha(0f).setDuration(400).start();
                continue;
            }
            image.setImageBitmap(bitmaps.get(i));
            setColour(i, 0f);
            image.setScaleX(1f);
            image.setScaleY(1f);
            image.setAlpha(0f);
            image.animate().alpha(1f).setStartDelay(i * 160L).setDuration(900).start();
            ObjectAnimator b = ObjectAnimator.ofPropertyValuesHolder(image,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.09f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.09f));
            b.setDuration(9_000 + (i % 3) * 2_500L);
            b.setRepeatCount(ObjectAnimator.INFINITE);
            b.setRepeatMode(ObjectAnimator.REVERSE);
            b.setInterpolator(new AccelerateDecelerateInterpolator());
            b.setStartDelay(i * 700L);
            b.start();
            breathe[i] = b;
        }
        if (shownCount > 0) postDelayed(turn, 1_400);
    }

    private void setColour(int i, float amount) {
        colour[i] = amount;
        android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
        m.setSaturation(amount);
        photos[i].setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
    }

    /** Every 3 seconds the colour moves to the next photo; the one before fades back to black and white. */
    private void nextColour() {
        if (shownCount == 0) return;
        final int from = active;
        final int to = (active + 1) % shownCount;
        active = to;
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(TINT_MS);
        a.setInterpolator(new AccelerateDecelerateInterpolator());
        a.addUpdateListener(v -> {
            float t = (float) v.getAnimatedValue();
            setColour(to, t);
            if (from >= 0 && from != to) setColour(from, 1f - t);
        });
        a.start();
        postDelayed(turn, TURN_MS);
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

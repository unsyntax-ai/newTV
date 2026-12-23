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
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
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
 * Photo frame. The photos come from the admin panel (Supabase) when it is set up in
 * res/values/supabase.xml, otherwise from the TV or a USB drive. One photo every 9 seconds, each
 * fading in while it drifts and slowly zooms. The TV only downloads: it never uploads anything.
 */
final class PhotoFrame extends FrameLayout {
    private static final String LOCAL_PERMISSION = Build.VERSION.SDK_INT >= 33
            ? "android.permission.READ_MEDIA_IMAGES" : "android.permission.READ_EXTERNAL_STORAGE";
    private static final long INTERVAL_MS = 9_000;
    private static final long FADE_MS = 1_400;
    private static final long RELIST_MS = 10 * 60_000L;   // look for new photos every 10 minutes
    private static final int MAX_PHOTOS = 9;   // the admin sets up to 9 canvas photos

    private final ImageView[] layers = new ImageView[2];
    private final ObjectAnimator[] drift = new ObjectAnimator[2];
    private final TextView hint;
    private final float unit;
    private final String baseUrl;
    private final String anonKey;
    private int front;
    private int next;

    private List<String> remotePaths = new ArrayList<>();
    private long listedAt;
    private final Runnable advance = this::showNext;

    PhotoFrame(Context context, float unit, Typeface face) {
        super(context);
        this.unit = unit;
        String url = context.getString(R.string.supabase_url).trim();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.anonKey = context.getString(R.string.supabase_anon_key).trim();
        setBackgroundColor(0xFF141416);
        for (int i = 0; i < 2; i++) {
            layers[i] = new ImageView(context);
            layers[i].setScaleType(ImageView.ScaleType.CENTER_CROP);
            layers[i].setAlpha(0f);
            addView(layers[i], new LayoutParams(-1, -1));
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
        removeCallbacks(advance);
        if (!hasFocus) return;
        if (remote()) {
            post(advance);
            return;
        }
        if (getContext().checkSelfPermission(LOCAL_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            post(advance);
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
        removeCallbacks(advance);
        super.onDetachedFromWindow();
    }

    private void showNext() {
        removeCallbacks(advance);
        postDelayed(advance, INTERVAL_MS);
        new Thread(() -> {
            Bitmap bitmap = null;
            String message = null;
            try {
                if (remote()) {
                    bitmap = nextRemote();
                    if (bitmap == null) message = "No photos yet. Add some in the admin panel.";
                } else {
                    bitmap = nextLocal();
                    if (bitmap == null) message = "Plug in a USB drive with photos";
                }
            } catch (Exception ignored) {
                // No connection or an unreadable photo: keep what is showing and try at the next turn.
            }
            final Bitmap shown = bitmap;
            final String text = message;
            post(() -> {
                if (shown != null) crossfadeTo(shown);
                else if (text != null && layers[front].getAlpha() == 0f) hint.setText(text);
            });
        }).start();
    }

    // ---- photos from the admin panel -------------------------------------------------------------

    private Bitmap nextRemote() throws Exception {
        if (remotePaths.isEmpty() || System.currentTimeMillis() - listedAt > RELIST_MS) {
            List<String> fresh = fetchList();
            remotePaths = fresh;
            listedAt = System.currentTimeMillis();
            pruneCache(fresh);
        }
        if (remotePaths.isEmpty()) return null;
        String path = remotePaths.get(next++ % remotePaths.size());
        File file = new File(cacheDir(), path.replace('/', '_'));
        if (!file.exists()) download(baseUrl + "/storage/v1/object/public/media/" + Uri.encode(path, "/"), file);
        return decodeFile(file);
    }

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

    private Bitmap nextLocal() throws Exception {
        if (getContext().checkSelfPermission(LOCAL_PERMISSION) != PackageManager.PERMISSION_GRANTED) return null;
        List<Long> ids = new ArrayList<>();
        try (Cursor c = getContext().getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media._ID}, null, null,
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            while (c != null && c.moveToNext() && ids.size() < 200) ids.add(c.getLong(0));
        }
        if (ids.isEmpty()) return null;
        Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ids.get(next++ % ids.size()));
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, options);
        }
        options.inJustDecodeBounds = false;
        options.inSampleSize = sampleFor(options);
        try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, options);
        }
    }

    // ---- showing a photo ------------------------------------------------------------------------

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
        while (options.outWidth / sample > 900 || options.outHeight / sample > 900) sample *= 2;
        return sample;
    }

    private void crossfadeTo(Bitmap bitmap) {
        hint.setVisibility(GONE);
        final int inIndex = 1 - front;
        ImageView in = layers[inIndex];
        ImageView out = layers[front];
        front = inIndex;

        in.setImageBitmap(bitmap);
        if (drift[inIndex] != null) drift[inIndex].cancel();
        in.setScaleX(1f);
        in.setScaleY(1f);
        in.setTranslationX(0f);
        in.setAlpha(0f);
        in.animate().alpha(1f).setDuration(FADE_MS).start();
        // A slow drift and zoom for the whole time the photo is on screen.
        ObjectAnimator move = ObjectAnimator.ofPropertyValuesHolder(in,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.14f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.14f),
                PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f, -14f * unit));
        move.setDuration(INTERVAL_MS + FADE_MS + 600);
        move.setInterpolator(new LinearInterpolator());
        move.start();
        drift[inIndex] = move;
        out.animate().alpha(0f).setDuration(FADE_MS).start();
    }
}

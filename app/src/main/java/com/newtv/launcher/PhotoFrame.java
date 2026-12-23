package com.newtv.launcher;

import android.app.Activity;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.widget.ImageView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Slideshow of the newest photos on the TV or a USB drive. One photo every 30 seconds, nothing leaves the TV. */
final class PhotoFrame extends ImageView {
    private static final String PERMISSION = Build.VERSION.SDK_INT >= 33
            ? "android.permission.READ_MEDIA_IMAGES" : "android.permission.READ_EXTERNAL_STORAGE";
    private static final long INTERVAL_MS = 30_000;

    private int next;
    private final Runnable advance = this::showNext;

    PhotoFrame(Context context) {
        super(context);
        setScaleType(ScaleType.CENTER_CROP);
        setVisibility(INVISIBLE);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        removeCallbacks(advance);
        if (!hasFocus) return;
        if (getContext().checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            post(advance);
            return;
        }
        // Ask once. After a "no" the home screen never asks again.
        SharedPreferences prefs = getContext().getSharedPreferences("photo_frame", Context.MODE_PRIVATE);
        if (!prefs.getBoolean("asked", false) && getContext() instanceof Activity) {
            prefs.edit().putBoolean("asked", true).apply();
            ((Activity) getContext()).requestPermissions(new String[]{PERMISSION}, 1);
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
            try {
                List<Long> ids = new ArrayList<>();
                try (Cursor c = getContext().getContentResolver().query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.Images.Media._ID}, null, null,
                        MediaStore.Images.Media.DATE_ADDED + " DESC")) {
                    while (c != null && c.moveToNext() && ids.size() < 200) ids.add(c.getLong(0));
                }
                if (ids.isEmpty()) return;
                Bitmap bitmap = decode(ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ids.get(next++ % ids.size())));
                if (bitmap != null) post(() -> {
                    setImageBitmap(bitmap);
                    setVisibility(VISIBLE);
                });
            } catch (Exception ignored) {
                // Unreadable photo or unplugged drive: try again at the next turn.
            }
        }).start();
    }

    // Downsample so a large photo cannot exhaust the TV's memory.
    private Bitmap decode(Uri uri) throws Exception {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, options);
        }
        int sample = 1;
        while (options.outWidth / sample > 1000 || options.outHeight / sample > 1000) sample *= 2;
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample;
        try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, options);
        }
    }
}

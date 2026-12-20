package com.gathin.tvhome;

import android.Manifest;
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
import android.util.AttributeSet;
import android.widget.ImageView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** A framed slideshow of the newest photos on the TV or its USB drive, one every 30 seconds. */
public class PhotoFrame extends ImageView {
    private static final String PERMISSION = Build.VERSION.SDK_INT >= 33
            ? "android.permission.READ_MEDIA_IMAGES" : Manifest.permission.READ_EXTERNAL_STORAGE;
    private int next;
    private final Runnable advance = this::showNext;

    public PhotoFrame(Context context, AttributeSet attrs) {
        super(context, attrs);
        setVisibility(INVISIBLE);
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        removeCallbacks(advance);
        if (!focused) return;
        if (getContext().checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            post(advance);
            return;
        }
        // Ask once; after a "no" the home screen never nags.
        SharedPreferences prefs = getContext().getSharedPreferences("photo_frame", Context.MODE_PRIVATE);
        if (!prefs.getBoolean("asked", false) && getContext() instanceof Activity) {
            prefs.edit().putBoolean("asked", true).apply();
            ((Activity) getContext()).requestPermissions(new String[]{PERMISSION}, 4201);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(advance);
        super.onDetachedFromWindow();
    }

    private void showNext() {
        removeCallbacks(advance);
        postDelayed(advance, 30_000);
        new Thread(() -> {
            try {
                List<Long> ids = new ArrayList<>();
                try (Cursor c = getContext().getContentResolver().query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, new String[]{MediaStore.Images.Media._ID},
                        null, null, MediaStore.Images.Media.DATE_ADDED + " DESC")) {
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
                // An unreadable photo or an unplugged drive: try again at the next turn.
            }
        }).start();
    }

    // Downsample so large photos do not run the TV out of memory.
    private Bitmap decode(Uri uri) throws Exception {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, options);
        }
        int sample = 1;
        while (options.outWidth / sample > 960 || options.outHeight / sample > 960) sample *= 2;
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample;
        try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, options);
        }
    }
}

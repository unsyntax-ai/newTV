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
import android.graphics.Color;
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

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Photo frame: the newest pictures on the TV or a USB drive, one every 9 seconds. Each one fades in
 * while drifting and slowly zooming, like a slow camera move. Nothing leaves the TV.
 */
final class PhotoFrame extends FrameLayout {
    private static final String PERMISSION = Build.VERSION.SDK_INT >= 33
            ? "android.permission.READ_MEDIA_IMAGES" : "android.permission.READ_EXTERNAL_STORAGE";
    private static final long INTERVAL_MS = 9_000;
    private static final long FADE_MS = 1_400;

    private final ImageView[] layers = new ImageView[2];
    private final TextView hint;
    private final float unit;
    private int front;
    private int next;
    private ObjectAnimator[] drift = new ObjectAnimator[2];
    private final Runnable advance = this::showNext;

    PhotoFrame(Context context, float unit, Typeface face) {
        super(context);
        this.unit = unit;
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

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        removeCallbacks(advance);
        if (!hasFocus) return;
        if (getContext().checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            post(advance);
            return;
        }
        hint.setText("Allow photos to show your pictures here");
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
            Bitmap bitmap = null;
            boolean any = false;
            try {
                List<Long> ids = new ArrayList<>();
                try (Cursor c = getContext().getContentResolver().query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.Images.Media._ID}, null, null,
                        MediaStore.Images.Media.DATE_ADDED + " DESC")) {
                    while (c != null && c.moveToNext() && ids.size() < 200) ids.add(c.getLong(0));
                }
                any = !ids.isEmpty();
                if (any) {
                    bitmap = decode(ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ids.get(next++ % ids.size())));
                }
            } catch (Exception ignored) {
                // Unreadable photo or unplugged drive: try again at the next turn.
            }
            final Bitmap shown = bitmap;
            final boolean found = any;
            post(() -> {
                if (shown != null) {
                    crossfadeTo(shown);
                } else if (!found) {
                    hint.setText("Plug in a USB drive with photos");
                }
            });
        }).start();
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

    // Downsample so a large photo cannot exhaust the TV's memory.
    private Bitmap decode(Uri uri) throws Exception {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, options);
        }
        int sample = 1;
        while (options.outWidth / sample > 900 || options.outHeight / sample > 900) sample *= 2;
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample;
        try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, options);
        }
    }
}

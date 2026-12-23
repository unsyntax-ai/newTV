package com.newtv.launcher;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The Picks screen: pictures, videos and links that people added in the admin panel. A large
 * preview of the selected pick sits on the left and a short list on the right. Pictures and videos
 * open full screen; a link opens in whichever app handles it (YouTube for YouTube links). A pick
 * leaves the list once it has been watched to the end or closed. That is remembered on this TV
 * only; the TV never writes anything back. Everything it downloads is checked: HTTPS only, known
 * hosts only, exact file-name shapes, and size limits.
 */
final class PicksPage extends FrameLayout {
    private static final int PREVIEW_W = 560;              // units
    private static final int PREVIEW_H = PREVIEW_W * 9 / 16;
    private static final int ROW_H = 58;
    private static final long MAX_PIC_BYTES = 9L * 1024 * 1024;
    private static final long MAX_THUMB_BYTES = 3L * 1024 * 1024;
    private static final String UUID = "[0-9a-f-]{36}";

    private static final class Item {
        String id, kind, path, url, thumb, title;
        boolean loaded;
        ImageView image;
    }

    private final float unit;
    private final Typeface regular, bold;
    private final String baseUrl, anonKey;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final SharedPreferences seenPrefs;

    private final TextView heading;
    private final TextView status;
    private final LinearLayout list;
    private final ScrollView scroll;
    private final LinearLayout stage;
    private final ImageView previewImage;
    private final TextView previewMark;
    private final TextView previewTitle;
    private final TextView previewKind;
    private final List<Item> all = new ArrayList<>();
    private final List<View> rows = new ArrayList<>();
    private boolean failed;
    private int generation;
    private int previewGeneration;
    private Item selected;

    PicksPage(Context context, float unit, Typeface regular, Typeface bold) {
        super(context);
        this.unit = unit;
        this.regular = regular;
        this.bold = bold;
        this.seenPrefs = context.getSharedPreferences("picks_seen", Context.MODE_PRIVATE);
        String url = context.getString(R.string.supabase_url).trim();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.anonKey = context.getString(R.string.supabase_anon_key).trim();

        LinearLayout page = new LinearLayout(context);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(u(56), u(28), u(56), 0);
        page.setClipChildren(false);
        heading = label("Picks", 26, Color.WHITE, bold);
        page.addView(heading);

        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setClipChildren(false);
        body.setPadding(0, u(22), 0, 0);

        // Left: the selected pick, large.
        stage = new LinearLayout(context);
        stage.setOrientation(LinearLayout.VERTICAL);
        FrameLayout box = new FrameLayout(context);
        box.setBackgroundColor(0xFF1C1C1E);
        box.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), u(20)); }
        });
        box.setClipToOutline(true);
        previewImage = new ImageView(context);
        previewImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        box.addView(previewImage, new LayoutParams(-1, -1));
        previewMark = label("", 34, Color.WHITE, bold);
        previewMark.setGravity(Gravity.CENTER);
        previewMark.setPadding(u(26), u(12), u(26), u(12));
        GradientDrawable mb = new GradientDrawable();
        mb.setColor(0x99000000);
        mb.setCornerRadius(u(60));
        previewMark.setBackground(mb);
        box.addView(previewMark, new LayoutParams(-2, -2, Gravity.CENTER));
        GradientDrawable rim = new GradientDrawable();
        rim.setColor(Color.TRANSPARENT);
        rim.setCornerRadius(u(20));
        rim.setStroke(Math.max(1, u(1)), 0x33FFFFFF);
        box.setForeground(rim);
        stage.addView(box, new LinearLayout.LayoutParams(u(PREVIEW_W), u(PREVIEW_H)));
        previewTitle = label("", 22, Color.WHITE, bold);
        previewTitle.setSingleLine();
        previewTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(u(PREVIEW_W), -2);
        tp.topMargin = u(16);
        stage.addView(previewTitle, tp);
        previewKind = label("", 14, 0x99FFFFFF, regular);
        LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(-2, -2);
        kp.topMargin = u(4);
        stage.addView(previewKind, kp);
        body.addView(stage, new LinearLayout.LayoutParams(-2, -2));

        // Right: the list.
        list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        scroll = new ScrollView(context);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setPadding(u(12), u(4), u(12), u(40));
        scroll.addView(list);
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> loadVisible());
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -1, 1f);
        sp.leftMargin = u(20);
        body.addView(scroll, sp);

        page.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
        addView(page, new LayoutParams(-1, -1));
        status = label("", 15, 0x99FFFFFF, regular);
        status.setGravity(Gravity.CENTER);
        status.setLineSpacing(u(6), 1f);
        addView(status, new LayoutParams(-1, -1));
        stage.setVisibility(INVISIBLE);
    }

    private int u(float v) {
        return Math.round(v * unit);
    }

    private TextView label(String text, float sizeU, int color, Typeface face) {
        TextView t = new TextView(getContext());
        t.setText(text);
        t.setTextColor(color);
        t.setTypeface(face);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeU * unit);
        return t;
    }

    private boolean remote() {
        return baseUrl.startsWith("https://") && !anonKey.isEmpty();
    }

    // ---- what has been watched (kept on this TV only) --------------------------------------------

    private Set<String> seen() {
        return new HashSet<>(seenPrefs.getStringSet("ids", new HashSet<String>()));
    }

    private void markSeen(Item it) {
        Set<String> ids = seen();
        ids.add(it.id);
        seenPrefs.edit().putStringSet("ids", ids).apply();
        int at = all.indexOf(it);
        all.remove(it);
        rebuild(Math.max(0, at));
    }

    // ---- loading the list -----------------------------------------------------------------------

    /** Called each time Picks opens. */
    void refresh() {
        final int mine = ++generation;
        if (!remote()) {
            status.setText("Picks is not connected yet.");
            return;
        }
        if (all.isEmpty()) status.setText("Loading...");
        pool.execute(() -> {
            List<Item> fresh = null;
            try {
                fresh = fetchItems();
            } catch (Exception ignored) {
                // Offline: keep showing what we have.
            }
            final List<Item> result = fresh;
            post(() -> {
                if (mine != generation) return;
                failed = result == null;
                if (result != null) {
                    Set<String> done = seen();
                    Set<String> present = new HashSet<>();
                    all.clear();
                    for (Item it : result) {
                        present.add(it.id);
                        if (!done.contains(it.id)) all.add(it);
                    }
                    done.retainAll(present);   // forget watched picks that are gone from the server
                    seenPrefs.edit().putStringSet("ids", done).apply();
                }
                rebuild(0);
                if (result != null) pool.execute(this::pruneCache);
            });
        });
    }
    private List<Item> fetchItems() throws Exception {
        HttpURLConnection c = open(baseUrl + "/rest/v1/items?select=id,kind,path,url,thumb,title"
                + "&kind=in.(pic,video,url)&order=created_at.desc&limit=220");
        try {
            if (c.getResponseCode() != 200) throw new Exception("list " + c.getResponseCode());
            StringBuilder sb = new StringBuilder();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    sb.append(new String(buf, 0, n, "UTF-8"));
                    if (sb.length() > 600_000) throw new Exception("too long");
                }
            }
            JSONArray array = new JSONArray(sb.toString());
            List<Item> out = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                Item it = parse(array.getJSONObject(i));
                if (it != null) out.add(it);
            }
            return out;
        } finally {
            c.disconnect();
        }
    }

    /** Anything that does not look exactly like what the admin panel makes is ignored. */
    private Item parse(JSONObject o) {
        Item it = new Item();
        it.id = o.optString("id", "");
        it.kind = o.optString("kind", "");
        it.title = o.optString("title", "");
        if (it.title.equals("null")) it.title = "";
        if (it.title.length() > 80) it.title = it.title.substring(0, 80);
        if (!it.id.matches(UUID)) return null;
        String path = o.optString("path", "");
        String thumb = o.optString("thumb", "");
        if (thumb.equals("null")) thumb = "";
        if (!thumb.isEmpty() && !thumbAllowed(thumb)) thumb = "";
        it.thumb = thumb.isEmpty() ? null : thumb;
        switch (it.kind) {
            case "pic":
                if (!path.matches("pic/" + UUID + "\\.(jpg|png|webp)")) return null;
                it.path = path;
                break;
            case "video":
                if (!path.matches("video/" + UUID + "\\.(mp4|webm)")) return null;
                it.path = path;
                break;
            case "url":
                String link = o.optString("url", "");
                if (link.length() > 500 || !link.startsWith("https://")) return null;
                it.url = link;
                break;
            default:
                return null;
        }
        return it;
    }

    private boolean thumbAllowed(String t) {
        return t.startsWith(baseUrl + "/storage/v1/object/public/media/thumb/") || t.startsWith("https://i.ytimg.com/vi/");
    }

    private String mediaUrl(String path) {
        return baseUrl + "/storage/v1/object/public/media/" + Uri.encode(path, "/");
    }

    // ---- building the screen --------------------------------------------------------------------

    private static String kindName(Item it) {
        return it.kind.equals("pic") ? "Photo" : it.kind.equals("video") ? "Video" : "Link";
    }

    private String titleOf(Item it) {
        if (!it.title.isEmpty()) return it.title;
        if (it.kind.equals("url")) {
            try {
                String host = Uri.parse(it.url).getHost();
                if (host != null) return host.startsWith("www.") ? host.substring(4) : host;
            } catch (Exception ignored) {
                // falls through
            }
        }
        return kindName(it);
    }

    /** Rebuilds the list and selects the pick at [index], or the one before it if that was the last. */
    private void rebuild(int index) {
        for (Item it : all) {
            it.loaded = false;
            it.image = null;
        }
        list.removeAllViews();
        rows.clear();
        selected = null;
        heading.setText(all.isEmpty() ? "Picks" : "Picks  \u00B7  " + all.size());

        if (all.isEmpty()) {
            stage.setVisibility(INVISIBLE);
            status.setVisibility(VISIBLE);
            status.setText(failed ? "Can't reach the server.\nPicks will appear when the TV is online."
                    : "Nothing new.\nPictures, videos and links your people share will appear here.");
            return;
        }
        status.setVisibility(GONE);
        stage.setVisibility(VISIBLE);
        for (Item it : all) {
            View row = row(it);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, u(ROW_H));
            lp.bottomMargin = u(8);
            list.addView(row, lp);
            rows.add(row);
        }
        scroll.scrollTo(0, 0);
        post(this::loadVisible);
        int at = Math.min(index, rows.size() - 1);
        rows.get(at).requestFocus();
    }

    private View row(final Item it) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(u(9), u(7), u(14), u(7));
        row.setFocusable(true);
        row.setClickable(true);
        row.setTag(it);
        final GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0x00FFFFFF, 0x00FFFFFF});
        bg.setCornerRadius(u(16));
        row.setBackground(bg);

        ImageView thumb = new ImageView(getContext());
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(0xFF1C1C1E);
        thumb.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), u(8)); }
        });
        thumb.setClipToOutline(true);
        it.image = thumb;
        row.addView(thumb, new LinearLayout.LayoutParams(u(72), u(40)));

        LinearLayout words = new LinearLayout(getContext());
        words.setOrientation(LinearLayout.VERTICAL);
        TextView name = label(titleOf(it), 14, Color.WHITE, bold);
        name.setSingleLine();
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(name);
        words.addView(label(kindName(it), 11, 0x99FFFFFF, regular));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, -2, 1f);
        wp.leftMargin = u(12);
        row.addView(words, wp);

        row.setOnFocusChangeListener((v, focused) -> {
            if (focused) {
                bg.setColors(new int[]{0x4DFFFFFF, 0x1FFFFFFF});
                bg.setStroke(Math.max(1, u(1)), 0x80FFFFFF);
                select(it);
            } else {
                bg.setColors(new int[]{0x00FFFFFF, 0x00FFFFFF});
                bg.setStroke(0, 0);
            }
            v.animate().scaleX(focused ? 1.03f : 1f).scaleY(focused ? 1.03f : 1f).setDuration(260)
                    .setInterpolator(new OvershootInterpolator(1.4f)).start();
        });
        row.setOnClickListener(v -> open(it));
        return row;
    }

    /** Shows the selected pick large, with a soft crossfade. */
    private void select(final Item it) {
        if (it == selected) return;
        selected = it;
        final int mine = ++previewGeneration;
        previewTitle.setText(titleOf(it));
        previewKind.setText(kindName(it) + "  \u00B7  Press OK to open");
        previewMark.setText(it.kind.equals("video") ? "\u25B6" : it.kind.equals("url") ? "LINK" : "");
        previewMark.setVisibility(it.kind.equals("pic") ? GONE : VISIBLE);
        previewImage.animate().alpha(0f).setDuration(140).start();
        final String source = it.kind.equals("pic") ? mediaUrl(it.path) : it.thumb;
        if (source == null) return;
        pool.execute(() -> {
            Bitmap b = null;
            try {
                b = decode(cached(it.id + (it.kind.equals("pic") ? "" : "_t"), source,
                        it.kind.equals("pic") ? MAX_PIC_BYTES : MAX_THUMB_BYTES), 960, Bitmap.Config.RGB_565);
            } catch (Exception ignored) {
                // No picture for this one: the dark box stays.
            }
            final Bitmap shown = b;
            post(() -> {
                if (mine != previewGeneration) return;
                previewImage.setImageBitmap(shown);
                previewImage.animate().alpha(1f).setDuration(320).start();
            });
        });
    }

    // ---- small pictures in the list: only the rows near the screen are loaded ---------------------

    private void loadVisible() {
        int top = scroll.getScrollY();
        int bottom = top + scroll.getHeight();
        int margin = u(ROW_H * 2);
        for (View row : rows) {
            Item it = (Item) row.getTag();
            boolean near = row.getBottom() > top - margin && row.getTop() < bottom + margin;
            if (near && !it.loaded) {
                it.loaded = true;
                loadThumb(it);
            } else if (!near && it.loaded) {
                it.loaded = false;
                if (it.image != null) it.image.setImageDrawable(null);
            }
        }
    }

    private void loadThumb(final Item it) {
        final String source = it.kind.equals("pic") ? mediaUrl(it.path) : it.thumb;
        if (source == null) return;
        final ImageView target = it.image;
        pool.execute(() -> {
            Bitmap b = null;
            try {
                File f = cached(it.id + (it.kind.equals("pic") ? "" : "_t"), source,
                        it.kind.equals("pic") ? MAX_PIC_BYTES : MAX_THUMB_BYTES);
                b = decode(f, 240, Bitmap.Config.RGB_565);
            } catch (Exception ignored) {
                // No picture for this one: the dark tile stays.
            }
            final Bitmap shown = b;
            post(() -> {
                if (shown != null && it.loaded && it.image == target) target.setImageBitmap(shown);
            });
        });
    }

    // ---- opening one ------------------------------------------------------------------------------

    private void open(Item it) {
        switch (it.kind) {
            case "pic":
                showPicture(it);
                break;
            case "video":
                showVideo(it);
                break;
            case "url":
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(it.url));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    getContext().startActivity(i);
                    markSeen(it);
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(getContext(), "No app on this TV can open that link", Toast.LENGTH_LONG).show();
                }
                break;
        }
    }

    private Dialog fullScreen() {
        Dialog d = new Dialog(getContext(), android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        return d;
    }

    private void showPicture(final Item it) {
        final Dialog d = fullScreen();
        final ImageView v = new ImageView(getContext());
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setBackgroundColor(Color.BLACK);
        d.setContentView(v);
        final boolean[] viewed = {false};
        d.setOnDismissListener(x -> {
            if (viewed[0]) markSeen(it);
        });
        d.show();
        pool.execute(() -> {
            Bitmap b = null;
            try {
                b = decode(cached(it.id, mediaUrl(it.path), MAX_PIC_BYTES), 1600, Bitmap.Config.ARGB_8888);
            } catch (Exception ignored) {
                // Falls through to the message below.
            }
            final Bitmap shown = b;
            post(() -> {
                if (!d.isShowing()) return;
                if (shown != null) {
                    viewed[0] = true;
                    v.setImageBitmap(shown);
                } else {
                    d.dismiss();
                    Toast.makeText(getContext(), "Could not load this picture", Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void showVideo(final Item it) {
        final Dialog d = fullScreen();
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(getContext());
        root.setBackgroundColor(Color.BLACK);
        final VideoView video = new VideoView(getContext());
        root.addView(video, new LayoutParams(-1, -1, Gravity.CENTER));
        final TextView note = label("Loading...", 16, Color.WHITE, bold);
        note.setGravity(Gravity.CENTER);
        note.setPadding(u(22), u(10), u(22), u(10));
        GradientDrawable nb = new GradientDrawable();
        nb.setColor(0x99000000);
        nb.setCornerRadius(u(30));
        note.setBackground(nb);
        root.addView(note, new LayoutParams(-2, -2, Gravity.CENTER));
        d.setContentView(root);

        final boolean[] started = {false};
        final Runnable hide = () -> note.setVisibility(GONE);
        video.setOnPreparedListener(mp -> {
            started[0] = true;
            note.setVisibility(GONE);
            video.start();
        });
        video.setOnErrorListener((mp, what, extra) -> {
            d.dismiss();
            Toast.makeText(getContext(), "Could not play this video", Toast.LENGTH_LONG).show();
            return true;
        });
        video.setOnCompletionListener(mp -> d.dismiss());
        d.setOnDismissListener(x -> {
            video.stopPlayback();
            if (started[0]) markSeen(it);   // finished, or closed after starting
        });
        d.setOnKeyListener((dialog, key, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            String text = null;
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    if (video.isPlaying()) {
                        video.pause();
                        text = "Paused";
                    } else {
                        video.start();
                        text = "Playing";
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    video.seekTo(Math.max(0, video.getCurrentPosition() - 10_000));
                    text = "-10 s";
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    video.seekTo(Math.min(video.getDuration(), video.getCurrentPosition() + 10_000));
                    text = "+10 s";
                    break;
                default:
                    return false;   // Back and the rest behave as usual
            }
            note.setText(text);
            note.setVisibility(VISIBLE);
            note.removeCallbacks(hide);
            if (!text.equals("Paused")) note.postDelayed(hide, 900);
            return true;
        });
        d.show();
        video.setVideoURI(Uri.parse(mediaUrl(it.path)));
    }
    // ---- network and files ------------------------------------------------------------------------

    private HttpURLConnection open(String address) throws Exception {
        URL url = new URL(address);
        if (!"https".equals(url.getProtocol())) throw new Exception("https only");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(8_000);
        c.setReadTimeout(20_000);
        // The public key goes to our own server only, never to another host.
        if (address.startsWith(baseUrl + "/")) {
            c.setRequestProperty("apikey", anonKey);
            c.setRequestProperty("Authorization", "Bearer " + anonKey);
        }
        return c;
    }

    private File cacheDir() {
        File d = new File(getContext().getCacheDir(), "picks");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private File cached(String name, String address, long limit) throws Exception {
        if (!name.matches("[0-9a-f-]{36}(_t)?")) throw new Exception("name");
        File target = new File(cacheDir(), name);
        if (target.exists()) return target;
        File tmp = new File(target.getPath() + ".part");
        HttpURLConnection c = open(address);
        try {
            if (c.getResponseCode() != 200) throw new Exception("http " + c.getResponseCode());
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > limit) throw new Exception("too large");
                    out.write(buf, 0, n);
                }
            }
            if (!tmp.renameTo(target)) throw new Exception("rename");
            return target;
        } finally {
            c.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }

    /** Anything no longer in the list is removed from the TV's cache, and the cache stays small. */
    void pruneCache() {
        Set<String> keep = new HashSet<>();
        for (Item it : all) {
            keep.add(it.id);
            keep.add(it.id + "_t");
        }
        File[] files = cacheDir().listFiles();
        if (files == null) return;
        for (File f : files) if (!keep.contains(f.getName())) f.delete();
    }

    private Bitmap decode(File f, int maxSide, Bitmap.Config config) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int sample = 1;
        while (o.outWidth / (sample * 2) >= maxSide || o.outHeight / (sample * 2) >= maxSide) sample *= 2;
        o.inJustDecodeBounds = false;
        o.inSampleSize = sample;
        o.inPreferredConfig = config;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null) f.delete();   // a broken download is fetched again next time
        return b;
    }
}

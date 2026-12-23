package com.newtv.launcher;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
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
 * The Picks screen: pictures, videos and links that people added in the admin panel. Pictures and
 * videos open full screen; a link opens in whichever app handles it (YouTube for YouTube links).
 * The TV only reads. Everything it downloads is checked: HTTPS only, known hosts only, exact
 * file-name shapes, and size limits.
 */
final class PicksPage extends FrameLayout {
    private static final int COLUMNS = 4;
    private static final int GAP = 16;
    private static final int TILE_W = 193;                 // units; 4 columns fit the page
    private static final int TILE_H = TILE_W * 9 / 16;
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

    private final TextView status;
    private final LinearLayout pills;
    private final LinearLayout grid;
    private final ScrollView scroll;
    private final List<Item> all = new ArrayList<>();
    private final List<View> tiles = new ArrayList<>();
    private String filter = "all";
    private boolean failed;
    private int generation;

    PicksPage(Context context, float unit, Typeface regular, Typeface bold) {
        super(context);
        this.unit = unit;
        this.regular = regular;
        this.bold = bold;
        String url = context.getString(R.string.supabase_url).trim();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.anonKey = context.getString(R.string.supabase_anon_key).trim();

        LinearLayout page = new LinearLayout(context);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(u(56), u(28), u(56), 0);
        page.setClipChildren(false);

        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(label("Picks", 26, Color.WHITE, bold), new LinearLayout.LayoutParams(0, -2, 1f));
        pills = new LinearLayout(context);
        pills.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(pills);
        page.addView(head);

        status = label("", 15, 0x99FFFFFF, regular);
        status.setGravity(Gravity.CENTER);
        status.setLineSpacing(u(6), 1f);

        grid = new LinearLayout(context);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        scroll = new ScrollView(context);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setPadding(u(14), u(26), u(14), u(40));
        scroll.addView(grid);
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> loadVisible());
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        addView(page, new LayoutParams(-1, -1));
        addView(status, new LayoutParams(-1, -1));
        buildPills();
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
                    all.clear();
                    all.addAll(result);
                }
                rebuild(true);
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

    private void buildPills() {
        pills.removeAllViews();
        String[][] defs = {{"all", "All"}, {"pic", "Pictures"}, {"video", "Videos"}, {"url", "Links"}};
        for (String[] d : defs) {
            final String id = d[0];
            TextView p = label(d[1], 14, Color.WHITE, bold);
            p.setGravity(Gravity.CENTER);
            p.setPadding(u(22), u(9), u(22), u(9));
            p.setFocusable(true);
            p.setClickable(true);
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0x38FFFFFF, 0x10FFFFFF});
            bg.setCornerRadius(u(40));
            p.setBackground(bg);
            p.setTag(id);
            styleCheck(p, bg, false);
            p.setOnFocusChangeListener((v, focused) -> {
                styleCheck(p, bg, focused);
                p.animate().scaleX(focused ? 1.09f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(320)
                        .setInterpolator(new OvershootInterpolator(2f)).start();
            });
            p.setOnClickListener(v -> {
                filter = id;
                rebuild(false);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = u(10);
            pills.addView(p, lp);
        }
    }

    private void styleCheck(TextView p, GradientDrawable bg, boolean focused) {
        boolean chosen = filter.equals(p.getTag());
        if (focused) {
            bg.setColors(new int[]{0xFFFFFFFF, 0xE6E4E6EE});
            bg.setStroke(Math.max(1, u(1)), 0xFFFFFFFF);
            p.setTextColor(Color.BLACK);
        } else if (chosen) {
            bg.setColors(new int[]{0x99FFFFFF, 0x55FFFFFF});
            bg.setStroke(Math.max(1, u(1)), 0xAAFFFFFF);
            p.setTextColor(Color.WHITE);
        } else {
            bg.setColors(new int[]{0x38FFFFFF, 0x10FFFFFF});
            bg.setStroke(Math.max(1, u(1)), 0x40FFFFFF);
            p.setTextColor(Color.WHITE);
        }
    }

    private void restylePills() {
        for (int i = 0; i < pills.getChildCount(); i++) {
            TextView p = (TextView) pills.getChildAt(i);
            styleCheck(p, (GradientDrawable) p.getBackground(), p.isFocused());
        }
    }

    private void rebuild(boolean focusFirst) {
        // Let go of the old pictures before building the new grid.
        for (Item it : all) {
            it.loaded = false;
            it.image = null;
        }
        grid.removeAllViews();
        tiles.clear();
        restylePills();

        List<Item> shown = new ArrayList<>();
        for (Item it : all) if (filter.equals("all") || it.kind.equals(filter)) shown.add(it);

        if (shown.isEmpty()) {
            status.setVisibility(VISIBLE);
            status.setText(failed ? "Can't reach the server.\nPicks will appear when the TV is online."
                    : "Nothing here yet.\nPictures, videos and links your people add will appear here.");
            return;
        }
        status.setVisibility(GONE);

        LinearLayout row = null;
        for (int i = 0; i < shown.size(); i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(getContext());
                row.setClipChildren(false);
                grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            View tile = tile(shown.get(i));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(u(TILE_W), u(TILE_H));
            lp.rightMargin = (i % COLUMNS) < COLUMNS - 1 ? u(GAP) : 0;
            lp.bottomMargin = u(GAP);
            row.addView(tile, lp);
            tiles.add(tile);
        }
        scroll.scrollTo(0, 0);
        post(this::loadVisible);
        if (focusFirst && !tiles.isEmpty()) tiles.get(0).requestFocus();
    }

    private View tile(Item it) {
        FrameLayout tile = new FrameLayout(getContext());
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setTag(it);
        tile.setBackgroundColor(0xFF1C1C1E);
        tile.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), u(12));
            }
        });
        tile.setClipToOutline(true);

        ImageView image = new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        it.image = image;
        tile.addView(image, new LayoutParams(-1, -1));

        // A mark for what it is, and the title for videos and links.
        String mark = it.kind.equals("video") ? "\u25B6" : it.kind.equals("url") ? "LINK" : "";
        if (!mark.isEmpty()) {
            TextView m = label(mark, 11, Color.WHITE, bold);
            m.setGravity(Gravity.CENTER);
            m.setPadding(u(9), u(3), u(9), u(3));
            GradientDrawable mb = new GradientDrawable();
            mb.setColor(0x99000000);
            mb.setCornerRadius(u(20));
            m.setBackground(mb);
            LayoutParams mp = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            mp.setMargins(u(8), u(8), 0, 0);
            tile.addView(m, mp);
        }
        if (!it.title.isEmpty() && !it.kind.equals("pic")) {
            TextView t = label(it.title, 11, Color.WHITE, regular);
            t.setSingleLine();
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(u(9), u(16), u(9), u(6));
            t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xB3000000}));
            tile.addView(t, new LayoutParams(-1, -2, Gravity.BOTTOM));
        }

        final GradientDrawable rim = new GradientDrawable();
        rim.setColor(Color.TRANSPARENT);
        rim.setCornerRadius(u(12));
        rim.setStroke(Math.max(2, u(2)), 0xFFFFFFFF);
        tile.setOnFocusChangeListener((v, focused) -> {
            v.setForeground(focused ? rim : null);
            v.setElevation(focused ? u(8) : 0);
            v.animate().scaleX(focused ? 1.08f : 1f).scaleY(focused ? 1.08f : 1f).setDuration(260)
                    .setInterpolator(new OvershootInterpolator(1.4f)).start();
        });
        tile.setOnClickListener(v -> open(it));
        return tile;
    }

    // ---- pictures in the grid: only the rows near the screen are loaded --------------------------

    private void loadVisible() {
        int top = scroll.getScrollY();
        int bottom = top + scroll.getHeight();
        int margin = u(TILE_H + GAP);
        for (View tile : tiles) {
            Item it = (Item) tile.getTag();
            View row = (View) tile.getParent();
            int y = row.getTop() + scroll.getPaddingTop();
            boolean near = y + row.getHeight() > top - margin && y < bottom + margin;
            if (near && !it.loaded) {
                it.loaded = true;
                loadThumb(it);
            } else if (!near && it.loaded) {
                it.loaded = false;
                it.image.setImageDrawable(null);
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
                b = decode(f, 320, Bitmap.Config.RGB_565);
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
                if (shown != null) v.setImageBitmap(shown);
                else {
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

        final Runnable hide = () -> note.setVisibility(GONE);
        video.setOnPreparedListener(mp -> {
            note.setVisibility(GONE);
            video.start();
        });
        video.setOnErrorListener((mp, what, extra) -> {
            d.dismiss();
            Toast.makeText(getContext(), "Could not play this video", Toast.LENGTH_LONG).show();
            return true;
        });
        video.setOnCompletionListener(mp -> d.dismiss());
        d.setOnDismissListener(x -> video.stopPlayback());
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

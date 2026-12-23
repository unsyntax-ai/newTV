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
import android.widget.HorizontalScrollView;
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
 * The Picks screen. Across the top are the people who shared something, each with a round profile
 * picture. Choosing one shows what that person added, in separate rows: pictures, then videos (and
 * links, for the admin). Pictures and videos open full screen; a link opens in whichever app handles
 * it. The TV only reads; it never writes anything back. Everything it downloads is checked: HTTPS
 * only, known hosts only, exact file-name shapes, and size limits.
 */
final class PicksPage extends FrameLayout {
    private static final int FACE = 64;                    // units: profile picture diameter
    private static final int CELL_W = 208;
    private static final int CELL_H = CELL_W * 9 / 16;
    private static final long MAX_PIC_BYTES = 9L * 1024 * 1024;
    private static final long MAX_THUMB_BYTES = 3L * 1024 * 1024;
    private static final long MAX_FACE_BYTES = 1024L * 1024;
    private static final String UUID = "[0-9a-f-]{36}";
    private static final String ADMIN_ID = "00000000-0000-0000-0000-000000000001";

    private static final class Person {
        String id, name, avatar;
        GradientDrawable frame;   // the round picture's outline
        boolean focused;
    }

    private static final class Item {
        String id, owner, kind, path, url, thumb, title;
        ImageView image;
    }

    private final float unit;
    private final Typeface regular, bold;
    private final String baseUrl, anonKey;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    private final TextView status;
    private final LinearLayout faces;
    private final HorizontalScrollView facesScroll;
    private final LinearLayout rowsBox;
    private final ScrollView rowsScroll;
    private final List<Person> people = new ArrayList<>();
    private final List<Item> all = new ArrayList<>();
    private boolean failed;
    private int generation;
    private int shownGeneration;
    private Person shown;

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
        page.addView(label("Picks", 26, Color.WHITE, bold));

        // Top: one round profile picture per person.
        faces = new LinearLayout(context);
        faces.setOrientation(LinearLayout.HORIZONTAL);
        faces.setClipChildren(false);
        facesScroll = new HorizontalScrollView(context);
        facesScroll.setHorizontalScrollBarEnabled(false);
        facesScroll.setClipChildren(false);
        facesScroll.setClipToPadding(false);
        facesScroll.setPadding(u(8), u(18), u(8), u(8));
        facesScroll.addView(faces);
        page.addView(facesScroll, new LinearLayout.LayoutParams(-1, -2));

        // Below: that person's pictures and videos, each kind on its own row.
        rowsBox = new LinearLayout(context);
        rowsBox.setOrientation(LinearLayout.VERTICAL);
        rowsBox.setClipChildren(false);
        rowsScroll = new ScrollView(context);
        rowsScroll.setVerticalScrollBarEnabled(false);
        rowsScroll.setClipChildren(false);
        rowsScroll.setClipToPadding(false);
        rowsScroll.setPadding(u(8), u(10), u(8), u(40));
        rowsScroll.addView(rowsBox);
        page.addView(rowsScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        addView(page, new LayoutParams(-1, -1));
        status = label("", 15, 0x99FFFFFF, regular);
        status.setGravity(Gravity.CENTER);
        status.setLineSpacing(u(6), 1f);
        addView(status, new LayoutParams(-1, -1));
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

    // ---- loading ---------------------------------------------------------------------------------

    /** Called each time Picks opens. */
    void refresh() {
        final int mine = ++generation;
        if (!remote()) {
            status.setText("Picks is not connected yet.");
            return;
        }
        if (all.isEmpty()) status.setText("Loading...");
        pool.execute(() -> {
            List<Person> ppl = null;
            List<Item> its = null;
            try {
                its = fetchItems();
                ppl = fetchPeople();
            } catch (Exception ignored) {
                // Offline: keep showing what we have.
            }
            final List<Person> p = ppl;
            final List<Item> i = its;
            post(() -> {
                if (mine != generation) return;
                failed = p == null || i == null;
                if (!failed) {
                    all.clear();
                    all.addAll(i);
                    people.clear();
                    for (Person person : p) {        // only people who have shared something
                        for (Item it : i) {
                            if (person.id.equals(it.owner)) {
                                people.add(person);
                                break;
                            }
                        }
                    }
                }
                rebuildFaces();
                if (!failed) pool.execute(this::pruneCache);
            });
        });
    }

    private String getJson(String path) throws Exception {
        HttpURLConnection c = open(baseUrl + path);
        try {
            if (c.getResponseCode() != 200) throw new Exception("list " + c.getResponseCode());
            StringBuilder sb = new StringBuilder();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    sb.append(new String(buf, 0, n, "UTF-8"));
                    if (sb.length() > 1_000_000) throw new Exception("too long");
                }
            }
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }

    private List<Item> fetchItems() throws Exception {
        JSONArray array = new JSONArray(getJson("/rest/v1/items?select=id,owner,kind,path,url,thumb,title"
                + "&kind=in.(pic,video,url)&order=created_at.desc&limit=800"));
        List<Item> out = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            Item it = parse(array.getJSONObject(i));
            if (it != null) out.add(it);
        }
        return out;
    }

    private List<Person> fetchPeople() throws Exception {
        JSONArray array = new JSONArray(getJson("/rest/v1/people?select=id,name,avatar&order=created_at.asc&limit=200"));
        List<Person> out = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject o = array.getJSONObject(i);
            Person p = new Person();
            p.id = o.optString("id", "");
            if (!p.id.matches(UUID)) continue;
            p.name = o.optString("name", "");
            if (p.name.isEmpty() || p.name.equals("null")) continue;
            if (p.name.length() > 40) p.name = p.name.substring(0, 40);
            String av = o.optString("avatar", "");
            p.avatar = av.matches("avatar/" + UUID + "\\.jpg") ? av : null;
            out.add(p);
        }
        return out;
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
        String owner = o.optString("owner", "");
        it.owner = owner.matches(UUID) ? owner : ADMIN_ID;   // links belong to the admin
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
                it.owner = ADMIN_ID;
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

    // ---- the profile strip -----------------------------------------------------------------------

    private void rebuildFaces() {
        faces.removeAllViews();
        rowsBox.removeAllViews();
        shown = null;
        if (people.isEmpty()) {
            facesScroll.setVisibility(GONE);
            rowsScroll.setVisibility(GONE);
            status.setVisibility(VISIBLE);
            status.setText(failed ? "Can't reach the server.\nPicks will appear when the TV is online."
                    : "Nothing here yet.\nPictures and videos your people share will appear here.");
            return;
        }
        status.setVisibility(GONE);
        facesScroll.setVisibility(VISIBLE);
        rowsScroll.setVisibility(VISIBLE);
        for (Person p : people) {
            LinearLayout cell = new LinearLayout(getContext());
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setFocusable(true);
            cell.setClickable(true);
            cell.setPadding(u(10), u(6), u(10), u(6));

            FrameLayout face = new FrameLayout(getContext());
            final GradientDrawable ring = new GradientDrawable();
            ring.setShape(GradientDrawable.OVAL);
            ring.setColor(0xFF2A2A2E);
            face.setBackground(ring);
            face.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
            });
            face.setClipToOutline(true);
            TextView initial = label(p.name.substring(0, 1).toUpperCase(), 26, Color.WHITE, bold);
            initial.setGravity(Gravity.CENTER);
            face.addView(initial, new LayoutParams(-1, -1));
            final ImageView photo = new ImageView(getContext());
            photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            face.addView(photo, new LayoutParams(-1, -1));
            final GradientDrawable frame = new GradientDrawable();
            frame.setShape(GradientDrawable.OVAL);
            frame.setColor(Color.TRANSPARENT);
            frame.setStroke(Math.max(2, u(2)), 0x33FFFFFF);
            face.setForeground(frame);
            p.frame = frame;
            cell.addView(face, new LinearLayout.LayoutParams(u(FACE), u(FACE)));
            TextView name = label(p.name, 12, 0xCCFFFFFF, regular);
            name.setSingleLine();
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setMaxWidth(u(FACE + 24));
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-2, -2);
            np.topMargin = u(6);
            cell.addView(name, np);
            faces.addView(cell, new LinearLayout.LayoutParams(-2, -2));

            final Person person = p;
            cell.setOnFocusChangeListener((v, focused) -> {
                person.focused = focused;
                frame.setStroke(Math.max(2, u(2)), focused ? 0xFFFFFFFF : person == shown ? 0x99FFFFFF : 0x33FFFFFF);
                v.animate().scaleX(focused ? 1.12f : 1f).scaleY(focused ? 1.12f : 1f).setDuration(240)
                        .setInterpolator(new OvershootInterpolator(1.4f)).start();
                if (focused) showPerson(person);
            });
            cell.setOnClickListener(v -> showPerson(person));
            if (p.avatar != null) loadFace(p, photo);
        }
        faces.getChildAt(0).requestFocus();
    }

    private void loadFace(final Person p, final ImageView target) {
        pool.execute(() -> {
            Bitmap b = null;
            try {
                String file = p.avatar.substring("avatar/".length(), p.avatar.length() - ".jpg".length());
                b = decode(cached(file + "_a", mediaUrl(p.avatar), MAX_FACE_BYTES), 256, Bitmap.Config.RGB_565);
            } catch (Exception ignored) {
                // The initial letter stays.
            }
            final Bitmap shownFace = b;
            post(() -> {
                if (shownFace != null) target.setImageBitmap(shownFace);
            });
        });
    }

    // ---- one person's rows ------------------------------------------------------------------------

    private void showPerson(Person p) {
        if (p == shown) return;
        shown = p;
        shownGeneration++;
        rowsBox.removeAllViews();
        List<Item> pics = new ArrayList<>(), vids = new ArrayList<>(), links = new ArrayList<>();
        for (Item it : all) {
            if (!p.id.equals(it.owner)) continue;
            (it.kind.equals("pic") ? pics : it.kind.equals("video") ? vids : links).add(it);
        }
        addRow("Pictures", pics);
        addRow("Videos", vids);
        addRow("Links", links);
        rowsScroll.scrollTo(0, 0);
        for (Person other : people) {
            if (other.frame != null && !other.focused) {
                other.frame.setStroke(Math.max(2, u(2)), other == p ? 0x99FFFFFF : 0x33FFFFFF);
            }
        }
    }

    private void addRow(String title, List<Item> items) {
        if (items.isEmpty()) return;
        TextView head = label(title + "  \u00B7  " + items.size(), 16, 0xCCFFFFFF, bold);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.topMargin = u(14);
        hp.bottomMargin = u(10);
        hp.leftMargin = u(6);
        rowsBox.addView(head, hp);

        LinearLayout strip = new LinearLayout(getContext());
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setClipChildren(false);
        HorizontalScrollView hs = new HorizontalScrollView(getContext());
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipChildren(false);
        hs.setClipToPadding(false);
        hs.setPadding(u(6), u(8), u(6), u(8));
        hs.addView(strip);
        for (Item it : items) {
            View cell = cell(it);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(u(CELL_W), u(CELL_H));
            lp.rightMargin = u(14);
            strip.addView(cell, lp);
        }
        rowsBox.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        final int mine = shownGeneration;
        loadCells(items, mine);
    }

    private View cell(final Item it) {
        FrameLayout cell = new FrameLayout(getContext());
        cell.setFocusable(true);
        cell.setClickable(true);
        cell.setBackgroundColor(0xFF1C1C1E);
        cell.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), u(14)); }
        });
        cell.setClipToOutline(true);
        ImageView image = new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cell.addView(image, new LayoutParams(-1, -1));
        it.image = image;
        if (!it.kind.equals("pic")) {
            TextView mark = label(it.kind.equals("video") ? "\u25B6" : "LINK", it.kind.equals("video") ? 24 : 14, Color.WHITE, bold);
            mark.setGravity(Gravity.CENTER);
            mark.setPadding(u(16), u(7), u(16), u(7));
            GradientDrawable mb = new GradientDrawable();
            mb.setColor(0x99000000);
            mb.setCornerRadius(u(40));
            mark.setBackground(mb);
            cell.addView(mark, new LayoutParams(-2, -2, Gravity.CENTER));
        }
        if (it.kind.equals("url") || !it.title.isEmpty()) {
            TextView t = label(titleOf(it), 12, Color.WHITE, bold);
            t.setSingleLine();
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(u(10), u(14), u(10), u(7));
            GradientDrawable fade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xCC000000});
            t.setBackground(fade);
            cell.addView(t, new LayoutParams(-1, -2, Gravity.BOTTOM));
        }
        final GradientDrawable rim = new GradientDrawable();
        rim.setColor(Color.TRANSPARENT);
        rim.setCornerRadius(u(14));
        rim.setStroke(Math.max(1, u(1)), 0x33FFFFFF);
        cell.setForeground(rim);
        cell.setOnFocusChangeListener((v, focused) -> {
            rim.setStroke(focused ? Math.max(2, u(3)) : Math.max(1, u(1)), focused ? 0xFFFFFFFF : 0x33FFFFFF);
            v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(240)
                    .setInterpolator(new OvershootInterpolator(1.4f)).start();
        });
        cell.setOnClickListener(v -> open(it));
        return cell;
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
        return it.kind.equals("pic") ? "Photo" : it.kind.equals("video") ? "Video" : "Link";
    }

    /** Small pictures for one row, two at a time; a stale load (another person chosen) is dropped. */
    private void loadCells(final List<Item> items, final int mine) {
        for (final Item it : items) {
            final String source = it.kind.equals("pic") ? mediaUrl(it.path) : it.thumb;
            if (source == null) continue;
            final ImageView target = it.image;
            pool.execute(() -> {
                if (mine != shownGeneration) return;
                Bitmap b = null;
                try {
                    File f = cached(it.id + (it.kind.equals("pic") ? "" : "_t"), source,
                            it.kind.equals("pic") ? MAX_PIC_BYTES : MAX_THUMB_BYTES);
                    b = decode(f, 320, Bitmap.Config.RGB_565);
                } catch (Exception ignored) {
                    // No picture for this one: the dark tile stays.
                }
                final Bitmap shownBitmap = b;
                post(() -> {
                    if (shownBitmap != null && mine == shownGeneration && it.image == target) target.setImageBitmap(shownBitmap);
                });
            });
        }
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
            final Bitmap shownPicture = b;
            post(() -> {
                if (!d.isShowing()) return;
                if (shownPicture != null) {
                    v.setImageBitmap(shownPicture);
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
        if (!name.matches("[0-9a-f-]{36}(_t|_a)?")) throw new Exception("name");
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

    /** Anything no longer in the lists is removed from the TV's cache, and the cache stays small. */
    void pruneCache() {
        Set<String> keep = new HashSet<>();
        for (Item it : all) {
            keep.add(it.id);
            keep.add(it.id + "_t");
        }
        for (Person p : people) {
            if (p.avatar != null) keep.add(p.avatar.substring("avatar/".length(), p.avatar.length() - ".jpg".length()) + "_a");
        }
        File[] files = cacheDir().listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (n.endsWith(".part")) continue;   // a download in progress
            if (!keep.contains(n)) f.delete();
        }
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

package com.newtv.launcher;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.widget.SeekBar;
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
 * The Picks screen, one page that scrolls down:
 *   1. a row of round profile pictures, with a dot on anyone who has shared something new;
 *   2. the 36 most recent pictures and videos from everyone, in a fixed 6 x 6 grid;
 *   3. the links the admin shared: the newest one big, the next few beside it, the rest below.
 * Choosing a person opens their page with two tabs, Photos and Videos. The TV only reads; which
 * uploads you have seen is remembered on this TV only. Everything it downloads is checked: HTTPS
 * only, known hosts only, exact file-name shapes, and size limits.
 */
final class PicksPage extends FrameLayout {
    private static final int FACE = 64;                    // units: profile picture diameter
    private static final int WIDTH = 832;                  // usable width inside the scroll area, units
    private static final int GAP = 12;
    private static final int GRID = 6;                     // the recent grid is 6 x 6
    private static final long MAX_PIC_BYTES = 9L * 1024 * 1024;
    private static final long MAX_THUMB_BYTES = 3L * 1024 * 1024;
    private static final long MAX_FACE_BYTES = 1024L * 1024;
    private static final String UUID = "[0-9a-f-]{36}";
    private static final String ADMIN_ID = "00000000-0000-0000-0000-000000000001";

    private static final class Person {
        String id, name, avatar, latest = "";
        GradientDrawable frame;   // the round picture's outline
        View cell, dot;
        boolean focused;
    }

    private static final class Item {
        String id, owner, kind, path, url, thumb, title, created = "";
        ImageView image;
    }

    private final float unit;
    private final Typeface regular, bold;
    private final String baseUrl, anonKey;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final SharedPreferences seenPrefs;

    private final TextView status;
    private final TextView heading;
    private final ScrollView landingScroll;
    private final LinearLayout landing;
    private final LinearLayout personView;
    private final LinearLayout tabs;
    private final ScrollView personScroll;
    private final LinearLayout personGrid;
    private final List<Person> people = new ArrayList<>();
    private final List<Item> all = new ArrayList<>();
    private boolean failed;
    private int generation;
    private int drawGeneration;
    private Person open;          // the person whose page is showing, or null on the landing page
    private String tab = "pic";
    private final List<TextView> tabPills = new ArrayList<>();
    private String lastSignature = "";

    PicksPage(Context context, float unit, Typeface regular, Typeface bold) {
        super(context);
        this.unit = unit;
        this.regular = regular;
        this.bold = bold;
        this.seenPrefs = context.getSharedPreferences("picks_seen_at", Context.MODE_PRIVATE);
        String url = context.getString(R.string.supabase_url).trim();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.anonKey = context.getString(R.string.supabase_anon_key).trim();

        setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF15151C, 0xFF050507}));
        LinearLayout page = new LinearLayout(context);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(u(56), u(28), u(56), 0);
        page.setClipChildren(false);
        heading = label("Picks", 26, Color.WHITE, bold);
        page.addView(heading);

        landing = new LinearLayout(context);
        landing.setOrientation(LinearLayout.VERTICAL);
        landing.setClipChildren(false);
        landingScroll = new ScrollView(context);
        landingScroll.setVerticalScrollBarEnabled(false);
        landingScroll.setClipChildren(false);
        landingScroll.setClipToPadding(false);
        landingScroll.setPadding(u(16), u(10), u(16), u(48));
        landingScroll.addView(landing);
        page.addView(landingScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        personView = new LinearLayout(context);
        personView.setOrientation(LinearLayout.VERTICAL);
        personView.setClipChildren(false);
        personView.setClipToPadding(false);
        tabs = new LinearLayout(context);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setClipChildren(false);
        tabs.setClipToPadding(false);
        tabs.setPadding(u(16), u(20), u(16), u(14));
        personView.addView(tabs);
        personGrid = new LinearLayout(context);
        personGrid.setOrientation(LinearLayout.VERTICAL);
        personGrid.setClipChildren(false);
        personScroll = new ScrollView(context);
        personScroll.setVerticalScrollBarEnabled(false);
        personScroll.setClipChildren(false);
        personScroll.setClipToPadding(false);
        personScroll.setPadding(u(16), u(10), u(16), u(48));
        personScroll.addView(personGrid);
        personView.addView(personScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        personView.setVisibility(GONE);
        page.addView(personView, new LinearLayout.LayoutParams(-1, 0, 1f));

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
        if (open != null) {          // opening Picks always starts on the landing page
            open = null;
            drawLanding();
        }
        post(() -> {                 // opening Picks always selects the first person
            if (open == null && !people.isEmpty() && people.get(0).cell != null) people.get(0).cell.requestFocus();
        });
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
                    for (Person person : p) {        // only people who shared a picture or a video
                        for (Item it : i) {
                            if (person.id.equals(it.owner) && !it.kind.equals("url")) {
                                if (it.created.compareTo(person.latest) > 0) person.latest = it.created;
                                if (!people.contains(person)) people.add(person);
                            }
                        }
                    }
                }
                String signature = signature();
                boolean same = !failed && signature.equals(lastSignature) && landing.getChildCount() > 0;
                lastSignature = signature;
                // Draw again only when something changed, so a refresh never moves the selection.
                if (!same && open == null) drawLanding();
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
        JSONArray array = new JSONArray(getJson("/rest/v1/items?select=id,owner,kind,path,url,thumb,title,created_at"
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
        it.created = o.optString("created_at", "");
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

    private String signature() {
        StringBuilder sb = new StringBuilder();
        for (Person p : people) sb.append(p.id).append(p.name).append(p.avatar).append(p.latest).append(';');
        for (Item it : all) sb.append(it.id).append(it.title).append(it.thumb).append(';');
        return sb.toString();
    }

    // ---- the landing page --------------------------------------------------------------------------

    private boolean unseen(Person p) {
        return p.latest.compareTo(seenPrefs.getString(p.id, "")) > 0;
    }

    private List<Item> ofKinds(String... kinds) {
        List<Item> out = new ArrayList<>();
        for (Item it : all) for (String k : kinds) if (it.kind.equals(k)) out.add(it);
        return out;
    }

    private void drawLanding() {
        final int mine = ++drawGeneration;
        landing.removeAllViews();
        personView.setVisibility(GONE);
        landingScroll.setVisibility(VISIBLE);
        heading.setText("Picks");
        List<Item> recent = ofKinds("pic", "video");
        List<Item> links = ofKinds("url");
        if (failed || (recent.isEmpty() && links.isEmpty())) {
            landingScroll.setVisibility(GONE);
            status.setVisibility(VISIBLE);
            status.setText(failed ? "Can't reach the server.\nPicks will appear when the TV is online."
                    : "Nothing here yet.\nPictures, videos and links your people share will appear here.");
            return;
        }
        status.setVisibility(GONE);

        // 1. People.
        if (!people.isEmpty()) {
            HorizontalScrollView hs = new HorizontalScrollView(getContext());
            hs.setHorizontalScrollBarEnabled(false);
            hs.setClipChildren(false);
            hs.setClipToPadding(false);
            hs.setPadding(u(12), u(16), u(12), u(10));
            LinearLayout faces = new LinearLayout(getContext());
            faces.setClipChildren(false);
            hs.addView(faces);
            for (Person p : people) faces.addView(faceCell(p), new LinearLayout.LayoutParams(-2, -2));
            landing.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        }

        // 2. Recent: always a full 6 x 6 grid. Spaces with nothing to show yet stay empty glass.
        addSection("Recent");
        int tile = (WIDTH - (GRID - 1) * GAP) / GRID;
        List<Item> shown = new ArrayList<>();
        for (int r = 0; r < GRID; r++) {
            LinearLayout row = new LinearLayout(getContext());
            row.setClipChildren(false);
            for (int c = 0; c < GRID; c++) {
                int index = r * GRID + c;
                View v;
                if (index < recent.size()) {
                    Item it = recent.get(index);
                    shown.add(it);
                    v = cell(it, 12, recent);
                } else {
                    v = emptyCell(12);
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(u(tile), u(tile));
                lp.rightMargin = c < GRID - 1 ? u(GAP) : 0;
                lp.bottomMargin = u(GAP);
                row.addView(v, lp);
            }
            landing.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }

        // 3. Links the admin shared.
        addSection("Shared links");
        if (links.isEmpty()) {
            TextView none = label("No links shared yet.", 14, 0x99FFFFFF, regular);
            none.setPadding(u(6), 0, 0, 0);
            landing.addView(none);
        } else {
            int heroW = 410, heroH = heroW * 9 / 16;
            int smallW = (WIDTH - heroW - GAP - GAP) / 2, smallH = smallW * 9 / 16;
            LinearLayout top = new LinearLayout(getContext());
            top.setClipChildren(false);
            View hero = cell(links.get(0), 18, links);
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(u(heroW), u(heroH));
            hp.rightMargin = u(GAP);
            top.addView(hero, hp);
            LinearLayout side = new LinearLayout(getContext());
            side.setOrientation(LinearLayout.VERTICAL);
            side.setClipChildren(false);
            for (int r = 0; r < 2; r++) {
                LinearLayout row = new LinearLayout(getContext());
                row.setClipChildren(false);
                for (int c = 0; c < 2; c++) {
                    int index = 1 + r * 2 + c;
                    if (index >= links.size()) break;
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(u(smallW), u(smallH));
                    lp.rightMargin = c == 0 ? u(GAP) : 0;
                    lp.bottomMargin = u(GAP);
                    row.addView(cell(links.get(index), 12, links), lp);
                }
                side.addView(row);
            }
            top.addView(side);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2);
            tp.bottomMargin = u(GAP);
            landing.addView(top, tp);
            // The rest, below, in 16:9 tiles.
            int cols = 4, w = (WIDTH - (cols - 1) * GAP) / cols, h = w * 9 / 16;
            for (int i = 5; i < links.size(); i += cols) {
                LinearLayout row = new LinearLayout(getContext());
                row.setClipChildren(false);
                for (int c = 0; c < cols && i + c < links.size(); c++) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(u(w), u(h));
                    lp.rightMargin = c < cols - 1 ? u(GAP) : 0;
                    lp.bottomMargin = u(GAP);
                    row.addView(cell(links.get(i + c), 12, links), lp);
                }
                landing.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
        }
        landingScroll.scrollTo(0, 0);
        landing.setAlpha(0f);
        landing.animate().alpha(1f).setDuration(Motion.dur(320)).start();
        loadCells(shown, mine, 320);
        loadCells(links, mine, 480);
        if (!people.isEmpty()) people.get(0).cell.requestFocus();
        else firstFocusable(landing);
    }

    private void firstFocusable(View root) {
        ArrayList<View> found = new ArrayList<>();
        root.addFocusables(found, View.FOCUS_DOWN);
        if (!found.isEmpty()) found.get(0).requestFocus();
    }

    private void addSection(String name) {
        TextView head = label(name, 18, 0xE6FFFFFF, bold);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.topMargin = u(20);
        hp.bottomMargin = u(12);
        hp.leftMargin = u(4);
        landing.addView(head, hp);
    }

    private View emptyCell(float radius) {
        View v = new View(getContext());
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0x1AFFFFFF, 0x08FFFFFF});
        glass.setCornerRadius(u(radius));
        glass.setStroke(Math.max(1, u(1)), 0x22FFFFFF);
        v.setBackground(glass);
        return v;
    }

    // ---- the profile strip -----------------------------------------------------------------------

    private View faceCell(final Person p) {
        LinearLayout cell = new LinearLayout(getContext());
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setFocusable(true);
        cell.setClickable(true);
        cell.setPadding(u(10), u(6), u(10), u(6));

        FrameLayout holder = new FrameLayout(getContext());
        FrameLayout face = new FrameLayout(getContext());
        GradientDrawable back = new GradientDrawable();
        back.setShape(GradientDrawable.OVAL);
        back.setColor(0xFF2A2A2E);
        face.setBackground(back);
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
        holder.addView(face, new LayoutParams(u(FACE), u(FACE)));
        // The dot for something new, outside the round picture so it is not clipped.
        View dot = new View(getContext());
        GradientDrawable dotShape = new GradientDrawable();
        dotShape.setShape(GradientDrawable.OVAL);
        dotShape.setColor(0xFFFF453A);
        dotShape.setStroke(Math.max(2, u(2)), 0xFF000000);
        dot.setBackground(dotShape);
        LayoutParams dp = new LayoutParams(u(18), u(18), Gravity.TOP | Gravity.END);
        dp.topMargin = u(1);
        dp.rightMargin = u(1);
        holder.addView(dot, dp);
        dot.setVisibility(unseen(p) ? VISIBLE : GONE);
        p.dot = dot;
        cell.addView(holder, new LinearLayout.LayoutParams(u(FACE), u(FACE)));

        TextView name = label(p.name, 12, 0xCCFFFFFF, regular);
        name.setSingleLine();
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setMaxWidth(u(FACE + 24));
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-2, -2);
        np.topMargin = u(6);
        cell.addView(name, np);
        p.cell = cell;

        cell.setOnFocusChangeListener((v, focused) -> {
            p.focused = focused;
            frame.setStroke(Math.max(2, u(2)), focused ? 0xFFFFFFFF : 0x33FFFFFF);
            v.animate().scaleX(focused ? 1.12f : 1f).scaleY(focused ? 1.12f : 1f).setDuration(Motion.dur(240))
                    .setInterpolator(Motion.SMOOTH).start();
        });
        cell.setOnClickListener(v -> showPerson(p));
        if (p.avatar != null) loadFace(p, photo);
        return cell;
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

    // ---- one tile --------------------------------------------------------------------------------

    private View cell(final Item it, final float radius, final List<Item> list) {
        FrameLayout cell = new FrameLayout(getContext());
        cell.setFocusable(true);
        cell.setClickable(true);
        cell.setBackgroundColor(0xFF1C1C1E);
        cell.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), u(radius)); }
        });
        cell.setClipToOutline(true);
        ImageView image = new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cell.addView(image, new LayoutParams(-1, -1));
        it.image = image;
        if (!it.kind.equals("pic")) {
            boolean video = it.kind.equals("video");
            TextView mark = label(video ? "\u25B6" : "LINK", video ? 20 : 12, Color.WHITE, bold);
            mark.setGravity(Gravity.CENTER);
            mark.setPadding(u(video ? 12 : 12), u(5), u(video ? 12 : 12), u(5));
            GradientDrawable mb = new GradientDrawable();
            mb.setColor(0x99000000);
            mb.setCornerRadius(u(40));
            mark.setBackground(mb);
            cell.addView(mark, new LayoutParams(-2, -2, Gravity.CENTER));
        }
        if (it.kind.equals("url") || !it.title.isEmpty()) {
            TextView t = label(titleOf(it), radius > 14 ? 15 : 11, Color.WHITE, bold);
            t.setSingleLine();
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(u(10), u(14), u(10), u(7));
            t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xCC000000}));
            cell.addView(t, new LayoutParams(-1, -2, Gravity.BOTTOM));
        }
        final GradientDrawable rim = new GradientDrawable();
        rim.setColor(Color.TRANSPARENT);
        rim.setCornerRadius(u(radius));
        rim.setStroke(Math.max(1, u(1)), 0x33FFFFFF);
        cell.setForeground(rim);
        cell.setOnFocusChangeListener((v, focused) -> {
            rim.setStroke(focused ? Math.max(2, u(3)) : Math.max(1, u(1)), focused ? 0xFFFFFFFF : 0x33FFFFFF);
            v.setElevation(focused ? u(8) : 0);
            v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(Motion.dur(240))
                    .setInterpolator(Motion.SMOOTH).start();
        });
        cell.setOnClickListener(v -> openItem(it, list));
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

    /** Small pictures, two at a time, newest first; a stale load (the page was redrawn) is dropped. */
    private void loadCells(final List<Item> items, final int mine, final int maxSide) {
        for (final Item it : items) {
            final String source = it.kind.equals("pic") ? mediaUrl(it.path) : it.thumb;
            if (source == null || it.image == null) continue;
            final ImageView target = it.image;
            pool.execute(() -> {
                if (mine != drawGeneration) return;
                Bitmap b = null;
                try {
                    File f = cached(it.id + (it.kind.equals("pic") ? "" : "_t"), source,
                            it.kind.equals("pic") ? MAX_PIC_BYTES : MAX_THUMB_BYTES);
                    b = decode(f, maxSide, Bitmap.Config.RGB_565);
                } catch (Exception ignored) {
                    // No picture for this one: the dark tile stays.
                }
                final Bitmap shownBitmap = b;
                post(() -> {
                    if (shownBitmap != null && mine == drawGeneration && it.image == target) target.setImageBitmap(shownBitmap);
                });
            });
        }
    }

    // ---- a person's page: Photos and Videos ------------------------------------------------------

    private void showPerson(Person p) {
        open = p;
        tab = "pic";
        seenPrefs.edit().putString(p.id, p.latest).apply();   // what they shared is now seen
        p.dot.setVisibility(GONE);
        landingScroll.setVisibility(GONE);
        personView.setVisibility(VISIBLE);
        personView.setAlpha(0f);
        personView.animate().alpha(1f).setDuration(Motion.dur(260)).start();
        heading.setText(p.name);
        buildTabs();
        drawPersonGrid();
        tabPills.get(0).requestFocus();
    }

    private int count(Person p, String kind) {
        int n = 0;
        for (Item it : all) if (p.id.equals(it.owner) && it.kind.equals(kind)) n++;
        return n;
    }

    private void buildTabs() {
        tabs.removeAllViews();
        tabPills.clear();
        String[][] defs = {{"pic", "Photos"}, {"video", "Videos"}};
        for (String[] d : defs) {
            final String id = d[0];
            final TextView pill = label(d[1] + "  \u00B7  " + count(open, id), 15, Color.WHITE, bold);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(u(26), u(11), u(26), u(11));
            pill.setFocusable(true);
            pill.setClickable(true);
            pill.setTag(id);
            final GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0x38FFFFFF, 0x10FFFFFF});
            bg.setCornerRadius(u(40));
            pill.setBackground(bg);
            pill.setOnFocusChangeListener((v, focused) -> {
                v.animate().scaleX(focused ? 1.08f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(Motion.dur(280))
                        .setInterpolator(Motion.SMOOTH).start();
                if (focused && !id.equals(tab)) {
                    tab = id;
                    drawPersonGrid();
                }
                refreshTabs();
            });
            pill.setOnClickListener(v -> {
                if (!id.equals(tab)) {
                    tab = id;
                    drawPersonGrid();
                }
                refreshTabs();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = u(14);
            tabs.addView(pill, lp);
            tabPills.add(pill);
        }
        refreshTabs();
    }

    private void refreshTabs() {
        for (TextView pill : tabPills) {
            styleTab(pill, (GradientDrawable) pill.getBackground(), pill.getTag().equals(tab), pill.isFocused());
        }
    }
    private void styleTab(TextView pill, GradientDrawable bg, boolean chosen, boolean focused) {
        if (focused) {
            bg.setColors(new int[]{0xFFFFFFFF, 0xE6E4E6EE});
            bg.setStroke(Math.max(1, u(1)), 0xFFFFFFFF);
            pill.setTextColor(Color.BLACK);
        } else if (chosen) {
            bg.setColors(new int[]{0x99FFFFFF, 0x55FFFFFF});
            bg.setStroke(Math.max(1, u(1)), 0xAAFFFFFF);
            pill.setTextColor(Color.WHITE);
        } else {
            bg.setColors(new int[]{0x38FFFFFF, 0x10FFFFFF});
            bg.setStroke(Math.max(1, u(1)), 0x40FFFFFF);
            pill.setTextColor(Color.WHITE);
        }
    }

    /** Big tiles, three across, of what this person shared in the chosen tab. */
    private void drawPersonGrid() {
        final int mine = ++drawGeneration;
        personGrid.removeAllViews();
        List<Item> items = new ArrayList<>();
        for (Item it : all) if (open.id.equals(it.owner) && it.kind.equals(tab)) items.add(it);
        if (items.isEmpty()) {
            TextView none = label(tab.equals("pic") ? "No photos yet." : "No videos yet.", 15, 0x99FFFFFF, regular);
            none.setPadding(u(6), u(20), 0, 0);
            personGrid.addView(none);
            return;
        }
        int cols = 3, w = (WIDTH - (cols - 1) * 14) / cols, h = w * 9 / 16;
        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = new LinearLayout(getContext());
            row.setClipChildren(false);
            for (int c = 0; c < cols && i + c < items.size(); c++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(u(w), u(h));
                lp.rightMargin = c < cols - 1 ? u(14) : 0;
                lp.bottomMargin = u(14);
                row.addView(cell(items.get(i + c), 16, items), lp);
            }
            personGrid.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        personScroll.scrollTo(0, 0);
        loadCells(items, mine, 480);
    }

    /** Back from a person's page returns to the landing page with that person selected. */
    boolean handleBack() {
        if (open == null) return false;
        Person was = open;
        open = null;
        drawLanding();
        if (was.cell != null) {
            for (Person p : people) if (p.id.equals(was.id) && p.cell != null) p.cell.requestFocus();
        }
        return true;
    }
    // ---- opening one ------------------------------------------------------------------------------

    private void openItem(Item it, List<Item> list) {
        if (it.kind.equals("url")) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(it.url));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            } catch (ActivityNotFoundException e) {
                Toast.makeText(getContext(), "No app on this TV can open that link", Toast.LENGTH_LONG).show();
            }
            return;
        }
        // Pictures and videos open as a slide show of the list they were chosen from.
        List<Item> media = new ArrayList<>();
        for (Item x : list) if (!x.kind.equals("url")) media.add(x);
        int at = media.indexOf(it);
        if (at < 0) {
            media.clear();
            media.add(it);
            at = 0;
        }
        showViewer(media, at);
    }

    private Dialog fullScreen() {
        Dialog d = new Dialog(getContext(), android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        return d;
    }

    private static String clock(int ms) {
        int s = Math.max(0, ms / 1000);
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    private TextView control(String text) {
        final TextView b = label(text, 15, Color.WHITE, bold);
        b.setGravity(Gravity.CENTER);
        b.setPadding(u(26), u(11), u(26), u(11));
        b.setFocusable(true);
        b.setClickable(true);
        final GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0x38FFFFFF, 0x10FFFFFF});
        bg.setCornerRadius(u(40));
        bg.setStroke(Math.max(1, u(1)), 0x40FFFFFF);
        b.setBackground(bg);
        b.setOnFocusChangeListener((v, focused) -> {
            if (focused) {
                bg.setColors(new int[]{0xFFFFFFFF, 0xE6E4E6EE});
                b.setTextColor(Color.BLACK);
            } else {
                bg.setColors(new int[]{0x38FFFFFF, 0x10FFFFFF});
                b.setTextColor(Color.WHITE);
            }
            v.animate().scaleX(focused ? 1.08f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(Motion.dur(260))
                    .setInterpolator(Motion.SMOOTH).start();
        });
        return b;
    }

    /**
     * Full screen. A picture: Left and Right go to the previous and next one. A video: a player with
     * Previous, Play/Pause and Next buttons and a timeline you can drag (Up reaches the timeline, then
     * Left and Right move it); it appears when you press a key and fades away by itself. A video that
     * ends moves on to the next one. Back closes the viewer and the tile you were last looking at is
     * selected.
     */
    private void showViewer(final List<Item> media, final int start) {
        final Dialog d = fullScreen();
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(getContext());
        root.setBackgroundColor(Color.BLACK);
        final ImageView picture = new ImageView(getContext());
        picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(picture, new LayoutParams(-1, -1));
        final VideoView video = new VideoView(getContext());
        root.addView(video, new LayoutParams(-1, -1, Gravity.CENTER));
        final TextView note = label("", 16, Color.WHITE, bold);
        note.setGravity(Gravity.CENTER);
        note.setPadding(u(22), u(10), u(22), u(10));
        GradientDrawable nb = new GradientDrawable();
        nb.setColor(0x99000000);
        nb.setCornerRadius(u(30));
        note.setBackground(nb);
        root.addView(note, new LayoutParams(-2, -2, Gravity.CENTER));
        final TextView counter = label("", 13, 0xCCFFFFFF, bold);
        counter.setPadding(u(14), u(6), u(14), u(6));
        LayoutParams cp = new LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        cp.setMargins(0, u(18), u(24), 0);
        root.addView(counter, cp);

        // The player controls, for videos.
        final LinearLayout controls = new LinearLayout(getContext());
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setClipChildren(false);
        controls.setPadding(u(56), u(40), u(56), u(30));
        controls.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xE6000000}));
        LinearLayout timeline = new LinearLayout(getContext());
        timeline.setGravity(Gravity.CENTER_VERTICAL);
        final SeekBar seek = new SeekBar(getContext());
        seek.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
        seek.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x55FFFFFF));
        seek.setSplitTrack(false);
        seek.setKeyProgressIncrement(10_000);   // each Left or Right press moves 10 seconds
        seek.setOnFocusChangeListener((v, focused) -> v.animate().scaleY(focused ? 1.5f : 1f).setDuration(Motion.dur(200)).start());
        timeline.addView(seek, new LinearLayout.LayoutParams(0, u(36), 1f));
        final TextView time = label("0:00 / 0:00", 14, 0xE6FFFFFF, bold);
        time.setPadding(u(16), 0, 0, 0);
        timeline.addView(time);
        controls.addView(timeline, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout buttons = new LinearLayout(getContext());
        buttons.setGravity(Gravity.CENTER);
        buttons.setClipChildren(false);
        final TextView prevButton = control("Previous");
        final TextView playButton = control("Pause");
        final TextView nextButton = control("Next");
        for (TextView b : new TextView[]{prevButton, playButton, nextButton}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = u(8);
            lp.rightMargin = u(8);
            buttons.addView(b, lp);
        }
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = u(14);
        controls.addView(buttons, bl);
        root.addView(controls, new LayoutParams(-1, -2, Gravity.BOTTOM));
        controls.setVisibility(GONE);
        d.setContentView(root);

        final int[] at = {start};
        final int[] token = {0};
        final Runnable hide = () -> note.setVisibility(GONE);
        final Runnable[] show = new Runnable[1];
        final Runnable[] hideControls = new Runnable[1];
        final Runnable[] tick = new Runnable[1];
        final boolean[] dragging = {false};

        hideControls[0] = () -> {
            if (!video.isPlaying()) return;    // stays while paused
            controls.animate().alpha(0f).setDuration(Motion.dur(300)).withEndAction(() -> {
                if (controls.getAlpha() == 0f) controls.setVisibility(GONE);
            }).start();
        };
        final Runnable showControls = () -> {
            controls.removeCallbacks(hideControls[0]);
            controls.setVisibility(VISIBLE);
            controls.animate().alpha(1f).setDuration(Motion.dur(200)).start();
            controls.postDelayed(hideControls[0], 4_500);
        };
        tick[0] = () -> {
            if (!d.isShowing()) return;
            if (video.getVisibility() == VISIBLE) {
                int duration = video.getDuration();
                if (duration > 0) {
                    seek.setMax(duration);
                    if (!dragging[0]) seek.setProgress(video.getCurrentPosition());
                    time.setText(clock(video.getCurrentPosition()) + " / " + clock(duration));
                }
                playButton.setText(video.isPlaying() ? "Pause" : "Play");
            }
            controls.postDelayed(tick[0], 500);
        };
        final Runnable toggle = () -> {
            if (video.isPlaying()) video.pause();
            else video.start();
            playButton.setText(video.isPlaying() ? "Pause" : "Play");
            showControls.run();
        };
        final Runnable previous = () -> {
            if (at[0] > 0) {
                at[0]--;
                show[0].run();
            } else {
                note.setText("That is the first one");
                note.setVisibility(VISIBLE);
                note.removeCallbacks(hide);
                note.postDelayed(hide, 900);
            }
        };
        final Runnable following = () -> {
            if (at[0] < media.size() - 1) {
                at[0]++;
                show[0].run();
            } else {
                note.setText("That is the last one");
                note.setVisibility(VISIBLE);
                note.removeCallbacks(hide);
                note.postDelayed(hide, 900);
            }
        };

        show[0] = () -> {
            final Item cur = media.get(at[0]);
            final int mine = ++token[0];
            counter.setText((at[0] + 1) + " / " + media.size());
            video.stopPlayback();
            note.removeCallbacks(hide);
            controls.removeCallbacks(hideControls[0]);
            if (cur.kind.equals("pic")) {
                controls.setVisibility(GONE);
                video.setVisibility(GONE);
                picture.setVisibility(VISIBLE);
                picture.setImageDrawable(null);
                note.setText("Loading...");
                note.setVisibility(VISIBLE);
                pool.execute(() -> {
                    Bitmap b = null;
                    try {
                        b = decode(cached(cur.id, mediaUrl(cur.path), MAX_PIC_BYTES), 1600, Bitmap.Config.ARGB_8888);
                    } catch (Exception ignored) {
                        // Falls through to the message below.
                    }
                    final Bitmap shown = b;
                    post(() -> {
                        if (mine != token[0] || !d.isShowing()) return;
                        note.setVisibility(GONE);
                        if (shown != null) {
                            picture.setAlpha(0f);
                            picture.setImageBitmap(shown);
                            picture.animate().alpha(1f).setDuration(Motion.dur(280)).start();
                        } else {
                            Toast.makeText(getContext(), "Could not load this picture", Toast.LENGTH_LONG).show();
                        }
                    });
                });
            } else {
                picture.setVisibility(GONE);
                video.setVisibility(VISIBLE);
                seek.setProgress(0);
                time.setText("0:00 / 0:00");
                note.setText("Loading...");
                note.setVisibility(VISIBLE);
                video.setVideoURI(Uri.parse(mediaUrl(cur.path)));
            }
        };

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                video.seekTo(progress);
                time.setText(clock(progress) + " / " + clock(bar.getMax()));
                showControls.run();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging[0] = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) { dragging[0] = false; }
        });
        playButton.setOnClickListener(v -> toggle.run());
        prevButton.setOnClickListener(v -> previous.run());
        nextButton.setOnClickListener(v -> following.run());

        video.setOnPreparedListener(mp -> {
            note.setVisibility(GONE);
            video.start();
            playButton.setText("Pause");
            showControls.run();
            playButton.requestFocus();
        });
        video.setOnErrorListener((mp, what, extra) -> {
            note.setText("Could not play this video");
            note.setVisibility(VISIBLE);
            return true;
        });
        video.setOnCompletionListener(mp -> {
            if (at[0] < media.size() - 1) {
                at[0]++;
                show[0].run();
            } else {
                d.dismiss();
            }
        });
        d.setOnDismissListener(x -> {
            video.stopPlayback();
            token[0]++;
            controls.removeCallbacks(tick[0]);
            controls.removeCallbacks(hideControls[0]);
            Item last = media.get(at[0]);
            if (last.image != null && last.image.getParent() instanceof View) ((View) last.image.getParent()).requestFocus();
        });
        d.setOnKeyListener((dialog, key, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_BACK) return false;
            boolean isVideo = media.get(at[0]).kind.equals("video");
            switch (key) {
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    following.run();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    previous.run();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    if (isVideo) toggle.run();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    if (isVideo) {
                        video.seekTo(Math.max(0, video.getCurrentPosition() - 10_000));
                        showControls.run();
                    }
                    return true;
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    if (isVideo) {
                        video.seekTo(Math.min(video.getDuration(), video.getCurrentPosition() + 10_000));
                        showControls.run();
                    }
                    return true;
                default:
                    break;
            }
            boolean arrow = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
                    || key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                    || key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
            if (!arrow) return false;
            if (!isVideo) {
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) following.run();
                else if (key == KeyEvent.KEYCODE_DPAD_LEFT) previous.run();
                return true;
            }
            // A video: the first key press only shows the controls; after that the arrows move around them.
            if (controls.getVisibility() != VISIBLE || controls.getAlpha() < 0.5f) {
                showControls.run();
                playButton.requestFocus();
                return true;
            }
            showControls.run();
            return false;
        });
        d.show();
        controls.post(tick[0]);
        show[0].run();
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

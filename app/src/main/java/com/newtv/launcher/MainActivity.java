package com.newtv.launcher;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * NewTV home screen. Black, with a soft glow in the colour of the focused app, a dock panel for
 * favourites, then the other apps. Nothing runs in the background.
 *
 * All sizes are in "units": 1/960 of the screen width, so the layout looks the same on any TV.
 * The values here mirror the design tokens in preview/index.html.
 */
public class MainActivity extends Activity {
    // Favourites in the dock, in this order, when installed. Edit freely.
    private static final String[] DOCK = {
            "com.netflix.ninja", "com.amazon.amazonvideo.livingroom",
            "com.google.android.youtube.tv", "in.startv.hotstar"};
    private static final int COLUMNS = 4;
    private static final int GAP = 22;
    private static final int RADIUS = 14;
    private static final float FOCUS_SCALE = 1.07f;
    private static final int GLOW_ALPHA = 0x6B; // about 42 percent

    private static final class App {
        final String label;
        final Intent launch;
        final Drawable image;
        final boolean banner;
        final int accent;

        App(String label, Intent launch, Drawable image, boolean banner, int accent) {
            this.label = label;
            this.launch = launch;
            this.image = image;
            this.banner = banner;
            this.accent = accent;
        }
    }

    private float unit;
    private Typeface regular;
    private Typeface bold;

    private TextView greeting;
    private TextView shelf;
    private LinearLayout dock;
    private LinearLayout grid;
    private ScrollView gridScroll;
    private GradientDrawable glowDrawable;
    private ValueAnimator glowAnim;
    private int glowColor;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        unit = getResources().getDisplayMetrics().widthPixels / 960f;
        regular = getResources().getFont(R.font.arimo_regular);
        bold = getResources().getFont(R.font.arimo_bold);
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);

        FrameLayout root = new FrameLayout(this);

        View glow = new View(this);
        glowDrawable = new GradientDrawable();
        glowDrawable.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glowDrawable.setGradientRadius(u(560));
        glowDrawable.setGradientCenter(0.38f, 0.52f);
        glowDrawable.setColors(new int[]{0, 0});
        glow.setBackground(glowDrawable);
        root.addView(glow, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(u(56), u(26), u(56), 0);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        content.addView(header());
        content.addView(middle());

        dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setClipChildren(false);
        dock.setPadding(u(14), u(14), u(14), u(14));
        GradientDrawable band = new GradientDrawable();
        band.setColor(0xFF131315);
        band.setCornerRadius(u(26));
        band.setStroke(Math.max(1, u(1)), 0x12FFFFFF);
        dock.setBackground(band);
        content.addView(dock, new LinearLayout.LayoutParams(-1, -2));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        gridScroll = new ScrollView(this);
        gridScroll.setClipChildren(false);
        gridScroll.setClipToPadding(false);
        gridScroll.setVerticalScrollBarEnabled(false);
        gridScroll.setPadding(u(14), u(34), u(14), u(40));
        gridScroll.addView(grid);
        content.addView(gridScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        greeting.setText(greetingText());
        buildApps();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Home pressed while already home: back to the first tile.
        if (Intent.ACTION_MAIN.equals(intent.getAction())) {
            gridScroll.scrollTo(0, 0);
            if (dock.getChildCount() > 0) dock.getChildAt(0).requestFocus();
        }
    }

    // This is the home screen: Back does nothing.
    @Override
    public void onBackPressed() {
    }

    // ---- header and shelf ----------------------------------------------------------------------

    private View header() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        greeting = text("", 11, 0x85FFFFFF, bold);
        greeting.setLetterSpacing(0.24f);
        left.addView(greeting);

        LinearLayout clockRow = new LinearLayout(this);
        clockRow.setGravity(Gravity.CENTER_VERTICAL);
        TextClock clock = clock("h:mm", "h:mm", 54, Color.WHITE, regular);
        clock.setLetterSpacing(-0.035f);
        clock.setIncludeFontPadding(false);
        clockRow.addView(clock);

        TextClock ampm = clock("a", "", 14, 0xB3FFFFFF, bold);
        ampm.setLetterSpacing(0.1f);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-2, -2);
        ap.leftMargin = u(6);
        ap.topMargin = u(20);
        clockRow.addView(ampm, ap);

        View divider = new View(this);
        divider.setBackgroundColor(0x38FFFFFF);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(Math.max(1, u(1)), u(26));
        dp.leftMargin = u(18);
        dp.rightMargin = u(18);
        dp.topMargin = u(10);
        clockRow.addView(divider, dp);

        TextClock date = clock("EEEE d MMMM", "EEEE d MMMM", 14, 0xA0FFFFFF, regular);
        date.setAllCaps(true);
        date.setLetterSpacing(0.16f);
        LinearLayout.LayoutParams datep = new LinearLayout.LayoutParams(-2, -2);
        datep.topMargin = u(10);
        clockRow.addView(date, datep);
        left.addView(clockRow);
        bar.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        bar.addView(pill("Inputs", () -> open(new Intent("com.android.tv.action.VIEW_INPUTS"))));
        bar.addView(pill("Wi-Fi", () -> open(new Intent(Settings.ACTION_WIFI_SETTINGS))));
        bar.addView(pill("Settings", () -> open(new Intent(Settings.ACTION_SETTINGS))));
        return bar;
    }

    private View middle() {
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        mid.setGravity(Gravity.BOTTOM);
        mid.setClipChildren(false);
        mid.setPadding(0, 0, 0, u(12));

        shelf = text("", 40, Color.WHITE, regular);
        shelf.setLetterSpacing(-0.02f);
        shelf.setSingleLine();
        shelf.setIncludeFontPadding(false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -2, 1f);
        sp.leftMargin = u(4);
        mid.addView(shelf, sp);

        PhotoFrame frame = new PhotoFrame(this);
        frame.setOutlineProvider(rounded(18));
        frame.setClipToOutline(true);
        frame.setElevation(u(6));
        mid.addView(frame, new LinearLayout.LayoutParams(u(178), u(100)));

        mid.setLayoutParams(new LinearLayout.LayoutParams(-1, u(118)));
        return mid;
    }

    private String greetingText() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour < 12 ? "GOOD MORNING" : hour < 18 ? "GOOD AFTERNOON" : "GOOD EVENING";
    }

    // ---- apps ----------------------------------------------------------------------------------

    private void buildApps() {
        List<App> all = loadApps();
        List<App> docked = new ArrayList<>();
        for (String pkg : DOCK) {
            for (App a : all) {
                if (pkg.equals(a.launch.getComponent().getPackageName())) {
                    docked.add(a);
                    break;
                }
            }
        }
        // With fewer favourites installed than slots, the first other apps fill the dock.
        for (App a : all) {
            if (docked.size() >= COLUMNS) break;
            if (!docked.contains(a)) docked.add(a);
        }
        List<App> rest = new ArrayList<>(all);
        rest.removeAll(docked);

        int tileW = (960 - 2 * 56 - 2 * 14 - (COLUMNS - 1) * GAP) / COLUMNS;
        int tileH = tileW * 9 / 16;

        dock.removeAllViews();
        for (int i = 0; i < docked.size(); i++) {
            View t = tile(docked.get(i), tileW, tileH, null);
            ((LinearLayout.LayoutParams) t.getLayoutParams()).rightMargin = i < COLUMNS - 1 ? u(GAP) : 0;
            dock.addView(t);
        }

        grid.removeAllViews();
        LinearLayout row = null;
        for (int i = 0; i < rest.size(); i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            // A cell is the tile plus a name that shows only while the tile has focus.
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setClipChildren(false);
            TextView name = text(rest.get(i).label, 15, Color.WHITE, bold);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine();
            name.setAlpha(0f);
            name.setPadding(0, u(8), 0, u(10));
            cell.addView(tile(rest.get(i), tileW, tileH, name));
            cell.addView(name, new LinearLayout.LayoutParams(u(tileW), -2));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
            cp.rightMargin = (i % COLUMNS) < COLUMNS - 1 ? u(GAP) : 0;
            row.addView(cell, cp);
        }
        if (dock.getChildCount() > 0) dock.getChildAt(0).requestFocus();
    }

    private List<App> loadApps() {
        PackageManager pm = getPackageManager();
        Map<String, App> byPackage = new LinkedHashMap<>();
        String[] categories = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
        for (String category : categories) {
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
            for (ResolveInfo ri : pm.queryIntentActivities(query, 0)) {
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(getPackageName()) || byPackage.containsKey(pkg)) continue;
                Drawable image = ri.activityInfo.loadBanner(pm);
                boolean banner = image != null;
                if (!banner) image = ri.loadIcon(pm);
                Intent launch = new Intent(Intent.ACTION_MAIN)
                        .setComponent(new ComponentName(pkg, ri.activityInfo.name))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                byPackage.put(pkg, new App(String.valueOf(ri.loadLabel(pm)), launch, image, banner, accent(image)));
            }
        }
        List<App> apps = new ArrayList<>(byPackage.values());
        apps.sort((a, b) -> a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT)));
        return apps;
    }

    /** The most colourful part of the artwork, used for the glow. Grey artwork gives a soft grey. */
    private static int accent(Drawable d) {
        final int w = 24, h = 14;
        Rect old = d.copyBounds();
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, w, h);
        d.draw(new Canvas(b));
        d.setBounds(old);
        float[] hsv = new float[3];
        double r = 0, g = 0, bl = 0, total = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = b.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                Color.colorToHSV(p, hsv);
                double weight = hsv[1] * hsv[1] * hsv[2];
                r += Color.red(p) * weight;
                g += Color.green(p) * weight;
                bl += Color.blue(p) * weight;
                total += weight;
            }
        }
        b.recycle();
        if (total < 6) return 0xFF6B6B70;
        return Color.rgb((int) (r / total), (int) (g / total), (int) (bl / total));
    }

    private void setGlow(int rgb) {
        int target = (GLOW_ALPHA << 24) | (rgb & 0x00FFFFFF);
        if (glowAnim != null) glowAnim.cancel();
        glowAnim = ValueAnimator.ofObject(new ArgbEvaluator(), glowColor, target);
        glowAnim.setDuration(450);
        glowAnim.addUpdateListener(a -> {
            glowColor = (Integer) a.getAnimatedValue();
            glowDrawable.setColors(new int[]{glowColor, glowColor & 0x00FFFFFF});
        });
        glowAnim.start();
    }

    // ---- building blocks -----------------------------------------------------------------------

    private View tile(App app, int widthU, int heightU, View name) {
        ImageView v = new ImageView(this);
        v.setFocusable(true);
        v.setClickable(true);
        v.setImageDrawable(app.image);
        v.setContentDescription(app.label);
        if (app.banner) {
            v.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.setBackgroundColor(0xFF1C1C1E);
        } else {
            // No banner: the icon on a card tinted from the icon.
            v.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            v.setPadding(u(widthU * 3 / 10), u(heightU / 5), u(widthU * 3 / 10), u(heightU / 5));
            GradientDrawable card = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{darken(app.accent, 0.55f), darken(app.accent, 0.3f)});
            v.setBackground(card);
        }
        v.setOutlineProvider(rounded(RADIUS));
        v.setClipToOutline(true);

        // Focus: a bright rim with a soft sheen from the top, like glass.
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x66FFFFFF, 0x00FFFFFF});
        glass.setCornerRadius(u(RADIUS));
        glass.setStroke(Math.max(2, u(3)), 0xF2FFFFFF);

        v.setOnFocusChangeListener((view, focused) -> {
            view.animate().scaleX(focused ? FOCUS_SCALE : 1f).scaleY(focused ? FOCUS_SCALE : 1f)
                    .translationZ(focused ? u(16) : 0).setDuration(160)
                    .setInterpolator(new DecelerateInterpolator()).start();
            view.setForeground(focused ? glass : null);
            if (name != null) name.animate().alpha(focused ? 1f : 0f).setDuration(160).start();
            if (focused) {
                shelf.setText(app.label);
                setGlow(app.accent);
            }
        });
        v.setOnClickListener(view -> open(app.launch));
        v.setLayoutParams(new LinearLayout.LayoutParams(u(widthU), u(heightU)));
        return v;
    }

    private static int darken(int color, float factor) {
        return Color.rgb((int) (Color.red(color) * factor), (int) (Color.green(color) * factor),
                (int) (Color.blue(color) * factor));
    }

    private TextView pill(String label, Runnable action) {
        TextView t = text(label, 14, Color.WHITE, bold);
        t.setGravity(Gravity.CENTER);
        t.setPadding(u(24), u(10), u(24), u(10));
        t.setFocusable(true);
        t.setClickable(true);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x24FFFFFF, 0x12FFFFFF});
        bg.setCornerRadius(u(40));
        bg.setStroke(Math.max(1, u(1)), 0x1FFFFFFF);
        t.setBackground(bg);
        t.setOnFocusChangeListener((v, focused) -> {
            if (focused) {
                bg.setColors(new int[]{Color.WHITE, Color.WHITE});
            } else {
                bg.setColors(new int[]{0x24FFFFFF, 0x12FFFFFF});
            }
            t.setTextColor(focused ? Color.BLACK : Color.WHITE);
            t.animate().scaleX(focused ? 1.05f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(150).start();
        });
        t.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.leftMargin = u(10);
        t.setLayoutParams(p);
        return t;
    }

    private TextClock clock(String f12, String f24, int sizeU, int color, Typeface face) {
        TextClock c = new TextClock(this);
        c.setFormat12Hour(f12);
        c.setFormat24Hour(f24.isEmpty() ? null : f24);
        c.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeU * unit);
        c.setTextColor(color);
        c.setTypeface(face);
        return c;
    }

    private TextView text(String s, int sizeU, int color, Typeface face) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeU * unit);
        t.setTextColor(color);
        t.setTypeface(face);
        return t;
    }

    private ViewOutlineProvider rounded(int radiusU) {
        return new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), u(radiusU));
            }
        };
    }

    private void open(Intent intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
            // App removed or no handler on this TV: stay on the home screen.
        }
    }

    private int u(int value) {
        return Math.round(value * unit);
    }
}

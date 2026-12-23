package com.newtv.launcher;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * NewTV home screen. Pure black, one focused tile at a time, nothing running in the background.
 * Layout, top to bottom: greeting + clock + date and three pills; the focused app's name with the
 * photo frame; a dock of favourite apps; the rest of the apps in a grid.
 */
public class MainActivity extends Activity {
    // Favourites shown in the dock, in this order, when installed. Edit freely.
    private static final String[] DOCK = {
            "com.netflix.ninja", "com.amazon.amazonvideo.livingroom",
            "com.google.android.youtube.tv", "in.startv.hotstar"};
    private static final int DOCK_SLOTS = 4;
    private static final int GRID_COLUMNS = 6;
    private static final int TILE_RADIUS_DP = 14;
    private static final int SURFACE = 0xFF1C1C1E;
    private static final int PILL = 0x26FFFFFF;

    private static final class App {
        final String label;
        final Intent launch;
        final Drawable image;
        final boolean banner;

        App(String label, Intent launch, Drawable image, boolean banner) {
            this.label = label;
            this.launch = launch;
            this.image = image;
            this.banner = banner;
        }
    }

    private float density;
    private TextView greeting;
    private TextView shelf;
    private LinearLayout dock;
    private LinearLayout grid;
    private ScrollView gridScroll;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(56), dp(28), dp(56), dp(0));
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.addView(header());
        root.addView(middle());

        dock = row();
        root.addView(dock, new LinearLayout.LayoutParams(-1, -2));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        gridScroll = new ScrollView(this);
        gridScroll.setClipChildren(false);
        gridScroll.setClipToPadding(false);
        gridScroll.setVerticalScrollBarEnabled(false);
        gridScroll.setPadding(0, dp(24), 0, dp(40));
        gridScroll.addView(grid);
        root.addView(gridScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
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

    // ---- header --------------------------------------------------------------------------------

    private View header() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.BOTTOM);
        bar.setClipChildren(false);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        greeting = text("", 12, 0x8CFFFFFF, Typeface.create("sans-serif-medium", Typeface.NORMAL));
        greeting.setLetterSpacing(0.22f);
        left.addView(greeting);

        LinearLayout clockRow = new LinearLayout(this);
        clockRow.setGravity(Gravity.BOTTOM);
        TextClock clock = new TextClock(this);
        clock.setFormat12Hour("h:mm");
        clock.setFormat24Hour("HH:mm");
        clock.setTextSize(52);
        clock.setTextColor(Color.WHITE);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clock.setLetterSpacing(-0.04f);
        clock.setIncludeFontPadding(false);
        clockRow.addView(clock);

        TextClock date = new TextClock(this);
        date.setFormat12Hour("EEEE, d MMMM");
        date.setFormat24Hour("EEEE, d MMMM");
        date.setTextSize(15);
        date.setTextColor(0xA6FFFFFF);
        date.setAllCaps(true);
        date.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams dateParams = new LinearLayout.LayoutParams(-2, -2);
        dateParams.leftMargin = dp(18);
        dateParams.bottomMargin = dp(9);
        clockRow.addView(date, dateParams);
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

        shelf = text("", 40, Color.WHITE, Typeface.create("sans-serif-light", Typeface.NORMAL));
        shelf.setLetterSpacing(-0.02f);
        shelf.setSingleLine();
        shelf.setIncludeFontPadding(false);
        mid.addView(shelf, new LinearLayout.LayoutParams(0, -2, 1f));

        PhotoFrame frame = new PhotoFrame(this);
        frame.setOutlineProvider(rounded(18));
        frame.setClipToOutline(true);
        mid.addView(frame, new LinearLayout.LayoutParams(dp(250), dp(140)));

        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(160));
        p.topMargin = dp(4);
        mid.setLayoutParams(p);
        return mid;
    }

    private String greetingText() {
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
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
            if (docked.size() >= DOCK_SLOTS) break;
            if (!docked.contains(a)) docked.add(a);
        }
        List<App> rest = new ArrayList<>(all);
        rest.removeAll(docked);

        dock.removeAllViews();
        for (App a : docked) dock.addView(tile(a, 168, 94));

        grid.removeAllViews();
        LinearLayout current = null;
        for (int i = 0; i < rest.size(); i++) {
            if (i % GRID_COLUMNS == 0) {
                current = row();
                grid.addView(current, new LinearLayout.LayoutParams(-1, -2));
            }
            current.addView(tile(rest.get(i), 126, 71));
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
                byPackage.put(pkg, new App(String.valueOf(ri.loadLabel(pm)), launch, image, banner));
            }
        }
        List<App> apps = new ArrayList<>(byPackage.values());
        apps.sort((a, b) -> a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT)));
        return apps;
    }

    // ---- building blocks -----------------------------------------------------------------------

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setClipChildren(false);
        r.setPadding(dp(8), dp(10), dp(8), dp(10));
        return r;
    }

    private View tile(App app, int widthDp, int heightDp) {
        ImageView v = new ImageView(this);
        v.setFocusable(true);
        v.setClickable(true);
        v.setImageDrawable(app.image);
        v.setContentDescription(app.label);
        v.setScaleType(app.banner ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.CENTER_INSIDE);
        if (!app.banner) v.setPadding(dp(widthDp / 4), dp(heightDp / 6), dp(widthDp / 4), dp(heightDp / 6));
        GradientDrawable base = new GradientDrawable();
        base.setColor(SURFACE);
        base.setCornerRadius(dp(TILE_RADIUS_DP));
        v.setBackground(base);
        v.setOutlineProvider(rounded(TILE_RADIUS_DP));
        v.setClipToOutline(true);

        GradientDrawable ring = new GradientDrawable();
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(3), Color.WHITE);
        ring.setCornerRadius(dp(TILE_RADIUS_DP));

        v.setOnFocusChangeListener((view, focused) -> {
            view.animate().scaleX(focused ? 1.12f : 1f).scaleY(focused ? 1.12f : 1f)
                    .translationZ(focused ? dp(14) : 0).setDuration(140)
                    .setInterpolator(new DecelerateInterpolator()).start();
            view.setForeground(focused ? ring : null);
            if (focused) shelf.setText(app.label);
        });
        v.setOnClickListener(view -> open(app.launch));

        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(widthDp), dp(heightDp));
        p.rightMargin = dp(16);
        v.setLayoutParams(p);
        return v;
    }

    private TextView pill(String label, Runnable action) {
        TextView t = text(label, 14, Color.WHITE, Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(22), dp(9), dp(22), dp(9));
        t.setFocusable(true);
        t.setClickable(true);
        GradientDrawable idle = new GradientDrawable();
        idle.setColor(PILL);
        idle.setCornerRadius(dp(40));
        t.setBackground(idle);
        t.setOnFocusChangeListener((v, focused) -> {
            idle.setColor(focused ? Color.WHITE : PILL);
            t.setTextColor(focused ? Color.BLACK : Color.WHITE);
        });
        t.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.leftMargin = dp(10);
        p.bottomMargin = dp(8);
        t.setLayoutParams(p);
        return t;
    }

    private TextView text(String s, int sp, int color, Typeface face) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(face);
        return t;
    }

    private ViewOutlineProvider rounded(int radiusDp) {
        return new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(radiusDp));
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

    private int dp(int value) {
        return (int) (value * density + 0.5f);
    }
}

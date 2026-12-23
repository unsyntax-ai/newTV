package com.newtv.launcher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * NewTV home screen: a header, a row of six favourite apps, and an All apps screen.
 *
 * All sizes are in "units": 1/960 of the screen width, so the layout looks the same on any TV.
 * The values mirror the design tokens in preview/index.html.
 */
public class MainActivity extends Activity {

    // ---- design values -------------------------------------------------------------------------

    // The six favourites at the bottom left, in this order. Apps that are not installed are skipped.
    private static final String[] ROW = {
            "com.google.android.youtube.tv",   // YouTube
            "app.netmirror.newtv",             // NetMirror
            "com.lonelycatgames.Xplore",        // File manager (X-plore); skipped until installed
            "com.creative.fastscreen.tv",      // FastScreen
            "com.esaba.downloader",            // Downloader
            "com.android.vending"};            // Play Store
    private static final int ICON = 56;            // square, like an iPhone icon
    private static final int ICON_WIDE = 120;      // rectangle when selected; same height and corner radius
    private static final int ICON_RADIUS = 12;
    private static final int ICON_GAP = 16;
    private static final float REST_SATURATION = 0.88f;   // resting apps are a little muted
    private static final float REST_ICON_ALPHA = 0.94f;     // how much of the icon shows through the clear glass
    private static final float SELECTED_SATURATION = 1.22f; // the selected app is richer than its artwork

    private static final int COLUMNS = 6;          // All apps grid: 6 columns of 16:9 tiles
    private static final int GRID_GAP = 20;
    private static final int TILE_RADIUS = 12;

    private static final int WASH_RADIUS = 620;    // faint colour across the canvas
    private static final int WASH_ALPHA = 0x46;
    private static final int AURA_BLUR = 40;       // soft edge of the light behind the selected app
    private static final int AURA_GROW = 16;       // how far the light reaches past the tile
    private static final int AURA_ALPHA = 0xB4;

    // Helper apps from the TV maker. They stay installed but are not shown in All apps.
    private static final java.util.Set<String> HIDDEN = new java.util.HashSet<>(Arrays.asList(
            "com.apps.function.audiolink",  // Audio Connect
            "com.apps.clear",                // Booster
            "com.apps.ota",                  // System Upgrade
            "com.apps.smartkey",             // SmartKey
            "com.apps.smartmenu",            // SmartMenu
            "com.apps.tvsettings",
            "com.apps.channels"));            // Widgets (S-Channel)

    private static final class App {
        final String pkg;
        final String label;
        final Intent launch;
        final Drawable icon;
        final Drawable banner;
        final int accent;
        final boolean system;

        App(String pkg, String label, Intent launch, Drawable icon, Drawable banner, int accent, boolean system) {
            this.pkg = pkg;
            this.label = label;
            this.launch = launch;
            this.icon = icon;
            this.banner = banner;
            this.accent = accent;
            this.system = system;
        }
    }

    // ---- state ---------------------------------------------------------------------------------

    private float unit;
    private Typeface regular;
    private Typeface bold;
    private SharedPreferences prefs;

    private TextView greeting;
    private PhotoFrame wall;
    private FrameSaver saver;
    private static final long IDLE_MS = 3 * 60_000L;   // nothing pressed for 3 minutes: show the framed picture
    private final android.os.Handler idleHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable startIdle = () -> {
        if (this.movingPkg != null || saver == null) return;
        saver.start();
        if (saver.isRunning()) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    };

    private void resetIdle() {
        idleHandler.removeCallbacks(startIdle);
        idleHandler.postDelayed(startIdle, IDLE_MS);
    }

    private void endIdle() {
        if (saver != null && saver.isRunning()) saver.stop();
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private TextView wifiPill;
    private TextView allAppsButton;
    private TextView picksButton;
    private FrameLayout picksLayer;
    private PicksPage picksPage;
    private boolean picksOpen;
    private FrameLayout canvas;
    private LinearLayout appRow;
    private View content;
    private View firstTile;

    private FrameLayout allLayer;
    private LinearLayout allGrid;
    private ScrollView allScroll;
    private TextView allHint;
    private boolean allOpen;
    private String movingPkg;

    private List<App> apps = new ArrayList<>();
    private final Map<String, Integer> accentCache = new HashMap<>();

    private GradientDrawable washDrawable;
    private AuraView aura;
    private ValueAnimator glowAnim;
    private int glowColor;

    // ---- life cycle ----------------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Motion.init(this);
        unit = getResources().getDisplayMetrics().widthPixels / 960f;
        regular = getResources().getFont(R.font.arimo_regular);
        bold = getResources().getFont(R.font.arimo_bold);
        prefs = getSharedPreferences("home", MODE_PRIVATE);
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);

        FrameLayout root = new FrameLayout(this);

        // Behind everything: a faint colour wash across the canvas, then the soft light behind the selection.
        washDrawable = new GradientDrawable();
        washDrawable.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        washDrawable.setGradientRadius(u(WASH_RADIUS));
        washDrawable.setColors(new int[]{0, 0});
        View wash = new View(this);
        wash.setBackground(washDrawable);
        root.addView(wash, new FrameLayout.LayoutParams(-1, -1));
        aura = new AuraView(this, u(AURA_BLUR), u(ICON_RADIUS + AURA_GROW));
        root.addView(aura, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout home = new LinearLayout(this);
        home.setOrientation(LinearLayout.VERTICAL);
        home.setPadding(u(55), u(21), u(55), 0);
        home.setClipChildren(false);
        home.setClipToPadding(false);
        home.addView(header());

        // The canvas under the header: the app row bottom left, the All apps button bottom right.
        canvas = new FrameLayout(this);
        canvas.setClipChildren(false);
        home.addView(canvas, new LinearLayout.LayoutParams(-1, 0, 1f));
        appRow = new LinearLayout(this);
        appRow.setOrientation(LinearLayout.HORIZONTAL);
        appRow.setClipChildren(false);
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        rp.bottomMargin = u(34);
        canvas.addView(appRow, rp);

        // Bottom right: Picks (videos shared by the admin) next to All apps.
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setClipChildren(false);
        picksButton = pill("Picks", this::openPicks);
        allAppsButton = pill("All apps", this::openAllApps);
        buttons.addView(picksButton);
        buttons.addView(allAppsButton);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        bp.bottomMargin = u(34 + 9);
        canvas.addView(buttons, bp);

        // The photo lane (two frames that take turns) and, to its right, the round clock with the weather.
        final int clockLane = 324, dial = 200;   // golden ratio: photos 61.8%, clock 38.2% of the canvas
        wall = new PhotoFrame(this, unit, regular);
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(u(PhotoFrame.WALL_W), u(PhotoFrame.WALL_H), Gravity.TOP | Gravity.END);
        fp.topMargin = u(10);
        fp.rightMargin = u(clockLane);
        canvas.addView(wall, fp);
        ClockView roundClock = new ClockView(this, unit, regular, bold);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(u(dial), u(dial), Gravity.TOP | Gravity.END);
        cp.rightMargin = u((clockLane - dial) / 2);
        cp.topMargin = u(10 + (PhotoFrame.WALL_H - dial) / 2);
        canvas.addView(roundClock, cp);

        content = home;
        root.addView(home, new FrameLayout.LayoutParams(-1, -1));
        root.addView(buildAllAppsLayer(), new FrameLayout.LayoutParams(-1, -1));
        root.addView(buildPicksLayer(), new FrameLayout.LayoutParams(-1, -1));
        saver = new FrameSaver(this, unit, regular, bold, () -> wall.photos());
        root.addView(saver, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    // The Wi-Fi pill turns red the moment Wi-Fi goes off and normal when it comes back.
    private final BroadcastReceiver wifiReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            showWifiState();
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        resetIdle();
        greeting.setText(greetingText());
        refreshApps();
        registerReceiver(wifiReceiver, new IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION));
        showWifiState();
        if (allOpen) {
            buildAllApps(null);
        } else if (firstTile != null && !picksOpen) {
            firstTile.requestFocus();   // arriving home (Home key or back from an app): YouTube is selected
        }
    }

    @Override
    protected void onPause() {
        idleHandler.removeCallbacks(startIdle);
        endIdle();
        unregisterReceiver(wifiReceiver);
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        endIdle();
        resetIdle();
        // Home pressed while already home: back to the start.
        if (movingPkg != null) endMove();
        // The Home key always lands on the first favourite (YouTube), whatever was open.
        View home = firstTile != null ? firstTile : allAppsButton;
        if (allOpen) closeAllApps(home);
        if (picksOpen) closePicks(home);
        if (!allOpen && !picksOpen) home.requestFocus();
    }

    @Override
    public void onBackPressed() {
        if (movingPkg != null) {
            endMove();
        } else if (allOpen) {
            closeAllApps();
        } else if (picksOpen) {
            if (picksPage.handleBack()) return;   // Back from a person's page goes to the Picks page first
            closePicks();
        }
        // On the home screen itself, Back does nothing.
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (saver != null && saver.isActive()) {   // any key wakes the home screen; that key does nothing else
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                saver.dismiss();   // fades out smoothly
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                resetIdle();
            }
            return true;
        }
        resetIdle();
        if (movingPkg != null) {
            int key = e.getKeyCode();
            boolean ours = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
                    || key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                    || key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                    || key == KeyEvent.KEYCODE_BACK;
            if (ours) {
                if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                    if (key == KeyEvent.KEYCODE_DPAD_LEFT) moveBy(-1);
                    else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) moveBy(1);
                    else if (key == KeyEvent.KEYCODE_DPAD_UP) moveBy(-COLUMNS);
                    else if (key == KeyEvent.KEYCODE_DPAD_DOWN) moveBy(COLUMNS);
                    else endMove();
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    // ---- apps ----------------------------------------------------------------------------------

    private void refreshApps() {
        apps = ordered(loadApps());
        buildAppRow();
    }

    private List<App> loadApps() {
        PackageManager pm = getPackageManager();
        Map<String, App> byPackage = new LinkedHashMap<>();
        String[] categories = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
        for (String category : categories) {
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
            for (ResolveInfo ri : pm.queryIntentActivities(query, 0)) {
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(getPackageName()) || HIDDEN.contains(pkg) || byPackage.containsKey(pkg)) continue;
                Drawable icon = ri.loadIcon(pm);
                Drawable banner = ri.activityInfo.loadBanner(pm);
                Intent launch = new Intent(Intent.ACTION_MAIN)
                        .setComponent(new ComponentName(pkg, ri.activityInfo.name))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                int flags = ri.activityInfo.applicationInfo.flags;
                boolean system = (flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                Integer accent = accentCache.get(pkg);
                if (accent == null) {
                    accent = accent(icon);
                    accentCache.put(pkg, accent);
                }
                byPackage.put(pkg, new App(pkg, String.valueOf(ri.loadLabel(pm)), launch, icon, banner,
                        0xFF000000 | accent, system));
            }
        }
        return new ArrayList<>(byPackage.values());
    }

    /** Apps in the order the user left them, then the rest A to Z. */
    private List<App> ordered(List<App> all) {
        final List<String> saved = new ArrayList<>(Arrays.asList(prefs.getString("order", "").split(",")));
        Collections.sort(all, (a, b) -> {
            int ia = saved.indexOf(a.pkg);
            int ib = saved.indexOf(b.pkg);
            if (ia < 0) ia = Integer.MAX_VALUE;
            if (ib < 0) ib = Integer.MAX_VALUE;
            if (ia != ib) return Integer.compare(ia, ib);
            return a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT));
        });
        return all;
    }

    private void saveOrder() {
        StringBuilder sb = new StringBuilder();
        for (App a : apps) {
            if (sb.length() > 0) sb.append(',');
            sb.append(a.pkg);
        }
        prefs.edit().putString("order", sb.toString()).apply();
    }

    private App find(String pkg) {
        for (App a : apps) if (a.pkg.equals(pkg)) return a;
        return null;
    }

    // ---- header --------------------------------------------------------------------------------

    private View header() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        greeting = text("", 10, 0xB0FFFFFF, bold);
        greeting.setLetterSpacing(0.04f);
        left.addView(greeting);

        LinearLayout clockRow = new LinearLayout(this);
        clockRow.setGravity(Gravity.CENTER_VERTICAL);
        TextClock clock = clock("h:mm", "h:mm", 34, Color.WHITE, android.graphics.Typeface.create("sans-serif-medium", Typeface.NORMAL));
        clock.setLetterSpacing(-0.03f);
        clock.setIncludeFontPadding(false);
        clockRow.addView(clock);

        TextClock ampm = clock("a", "", 13, 0xB3FFFFFF, android.graphics.Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ampm.setLetterSpacing(0.02f);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-2, -2);
        ap.leftMargin = u(5);
        ap.topMargin = u(9);
        clockRow.addView(ampm, ap);

        View divider = new View(this);
        divider.setBackgroundColor(0x38FFFFFF);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(Math.max(1, u(1)), u(16));
        dp.leftMargin = u(12);
        dp.rightMargin = u(12);
        dp.topMargin = u(5);
        clockRow.addView(divider, dp);

        TextClock date = clock("EEEE d MMMM", "EEEE d MMMM", 13, 0xC0FFFFFF, android.graphics.Typeface.create("sans-serif", Typeface.NORMAL));
        date.setLetterSpacing(0.01f);
        LinearLayout.LayoutParams datep = new LinearLayout.LayoutParams(-2, -2);
        datep.topMargin = u(5);
        clockRow.addView(date, datep);
        left.addView(clockRow);
        bar.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView inputs = pill("Inputs", () -> open(new Intent("com.android.tv.action.VIEW_INPUTS")));
        inputs.setId(View.generateViewId());
        inputs.setNextFocusLeftId(inputs.getId());   // Left on the first button stays put
        bar.addView(inputs);
        wifiPill = pill("Wi-Fi", this::toggleWifi);
        bar.addView(wifiPill);
        bar.addView(pill("Settings", () -> open(new Intent(Settings.ACTION_SETTINGS))));
        return bar;
    }

    private String greetingText() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour < 12 ? "Good Morning" : hour < 18 ? "Good Afternoon" : "Good Evening";
    }

    /** One press switches Wi-Fi off, the next switches it on. */
    @SuppressWarnings("deprecation")
    private void toggleWifi() {
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifi == null) return;
        try {
            wifi.setWifiEnabled(!wifi.isWifiEnabled());
        } catch (SecurityException ignored) {
            // The system refused: do nothing rather than open another screen.
        }
    }

    private void showWifiState() {
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifi == null || wifiPill == null) return;
        int state = wifi.getWifiState();
        boolean off = state == WifiManager.WIFI_STATE_DISABLED || state == WifiManager.WIFI_STATE_DISABLING;
        wifiPill.setActivated(off);
        stylePill(wifiPill, wifiPill.isFocused());
    }

    // ---- favourites row ------------------------------------------------------------------------

    private void buildAppRow() {
        appRow.removeAllViews();
        firstTile = null;
        for (String pkg : ROW) {
            App app = find(pkg);
            if (app == null) continue;
            View tile = rowTile(app);
            appRow.addView(tile);
            if (firstTile == null) firstTile = tile;
        }
    }

    private View rowTile(App app) {
        FrameLayout tile = new FrameLayout(this);
        tile.setFocusable(true);
        tile.setClickable(true);
        // Resting: clear glass, with the icon showing through it. Selected: solid, with the artwork.
        final GradientDrawable clearGlass = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0x3DFFFFFF, 0x0DFFFFFF});
        clearGlass.setCornerRadius(u(ICON_RADIUS));
        clearGlass.setStroke(Math.max(1, u(1)), 0x59FFFFFF);
        tile.setBackground(clearGlass);
        tile.setOutlineProvider(rounded(ICON_RADIUS));
        tile.setClipToOutline(true);

        // Square: the app icon. Wide: its banner, or the icon centred on a card.
        ImageView square = new ImageView(this);
        square.setImageDrawable(app.icon);
        square.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ColorMatrix muted = new ColorMatrix();
        muted.setSaturation(REST_SATURATION);
        square.setColorFilter(new ColorMatrixColorFilter(muted));
        square.setAlpha(REST_ICON_ALPHA);
        tile.addView(square, new FrameLayout.LayoutParams(-1, -1));

        ImageView wide = new ImageView(this);
        if (app.banner != null) {
            wide.setImageDrawable(app.banner);
            wide.setScaleType(ImageView.ScaleType.CENTER_CROP);
        } else {
            wide.setImageDrawable(copyOf(app.icon));
            wide.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            wide.setPadding(u(30), u(6), u(30), u(6));
        }
        ColorMatrix rich = new ColorMatrix();
        rich.setSaturation(SELECTED_SATURATION);
        wide.setColorFilter(new ColorMatrixColorFilter(rich));
        wide.setAlpha(0f);
        tile.addView(wide, new FrameLayout.LayoutParams(-1, -1));

        GradientDrawable glass = glass(ICON_RADIUS);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(u(ICON), u(ICON));
        lp.rightMargin = u(ICON_GAP);
        tile.setLayoutParams(lp);

        tile.setOnFocusChangeListener((v, focused) -> {
            Object running = v.getTag();
            if (running instanceof ValueAnimator) ((ValueAnimator) running).cancel();
            final int from = v.getLayoutParams().width;
            final int to = u(focused ? ICON_WIDE : ICON);
            // The width springs past its target and settles, while the tile squashes a little, like a drop.
            final android.view.animation.Interpolator spring = Motion.SMOOTH;
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(Motion.dur(420));
            a.setInterpolator(new LinearInterpolator());
            a.addUpdateListener(anim -> {
                float t = anim.getAnimatedFraction();
                v.getLayoutParams().width = Math.round(from + (to - from) * spring.getInterpolation(t));
                v.setScaleY(1f - 0.06f * (float) Math.sin(Math.PI * t));
                v.requestLayout();
                if (focused) moveGlow(v, ICON_RADIUS, t < 0.3f);
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    v.setScaleY(1f);
                }
            });
            v.setTag(a);
            a.start();
            square.animate().alpha(focused ? 0f : REST_ICON_ALPHA).setDuration(Motion.dur(260)).start();
            tile.setBackground(focused ? new android.graphics.drawable.ColorDrawable(0xFF1C1C1E) : clearGlass);
            wide.animate().alpha(focused ? 1f : 0f).setDuration(Motion.dur(260)).start();
            tile.setForeground(focused ? glass : null);
            if (focused) setGlow(app.accent);
        });
        tile.setOnClickListener(v -> open(app.launch));
        return tile;
    }

    // ---- All apps ------------------------------------------------------------------------------

    private View buildAllAppsLayer() {
        allLayer = new FrameLayout(this);
        allLayer.setVisibility(View.GONE);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(u(56), u(28), u(56), 0);
        page.setClipChildren(false);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("All apps", 26, Color.WHITE, bold);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        allHint = text("", 13, 0xB3FFFFFF, regular);
        head.addView(allHint);
        page.addView(head);

        allGrid = new LinearLayout(this);
        allGrid.setOrientation(LinearLayout.VERTICAL);
        allGrid.setClipChildren(false);
        allScroll = new ScrollView(this);
        allScroll.setClipChildren(false);
        allScroll.setClipToPadding(false);
        allScroll.setVerticalScrollBarEnabled(false);
        allScroll.setPadding(u(14), u(30), u(14), u(40));
        allScroll.addView(allGrid);
        // The light behind the selection follows the grid as it scrolls.
        allScroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            View focus = getCurrentFocus();
            if (allOpen && focus != null && focus.getTag(R.id.tile_app) != null) moveGlow(focus, TILE_RADIUS, false);
        });
        page.addView(allScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        allLayer.addView(page, new FrameLayout.LayoutParams(-1, -1));
        return allLayer;
    }

    private void openAllApps() {
        if (allOpen) return;
        allOpen = true;
        allScroll.scrollTo(0, 0);
        buildAllApps(null);
        transition(allLayer, true);
        cascadeIn();
    }

    private void closeAllApps() {
        closeAllApps(allAppsButton);
    }

    /** Back goes home with the All apps button selected; the Home key passes the first favourite instead. */
    private void closeAllApps(View focusAfter) {
        if (!allOpen) return;
        allOpen = false;
        transition(allLayer, false);
        content.post(focusAfter::requestFocus);
    }

    /** Tiles rise into place one after another, each with a little spring. */
    private void cascadeIn() {
        int n = 0;
        for (int r = 0; r < allGrid.getChildCount(); r++) {
            LinearLayout row = (LinearLayout) allGrid.getChildAt(r);
            for (int c = 0; c < row.getChildCount(); c++) {
                View cell = row.getChildAt(c);
                cell.setAlpha(0f);
                cell.setTranslationY(u(26));
                cell.animate().alpha(1f).translationY(0f).setStartDelay(Math.min(n * 16L, 420L)).setDuration(Motion.dur(460))
                        .setInterpolator(Motion.SMOOTH).start();
                n++;
            }
        }
    }



    // ---- Picks: videos the admin shares (the sharing itself comes later) -------------------------

    private View buildPicksLayer() {
        picksLayer = new FrameLayout(this);
        picksLayer.setVisibility(View.GONE);

        picksPage = new PicksPage(this, unit, regular, bold);
        picksLayer.addView(picksPage, new FrameLayout.LayoutParams(-1, -1));
        return picksLayer;
    }

    private void openPicks() {
        if (picksOpen || allOpen) return;
        picksOpen = true;
        picksPage.refresh();
        fadeGlowOut();
        transition(picksLayer, true);
    }

    private void closePicks() {
        closePicks(picksButton);
    }

    private void closePicks(View focusAfter) {
        if (!picksOpen) return;
        picksOpen = false;
        transition(picksLayer, false);
        content.post(focusAfter::requestFocus);
    }



    /** The iPhone-unlock move: the page rises in with a little spring while the home screen eases away. */
    private void transition(View layer, boolean open) {
        if (open) {
            layer.setVisibility(View.VISIBLE);
            layer.setAlpha(0f);
            layer.setScaleX(0.94f);
            layer.setScaleY(0.94f);
            layer.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.dur(400))
                    .setInterpolator(Motion.SMOOTH).start();
            content.animate().alpha(0f).scaleX(1.05f).scaleY(1.05f).setDuration(Motion.dur(300))
                    .withEndAction(() -> {
                        if (allOpen || picksOpen) content.setVisibility(View.INVISIBLE);
                    }).start();
        } else {
            content.setVisibility(View.VISIBLE);
            content.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.dur(380))
                    .setInterpolator(Motion.SMOOTH).start();
            layer.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(Motion.dur(280))
                    .withEndAction(() -> {
                        boolean stillOpen = layer == allLayer ? allOpen : picksOpen;
                        if (!stillOpen) layer.setVisibility(View.GONE);
                    }).start();
        }
    }

    /** Rebuilds the grid. The tile of [focusPkg] (or the first tile) gets focus. */
    private void buildAllApps(String focusPkg) {
        allGrid.removeAllViews();
        int tileW = (960 - 2 * 56 - 2 * 14 - (COLUMNS - 1) * GRID_GAP) / COLUMNS;
        int tileH = tileW * 9 / 16;
        LinearLayout row = null;
        View toFocus = null;
        for (int i = 0; i < apps.size(); i++) {
            App app = apps.get(i);
            if (i % COLUMNS == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                allGrid.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setClipChildren(false);
            TextView name = text(app.label, 13, 0xB3FFFFFF, regular);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine();
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setPadding(0, u(9), 0, 0);
            View tile = gridTile(app, tileW, tileH, name);
            cell.addView(tile);
            cell.addView(name, new LinearLayout.LayoutParams(u(tileW), -2));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
            cp.rightMargin = (i % COLUMNS) < COLUMNS - 1 ? u(GRID_GAP) : 0;
            cp.bottomMargin = u(20);
            row.addView(cell, cp);
            if (toFocus == null || app.pkg.equals(focusPkg)) {
                if (toFocus == null || focusPkg != null) toFocus = tile;
            }
        }
        final View target = toFocus;
        if (target != null) allGrid.post(target::requestFocus);
        updateHint();
    }

    private View gridTile(App app, int widthU, int heightU, TextView name) {
        ImageView v = new ImageView(this);
        v.setFocusable(true);
        v.setClickable(true);
        v.setLongClickable(true);
        v.setTag(R.id.tile_app, app);
        v.setContentDescription(app.label);
        if (app.banner != null) {
            v.setImageDrawable(app.banner);
            v.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.setBackgroundColor(0xFF1C1C1E);
        } else {
            // No banner: the icon on a card tinted from the icon.
            v.setImageDrawable(copyOf(app.icon));
            v.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            v.setPadding(u(widthU * 3 / 10), u(heightU / 6), u(widthU * 3 / 10), u(heightU / 6));
            v.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{darken(app.accent, 0.6f), darken(app.accent, 0.32f)}));
        }
        v.setOutlineProvider(rounded(TILE_RADIUS));
        v.setClipToOutline(true);
        setSaturation(v, REST_SATURATION + 0.12f);
        v.setLayoutParams(new LinearLayout.LayoutParams(u(widthU), u(heightU)));

        GradientDrawable glass = glass(TILE_RADIUS);
        boolean moving = app.pkg.equals(movingPkg);
        v.setOnFocusChangeListener((view, focused) -> {
            float scale = focused ? (app.pkg.equals(movingPkg) ? 1.14f : 1.08f) : 1f;
            view.animate().scaleX(scale).scaleY(scale).setDuration(Motion.dur(260))
                    .setInterpolator(Motion.SMOOTH)
                    .setUpdateListener(an -> {
                        if (focused) moveGlow(view, TILE_RADIUS, false);
                    }).start();
            view.setForeground(focused ? glass : null);
            fadeSaturation(v, focused ? REST_SATURATION + 0.12f : SELECTED_SATURATION,
                    focused ? SELECTED_SATURATION : REST_SATURATION + 0.12f);
            name.animate().alpha(1f).setDuration(Motion.dur(120)).start();
            name.setTextColor(focused ? Color.WHITE : 0xB3FFFFFF);
            name.setTypeface(focused ? bold : regular);
            if (focused) {
                setGlow(app.accent);
                moveGlow(view, TILE_RADIUS, true);
            }
        });
        if (moving) v.setScaleX(1.14f);
        v.setOnClickListener(view -> {
            if (movingPkg == null) open(app.launch);
        });
        v.setOnLongClickListener(view -> {
            if (movingPkg == null) showAppMenu(app);
            return true;
        });
        return v;
    }

    // ---- long press: move and uninstall ----------------------------------------------------------

    private void showAppMenu(App app) {
        Dialog d = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(u(30), u(26), u(30), u(26));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2161618);
        bg.setCornerRadius(u(24));
        bg.setStroke(Math.max(1, u(1)), 0x24FFFFFF);
        panel.setBackground(bg);

        TextView title = text(app.label, 18, Color.WHITE, bold);
        title.setGravity(Gravity.CENTER);
        panel.addView(title, new LinearLayout.LayoutParams(-2, -2));

        List<TextView> items = new ArrayList<>();
        items.add(menuItem("Move", () -> {
            d.dismiss();
            startMove(app);
        }));
        // Android doesn't let one app clear another's cache, so this opens the app's own info page in
        // the TV settings, where "Clear cache" is one press away.
        items.add(menuItem("Clear cache", () -> {
            d.dismiss();
            open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.pkg)));
        }));
        if (!app.system) {
            items.add(menuItem("Uninstall", () -> {
                d.dismiss();
                open(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.pkg)));
            }));
        }
        items.add(menuItem("Cancel", d::dismiss));
        for (TextView item : items) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(u(220), -2);
            p.topMargin = u(12);
            panel.addView(item, p);
        }
        if (app.system) {
            TextView note = text("System app: it can't be uninstalled", 11, 0x99FFFFFF, regular);
            note.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-2, -2);
            np.topMargin = u(12);
            panel.addView(note, np);
        }

        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(panel, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        d.setContentView(wrap);
        d.show();
        items.get(0).requestFocus();
    }

    private TextView menuItem(String label, Runnable action) {
        TextView t = pill(label, action, false);
        t.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return t;
    }

    private void startMove(App app) {
        movingPkg = app.pkg;
        buildAllApps(app.pkg);
    }

    private void moveBy(int delta) {
        int i = -1;
        for (int k = 0; k < apps.size(); k++) if (apps.get(k).pkg.equals(movingPkg)) i = k;
        int j = i + delta;
        if (i < 0 || j < 0 || j >= apps.size()) return;
        Collections.swap(apps, i, j);
        buildAllApps(movingPkg);
    }

    private void endMove() {
        String pkg = movingPkg;
        movingPkg = null;
        saveOrder();
        buildAllApps(pkg);
    }

    private void updateHint() {
        App moving = movingPkg == null ? null : find(movingPkg);
        allHint.setText(moving == null ? "Hold OK on an app to move or uninstall it"
                : "Moving " + moving.label + ": use the arrows, then press OK to drop it");
    }

    // ---- glow: soft light behind the selected app, and a faint wash of its colour ---------------

    private void paintGlow() {
        int rgb = glowColor & 0x00FFFFFF;
        int alpha = glowColor >>> 24;
        washDrawable.setColors(new int[]{((alpha * WASH_ALPHA / 255) << 24) | rgb, rgb});
        aura.setColor(((alpha * AURA_ALPHA / 255) << 24) | rgb);
    }

    /** Fades the glow to a new colour (alpha 0 in the colour fades it out). */
    private void setGlow(int argb) {
        if (glowAnim != null) glowAnim.cancel();
        glowAnim = ValueAnimator.ofObject(new ArgbEvaluator(), glowColor, argb);
        glowAnim.setDuration(Motion.dur(500));
        glowAnim.addUpdateListener(an -> {
            glowColor = (Integer) an.getAnimatedValue();
            paintGlow();
        });
        glowAnim.start();
    }

    private void fadeGlowOut() {
        setGlow(glowColor & 0x00FFFFFF);
    }

    /** Puts the light behind [tile], with the tile's shape, and centres the wash on it. */
    private void moveGlow(View tile, int radiusU, boolean moveWash) {
        int[] loc = new int[2];
        tile.getLocationInWindow(loc);
        float w = tile.getWidth() * tile.getScaleX();
        float h = tile.getHeight() * tile.getScaleY();
        float grow = u(AURA_GROW);

    }

    /** The most colourful part of the artwork. Grey artwork gives a soft grey. */
    private static int accent(Drawable d) {
        final int w = 24, h = 24;
        Rect old = d.copyBounds();
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, w, h);
        d.draw(new Canvas(b));
        d.setBounds(old);
        float[] hsv = new float[3];
        double r = 0, g = 0, bl = 0, total = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int px = b.getPixel(x, y);
                if (Color.alpha(px) < 128) continue;
                Color.colorToHSV(px, hsv);
                double weight = hsv[1] * hsv[1] * hsv[2];
                r += Color.red(px) * weight;
                g += Color.green(px) * weight;
                bl += Color.blue(px) * weight;
                total += weight;
            }
        }
        b.recycle();
        if (total < 6) return 0x8A8A92;
        return Color.rgb((int) (r / total), (int) (g / total), (int) (bl / total));
    }

    // ---- building blocks -----------------------------------------------------------------------

    private TextView pill(String label, Runnable action) {
        return pill(label, action, true);
    }

    private TextView pill(String label, Runnable action, boolean fadesGlow) {
        TextView t = text(label, 13, Color.WHITE, bold);
        t.setGravity(Gravity.CENTER);
        t.setPadding(u(21), u(8), u(21), u(8));
        t.setFocusable(true);
        t.setClickable(true);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0x38FFFFFF, 0x10FFFFFF});
        bg.setCornerRadius(u(40));
        bg.setStroke(Math.max(1, u(1)), 0x40FFFFFF);
        t.setBackground(bg);
        t.setTag(bg);
        t.setOnFocusChangeListener((v, focused) -> {
            stylePill(t, focused);
            if (focused && fadesGlow) fadeGlowOut();
            // Liquid: it swells past its size and settles, wider than it is tall, like a drop of glass.
            t.animate().scaleX(focused ? 1.09f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(Motion.dur(340))
                    .setInterpolator(Motion.SMOOTH).start();
        });
        t.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.leftMargin = u(10);
        t.setLayoutParams(p);
        return t;
    }

    /** Idle, focused, and "alert" (an activated pill is red: used for Wi-Fi when it is off). */
    private void stylePill(TextView t, boolean focused) {
        GradientDrawable bg = (GradientDrawable) t.getTag();
        boolean alert = t.isActivated();
        if (alert) {
            bg.setColors(focused ? new int[]{0xFFFF6A60, 0xFFFF3B30} : new int[]{0x66FF453A, 0x22FF453A});
            bg.setStroke(Math.max(1, u(1)), focused ? 0xCCFFFFFF : 0x99FF453A);
            t.setTextColor(focused ? Color.WHITE : 0xFFFF6A60);
        } else {
            // Resting: clear glass with a light edge. Focused: bright frosted glass.
            bg.setColors(focused ? new int[]{0xFFFFFFFF, 0xE6E4E6EE} : new int[]{0x38FFFFFF, 0x10FFFFFF});
            bg.setStroke(Math.max(1, u(1)), focused ? 0xFFFFFFFF : 0x40FFFFFF);
            t.setTextColor(focused ? Color.BLACK : Color.WHITE);
        }
    }

    /** Liquid glass on selection: a bright sheen from the top left and a thin light rim. */
    private GradientDrawable glass(int radiusU) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0x66FFFFFF, 0x14FFFFFF, 0x00FFFFFF});
        g.setCornerRadius(u(radiusU));
        g.setStroke(Math.max(2, u(2)), 0x99FFFFFF);
        return g;
    }

    private static void setSaturation(ImageView v, float saturation) {
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(saturation);
        v.setColorFilter(new ColorMatrixColorFilter(m));
    }

    private static void fadeSaturation(ImageView v, float from, float to) {
        ValueAnimator a = ValueAnimator.ofFloat(from, to);
        a.setDuration(Motion.dur(260));
        a.addUpdateListener(an -> setSaturation(v, (Float) an.getAnimatedValue()));
        a.start();
    }

    private static Drawable copyOf(Drawable d) {
        return d.getConstantState() != null ? d.getConstantState().newDrawable().mutate() : d;
    }

    private static int darken(int color, float factor) {
        return Color.rgb((int) (Color.red(color) * factor), (int) (Color.green(color) * factor),
                (int) (Color.blue(color) * factor));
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
            // No handler on this TV, or the app is gone: stay where we are.
        }
    }

    private int u(int value) {
        return Math.round(value * unit);
    }
}

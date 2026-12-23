package com.newtv.launcher;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.view.animation.OvershootInterpolator;
import android.view.animation.LinearInterpolator;
import android.graphics.Rect;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.animation.ArgbEvaluator;
import android.animation.AnimatorListenerAdapter;
import android.animation.Animator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import java.util.Calendar;

/**
 * NewTV home screen. For now: the header (greeting, clock, date and three pills) over a blank canvas.
 *
 * All sizes are in "units": 1/960 of the screen width, so the layout looks the same on any TV.
 * The values mirror the design tokens in preview/index.html.
 */
public class MainActivity extends Activity {
    private float unit;
    private Typeface regular;
    private Typeface bold;
    private TextView greeting;
    private TextView wifiPill;
    private View firstTile;
    private GradientDrawable washDrawable;
    private GradientDrawable auraDrawable;
    private ValueAnimator glowAnim;
    private int glowColor;
    private FrameLayout canvas;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        unit = getResources().getDisplayMetrics().widthPixels / 960f;
        regular = getResources().getFont(R.font.arimo_regular);
        bold = getResources().getFont(R.font.arimo_bold);
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(u(56), u(26), u(56), 0);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        content.addView(header());

        // The blank canvas under the header. Everything else on the home screen goes in here.
        canvas = new FrameLayout(this);
        canvas.setClipChildren(false);
        content.addView(canvas, new LinearLayout.LayoutParams(-1, 0, 1f));
        buildAppRow();

        // Behind everything: the colour wash across the canvas, then the tighter aura.
        FrameLayout root = new FrameLayout(this);
        washDrawable = radial(WASH_RADIUS);
        auraDrawable = radial(AURA_RADIUS);
        View wash = new View(this);
        wash.setBackground(washDrawable);
        View aura = new View(this);
        aura.setBackground(auraDrawable);
        root.addView(wash, new FrameLayout.LayoutParams(-1, -1));
        root.addView(aura, new FrameLayout.LayoutParams(-1, -1));
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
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
        greeting.setText(greetingText());
        if (firstTile != null) firstTile.requestFocus();   // YouTube is selected on arrival
        registerReceiver(wifiReceiver, new IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION));
        showWifiState();
    }

    @Override
    protected void onPause() {
        unregisterReceiver(wifiReceiver);
        super.onPause();
    }

    // This is the home screen: Back does nothing.
    @Override
    public void onBackPressed() {
    }

    // ---- header --------------------------------------------------------------------------------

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
        wifiPill = pill("Wi-Fi", this::toggleWifi);
        bar.addView(wifiPill);
        bar.addView(pill("Settings", () -> open(new Intent(Settings.ACTION_SETTINGS))));
        return bar;
    }

    private String greetingText() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour < 12 ? "GOOD MORNING" : hour < 18 ? "GOOD AFTERNOON" : "GOOD EVENING";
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

    // ---- app row -------------------------------------------------------------------------------

    // The six apps at the bottom left, in this order. Apps that are not installed are skipped.
    // The first one is selected when the home screen opens.
    private static final String[] ROW = {
            "com.google.android.youtube.tv",   // YouTube
            "app.netmirror.newtv",             // NetMirror
            "com.jio.web.androidtv",           // JioSphere
            "com.creative.fastscreen.tv",      // FastScreen
            "com.esaba.downloader",            // Downloader
            "com.android.vending"};            // Play Store
    private static final int ICON = 64;               // square size, like an iPhone icon
    private static final int ICON_WIDE = 138;         // the rectangle when selected, same height
    private static final int ICON_RADIUS = 14;        // kept the same when it widens
    private static final int ICON_GAP = 18;
    private static final int WASH_RADIUS = 620;       // colour across the canvas
    private static final int AURA_RADIUS = 150;       // light right behind the selected app

    private void buildAppRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        for (String pkg : ROW) {
            View tile = appTile(pkg);
            if (tile == null) continue;
            row.addView(tile);
            if (firstTile == null) firstTile = tile;
        }
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        p.bottomMargin = u(44);
        canvas.addView(row, p);
    }

    private View appTile(String pkg) {
        PackageManager pm = getPackageManager();
        Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
        if (launch == null) return null;
        Drawable icon;
        Drawable banner;
        try {
            icon = pm.getApplicationIcon(pkg);
            banner = pm.getApplicationBanner(pkg);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
        final Intent intent = launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        final int accent = 0xFF000000 | accent(icon);

        FrameLayout tile = new FrameLayout(this);
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setBackgroundColor(0xFF1C1C1E);
        tile.setOutlineProvider(rounded(ICON_RADIUS));
        tile.setClipToOutline(true);

        // Square: the app icon. Wide: its banner, or the icon centred on a card.
        ImageView square = new ImageView(this);
        square.setImageDrawable(icon);
        square.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.addView(square, new FrameLayout.LayoutParams(-1, -1));

        ImageView wide = new ImageView(this);
        if (banner != null) {
            wide.setImageDrawable(banner);
            wide.setScaleType(ImageView.ScaleType.CENTER_CROP);
        } else {
            wide.setImageDrawable(icon.getConstantState() != null ? icon.getConstantState().newDrawable() : icon);
            wide.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            wide.setPadding(u(34), u(6), u(34), u(6));
        }
        wide.setAlpha(0f);
        tile.addView(wide, new FrameLayout.LayoutParams(-1, -1));

        // Liquid glass on selection: a bright sheen from the top left and a thin light rim.
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0x66FFFFFF, 0x14FFFFFF, 0x00FFFFFF});
        glass.setCornerRadius(u(ICON_RADIUS));
        glass.setStroke(Math.max(2, u(2)), 0x99FFFFFF);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(u(ICON), u(ICON));
        lp.rightMargin = u(ICON_GAP);
        tile.setLayoutParams(lp);

        tile.setOnFocusChangeListener((v, focused) -> {
            Object running = v.getTag();
            if (running instanceof ValueAnimator) ((ValueAnimator) running).cancel();
            final int from = v.getLayoutParams().width;
            final int to = u(focused ? ICON_WIDE : ICON);
            // The width springs past its target and settles, while the tile squashes a little, like a drop.
            final OvershootInterpolator spring = new OvershootInterpolator(1.5f);
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(420);
            a.setInterpolator(new LinearInterpolator());
            a.addUpdateListener(anim -> {
                float t = anim.getAnimatedFraction();
                v.getLayoutParams().width = Math.round(from + (to - from) * spring.getInterpolation(t));
                v.setScaleY(1f - 0.06f * (float) Math.sin(Math.PI * t));
                v.requestLayout();
                if (focused) moveGlow(v);
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    v.setScaleY(1f);
                }
            });
            v.setTag(a);
            a.start();
            square.animate().alpha(focused ? 0f : 1f).setDuration(260).start();
            wide.animate().alpha(focused ? 1f : 0f).setDuration(260).start();
            tile.setForeground(focused ? glass : null);
            if (focused) setGlow(accent);
        });
        tile.setOnClickListener(v -> open(intent));
        return tile;
    }

    // ---- glow: the aura behind the selected app and the colour washing across the canvas -------

    private GradientDrawable radial(int radiusU) {
        GradientDrawable g = new GradientDrawable();
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientRadius(u(radiusU));
        g.setColors(new int[]{0, 0});
        return g;
    }

    private void paintGlow() {
        int rgb = glowColor & 0x00FFFFFF;
        int alpha = glowColor >>> 24;
        washDrawable.setColors(new int[]{((alpha * 0x70 / 255) << 24) | rgb, rgb});
        auraDrawable.setColors(new int[]{((alpha * 0xB8 / 255) << 24) | rgb, rgb});
    }

    /** Fades the glow to a new colour (alpha 0 in the colour fades it out). */
    private void setGlow(int argb) {
        if (glowAnim != null) glowAnim.cancel();
        glowAnim = ValueAnimator.ofObject(new ArgbEvaluator(), glowColor, argb);
        glowAnim.setDuration(500);
        glowAnim.addUpdateListener(an -> {
            glowColor = (Integer) an.getAnimatedValue();
            paintGlow();
        });
        glowAnim.start();
    }

    private void fadeGlowOut() {
        setGlow(glowColor & 0x00FFFFFF);
    }

    /** Centres both glows on the tile, following it as it widens. */
    private void moveGlow(View tile) {
        int[] loc = new int[2];
        tile.getLocationInWindow(loc);
        float cx = (loc[0] + tile.getWidth() / 2f) / getResources().getDisplayMetrics().widthPixels;
        float cy = (loc[1] + tile.getHeight() / 2f) / getResources().getDisplayMetrics().heightPixels;
        washDrawable.setGradientCenter(cx, cy);
        auraDrawable.setGradientCenter(cx, cy);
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

    private ViewOutlineProvider rounded(int radiusU) {
        return new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), u(radiusU));
            }
        };
    }

    // ---- building blocks -----------------------------------------------------------------------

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
        t.setTag(bg);
        t.setOnFocusChangeListener((v, focused) -> {
            stylePill(t, focused);
            if (focused) fadeGlowOut();
            t.animate().scaleX(focused ? 1.05f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(150).start();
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
            bg.setColors(focused ? new int[]{0xFFFF453A, 0xFFFF453A} : new int[]{0x4DFF453A, 0x33FF453A});
            bg.setStroke(Math.max(1, u(1)), focused ? 0xFFFF453A : 0x80FF453A);
            t.setTextColor(focused ? Color.WHITE : 0xFFFF6A60);
        } else {
            bg.setColors(focused ? new int[]{Color.WHITE, Color.WHITE} : new int[]{0x24FFFFFF, 0x12FFFFFF});
            bg.setStroke(Math.max(1, u(1)), 0x1FFFFFFF);
            t.setTextColor(focused ? Color.BLACK : Color.WHITE);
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

    private void open(Intent intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
            // No handler on this TV: stay on the home screen.
        }
    }

    private int u(int value) {
        return Math.round(value * unit);
    }
}

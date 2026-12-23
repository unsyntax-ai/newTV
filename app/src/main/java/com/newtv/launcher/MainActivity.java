package com.newtv.launcher;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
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
        setContentView(content);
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
        // Exit: out to the normal Android TV menu (the TV's own settings, from where any app can be opened).
        bar.addView(pill("Exit", () -> open(new Intent(Settings.ACTION_SETTINGS))));
        wifiPill.requestFocus();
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

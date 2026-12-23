package com.newtv.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.SecureRandom;

/**
 * Lets the admin panel press keys, move a pointer and type inside this launcher.
 *
 * No new Android permission and no way to touch other apps: the commands are replayed as ordinary key and
 * touch events on the launcher's own window, and only while the launcher is on screen.
 *
 * How it stays safe: the TV makes a random key once and keeps it private. It is paired only when the admin
 * presses "Pair TV" (a two minute window), after which the server holds a hash of the key and obeys nobody
 * else. Commands can only come from a signed-in admin session. Every request is HTTPS. The TV only asks
 * "anything for me?" (every 15 seconds, or every second while the admin has the remote open) and never
 * sends anything about the TV or its owner.
 */
final class RemoteLink {
    interface Target {
        void key(String name);
        void move(int dx, int dy);
        void click();
        void text(String s);
        void erase();
        void paired();
    }

    private static final long IDLE_MS = 15_000, LIVE_MS = 700;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Target target;
    private final String endpoint, anonKey;
    private final SharedPreferences prefs;
    private boolean running, wasPaired;
    private long after = -1;

    RemoteLink(Context context, Target target) {
        this.target = target;
        String url = context.getString(R.string.supabase_url).trim();
        if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        this.endpoint = url.startsWith("https://") ? url + "/functions/v1/api" : "";
        this.anonKey = context.getString(R.string.supabase_anon_key).trim();
        this.prefs = context.getSharedPreferences("remote", Context.MODE_PRIVATE);
    }

    private String key() {
        String k = prefs.getString("key", "");
        if (!k.matches("[0-9a-f]{32}")) {
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            k = sb.toString();
            prefs.edit().putString("key", k).apply();
        }
        return k;
    }

    void start() {
        if (endpoint.isEmpty() || anonKey.isEmpty() || running) return;
        running = true;
        after = -1;
        schedule(2_000);
    }

    void stop() {
        running = false;
        main.removeCallbacksAndMessages(null);
    }

    private void schedule(long ms) {
        main.removeCallbacksAndMessages(null);
        if (running) main.postDelayed(() -> new Thread(this::poll).start(), ms);
    }

    private void poll() {
        long next = IDLE_MS;
        JSONObject r = null;
        try {
            JSONObject req = new JSONObject().put("action", "tv_poll").put("key", key()).put("after", after);
            r = post(req);
            if (r != null && !r.optBoolean("paired")) {
                if (r.optBoolean("pairing")) {   // the admin pressed Pair TV: introduce ourselves once
                    JSONObject reg = post(new JSONObject().put("action", "tv_register").put("key", key()));
                    if (reg != null && reg.optBoolean("paired")) {
                        wasPaired = true;
                        main.post(target::paired);
                        next = 1_000;
                    } else {
                        next = 3_000;
                    }
                } else {
                    wasPaired = false;
                }
                r = null;
            }
        } catch (Exception ignored) {
            r = null;   // offline: try again later
        }
        final JSONObject result = r;
        final long delay = next;
        main.post(() -> {
            if (!running) return;
            long wait = delay;
            if (result != null) {
                wasPaired = true;
                long latest = result.optLong("latest", 0);
                if (after < 0) {
                    after = latest;   // first look: skip anything old
                } else {
                    JSONArray cmds = result.optJSONArray("cmds");
                    for (int i = 0; cmds != null && i < cmds.length(); i++) {
                        JSONObject c = cmds.optJSONObject(i);
                        if (c == null) continue;
                        after = Math.max(after, c.optLong("id", 0));
                        run(c.optJSONObject("cmd"));
                    }
                }
                wait = result.optBoolean("live") ? LIVE_MS : IDLE_MS;
            }
            schedule(wait);
        });
    }

    private void run(JSONObject c) {
        if (c == null) return;
        String t = c.optString("t");
        if ("key".equals(t)) target.key(c.optString("k"));
        else if ("move".equals(t)) target.move(clamp(c.optInt("dx")), clamp(c.optInt("dy")));
        else if ("click".equals(t)) target.click();
        else if ("erase".equals(t)) target.erase();
        else if ("text".equals(t)) target.text(c.optString("s").replaceAll("[\\u0000-\\u001f\\u007f]", ""));
    }

    private static int clamp(int v) {
        return Math.max(-300, Math.min(300, v));
    }

    private JSONObject post(JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(endpoint).openConnection();
        try {
            c.setConnectTimeout(8_000);
            c.setReadTimeout(10_000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("apikey", anonKey);
            c.setRequestProperty("Authorization", "Bearer " + anonKey);
            try (OutputStream out = c.getOutputStream()) {
                out.write(body.toString().getBytes("UTF-8"));
            }
            if (c.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    sb.append(new String(buf, 0, n, "UTF-8"));
                    if (sb.length() > 60_000) return null;
                }
            }
            return new JSONObject(sb.toString());
        } finally {
            c.disconnect();
        }
    }
}

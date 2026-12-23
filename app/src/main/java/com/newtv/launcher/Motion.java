package com.newtv.launcher;

import android.content.Context;
import android.provider.Settings;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * One feel for all movement in the launcher.
 *
 * Focus and page moves ease out and settle without bouncing (a critically damped spring, in Apple's words),
 * and their durations are real time: Android's "animator duration scale" in Developer options would
 * otherwise shorten or stretch every one of them (this TV runs it at 0.5, which made everything abrupt).
 */
final class Motion {
    /** Fast start, long soft landing (ease-out quint). */
    static final Interpolator SMOOTH = new PathInterpolator(0.22f, 1f, 0.36f, 1f);

    private static volatile float scale = 1f;

    private Motion() {}

    static void init(Context context) {
        scale = Settings.Global.getFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
    }

    /** [ms] of real time, whatever the TV's animation speed is set to. */
    static long dur(long ms) {
        float s = scale;
        return s > 0f ? Math.round(ms / s) : ms;
    }
}

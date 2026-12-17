package com.tct.bothcam;

import android.content.Context;
import android.content.SharedPreferences;

/** The app's settings, saved on the phone between launches. */
final class Prefs {
    static final String POPUPS = "popups";
    static final String LOCK_SCREEN = "lock_screen";
    static final String SOUND = "sound";
    static final String STABILIZE = "stabilize";
    static final String RESOLUTION = "resolution"; // 720 or 1080
    static final String FPS = "fps";               // 24, 30 or 60
    static final String MBPS = "mbps";             // video bitrate in megabits per second
    static final String HEVC = "hevc";             // H.265 for smaller files
    static final String VAULT = "vault";           // save inside Priv, out of the Gallery
    static final String FINGERPRINT = "fingerprint";
    static final String HIDE = "hide_recents";     // blank in recent apps, no screenshots
    static final String AUTO_STOP_MIN = "auto_stop_min"; // 0 = off
    static final String LOW_STOP = "low_stop";     // stop when battery or space is low
    static final String ZOOM = "zoom";             // back camera zoom, kept between uses
    static final String FRONT_BIG = "front_big";   // which preview is big, kept between uses

    private Prefs() {
    }

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** Show the short pop-up messages (like "Saved 2 videos"). On unless turned off. */
    static boolean popups(Context c) {
        return get(c).getBoolean(POPUPS, true);
    }

    /** Let the record screen open over the lock screen. On unless turned off. */
    static boolean lockScreen(Context c) {
        return get(c).getBoolean(LOCK_SCREEN, true);
    }

    static boolean sound(Context c) {
        return get(c).getBoolean(SOUND, true);
    }

    static boolean stabilize(Context c) {
        return get(c).getBoolean(STABILIZE, false);
    }

    static boolean hevc(Context c) {
        return get(c).getBoolean(HEVC, false);
    }

    static int resolution(Context c) {
        return get(c).getInt(RESOLUTION, 1080);
    }

    static int fps(Context c) {
        return get(c).getInt(FPS, 30);
    }

    /** 0 means Auto: Priv picks a high-quality bitrate for the size and frame rate. */
    static int mbps(Context c) {
        return get(c).getInt(MBPS, 0);
    }

    static float zoom(Context c) {
        return get(c).getFloat(ZOOM, 1f);
    }

    static boolean frontBig(Context c) {
        return get(c).getBoolean(FRONT_BIG, false);
    }

    static boolean vault(Context c) {
        return get(c).getBoolean(VAULT, true);
    }

    static boolean fingerprint(Context c) {
        return get(c).getBoolean(FINGERPRINT, false);
    }

    static boolean hide(Context c) {
        return get(c).getBoolean(HIDE, true);
    }

    static int autoStopMin(Context c) {
        return get(c).getInt(AUTO_STOP_MIN, 0);
    }

    static boolean lowStop(Context c) {
        return get(c).getBoolean(LOW_STOP, true);
    }

    static void set(Context c, String key, boolean value) {
        get(c).edit().putBoolean(key, value).apply();
    }

    static void setFloat(Context c, String key, float value) {
        get(c).edit().putFloat(key, value).apply();
    }

    static void setInt(Context c, String key, int value) {
        get(c).edit().putInt(key, value).apply();
    }
}

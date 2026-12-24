package com.echovr.installer;

import android.content.Context;

/** The release channel picked in Settings: stable unless the user switched to beta. */
public final class Channel {
    private static final String PREFS_NAME = "EchoVRInstallerPrefs";
    private static final String PREF_CHANNEL = "nevr_channel"; // the name from before 6.0, so the choice survives the update

    private Channel() {}

    public static boolean isBeta(Context context) {
        return "beta".equals(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(PREF_CHANNEL, "stable"));
    }

    public static void setBeta(Context context, boolean beta) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(PREF_CHANNEL, beta ? "beta" : "stable").apply();
    }
}

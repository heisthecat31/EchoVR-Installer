package com.echovr.installer;

import android.content.Context;

import com.echovr.installer.core.ChannelFile;

import java.io.File;

/**
 * The release channel picked in Settings: stable unless the user switched to beta. The game reads the pick from a file in
 * its folder and offers that channel's EVR-Runtime at its next start.
 */
public final class Channel {
    private static final String PREFS_NAME = "EchoVRInstallerPrefs";
    private static final String PREF_CHANNEL = "nevr_channel"; // the name from before 6.0, so the choice survives the update

    private Channel() {}

    public static boolean isBeta(Context context) {
        return "beta".equals(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(PREF_CHANNEL, "stable"));
    }

    /** Whether the player ever picked one; until then the game keeps to the channel its server names. */
    private static boolean isPicked(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).contains(PREF_CHANNEL);
    }

    /** Not on the main thread. Tells the game; without storage access or a game folder a later call does. */
    static void tellGame(Context context, File gameFiles) {
        if (isPicked(context)) ChannelFile.write(gameFiles, isBeta(context));
    }

    public static void setBeta(Context context, boolean beta) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(PREF_CHANNEL, beta ? "beta" : "stable").apply();
    }
}

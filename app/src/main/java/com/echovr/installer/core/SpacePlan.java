package com.echovr.installer.core;

/** How much free space the rest of an install needs at its fullest moment, given what is on disk already. */
public final class SpacePlan {
    private static final long MB = 1024 * 1024;
    static final long STORE_APK = 97 * MB;
    static final long KIT = 40 * MB;
    static final long WORK_COPY = 110 * MB;
    /** Android's own copy of the game: the APK and its unpacked libraries. */
    static final long INSTALLED = 370 * MB;
    static final long DATA_ZIP = 895 * MB;
    static final long DATA_UNPACKED = 902 * MB;
    /** Android gets unreliable when storage is really full. */
    static final long RESERVE = 200 * MB;

    private SpacePlan() {}

    /**
     * @param app      whether the game itself gets installed
     * @param data     whether the game data gets installed
     * @param haveApp  bytes of the original APK and the kit that are downloaded already
     * @param haveData bytes of the data zip that are downloaded already
     */
    public static long needed(boolean app, boolean data, long haveApp, long haveData) {
        long downloads = app ? Math.max(0, STORE_APK + KIT - haveApp) : 0;
        // Patching and signing each write a copy; the first is gone before Android makes its own
        long whileInstalling = app ? downloads + WORK_COPY + Math.max(WORK_COPY, INSTALLED) : 0;
        long whileUnpacking = data ? downloads + (app ? INSTALLED : 0) + Math.max(0, DATA_ZIP - haveData) + DATA_UNPACKED : 0;
        return Math.max(whileInstalling, whileUnpacking) + RESERVE;
    }

    /**
     * The game data and the packs together: all zips are there until everything is downloaded. The packs hardly compress
     * (Echo Combat's files are a sixth larger than its zip).
     */
    public static long neededWithPacks(boolean data, long haveData, long packZips, long havePacks) {
        return needed(false, data, 0, haveData) + Math.max(0, packZips - havePacks) + packZips * 5 / 4;
    }

    public static void check(long needed, long free) throws InstallException {
        if (free < needed) {
            throw new InstallException("Not enough free space. This needs " + gb(needed) + " GB and the headset has "
                    + gb(free) + " GB. Free up some space, then try again.");
        }
    }

    private static String gb(long bytes) {
        long tenths = (bytes * 10 + (1L << 30) - 1) >> 30;
        return tenths / 10 + "." + tenths % 10;
    }
}

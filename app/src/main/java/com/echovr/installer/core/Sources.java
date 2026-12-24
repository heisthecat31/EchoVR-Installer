package com.echovr.installer.core;

import java.util.Locale;

/** Where everything comes from. */
public final class Sources {
    public static final String STORE_APK = "quest/base/echostore.apk";
    public static final String DATA_ZIP = "quest/base/_data.zip";
    /** Echo Combat, maps, cosmetics and posters. The game would download them itself, but only have them from its second start on. */
    public static String packs(boolean beta) {
        return "quest/" + (beta ? "dev" : "prod") + "/";
    }
    public static final String KIT = "evr-runtime-quest.zip";

    private final String cdn, manifest, releases;

    /** @param testHost empty, or a stand-in server for everything (a test build's -PechovrTestHost) */
    public Sources(String testHost) {
        boolean real = testHost.isEmpty();
        cdn = real ? "https://cdn.readyatdusk.com/" : testHost + "/cdn/";
        manifest = real ? "https://raw.githubusercontent.com/echo-vrce/cdn-manifest/main/manifest.json" : testHost + "/manifest.json";
        releases = real ? "https://github.com/echo-vrce/EVR-Runtime/releases/" : testHost + "/releases/";
    }

    public String manifest() {
        return manifest;
    }

    public String cdn(String path) {
        return cdn + path;
    }

    /** Stable is the release marked latest; beta is the rolling devtest one. */
    public String kit(boolean beta) {
        return releases + (beta ? "download/devtest/" : "latest/download/") + KIT;
    }

    public String kitSha256(boolean beta) {
        return kit(beta) + ".sha256";
    }

    /** "hash  name", as sha256sum writes it, or the hash alone. */
    public static String parseSha256(String text) throws InstallException {
        String hash = text.trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
        if (!Hashes.isSha256(hash)) throw new InstallException("The Echo VR release's checksum couldn't be read. Try again later.");
        return hash;
    }
}

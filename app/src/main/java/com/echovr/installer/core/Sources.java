package com.echovr.installer.core;

/** Where everything comes from. */
public final class Sources {
    public static final String STORE_APK = "quest/base/echostore.apk";
    public static final String DATA_ZIP = "quest/base/_data.zip";
    /** Echo Combat, maps, cosmetics and posters. The game would download them itself, but only have them from its second start on. */
    public static String packs(boolean beta) {
        return "quest/" + (beta ? "dev" : "prod") + "/";
    }
    public static final String KIT = "evr-runtime-quest.zip";

    private final String cdn, manifest, releases, releaseKey;

    /** @param testHost empty, or a stand-in server for everything (a test build's -PechovrTestHost)
     *  @param testKey the public key of its releases (-PechovrTestKey); without a stand-in server it counts for nothing */
    public Sources(String testHost, String testKey) {
        boolean real = testHost.isEmpty();
        releaseKey = real ? ReleaseManifest.RELEASE_KEY : testKey;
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

    /** Stable is the release marked latest; beta is the rolling devtest one. Only for its size: ReleaseManifest names the one to install. */
    public String kit(boolean beta) {
        return releases + (beta ? "download/devtest/" : "latest/download/") + KIT;
    }

    /** That release's signed manifest (ReleaseManifest), which has the kit's checksum and lasting address. */
    public String releaseManifest(boolean beta) {
        return releases + (beta ? "download/devtest/" : "latest/download/") + "manifest.signed.json";
    }

    /** Who has to have signed it. */
    public String releaseKey() {
        return releaseKey;
    }
}

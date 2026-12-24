package com.echovr.installer.core;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;

/** How much an install downloads, for the texts: asked from the servers, with the sizes of December 2026 until then. */
public final class DownloadSizes {
    /** The original app and the update that is put into it. */
    public final long app;
    /** The game data and the channel's packs. */
    public final long data;
    /** The packs that this headset doesn't have; 0 also when the servers didn't answer. */
    public final long missingPacks;

    private DownloadSizes(long app, long data, long missingPacks) {
        this.app = app;
        this.data = data;
        this.missingPacks = missingPacks;
    }

    /** Only the beta channel has packs so far. */
    public static DownloadSizes usual(boolean beta) {
        return new DownloadSizes(96177060L + 3943053, 937395400L + (beta ? 751580912L : 0), 0);
    }

    /** Asks the servers; whatever doesn't answer counts with its usual size, and what isn't there with nothing. */
    public static DownloadSizes ask(Downloader downloader, Sources sources, boolean beta, ContentPack here) {
        long app = size(downloader, sources.cdn(Sources.STORE_APK), 96177060L) + size(downloader, sources.kit(beta), 3943053);
        long data = size(downloader, sources.cdn(Sources.DATA_ZIP), 937395400L), packs = 0, missing = 0;
        try {
            CdnManifest manifest = CdnManifest.parse(downloader.text(sources.manifest(), CdnManifest.MAX_BYTES));
            for (Map.Entry<String, String> pack : manifest.packs(Sources.packs(beta)).entrySet()) {
                long size = size(downloader, sources.cdn(pack.getKey()), 0);
                packs += size;
                if (!here.has(pack.getKey())) missing += size;
            }
        } catch (IOException e) {
            packs = usual(beta).data - 937395400L;
        }
        return new DownloadSizes(app, data + packs, missing);
    }

    private static long size(Downloader downloader, String url, long usual) {
        long size = downloader.size(url);
        return size < 0 ? usual : size;
    }

    public static String text(long bytes) {
        return bytes >= 999500000L ? String.format(Locale.ROOT, "%.1f GB", bytes / 1e9) : Math.round(bytes / 1e6) + " MB";
    }
}

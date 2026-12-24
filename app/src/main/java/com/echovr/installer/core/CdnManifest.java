package com.echovr.installer.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** The cdn-manifest repo's manifest.json: the sha256 of every file on the CDN. */
public class CdnManifest {
    public static final int MAX_BYTES = 4 * 1024 * 1024;

    private final Map<String, String> sha256ByPath = new HashMap<>();

    public static CdnManifest parse(String text) throws InstallException {
        CdnManifest result = new CdnManifest();
        try {
            JSONObject root = new JSONObject(text);
            if (root.getInt("version") != 1) {
                throw new InstallException("The download list has a newer format. Update this installer, then try again.");
            }
            JSONObject files = root.getJSONObject("files");
            for (Iterator<String> it = files.keys(); it.hasNext(); ) {
                String path = it.next();
                JSONObject entry = files.optJSONObject(path);
                String sha = entry == null ? null : entry.optString("sha256", "").toLowerCase(Locale.ROOT);
                // One bad entry must not take the others down; it counts as missing when somebody asks for it.
                if (Hashes.isSha256(sha)) result.sha256ByPath.put(path, sha);
            }
        } catch (JSONException e) {
            throw new InstallException("The download list couldn't be read. Try again in a few minutes.", e);
        }
        return result;
    }

    /** Every pack in a channel's folder that the game knows by its name (cdn_content.h, ParseQuestManifest): path to sha256. */
    public Map<String, String> packs(String folder) {
        Map<String, String> packs = new TreeMap<>();
        for (Map.Entry<String, String> file : sha256ByPath.entrySet()) {
            String path = file.getKey();
            if (path.startsWith(folder) && path.substring(folder.length()).toLowerCase(Locale.ROOT)
                    .matches("content-[a-z0-9_-]+\\.zip|(poster|cosmetic)[a-z0-9_/-]*\\.zip")) packs.put(path, file.getValue());
        }
        return packs;
    }

    /** The file's sha256, or null when it has no (valid) entry - then it must not be downloaded. */
    public String sha256(String path) {
        return sha256ByPath.get(path);
    }
}

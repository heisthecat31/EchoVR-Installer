package com.echovr.installer.core;

import com.google.crypto.tink.subtle.Ed25519Verify;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

/**
 * An EVR-Runtime release's manifest.signed.json: {"manifest": text, "sigs": [{"key", "sig"}]}. The signature is over the
 * exact bytes of that text (EVR-Runtime: crates/evr-manifest). Here only its "kit" is of interest: the address and
 * checksum of evr-runtime-quest.zip. Nothing in it is looked at before the signature has been checked.
 */
public final class ReleaseManifest {
    /** The public half of the key that EVR-Runtime's releases are signed with (its keys/pinned.txt, RELEASE). */
    public static final String RELEASE_KEY = "4puRi1axlsVTd834wFr4wZfdTaxqijn4Yhyf6iA8QqM=";
    public static final int MAX_BYTES = 1024 * 1024;
    /** Older ones are refused, so that nobody can hand out an old release with a known fault. Raise it after such a fault. */
    static final int[] OLDEST = {1, 0, 5};
    private static final String KEY_LABEL = "RELEASE";

    public final String version, kitUrl, kitSha256;

    private ReleaseManifest(String version, String kitUrl, String kitSha256) {
        this.version = version;
        this.kitUrl = kitUrl;
        this.kitSha256 = kitSha256;
    }

    /**
     * Its "expires" is left alone on purpose: it is 30 days, and installs must go on when there was no release for longer.
     *
     * @param publicKey base64, RELEASE_KEY for the real releases
     */
    public static ReleaseManifest open(String text, String publicKey, boolean beta) throws InstallException {
        String signed;
        try {
            JSONObject envelope = new JSONObject(text);
            signed = envelope.getString("manifest");
            if (!isSigned(signed, envelope.getJSONArray("sigs"), publicKey)) {
                throw new InstallException("This Echo VR release isn't signed by EVR-Runtime, so it isn't safe to install. Nothing was changed.");
            }
        } catch (JSONException e) {
            throw unreadable(e);
        }
        try {
            JSONObject manifest = new JSONObject(signed);
            if (manifest.getInt("schema") != 1) {
                throw new InstallException("This Echo VR release needs a newer installer. Update this installer, then try again.");
            }
            String channel = beta ? "beta" : "stable";
            if (!channel.equals(manifest.getString("channel"))) {
                throw new InstallException("The download server sent a release of another channel, not " + channel + ". Nothing was changed.");
            }
            String version = manifest.getString("version");
            JSONObject kit = manifest.optJSONObject("kit");
            if (kit == null || isTooOld(version)) {
                throw new InstallException("The Echo VR release on the server (" + version + ") is too old for this installer. Try again later. Nothing was changed.");
            }
            String sha = kit.getString("sha256");
            if (!Hashes.isSha256(sha)) throw unreadable(null);
            return new ReleaseManifest(version, kit.getString("url"), sha);
        } catch (JSONException e) {
            throw unreadable(e);
        }
    }

    private static boolean isSigned(String signed, JSONArray signatures, String publicKey) {
        byte[] bytes = signed.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < signatures.length(); i++) {
            JSONObject s = signatures.optJSONObject(i);
            if (s == null || !KEY_LABEL.equals(s.optString("key"))) continue;
            try {
                new Ed25519Verify(Base64.getDecoder().decode(publicKey)).verify(Base64.getDecoder().decode(s.optString("sig")), bytes);
                return true;
            } catch (GeneralSecurityException | IllegalArgumentException e) {
                // not this one
            }
        }
        return false;
    }

    private static boolean isTooOld(String version) throws InstallException {
        if (!version.matches("\\d{1,6}\\.\\d{1,6}\\.\\d{1,6}")) throw unreadable(null);
        String[] parts = version.split("\\.");
        for (int i = 0; i < OLDEST.length; i++) {
            int n = Integer.parseInt(parts[i]);
            if (n != OLDEST[i]) return n < OLDEST[i];
        }
        return false;
    }

    private static InstallException unreadable(Throwable cause) {
        return new InstallException("The Echo VR release's signature file couldn't be read. Try again later. Nothing was changed.", cause);
    }
}

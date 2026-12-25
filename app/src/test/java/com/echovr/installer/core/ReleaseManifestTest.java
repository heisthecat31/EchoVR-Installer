package com.echovr.installer.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.google.crypto.tink.subtle.Ed25519Sign;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;

public class ReleaseManifestTest {
    private static final String SHA = "fc2eedeacc50d9ddf751e21914bb4188660cf5e79ce48aab24b84e757f4b543c";
    private static final String URL = "https://github.com/x/releases/download/v1.0.6/evr-runtime-quest.zip";

    private final Ed25519Sign.KeyPair pair = Ed25519Sign.KeyPair.newKeyPair();
    private final String key = Base64.getEncoder().encodeToString(pair.getPublicKey());

    public ReleaseManifestTest() throws Exception {
    }

    private static JSONObject manifest() throws Exception {
        return new JSONObject().put("schema", 1).put("version", "1.0.6").put("channel", "stable").put("expires", 1)
                .put("kit", new JSONObject().put("url", URL).put("sha256", SHA).put("size", 5));
    }

    private JSONObject signature(String text, String label) throws Exception {
        byte[] sig = new Ed25519Sign(pair.getPrivateKey()).sign(text.getBytes(StandardCharsets.UTF_8));
        return new JSONObject().put("key", label).put("sig", Base64.getEncoder().encodeToString(sig));
    }

    private static String envelope(String text, JSONObject... signatures) throws Exception {
        return new JSONObject().put("manifest", text).put("sigs", new JSONArray(signatures)).toString();
    }

    private String signed(JSONObject manifest) throws Exception {
        return envelope(manifest.toString(), signature(manifest.toString(), "RELEASE"));
    }

    private void refused(String why, String text) {
        InstallException e = assertThrows(why, InstallException.class, () -> ReleaseManifest.open(text, key, false));
        assertTrue(e.getMessage(), e.getMessage().contains(why));
    }

    @Test
    public void readsTheKitOfASignedReleaseAlsoOnceItHasExpired() throws Exception {
        ReleaseManifest m = ReleaseManifest.open(signed(manifest().put("notes", "caf\u00e9")), key, false);
        assertEquals("1.0.6", m.version);
        assertEquals(URL, m.kitUrl);
        assertEquals(SHA, m.kitSha256);
        assertEquals("1.0.6", ReleaseManifest.open(signed(manifest().put("channel", "beta")), key, true).version);
    }

    @Test
    public void refusesWhatTheKeyDidNotSign() throws Exception {
        String text = manifest().toString();
        JSONObject good = signature(text, "RELEASE");
        refused("isn't signed", envelope(text.replace(SHA, SHA.replace('f', 'e')), good));
        refused("isn't signed", envelope(text));
        refused("isn't signed", envelope(text, signature(text, "DEV")));
        for (String sig : new String[] {"", "%%", "AAAA", Base64.getEncoder().encodeToString(new byte[64])}) {
            refused("isn't signed", envelope(text, new JSONObject().put("key", "RELEASE").put("sig", sig)));
        }
        // Signed, but not by EVR-Runtime
        assertThrows(InstallException.class, () -> ReleaseManifest.open(signed(manifest()), ReleaseManifest.RELEASE_KEY, false));
        assertThrows(InstallException.class, () -> ReleaseManifest.open(signed(manifest()), "", false));
        // One good signature among others is enough
        assertEquals(SHA, ReleaseManifest.open(envelope(text, signature("other", "RELEASE"), good), key, false).kitSha256);
    }

    @Test
    public void refusesASignedReleaseThatIsNotForThis() throws Exception {
        refused("another channel", signed(manifest().put("channel", "beta")));
        refused("newer installer", signed(manifest().put("schema", 2)));
        for (String old : new String[] {"1.0.4", "0.99.99"}) refused("too old", signed(manifest().put("version", old)));
        for (String fine : new String[] {"1.0.5", "1.0.10", "1.1.0", "2.0.0"}) {
            assertEquals(fine, ReleaseManifest.open(signed(manifest().put("version", fine)), key, false).version);
        }
        JSONObject noKit = manifest();
        noKit.remove("kit");
        refused("too old", signed(noKit));
    }

    @Test
    public void refusesWhatItCannotRead() throws Exception {
        for (String text : new String[] {"", "<html>", "[]", "{}", "{\"manifest\":\"{}\"}", "{\"manifest\":5,\"sigs\":[]}"}) refused("couldn't be read", text);
        refused("couldn't be read", envelope("no json", signature("no json", "RELEASE")));
        refused("couldn't be read", signed(manifest().put("version", "1.0")));
        refused("couldn't be read", signed(manifest().put("kit", new JSONObject().put("url", URL).put("sha256", "12"))));
    }

    @Test
    public void onlyATestBuildTakesAnotherKey() {
        assertEquals(ReleaseManifest.RELEASE_KEY, new Sources("", key).releaseKey());
        assertEquals("https://github.com/echo-vrce/EVR-Runtime/releases/latest/download/manifest.signed.json", new Sources("", "").releaseManifest(false));
        assertEquals("https://github.com/echo-vrce/EVR-Runtime/releases/download/devtest/manifest.signed.json", new Sources("", "").releaseManifest(true));
        assertEquals(key, new Sources("http://10.0.2.2:8080", key).releaseKey());
    }

    /** -PechovrSignedManifest=<file> -PechovrSignedKey=<base64>: one that evr-sign made, for the stable channel. */
    @Test
    public void readsWhatEvrSignWrites() throws Exception {
        String file = System.getProperty("signedManifest", "");
        assumeTrue(!file.isEmpty());
        String text = new String(Files.readAllBytes(new File(file).toPath()), StandardCharsets.UTF_8);
        String by = System.getProperty("signedKey", "");
        ReleaseManifest m = ReleaseManifest.open(text, by, false);
        System.out.println("evr-sign manifest: " + m.version + " " + m.kitUrl + " " + m.kitSha256);
    }
}

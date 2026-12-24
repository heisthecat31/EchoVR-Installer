package com.echovr.installer.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public class CdnManifestTest {
    private static final String SHA = "fc2eedeacc50d9ddf751e21914bb4188660cf5e79ce48aab24b84e757f4b543c";

    @Test
    public void readsTheChecksumOfAFile() throws Exception {
        CdnManifest m = CdnManifest.parse("{\"version\":1,\"files\":{\"quest/base/_data.zip\":{\"sha256\":\"" + SHA.toUpperCase() + "\",\"notes\":\"x\"}}}");
        assertEquals(SHA, m.sha256("quest/base/_data.zip"));
        assertNull(m.sha256("quest/base/echostore.apk"));
    }

    @Test
    public void aBadEntryCountsAsMissingAndLeavesTheOthersAlone() throws Exception {
        CdnManifest m = CdnManifest.parse("{\"version\":1,\"files\":{\"a\":{\"sha256\":\"12\"},\"b\":5,\"c\":{},\"d\":{\"sha256\":\"" + SHA + "\"}}}");
        assertNull(m.sha256("a"));
        assertNull(m.sha256("b"));
        assertNull(m.sha256("c"));
        assertEquals(SHA, m.sha256("d"));
    }

    @Test
    public void listsEveryPackOfOneChannel() throws Exception {
        StringBuilder files = new StringBuilder();
        for (String path : new String[] {"quest/dev/content-combat.zip", "quest/dev/posters-xmas.zip", "quest/dev/cosmetics.zip", "quest/dev/map.kfclvl",
                "quest/dev/../x/content-a.zip", "quest/prod/posters.zip", "pc/dev/posters.zip", "quest/base/_data.zip"}) {
            files.append(files.length() == 0 ? "" : ",").append('"').append(path).append("\":{\"sha256\":\"").append(SHA).append("\"}");
        }
        CdnManifest m = CdnManifest.parse("{\"version\":1,\"files\":{" + files + "}}");
        assertEquals("[quest/dev/content-combat.zip, quest/dev/cosmetics.zip, quest/dev/posters-xmas.zip]", m.packs(Sources.packs(true)).keySet().toString());
        assertEquals("[quest/prod/posters.zip]", m.packs(Sources.packs(false)).keySet().toString());
    }

    @Test
    public void refusesWhatItDoesNotKnow() {
        for (String text : new String[] {"", "<html>", "[]", "{\"files\":{}}", "{\"version\":2,\"files\":{}}", "{\"version\":1}"}) {
            assertThrows(text, InstallException.class, () -> CdnManifest.parse(text));
        }
    }

    @Test
    public void readsAChecksumFile() throws Exception {
        assertEquals(SHA, Sources.parseSha256(SHA + "  evr-runtime-quest.zip\n"));
        assertEquals(SHA, Sources.parseSha256(SHA.toUpperCase() + "\r\n"));
        assertThrows(InstallException.class, () -> Sources.parseSha256(""));
        assertThrows(InstallException.class, () -> Sources.parseSha256("<html>"));
    }
}

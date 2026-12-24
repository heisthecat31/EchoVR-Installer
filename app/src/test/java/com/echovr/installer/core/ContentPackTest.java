package com.echovr.installer.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public class ContentPackTest {
    private static final String FOLDER = "quest/dev/", PATH = FOLDER + "content-combat.zip", XMAS = FOLDER + "content-xmas.zip";
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final Map<String, byte[]> files = new LinkedHashMap<>();
    private File target, state;
    private ContentPack pack;

    @Before
    public void files() {
        files.put("pack.json", "{\"id\":\"combat\"}".getBytes(StandardCharsets.UTF_8));
        files.put("lib/arm64-v8a/libx.so", TestFiles.random(1, 100000));
        files.put("data/a", TestFiles.random(2, 50));
        target = new File(folder.getRoot(), "files");
        state = new File(target, "EVR/cdn/cdn.json");
        pack = new ContentPack(target);
    }

    private String unpack() throws Exception {
        File zip = TestFiles.zip(new File(folder.getRoot(), "p.zip"), files, Collections.emptyList());
        String sha = Hashes.sha256(zip, new CancelToken());
        pack.unpack(zip, PATH, sha, FOLDER, new CancelToken(), (done, total) -> { });
        return sha;
    }

    private JSONObject state() throws Exception {
        return new JSONObject(new String(Files.readAllBytes(state.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void theGameFindsItAtItsFirstStart() throws Exception {
        String sha = unpack();
        assertTrue(pack.isInstalled(sha));
        File dir = new File(target, "EVR/cdn/packs/" + sha);
        assertArrayEquals(files.get("lib/arm64-v8a/libx.so"), Files.readAllBytes(new File(dir, "lib/arm64-v8a/libx.so").toPath()));
        assertEquals(1, new File(target, "EVR/cdn/packs").list().length);
        assertEquals(sha, state().getJSONObject("wanted").getString(PATH));
        assertEquals(sha, state().getJSONObject("packs").getString(PATH));
        JSONObject line = state().getJSONArray("in_use").getJSONObject(0);
        assertEquals(sha, line.getString("sha256"));
        assertEquals(Hashes.sha256(files.get("pack.json")), line.getString("pack_json_sha256"));
    }

    @Test
    public void missingOnceTheListOrTheFilesAreGone() throws Exception {
        assertFalse(pack.has(PATH));
        String sha = unpack();
        assertTrue(pack.has(PATH));
        assertFalse(pack.has("quest/dev/content-xmas.zip"));
        File file = new File(target, "EVR/cdn/packs/" + sha + "/data/a");
        Files.write(file.toPath(), new byte[1]);
        unpack(); // again: damaged files are replaced
        assertArrayEquals(files.get("data/a"), Files.readAllBytes(file.toPath()));
        byte[] list = Files.readAllBytes(state.toPath());
        Files.write(state.toPath(), "{\"in_use\":[],\"packs\":{},\"wanted\":{}}".getBytes(StandardCharsets.UTF_8)); // as Echo 0.11.1 left it
        assertFalse(pack.has(PATH));
        Files.write(state.toPath(), list);
        assertTrue(new File(target, "EVR/cdn/packs/" + sha + "/pack.json").delete());
        assertFalse(pack.has(PATH));
    }

    @Test
    public void aNewVersionTakesTheOldOnesPlaceAndLeavesTheOthers() throws Exception {
        String old = unpack();
        String xmas = unpack(XMAS, "{\"id\":\"xmas\"}");
        files.put("data/b", new byte[9]);
        String sha = unpack();
        assertFalse(sha.equals(old));
        assertInUse(xmas, sha);
        assertEquals(xmas, state().getJSONObject("wanted").getString(XMAS));
    }

    private String unpack(String path, String index) throws Exception {
        Map<String, byte[]> own = new LinkedHashMap<>();
        own.put(path.contains("content-") ? "pack.json" : "evr_cdn.json", index.getBytes(StandardCharsets.UTF_8));
        File zip = TestFiles.zip(new File(folder.getRoot(), "q.zip"), own, Collections.emptyList());
        String sha = Hashes.sha256(zip, new CancelToken());
        pack.unpack(zip, path, sha, path.substring(0, path.lastIndexOf('/') + 1), new CancelToken(), (done, total) -> { });
        return sha;
    }

    private void assertInUse(String... shas) throws Exception {
        JSONArray inUse = state().getJSONArray("in_use");
        assertEquals(shas.length, inUse.length());
        for (int i = 0; i < shas.length; i++) assertEquals(shas[i], inUse.getJSONObject(i).getString("sha256"));
    }

    @Test
    public void ordersThePacksAsTheGameDoes() throws Exception {
        String xmas = unpack(XMAS, "{\"id\":\"xmas\",\"order\":1}");
        String high = unpack(FOLDER + "content-b.zip", "{\"id\":\"b\",\"order\":20}");
        String posters = unpack(FOLDER + "posters.zip", "{}"); // the loader has nothing to do with these
        String combat = unpack();
        unpack(FOLDER + "content-never.zip", "{\"id\":\"never\",\"season\":{\"from\":\"02-30\",\"to\":\"02-30\"}}");
        assertInUse(xmas, high, combat);
        assertTrue(pack.has(FOLDER + "posters.zip"));
        assertEquals(posters, state().getJSONObject("packs").getString(FOLDER + "posters.zip"));
    }

    @Test
    public void removeLobbyCombatLeavesTheRestOfCombat() throws Exception {
        File settings = new File(target, "EVR/evr-settings.json");
        assertTrue(settings.getParentFile().mkdirs());
        Files.write(settings.toPath(), "{\"combat\":false}".getBytes(StandardCharsets.UTF_8));
        String xmas = unpack(XMAS, "{\"id\":\"xmas\"}");
        String combat = unpack(PATH, "{\"id\":\"combat\",\"files\":{\"lib/arm64-v8a/libvrapi.so\":{},"
                + "\"lib/arm64-v8a/libf808c072bb49da47.so\":{},\"lib/arm64-v8a/liba.so\":{},\"afk/decals.bin\":{}}}");
        assertInUse(xmas, combat);
        JSONObject line = state().getJSONArray("in_use").getJSONObject(1);
        assertEquals("no_lobby", line.getString("part"));
        assertEquals("[\"liba.so\",\"libvrapi.so\"]", line.getJSONArray("only").toString());
        assertFalse(state().getJSONArray("in_use").getJSONObject(0).has("only"));
    }

    @Test
    public void whatThePlayerRemovedStaysOff() throws Exception {
        File settings = new File(target, "EVR/config.json");
        assertTrue(settings.getParentFile().mkdirs());
        Files.write(settings.toPath(), "{\"combat\":false}".getBytes(StandardCharsets.UTF_8));
        String xmas = unpack(XMAS, "{\"id\":\"xmas\"}");
        unpack();
        assertInUse(xmas);
        assertTrue(pack.has(PATH)); // there, so it is back at once when it is turned on again
    }

    @Test
    public void theOtherChannelsPacksReplaceThese() throws Exception {
        unpack();
        String stable = unpack("quest/prod/content-combat.zip", "{\"id\":\"combat\",\"version\":\"1\"}");
        assertInUse(stable);
        assertFalse(pack.has(PATH));
        assertEquals(1, state().getJSONObject("wanted").length());
    }

    @Test
    public void seasonsMayPassTheNewYear() throws Exception {
        JSONObject winter = new JSONObject("{\"from\":\"12-01\",\"to\":\"01-07\"}");
        assertTrue(ContentPack.inSeason(winter, 1222));
        assertTrue(ContentPack.inSeason(winter, 107));
        assertFalse(ContentPack.inSeason(winter, 108));
        assertTrue(ContentPack.inSeason(null, 601));
    }

    @Test
    public void aDamagedListIsMadeAnew() throws Exception {
        assertTrue(state.getParentFile().mkdirs());
        Files.write(state.toPath(), "{oops".getBytes(StandardCharsets.UTF_8));
        String sha = unpack();
        assertEquals(sha, state().getJSONObject("wanted").getString(PATH));
    }

    @Test
    public void refusesAnotherPackAndFilesOutside() {
        files.put("../outside", new byte[1]);
        assertThrows(IOException.class, this::unpack);
        files.remove("../outside");
        files.put("pack.json", "{\"id\":\"xmas\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, this::unpack);
        assertFalse(state.exists());
        assertEquals(0, new File(target, "EVR/cdn/packs").list().length);
    }

    @Test
    public void cancelledLeavesNothing() throws Exception {
        CancelToken parent = new CancelToken(), token = parent.child();
        File zip = TestFiles.zip(new File(folder.getRoot(), "p.zip"), files, Collections.emptyList());
        assertThrows(CancelToken.CancelledException.class, () -> pack.unpack(zip, PATH, Hashes.sha256(new byte[1]), FOLDER, token, (done, total) -> parent.cancel()));
        assertFalse(state.exists());
        assertEquals(0, new File(target, "EVR/cdn/packs").list().length);
    }

    /** The real pack, with -PechovrCombatPack and -PechovrStandInOut. */
    @Test
    public void theRealPack() throws Exception {
        String path = System.getProperty("combatPack", "");
        assumeTrue(!path.isEmpty());
        File zip = new File(path), out = new File(System.getProperty("standInOut"), "combat-files");
        String sha = Hashes.sha256(zip, new CancelToken());
        long start = System.nanoTime();
        new ContentPack(out).unpack(zip, PATH, sha, FOLDER, new CancelToken(), (done, total) -> { });
        System.out.println("combat unpacked in " + (System.nanoTime() - start) / 1000000 + " ms");
        assertTrue(new ContentPack(out).isInstalled(sha));
    }
}

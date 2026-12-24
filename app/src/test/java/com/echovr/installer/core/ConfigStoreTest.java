package com.echovr.installer.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** The configs are made up. */
public class ConfigStoreTest {
    private static final String HOME = "{\"configservice_host\":\"ws://10.0.0.1:4280/config\",\"loginservice_host\":\"ws://10.0.0.1:4280/login?password=pw-x\"}";
    private static final String OTHER = "{\"configservice_host\":\"wss://me:pw-y@echo.example.org/config\",\"loginservice_host\":\"wss://echo.example.org/login\",\"n\":1}";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();
    private File dir, config, added;
    private ConfigStore store;

    @Before
    public void setUp() {
        dir = new File(folder.getRoot(), "media/game");
        config = new File(dir, "config.json");
        added = new File(dir, "evr-configs-added.json");
        store = new ConfigStore(dir);
    }

    private static String text(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private void put(File file, String text) throws Exception {
        dir.mkdirs();
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void refused(String part, org.junit.function.ThrowingRunnable run) {
        String message = assertThrows(InstallException.class, run).getMessage();
        assertTrue(message, message.contains(part));
        assertFalse(message, message.contains("pw-"));
    }

    @Test
    public void nothingYet() throws Exception {
        ConfigStore.State state = store.read();
        assertTrue(state.saved.isEmpty());
        assertNull(state.runningServer);
    }

    @Test
    public void savesInTheFormTheGameReads() throws Exception {
        store.save("  My   Home\u00e9 ", "\ufeff" + HOME);
        JSONArray configs = new JSONObject(text(added)).getJSONArray("configs");
        assertEquals(1, configs.length());
        JSONObject c = configs.getJSONObject(0);
        assertEquals("My Home", c.getString("name"));
        assertEquals("10.0.0.1:4280", c.getString("server"));
        assertTrue(c.getString("saved").matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ"));
        assertTrue(ConfigStore.same(new JSONObject(HOME), new JSONObject(c.getString("config"))));
        assertFalse(text(added).contains("\\/"));
        assertFalse(config.exists()); // saving doesn't switch
    }

    @Test
    public void switchingKeepsWhatWasThere() throws Exception {
        put(config, HOME);
        store.save("Friends", OTHER);
        assertEquals("10.0.0.1:4280", store.read().runningServer);
        assertFalse(store.read().runningSaved);
        store.use("friends");
        assertTrue(ConfigStore.same(new JSONObject(OTHER), new JSONObject(text(config))));
        ConfigStore.State state = store.read();
        assertEquals(2, state.saved.size());
        assertTrue(state.saved.get(0).active);
        assertEquals("echo.example.org", state.saved.get(0).server); // no login
        assertEquals("10.0.0.1:4280", state.saved.get(1).name);
        store.use("10.0.0.1:4280");
        assertTrue(ConfigStore.same(new JSONObject(HOME), new JSONObject(text(config))));
        assertEquals(2, store.read().saved.size());
        // The game writes it spaced and in another order: still the same config
        put(config, "{ \"loginservice_host\": \"ws://10.0.0.1:4280/login?password=pw-x\",\n  \"configservice_host\": \"ws://10.0.0.1:4280/config\" }\n");
        assertTrue(store.read().saved.get(1).active);
        assertEquals(2, dir.list().length); // no leftovers
    }

    @Test
    public void aKeptConfigNeverReplacesAnother() throws Exception {
        store.save("10.0.0.1:4280", OTHER);
        store.save("B", OTHER.replace("1}", "2}"));
        put(config, HOME);
        store.use("B");
        assertEquals("10.0.0.1:4280 2", store.read().saved.get(2).name);
    }

    @Test
    public void replacesByNameAndStopsAtFour() throws Exception {
        for (int i = 0; i < 4; i++) store.save("c" + i, HOME);
        store.save("C1", OTHER);
        assertEquals(4, store.read().saved.size());
        assertEquals("echo.example.org", store.read().saved.get(1).server);
        refused("already have 4", () -> store.save("c4", HOME));
        store.remove("c0");
        store.save("c4", HOME);
        assertEquals(4, store.read().saved.size());
        // A config that would be lost is kept all the same
        put(config, HOME.replace("10.0.0.1", "10.0.0.2"));
        store.use("c4");
        assertEquals(5, store.read().saved.size());
    }

    @Test
    public void refusesWhatIsNoConfig() {
        refused("empty", () -> store.save("a", "  "));
        refused("name", () -> store.save("\u00e9 ", HOME));
        refused("valid JSON", () -> store.save("a", HOME.substring(0, 60)));
        refused("valid JSON", () -> store.save("a", HOME + HOME));
        refused("valid JSON", () -> store.save("a", "[1]"));
        refused("no loginservice_host", () -> store.save("a", "{\"configservice_host\":\"ws://a\"}"));
        refused("configservice_host is not", () -> store.save("a", HOME.replace("ws://10.0.0.1:4280/config", "10.0.0.1")));
        refused("apiservice_host is not", () -> store.save("a", HOME.replace("}", ",\"apiservice_host\":5}")));
        refused("too long", () -> store.save("a", HOME + new String(new char[ConfigStore.MAX_CHARS]).replace('\0', ' ')));
        assertFalse(added.exists());
    }

    @Test
    public void brokenFilesAreNoDeadEnd() throws Exception {
        put(added, "{\"configs\":[5,{\"name\":\"x\"}");
        put(config, "{ half");
        assertEquals("", store.read().runningServer);
        store.save("Home", HOME);
        store.use("Home");
        assertTrue(store.read().saved.get(0).active);
        assertEquals("{ half", text(new File(dir, "config.json.old")));
    }

    @Test
    public void backToTheDefault() throws Exception {
        put(config, HOME);
        store.useDefault();
        assertFalse(config.exists());
        assertEquals("10.0.0.1:4280", store.read().saved.get(0).name);
        store.useDefault();
        assertEquals(1, store.read().saved.size());
    }

    @Test
    public void suggestsANameThePlayerKnows() {
        assertEquals("friends server", ConfigStore.suggestName("friends server.json", HOME));
        assertEquals("10.0.0.1:4280", ConfigStore.suggestName("config.json", HOME));
        assertEquals("10.0.0.1:4280", ConfigStore.suggestName("config (1).json", HOME));
        assertEquals("echo.example.org", ConfigStore.suggestName(null, OTHER));
        assertEquals("", ConfigStore.suggestName(null, "junk"));
    }

    @Test
    public void sizesInTheTexts() {
        assertEquals("100 MB", DownloadSizes.text(DownloadSizes.usual(true).app));
        assertEquals("1.7 GB", DownloadSizes.text(DownloadSizes.usual(true).data));
        assertEquals("937 MB", DownloadSizes.text(DownloadSizes.usual(false).data));
        assertEquals("1.0 GB", DownloadSizes.text(999600000L));
    }
}

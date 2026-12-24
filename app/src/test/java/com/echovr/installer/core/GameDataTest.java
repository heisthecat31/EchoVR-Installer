package com.echovr.installer.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public class GameDataTest {
    private static final String ROOT = "_data/5932408047/rad15/android/", SHA = Hashes.sha256(new byte[0]);
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final Map<String, byte[]> files = new LinkedHashMap<>();
    private File zip, target;
    private GameData data;

    @Before
    public void files() {
        files.put("_data/", new byte[0]);
        for (String name : new String[] {"manifests/a", "manifests/b", "packages/a_0", "packages/b_0"}) files.put(ROOT + name, TestFiles.random(1, 100000));
        zip = new File(folder.getRoot(), "data.zip");
        target = new File(folder.getRoot(), "media/files");
        data = new GameData(target);
    }

    private void unpack(CancelToken token, GameData.Progress progress) throws Exception {
        data.unpack(TestFiles.zip(zip, files, Collections.emptyList()), SHA, token, progress);
    }

    @Test
    public void unpacksAndRemembersWhat() throws Exception {
        assertFalse(data.isInstalled());
        long[] last = new long[2];
        unpack(new CancelToken(), (done, total) -> {
            last[0] = done;
            last[1] = total;
        });
        assertEquals(400000, last[0]);
        assertEquals(400000, last[1]);
        assertTrue(data.isInstalled());
        assertTrue(data.isInstalled(SHA));
        assertFalse(data.isInstalled(Hashes.sha256(new byte[1])));
    }

    @Test
    public void anotherInstallersDataCountsAsInstalledUntilItIsReplaced() throws Exception {
        unpack(new CancelToken(), (done, total) -> { });
        assertTrue(new File(target, ".evr-installer-data").delete());
        assertTrue(data.isInstalled());
        assertFalse(data.isInstalled(SHA));
    }

    @Test
    public void halfUnpackedDataIsNotInstalled() throws Exception {
        CancelToken token = new CancelToken();
        // Every file is there, the last one is short
        assertThrows(CancelToken.CancelledException.class, () -> unpack(token, (done, total) -> {
            if (done > 320000) token.cancel();
        }));
        assertEquals(2, new File(target, ROOT + "packages").list().length);
        assertFalse(data.isInstalled());
        unpack(new CancelToken(), (done, total) -> { });
        assertTrue(data.isInstalled(SHA));
    }

    @Test
    public void refusesNamesOutsideTheDataFolder() {
        for (String name : new String[] {"../evil", "_data/../../evil", "_data/../EVR/evil", "EVR/config.json", "_database/evil"}) {
            files.put(name, new byte[10]);
            assertThrows(name, InstallException.class, () -> unpack(new CancelToken(), (done, total) -> { }));
            files.remove(name);
            assertFalse("nothing was unpacked", new File(target, "_data").exists());
        }
        assertFalse(new File(folder.getRoot(), "media/evil").exists());
    }

    @Test
    public void asksForTheSpaceThatIsStillNeeded() throws Exception {
        long all = SpacePlan.needed(true, true, 0, 0), mb = 1024 * 1024;
        assertEquals((97 + 40 + 370 + 895 + 902 + 200) * mb, all);
        assertEquals(all - 500 * mb, SpacePlan.needed(true, true, 0, 500 * mb));
        assertTrue(SpacePlan.needed(true, false, 0, 0) < 900 * mb);
        assertEquals((895 + 902 + 200) * mb, SpacePlan.needed(false, true, 0, 0));
        SpacePlan.check(all, all);
        InstallException e = assertThrows(InstallException.class, () -> SpacePlan.check(all, 1024 * mb));
        assertTrue(e.getMessage(), e.getMessage().contains("needs 2.5 GB") && e.getMessage().contains("has 1.0 GB"));
    }
}

package com.echovr.installer.core;

import static com.echovr.installer.core.TestFiles.GAME;
import static com.echovr.installer.core.TestFiles.LOADER;
import static com.echovr.installer.core.TestFiles.OPENXR;
import static org.junit.Assert.assertArrayEquals;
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
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

public class ApkPatcherTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final Map<String, byte[]> original = TestFiles.originalFiles();
    private File apk, out, kitFile;

    @Before
    public void files() throws Exception {
        apk = TestFiles.zip(folder.newFile("original.apk"), original, Arrays.asList("resources.arsc", "assets/a.txt"));
        out = new File(folder.getRoot(), "out.apk");
        kitFile = new File(folder.getRoot(), "kit.zip");
    }

    private void patch(TestFiles.Kit kit) throws Exception {
        try (PatchKit opened = PatchKit.open(kit.write(kitFile))) {
            ApkPatcher.patch(apk, opened, out, new CancelToken(), percent -> { });
        }
    }

    private void refused(TestFiles.Kit kit, String why) {
        InstallException e = assertThrows(InstallException.class, () -> patch(kit));
        assertTrue(e.getMessage(), e.getMessage().contains(why));
        assertFalse("no half-patched file may stay", out.exists());
    }

    private static TestFiles.Kit fullKit(byte[] game) throws Exception {
        // Runs at the start, across a 64 KiB border, touching each other, and at the end
        TestFiles.Kit kit = new TestFiles.Kit().file("add", LOADER, TestFiles.random(9, 80000)).file("replace", OPENXR, TestFiles.random(10, 90000))
                .bytes(GAME, game, new int[] {299990, 10}, new int[] {0, 4}, new int[] {65530, 12}, new int[] {65542, 70000});
        kit.json.getJSONObject("manifest").getJSONArray("add_permissions").put("android.permission.INTERNET").put("horizonos.permission.TEST");
        return kit;
    }

    @Test
    public void appliesEveryKindOfChangeAndKeepsTheRest() throws Exception {
        TestFiles.Kit kit = fullKit(original.get(GAME));
        patch(kit);
        try (ZipFile zip = new ZipFile(out)) {
            assertNull(zip.getEntry("META-INF/CERT.RSA"));
            assertNull(zip.getEntry("META-INF/MANIFEST.MF"));
            assertEquals(original.size() - 3 + 1, zip.size());
            for (String name : Arrays.asList("resources.arsc", "assets/a.txt", "classes.dex")) {
                assertArrayEquals(name, original.get(name), TestFiles.readAll(zip.getInputStream(zip.getEntry(name))));
            }
            for (String name : Arrays.asList(LOADER, OPENXR)) {
                assertArrayEquals(name, kit.files.get(name), TestFiles.readAll(zip.getInputStream(zip.getEntry(name))));
            }
            String after = kit.json.getJSONArray("bytes").getJSONObject(0).getString("sha256_after");
            assertEquals(after, Hashes.sha256(TestFiles.readAll(zip.getInputStream(zip.getEntry(GAME)))));
        }
        ApkSigning.checkAlignment(out);
    }

    @Test
    public void refusesWrongOldBytes() throws Exception {
        TestFiles.Kit kit = fullKit(original.get(GAME));
        JSONObject run = kit.json.getJSONArray("bytes").getJSONObject(0).getJSONArray("runs").getJSONObject(2);
        String old = run.getString("old");
        run.put("old", (old.startsWith("0") ? "1" : "0") + old.substring(1));
        refused(kit, "differs at 0xfffa");
    }

    @Test
    public void refusesWrongHashes() throws Exception {
        String other = Hashes.sha256(new byte[] {1});
        TestFiles.Kit before = fullKit(original.get(GAME));
        before.json.getJSONArray("bytes").getJSONObject(0).put("sha256_before", new JSONArray().put(other));
        refused(before, "another version");
        TestFiles.Kit after = fullKit(original.get(GAME));
        after.json.getJSONArray("bytes").getJSONObject(0).put("sha256_after", other);
        refused(after, "came out wrong");
        for (String list : new String[] {"add", "replace"}) {
            TestFiles.Kit file = fullKit(original.get(GAME));
            file.json.getJSONArray(list).getJSONObject(0).put("sha256", other);
            refused(file, "wrong checksum");
        }
        TestFiles.Kit size = fullKit(original.get(GAME));
        size.json.getJSONArray("bytes").getJSONObject(0).put("size", 300001);
        refused(size, "another size");
    }

    @Test
    public void refusesMissingFiles() throws Exception {
        TestFiles.Kit member = fullKit(original.get(GAME));
        member.files.remove(LOADER);
        refused(member, "missing file");
        refused(new TestFiles.Kit().file("replace", "lib/arm64-v8a/libnone.so", new byte[4]), "libnone.so is missing");
        refused(new TestFiles.Kit().bytes("lib/arm64-v8a/libnone.so", new byte[9], new int[] {0, 1}), "libnone.so is missing");
        refused(new TestFiles.Kit().file("add", OPENXR, new byte[4]), "already in it");
    }

    @Test
    public void refusesNamesThatLeaveTheirPlace() throws Exception {
        for (String name : new String[] {"../evil.so", "lib/../../evil.so", "/etc/evil", "C:/evil", "lib\\..\\evil.so", "lib//evil.so", "./evil.so"}) {
            refused(kitWithPath(name), "may not change");
            TestFiles.Kit from = new TestFiles.Kit().file("add", LOADER, new byte[4]);
            from.json.getJSONArray("add").getJSONObject(0).put("from", name);
            refused(from, "missing file");
            TestFiles.Kit unused = new TestFiles.Kit();
            unused.files.put(name, new byte[4]);
            refused(unused, "unsafe file name");
        }
        for (String name : new String[] {"AndroidManifest.xml", "META-INF/CERT.RSA"}) refused(kitWithPath(name), "may not change");
        refused(new TestFiles.Kit().file("replace", OPENXR, new byte[4]).bytes(OPENXR, original.get(OPENXR), new int[] {0, 1}), "twice");
    }

    private static TestFiles.Kit kitWithPath(String path) throws Exception {
        TestFiles.Kit kit = new TestFiles.Kit().file("add", LOADER, new byte[4]);
        kit.json.getJSONArray("add").getJSONObject(0).put("path", path);
        return kit;
    }

    @Test
    public void refusesBadRunsAndFormats() throws Exception {
        byte[] game = original.get(GAME);
        refused(new TestFiles.Kit().bytes(GAME, game, new int[] {10, 5}, new int[] {14, 5}), "bad byte run"); // overlap
        for (Object[] change : new Object[][] {{"offset", -1}, {"offset", 300000}, {"offset", Long.MAX_VALUE}, {"old", ""}, {"old", "zz"}, {"old", "AB"}, {"new", "0011"}}) {
            TestFiles.Kit kit = new TestFiles.Kit().bytes(GAME, game, new int[] {10, 1});
            kit.json.getJSONArray("bytes").getJSONObject(0).getJSONArray("runs").getJSONObject(0).put((String) change[0], change[1]);
            refused(kit, "bad byte run");
        }
        TestFiles.Kit format = new TestFiles.Kit(), app = new TestFiles.Kit(), text = new TestFiles.Kit();
        format.json.put("format", 2);
        refused(format, "newer installer");
        app.json.put("package", "com.readyatdawn.afk");
        refused(app, "it is for");
        text.json.remove("version");
        refused(text, "damaged");
        TestFiles.zip(kitFile, Collections.singletonMap("x", new byte[1]), Collections.emptyList());
        assertThrows(InstallException.class, () -> PatchKit.open(kitFile));
    }

    @Test
    public void cancellingLeavesNothingBehind() throws Exception {
        CancelToken token = new CancelToken();
        try (PatchKit kit = PatchKit.open(fullKit(original.get(GAME)).write(kitFile))) {
            assertThrows(CancelToken.CancelledException.class, () -> ApkPatcher.patch(apk, kit, out, token, percent -> token.cancel()));
        }
        assertFalse(out.exists());
    }

    @Test
    public void alignsStoredFilesAndLibraries() throws Exception {
        List<String> stored = Arrays.asList("resources.arsc", "assets/a.txt", GAME, OPENXR);
        TestFiles.zip(apk, original, stored);
        patch(fullKit(original.get(GAME)));
        int libraries = 0;
        try (ApkZip.Reader in = new ApkZip.Reader(out)) {
            for (ApkZip.Entry e : in.entries) {
                if (e.name.endsWith(".so")) {
                    assertTrue(e.name + " is stored like the game's own", e.isStored());
                    assertEquals(e.name, 0, e.dataOffset() % 16384);
                    libraries++;
                } else if (e.isStored()) {
                    assertEquals(e.name, 0, e.dataOffset() % 4);
                }
            }
        }
        assertEquals(3, libraries);
        try (ZipFile zip = new ZipFile(out)) { // the padding must not confuse others
            assertEquals(90000, TestFiles.readAll(zip.getInputStream(zip.getEntry(OPENXR))).length);
        }
    }

    @Test
    public void refusesABrokenApk() throws Exception {
        byte[] whole = Files.readAllBytes(apk.toPath());
        for (int size : new int[] {0, 10, whole.length / 2, whole.length - 1}) {
            Files.write(apk.toPath(), Arrays.copyOf(whole, size));
            refused(new TestFiles.Kit(), "couldn't be read");
        }
    }
}

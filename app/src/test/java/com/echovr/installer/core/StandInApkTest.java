package com.echovr.installer.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The whole patch on a full-size game: -PechovrStandInApk=(apk) -PechovrStandInOut=(folder). Leaves the kit and the
 * signed APK in that folder for apksigner, zipalign, aapt2 and the emulator. Skipped without them.
 */
public class StandInApkTest {
    private static final String VRAPI = "lib/arm64-v8a/libvrapi.so"; // in every Echo VR APK, the original included

    /** The same with a kit EVR-Runtime made (quest/kit/make_kit.py): -PechovrStandInKit=(zip), into (folder)/real.apk. */
    @Test
    public void patchesWithARealKit() throws Exception {
        String apkPath = System.getProperty("standInApk", ""), outPath = System.getProperty("standInOut", ""), kitPath = System.getProperty("standInKit", "");
        assumeTrue(!apkPath.isEmpty() && !outPath.isEmpty() && !kitPath.isEmpty());
        File out = new File(outPath), unsigned = new File(out, "real-unsigned.apk"), signed = new File(out, "real.apk");
        out.mkdirs();
        try (PatchKit kit = PatchKit.open(new File(kitPath))) {
            kit.verifyFiles(new CancelToken());
            ApkPatcher.patch(new File(apkPath), kit, unsigned, new CancelToken(), percent -> { });
            ApkSigning.sign(unsigned, signed, SigningKey.loadOrCreate(new File(out, "test-key.pem")));
            try (ZipFile zip = new ZipFile(signed)) {
                for (PatchKit.FileItem f : kit.add.values()) assertEquals(f.path, f.sha256, sha(zip, f.path));
                for (PatchKit.FileItem f : kit.replace.values()) assertEquals(f.path, f.sha256, sha(zip, f.path));
                for (PatchKit.BytePatch b : kit.bytes.values()) assertEquals(b.path, b.sha256After, sha(zip, b.path));
            }
        } finally {
            unsigned.delete();
        }
    }

    private static String sha(ZipFile zip, String path) throws Exception {
        return Hashes.sha256(TestFiles.readAll(zip.getInputStream(zip.getEntry(path))));
    }

    @Test
    public void patchesAndSignsAFullSizeGame() throws Exception {
        String apkPath = System.getProperty("standInApk", ""), outPath = System.getProperty("standInOut", "");
        assumeTrue(!apkPath.isEmpty() && !outPath.isEmpty());
        File apk = new File(apkPath), out = new File(outPath);
        out.mkdirs();
        String before = Hashes.sha256(apk, new CancelToken());

        byte[] game, vrapi;
        try (ZipFile zip = new ZipFile(apk)) {
            game = TestFiles.readAll(zip.getInputStream(zip.getEntry(TestFiles.GAME)));
            vrapi = TestFiles.readAll(zip.getInputStream(zip.getEntry(VRAPI)));
        }
        TestFiles.Kit kit = new TestFiles.Kit().file("add", TestFiles.LOADER, TestFiles.random(1, 400000))
                .file("add", "lib/arm64-v8a/libevr_runtime.so", TestFiles.random(2, 4000000))
                .file("replace", VRAPI, vrapi)
                .bytes(TestFiles.GAME, game, new int[] {0x1000, 4}, new int[] {65534, 8}, new int[] {game.length - 4, 4}, new int[] {30000000, 200000});
        kit.json.getJSONObject("manifest").getJSONArray("add_permissions").put("com.oculus.permission.HAND_TRACKING").put("android.permission.INTERNET");
        kit.json.getJSONObject("manifest").getJSONArray("add_features").put("oculus.software.handtracking");
        File kitFile = kit.write(new File(out, Sources.KIT));
        Files.write(new File(out, Sources.KIT + ".sha256").toPath(),
                (Hashes.sha256(kitFile, new CancelToken()) + "  " + Sources.KIT + "\n").getBytes(StandardCharsets.US_ASCII));

        File unsigned = new File(out, "unsigned.apk"), signed = new File(out, "signed.apk");
        long start = System.nanoTime();
        try (PatchKit opened = PatchKit.open(kitFile)) {
            ApkPatcher.patch(apk, opened, unsigned, new CancelToken(), percent -> { });
        }
        long patched = System.nanoTime();
        ApkSigning.sign(unsigned, signed, SigningKey.loadOrCreate(new File(out, "test-key.pem")));
        System.out.println("patch " + (patched - start) / 1000000 + " ms, sign and check " + (System.nanoTime() - patched) / 1000000 + " ms");
        unsigned.delete();

        try (ZipFile a = new ZipFile(apk); ZipFile b = new ZipFile(signed)) {
            assertEquals(a.size() - 3 + 2, b.size());
            int same = 0;
            for (ZipEntry e : Collections.list(a.entries())) {
                ZipEntry f = b.getEntry(e.getName());
                if (f != null && f.getCrc() == e.getCrc() && f.getSize() == e.getSize()) same++;
            }
            assertEquals("all but the signature, the manifest and the game library", a.size() - 5, same);
        }
        assertEquals("the original is only read", before, Hashes.sha256(apk, new CancelToken()));
        assertTrue(signed.length() > 90000000);
    }
}

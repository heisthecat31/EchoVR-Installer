package com.echovr.installer.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Applies a kit to the original APK: one pass, 64 KiB at a time, with every check the kit's format asks for. The output
 * is aligned but unsigned. On any mismatch there is no output file, so a half-patched game can't be installed.
 */
public final class ApkPatcher {
    private static final String MANIFEST = "AndroidManifest.xml";
    private static final int MAX_MANIFEST_BYTES = 4 * 1024 * 1024;

    public interface Progress {
        void onProgress(int percent);
    }

    private ApkPatcher() {}

    public static void patch(File original, PatchKit kit, File out, CancelToken token, Progress progress) throws IOException {
        boolean ok = false;
        try {
            kit.verifyFiles(token);
            try (ApkZip.Reader in = new ApkZip.Reader(original); ApkZip.Writer to = new ApkZip.Writer(out)) {
                write(in, original.length(), kit, to, token, progress);
                to.finish();
            }
            ok = true;
        } finally {
            if (!ok) out.delete();
        }
    }

    private static void write(ApkZip.Reader in, long total, PatchKit kit, ApkZip.Writer out, CancelToken token, Progress progress) throws IOException {
        Set<String> names = new HashSet<>();
        boolean storedLibraries = false;
        for (ApkZip.Entry e : in.entries) {
            names.add(e.name);
            if (e.isStored() && e.name.startsWith("lib/") && e.name.endsWith(".so")) storedLibraries = true;
        }
        // Everything that can be refused before writing 90 MB
        for (String path : kit.add.keySet()) if (names.contains(path)) throw mismatch(path + " is already in it");
        for (String path : kit.replace.keySet()) if (!names.contains(path)) throw mismatch(path + " is missing");
        for (String path : kit.bytes.keySet()) if (!names.contains(path)) throw mismatch(path + " is missing");
        if (!names.contains(MANIFEST)) throw mismatch(MANIFEST + " is missing");

        long done = 0;
        int shown = -1;
        for (ApkZip.Entry e : in.entries) {
            token.check();
            if (isSignatureFile(e.name)) continue;
            if (e.name.equals(MANIFEST)) {
                byte[] manifest = BinaryManifest.add(readAll(in.open(e)), kit.addPermissions, kit.addFeatures);
                out.begin(e.name, e.method, e);
                out.write(manifest, manifest.length);
                out.end();
            } else if (kit.replace.containsKey(e.name)) {
                copyFromKit(kit, kit.replace.get(e.name), e.method, e, out, token);
            } else if (kit.bytes.containsKey(e.name)) {
                patchBytes(in, e, kit.bytes.get(e.name), out, token);
            } else {
                out.copy(in, e, token);
            }
            done += e.compressedSize;
            int percent = (int) (done * 100 / total);
            if (percent != shown) progress.onProgress(shown = percent);
        }

        for (String path : new TreeSet<>(kit.add.keySet())) {
            int method = storedLibraries && path.endsWith(".so") ? ApkZip.STORED : ApkZip.DEFLATED;
            copyFromKit(kit, kit.add.get(path), method, null, out, token);
        }
    }

    private static void copyFromKit(PatchKit kit, PatchKit.FileItem item, int method, ApkZip.Entry like, ApkZip.Writer out, CancelToken token) throws IOException {
        out.begin(item.path, method, like);
        MessageDigest digest = Hashes.sha256();
        byte[] buffer = new byte[65536];
        try (InputStream from = kit.open(item)) {
            int n;
            while ((n = from.read(buffer)) != -1) {
                token.check();
                digest.update(buffer, 0, n);
                out.write(buffer, n);
            }
        }
        if (!Hashes.hex(digest.digest()).equals(item.sha256)) throw mismatch("wrong checksum: " + item.from);
        out.end();
    }

    private static void patchBytes(ApkZip.Reader in, ApkZip.Entry e, PatchKit.BytePatch patch, ApkZip.Writer out, CancelToken token) throws IOException {
        if (e.size != patch.size) throw mismatch(e.name + " has another size");
        MessageDigest before = Hashes.sha256(), after = Hashes.sha256();
        byte[] buffer = new byte[65536];
        long position = 0;
        int next = 0; // first run that may still reach into this or a later piece
        out.begin(e.name, e.method, e);
        try (InputStream from = in.open(e)) {
            int n;
            while ((n = from.read(buffer)) != -1) {
                token.check();
                before.update(buffer, 0, n);
                for (int r = next; r < patch.runs.size(); r++) {
                    PatchKit.Run run = patch.runs.get(r);
                    if (run.offset >= position + n) break;
                    long runEnd = run.offset + run.before.length;
                    long end = Math.min(runEnd, position + n);
                    for (long p = Math.max(run.offset, position); p < end; p++) {
                        int inBuffer = (int) (p - position), inRun = (int) (p - run.offset);
                        if (buffer[inBuffer] != run.before[inRun]) {
                            throw mismatch(e.name + " differs at 0x" + Long.toHexString(p));
                        }
                        buffer[inBuffer] = run.after[inRun];
                    }
                    if (runEnd <= position + n) next = r + 1;
                }
                after.update(buffer, 0, n);
                out.write(buffer, n);
                position += n;
            }
        }
        if (position != patch.size) throw mismatch(e.name + " has another size");
        if (!patch.sha256Before.contains(Hashes.hex(before.digest()))) throw mismatch(e.name + " is another version");
        if (!Hashes.hex(after.digest()).equals(patch.sha256After)) throw mismatch(e.name + " came out wrong");
        out.end();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream closing = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = closing.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                if (out.size() > MAX_MANIFEST_BYTES) throw mismatch("its manifest is too big");
            }
            return out.toByteArray();
        }
    }

    /** The original's own signature. It can't match any more; the new one goes in when the APK is signed. */
    static boolean isSignatureFile(String name) {
        if (!name.startsWith("META-INF/") || name.indexOf('/', 9) >= 0) return false;
        String file = name.substring(9).toUpperCase(Locale.ROOT);
        return file.equals("MANIFEST.MF") || file.startsWith("SIG-") || file.endsWith(".SF") || file.endsWith(".RSA")
                || file.endsWith(".DSA") || file.endsWith(".EC");
    }

    private static InstallException mismatch(String why) {
        return new InstallException("This Echo VR release doesn't fit the original game: " + why + ". Nothing was installed.");
    }
}

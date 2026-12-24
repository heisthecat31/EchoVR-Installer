package com.echovr.installer.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The game's _data folder. A small file next to it says whether unpacking finished and what was unpacked, so data that
 * was cut off halfway is never taken for a finished install.
 */
public class GameData {
    private static final String FOLDER = "_data", MARKER = ".evr-installer-data";
    private static final String UNPACKING = "unpacking", COMPLETE = "complete ";
    private static final String[] REQUIRED = {
            FOLDER + "/5932408047/rad15/android/manifests",
            FOLDER + "/5932408047/rad15/android/packages",
    };

    public interface Progress {
        void onProgress(long done, long total);
    }

    private final File filesDir;

    /** @param filesDir Android/media/com.readyatdawn.r15/files, where the game looks for _data */
    public GameData(File filesDir) {
        this.filesDir = filesDir;
    }

    /** All there, no matter which installer put it there. */
    public boolean isInstalled() {
        if (UNPACKING.equals(marker())) return false;
        for (String path : REQUIRED) {
            String[] files = new File(filesDir, path).list();
            if (files == null || files.length < 2) return false;
        }
        return true;
    }

    /** All there, and unpacked from the zip with this sha256. */
    public boolean isInstalled(String zipSha256) {
        return (COMPLETE + zipSha256).equals(marker()) && isInstalled();
    }

    public void unpack(File zip, String zipSha256, CancelToken token, Progress progress) throws IOException {
        if (!filesDir.isDirectory() && !filesDir.mkdirs()) throw cannotWrite(null);
        String root = filesDir.getCanonicalPath() + File.separator + FOLDER;
        try (ZipFile in = new ZipFile(zip)) {
            long total = 0, done = 0;
            for (Enumeration<? extends ZipEntry> e = in.entries(); e.hasMoreElements(); ) {
                ZipEntry entry = e.nextElement();
                String path = new File(filesDir, entry.getName()).getCanonicalPath();
                if (!path.equals(root) && !path.startsWith(root + File.separator)) {
                    throw new InstallException("The game data has a file that belongs somewhere else. Nothing was unpacked.");
                }
                total += Math.max(0, entry.getSize());
            }
            writeMarker(UNPACKING);
            byte[] buffer = new byte[65536];
            for (Enumeration<? extends ZipEntry> e = in.entries(); e.hasMoreElements(); ) {
                ZipEntry entry = e.nextElement();
                File out = new File(filesDir, entry.getName());
                File dir = entry.isDirectory() ? out : out.getParentFile();
                if (!dir.isDirectory() && !dir.mkdirs()) throw cannotWrite(null);
                if (entry.isDirectory()) continue;
                try (InputStream from = in.getInputStream(entry); FileOutputStream to = new FileOutputStream(out)) {
                    int n;
                    while ((n = from.read(buffer)) != -1) {
                        token.check();
                        to.write(buffer, 0, n);
                        done += n;
                        progress.onProgress(done, total);
                    }
                    to.getFD().sync();
                }
            }
            writeMarker(COMPLETE + zipSha256);
        } catch (InstallException | CancelToken.CancelledException e) {
            throw e;
        } catch (IOException e) {
            throw cannotWrite(e);
        }
        if (!isInstalled()) throw new InstallException("The game data is incomplete. Try again.");
    }

    private static InstallException cannotWrite(IOException cause) {
        return new InstallException("The game data couldn't be unpacked. Check the headset's free space and the installer's storage permission, then try again.", cause);
    }

    private String marker() {
        byte[] text = new byte[128];
        try (InputStream in = new FileInputStream(new File(filesDir, MARKER))) {
            int n = in.read(text);
            return n <= 0 ? "" : new String(text, 0, n, StandardCharsets.US_ASCII).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private void writeMarker(String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(new File(filesDir, MARKER))) {
            out.write(text.getBytes(StandardCharsets.US_ASCII));
            out.getFD().sync();
        }
    }
}

package com.echovr.installer.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Downloads that are checked against a known sha256 and continue where they stopped: the bytes so far stay in
 * "name.part", and only a file whose checksum is right ever gets its real name.
 */
public class Downloader {
    private static final int MAX_FAILURES = 4; // in a row, without a single new byte

    public interface Progress {
        /** @param total 0 while unknown */
        void onProgress(long done, long total);
    }

    /** The server answered with an error that trying again won't change. */
    public static class HttpException extends InstallException {
        public final int status;

        HttpException(int status) {
            super("The download server answered with an error (HTTP " + status + "). Try again later.");
            this.status = status;
        }

        public boolean isMissing() {
            return status == 404 || status == 410;
        }
    }

    private final CancelToken token;
    private int timeoutMs = 20000;
    private long retryDelayMs = 1000;

    public Downloader(CancelToken token) {
        this.token = token;
    }

    /** For tests. */
    void setTimes(int timeout, long retryDelay) {
        timeoutMs = timeout;
        retryDelayMs = retryDelay;
    }

    /** Bytes of this download that are on disk already, finished or not. */
    public static long bytesOnDisk(File file) {
        return file.exists() ? file.length() : part(file).length();
    }

    private static File part(File file) {
        return new File(file.getPath() + ".part");
    }

    public void download(String url, File file, String sha256, Progress progress) throws IOException {
        File dir = file.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw noStorage(null);
        if (file.exists()) {
            if (Hashes.sha256(file, token).equals(sha256)) return;
            file.delete();
        }
        File part = part(file);
        for (int round = 0; ; round++) {
            boolean resumed = part.length() > 0;
            fetch(url, part, progress);
            if (Hashes.sha256(part, token).equals(sha256)) break;
            part.delete();
            // The rest may have been added to bytes of another version: that deserves one clean start
            if (!resumed || round > 0) throw new InstallException("The download was damaged on the way. Try again.");
        }
        if (!part.renameTo(file)) throw noStorage(null);
    }

    private void fetch(String url, File part, Progress progress) throws IOException {
        int failures = 0;
        while (true) {
            token.check();
            long before = part.length();
            try {
                if (fetchOnce(url, part, progress)) return;
            } catch (InstallException e) {
                throw e;
            } catch (IOException e) {
                token.check();
                if (part.length() > before) failures = 0;
                if (++failures >= MAX_FAILURES) {
                    throw new InstallException("The connection was lost. Tap again to continue where it stopped.", e);
                }
                pause(retryDelayMs << (failures - 1));
            }
        }
    }

    /** @return false when the part on disk doesn't fit the server's file and the download has to start over */
    private boolean fetchOnce(String url, File part, Progress progress) throws IOException {
        long have = part.length();
        HttpURLConnection connection = open(url);
        try {
            if (have > 0) connection.setRequestProperty("Range", "bytes=" + have + "-");
            int status = connection.getResponseCode();
            long total;
            if (status == HttpURLConnection.HTTP_PARTIAL && have > 0) {
                String range = connection.getHeaderField("Content-Range"); // bytes 100-999/1000
                if (range == null || !range.startsWith("bytes " + have + "-")) {
                    part.delete();
                    return false;
                }
                total = number(range.substring(range.indexOf('/') + 1));
            } else if (status == 416 && have > 0) {
                String range = connection.getHeaderField("Content-Range"); // bytes */1000
                if (range != null && number(range.substring(range.indexOf('/') + 1)) == have) return true; // all there
                part.delete();
                return false;
            } else if (status == HttpURLConnection.HTTP_OK) {
                have = 0;
                total = Math.max(0, connection.getContentLengthLong());
            } else {
                throw failure(status);
            }

            long done = have;
            try (InputStream in = connection.getInputStream(); FileOutputStream out = openOutput(part, have > 0)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    token.check();
                    try {
                        out.write(buffer, 0, n);
                    } catch (IOException e) {
                        throw noStorage(e);
                    }
                    done += n;
                    progress.onProgress(done, total);
                }
            }
            if (total > 0 && done < total) throw new IOException("ended early");
            return true;
        } finally {
            token.setOnCancel(null);
            connection.disconnect();
        }
    }

    /** A small text file. */
    public String text(String url, int maxBytes) throws IOException {
        for (int failures = 1; ; failures++) {
            token.check();
            HttpURLConnection connection = null;
            try {
                connection = open(url);
                connection.setRequestProperty("Cache-Control", "no-cache");
                int status = connection.getResponseCode();
                if (status != HttpURLConnection.HTTP_OK) throw failure(status);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream in = connection.getInputStream()) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                        if (out.size() > maxBytes) throw new InstallException("The download server sent something unexpected. Try again later.");
                    }
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            } catch (InstallException e) {
                throw e;
            } catch (IOException e) {
                token.check();
                if (failures >= MAX_FAILURES) throw new InstallException("The download server can't be reached. Check the headset's Wi-Fi, then try again.", e);
                pause(retryDelayMs << (failures - 1));
            } finally {
                token.setOnCancel(null);
                if (connection != null) connection.disconnect();
            }
        }
    }

    /** How big a file on the server is: 0 when it isn't there, -1 when the server doesn't say. */
    public long size(String url) {
        HttpURLConnection connection = null;
        try {
            connection = open(url);
            connection.setRequestMethod("HEAD");
            int status = connection.getResponseCode();
            return status == HttpURLConnection.HTTP_OK ? connection.getContentLengthLong() : status == 404 || status == 410 ? 0 : -1;
        } catch (IOException e) {
            return -1;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private HttpURLConnection open(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestProperty("User-Agent", "EchoVR-Installer");
        connection.setRequestProperty("Accept-Encoding", "identity"); // or sizes and ranges mean something else
        connection.setConnectTimeout(timeoutMs);
        connection.setReadTimeout(timeoutMs);
        // Not on the caller's thread: that is Android's main thread, where touching the network throws
        token.setOnCancel(() -> new Thread(connection::disconnect).start());
        return connection;
    }

    private static IOException failure(int status) {
        // Busy or broken for the moment: worth another try. Everything else is final.
        return status >= 500 || status == 429 || status == 408 ? new IOException("HTTP " + status) : new HttpException(status);
    }

    private static FileOutputStream openOutput(File file, boolean append) throws InstallException {
        try {
            return new FileOutputStream(file, append);
        } catch (IOException e) {
            throw noStorage(e);
        }
    }

    private static InstallException noStorage(IOException cause) {
        return new InstallException("The download couldn't be saved. Check the headset's free space, then try again.", cause);
    }

    private static long number(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void pause(long ms) throws IOException {
        long until = System.nanoTime() + ms * 1000000;
        while (System.nanoTime() < until) {
            token.check();
            try {
                Thread.sleep(Math.min(ms, 100));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancelToken.CancelledException();
            }
        }
    }
}

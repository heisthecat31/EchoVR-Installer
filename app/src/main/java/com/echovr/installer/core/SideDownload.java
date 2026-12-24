package com.echovr.installer.core;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * More downloads beside the main one, one after the other on their own thread. The install works without them, so a
 * failure is only remembered; what they got stays on disk. All report their bytes as one.
 */
public class SideDownload {
    public static final class Item {
        final String url, sha256;
        final File file;
        final long size;

        /** @param size what the server says, or 0 */
        public Item(String url, File file, String sha256, long size) {
            this.url = url;
            this.file = file;
            this.sha256 = sha256;
            this.size = Math.max(0, size);
        }
    }

    private final CancelToken token;
    private final Downloader.Progress progress;
    private final Thread thread;
    private final Set<File> finished = Collections.synchronizedSet(new HashSet<>());
    private long mainDone, mainTotal, sideDone, sideTotal;
    private long before, after; // sizes of the files that are through, and of those still waiting
    private volatile IOException failure;

    public SideDownload(CancelToken parent, List<Item> items, Downloader.Progress progress) {
        this.progress = progress;
        token = parent.child();
        for (Item item : items) after += item.size;
        sideTotal = after;
        thread = new Thread(() -> {
            for (Item item : items) {
                if (token.isCancelled()) return;
                synchronized (this) {
                    after -= item.size;
                }
                long size = 0;
                try {
                    new Downloader(token).download(item.url, item.file, item.sha256, this::sideMoved);
                    finished.add(item.file);
                    size = item.file.length();
                } catch (IOException e) {
                    failure = e;
                } catch (RuntimeException e) {
                    failure = new IOException(e);
                }
                synchronized (this) {
                    before += size;
                    sideMoved(0, 0);
                }
            }
        }, "side-download");
        thread.start();
    }

    /** The main download's progress goes through here. */
    public synchronized void mainMoved(long done, long total) {
        mainDone = done;
        mainTotal = total;
        progress.onProgress(mainDone + sideDone, mainTotal + sideTotal);
    }

    private synchronized void sideMoved(long done, long total) {
        sideDone = before + done;
        sideTotal = before + total + after;
        progress.onProgress(mainDone + sideDone, mainTotal + sideTotal);
    }

    /** Waits for the end. The files that are there and right. */
    public Set<File> await() throws CancelToken.CancelledException {
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelToken.CancelledException();
        }
        return finished;
    }

    public void cancel() {
        token.cancel();
    }

    public IOException failure() {
        return failure;
    }
}

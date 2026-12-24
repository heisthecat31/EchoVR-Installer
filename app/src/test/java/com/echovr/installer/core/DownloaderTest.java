package com.echovr.installer.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Collections;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class DownloaderTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final byte[] data = TestFiles.random(5, 500000);
    private final String sha = Hashes.sha256(data);
    private final List<String> ranges = new CopyOnWriteArrayList<>();
    private final CancelToken token = new CancelToken();
    private ServerSocket server;
    private volatile int dropAfter = Integer.MAX_VALUE, drops = 0, status = 200;
    private volatile boolean stall;
    private File file;
    private String url;
    private Downloader downloader;

    @Before
    public void serve() throws Exception {
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) {
                    answer(s);
                } catch (IOException ignored) {
                    // the client went away, or the test is over
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
        url = "http://127.0.0.1:" + server.getLocalPort() + "/file";
        file = new File(folder.getRoot(), "dir/file");
        downloader = new Downloader(token);
        downloader.setTimes(1000, 5);
    }

    @After
    public void stop() throws Exception {
        server.close();
    }

    private void answer(Socket s) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
        int from = 0;
        String range = "";
        for (String line; (line = in.readLine()) != null && !line.isEmpty(); ) {
            if (line.startsWith("Range: ")) {
                range = line.substring(7);
                from = Integer.parseInt(range.replaceAll("[^0-9]", ""));
            }
        }
        ranges.add(range);
        OutputStream out = s.getOutputStream();
        String end = "Connection: close\r\n\r\n";
        if (status != 200) {
            out.write(("HTTP/1.1 " + status + " X\r\nContent-Length: 0\r\n" + end).getBytes());
            return;
        }
        if (from >= data.length) {
            out.write(("HTTP/1.1 416 X\r\nContent-Range: bytes */" + data.length + "\r\nContent-Length: 0\r\n" + end).getBytes());
            return;
        }
        String head = range.isEmpty() ? "HTTP/1.1 200 OK\r\n"
                : "HTTP/1.1 206 P\r\nContent-Range: bytes " + from + "-" + (data.length - 1) + "/" + data.length + "\r\n";
        out.write((head + "Content-Length: " + (data.length - from) + "\r\n" + end).getBytes());
        int n = data.length - from;
        if (drops > 0 || stall) n = Math.min(n, dropAfter);
        if (drops > 0) drops--;
        out.write(data, from, n);
        out.flush();
        if (stall) in.readLine(); // hold the connection until the client goes away
    }

    private File part() {
        return new File(file.getPath() + ".part");
    }

    private void download() throws IOException {
        downloader.download(url, file, sha, (done, total) -> assertEquals(data.length, total));
        assertArrayEquals(data, Files.readAllBytes(file.toPath()));
        assertFalse(part().exists());
    }

    @Test
    public void downloadsAndThenUsesWhatIsThere() throws Exception {
        download();
        download();
        assertEquals(Arrays.asList(""), ranges);
    }

    @Test
    public void goesOnWhereTheConnectionBroke() throws Exception {
        dropAfter = 100000;
        drops = 3;
        download();
        assertEquals(Arrays.asList("", "bytes=100000-", "bytes=200000-", "bytes=300000-"), ranges);
    }

    @Test
    public void aSecondTapGoesOnAfterGivingUp() throws Exception {
        dropAfter = 0;
        drops = 100;
        file.getParentFile().mkdirs();
        Files.write(part().toPath(), Arrays.copyOf(data, 1234));
        InstallException e = assertThrows(InstallException.class, this::download);
        assertTrue(e.getMessage(), e.getMessage().contains("Tap again"));
        assertEquals(1234, part().length());
        drops = 0;
        ranges.clear();
        download();
        assertEquals(Arrays.asList("bytes=1234-"), ranges);
    }

    @Test
    public void startsOverOnceWhenTheOldPartWasWrong() throws Exception {
        file.getParentFile().mkdirs();
        Files.write(part().toPath(), new byte[1000]);
        download();
        assertEquals(Arrays.asList("bytes=1000-", ""), ranges);
        // A part that is complete, and one that is longer than the file
        Files.move(file.toPath(), part().toPath());
        ranges.clear();
        download();
        assertEquals(Arrays.asList("bytes=500000-"), ranges);
        file.delete();
        Files.write(part().toPath(), new byte[600000]);
        download();
    }

    @Test
    public void refusesAWrongChecksum() {
        InstallException e = assertThrows(InstallException.class, () -> downloader.download(url, file, Hashes.sha256(new byte[1]), (d, t) -> { }));
        assertTrue(e.getMessage(), e.getMessage().contains("damaged"));
        assertFalse(file.exists());
        assertFalse(part().exists());
        assertEquals(1, ranges.size());
    }

    @Test
    public void tellsAMissingFileFromABusyServer() {
        status = 404;
        assertTrue(assertThrows(Downloader.HttpException.class, this::download).isMissing());
        assertEquals("final, so asked once", 1, ranges.size());
        assertTrue(assertThrows(Downloader.HttpException.class, () -> downloader.text(url, 100)).isMissing());
        status = 503;
        ranges.clear();
        assertThrows(InstallException.class, this::download);
        assertEquals(4, ranges.size());
    }

    @Test(timeout = 10000)
    public void cancellingAStalledDownloadKeepsThePart() {
        // Android's disconnect() ends the blocked read at once; here only the timeout does
        stall = true;
        dropAfter = 150000;
        assertThrows(CancelToken.CancelledException.class, () -> downloader.download(url, file, sha, (done, total) -> {
            if (done == 150000) new Thread(() -> {
                try {
                    Thread.sleep(200); // let it block on the next read
                } catch (InterruptedException ignored) { }
                token.cancel();
            }).start();
        }));
        assertEquals(150000, part().length());
    }

    @Test
    public void refusesALongText() {
        assertThrows(InstallException.class, () -> downloader.text(url, 1000));
    }

    private List<SideDownload.Item> items(File file, String sha256) {
        return Collections.singletonList(new SideDownload.Item(url, file, sha256, 0));
    }

    @Test
    public void severalCountAsOneAndABrokenOneLeavesTheRest() throws Exception {
        long[] last = new long[2];
        File a = new File(folder.getRoot(), "side/a"), b = new File(folder.getRoot(), "side/b"), c = new File(folder.getRoot(), "side/c");
        SideDownload side = new SideDownload(token, Arrays.asList(new SideDownload.Item(url, a, sha, data.length),
                new SideDownload.Item(url, b, Hashes.sha256(new byte[1]), data.length), new SideDownload.Item(url, c, sha, data.length)), (done, total) -> {
            last[0] = done;
            last[1] = total;
        });
        assertEquals(new HashSet<>(Arrays.asList(a, c)), side.await());
        assertEquals(2L * data.length, last[0]);
        assertEquals(2L * data.length, last[1]);
    }

    @Test
    public void aSecondDownloadCountsWithTheFirst() throws Exception {
        long[] last = new long[2];
        File other = new File(folder.getRoot(), "side/file");
        SideDownload side = new SideDownload(token, items(other, sha), (done, total) -> {
            last[0] = done;
            last[1] = total;
        });
        side.mainMoved(1000, 3000);
        assertEquals(1, side.await().size());
        assertArrayEquals(data, Files.readAllBytes(other.toPath()));
        side.mainMoved(3000, 3000);
        assertEquals(503000, last[0]);
        assertEquals(503000, last[1]);
    }

    @Test
    public void aFailedSecondDownloadDoesNotStopTheFirst() throws Exception {
        long[] last = new long[2];
        SideDownload side = new SideDownload(token, items(new File(folder.getRoot(), "side/file"), Hashes.sha256(new byte[1])), (done, total) -> last[1] = total);
        side.mainMoved(1, 3000);
        assertTrue(side.await().isEmpty());
        assertTrue(side.failure() instanceof InstallException);
        assertEquals(3000, last[1]);
        assertFalse(token.isCancelled());
        token.check();
    }

    @Test
    public void cancellingStopsBoth() throws Exception {
        SideDownload side = new SideDownload(token, items(new File(folder.getRoot(), "side/file"), sha), (done, total) -> token.cancel());
        assertTrue(side.await().isEmpty());
        assertTrue(token.child().isCancelled());
    }
}

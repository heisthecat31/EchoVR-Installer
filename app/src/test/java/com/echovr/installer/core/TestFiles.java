package com.echovr.installer.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Small stand-ins for the original APK and the kit. */
final class TestFiles {
    static final String LOADER = "lib/arm64-v8a/libevr_loader.so", OPENXR = "lib/arm64-v8a/libopenxr_loader.so", GAME = "lib/arm64-v8a/libr15.so";

    static byte[] random(int seed, int size) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[65536];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        in.close();
        return out.toByteArray();
    }

    /** @param stored names that go in uncompressed */
    static File zip(File file, Map<String, byte[]> files, List<String> stored) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(file))) {
            for (Map.Entry<String, byte[]> f : files.entrySet()) {
                ZipEntry e = new ZipEntry(f.getKey());
                e.setTime(1700000000000L); // the same files give the same zip
                if (stored.contains(f.getKey())) {
                    CRC32 crc = new CRC32();
                    crc.update(f.getValue());
                    e.setMethod(ZipEntry.STORED);
                    e.setSize(f.getValue().length);
                    e.setCrc(crc.getValue());
                }
                out.putNextEntry(e);
                out.write(f.getValue());
                out.closeEntry();
            }
        }
        return file;
    }

    static Map<String, byte[]> originalFiles() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("META-INF/MANIFEST.MF", "old".getBytes());
        files.put("META-INF/CERT.SF", "old".getBytes());
        files.put("META-INF/CERT.RSA", "old".getBytes());
        files.put("AndroidManifest.xml", manifest(true, false));
        files.put("resources.arsc", random(1, 601));
        files.put("assets/a.txt", "text".getBytes());
        files.put("classes.dex", random(2, 5000));
        files.put(GAME, random(3, 300000));
        files.put(OPENXR, random(4, 70001));
        return files;
    }

    static class Kit {
        final JSONObject json = new JSONObject();
        final Map<String, byte[]> files = new LinkedHashMap<>();

        Kit() throws JSONException {
            json.put("format", 1).put("version", "0.0.1").put("channel", "stable").put("package", "com.readyatdawn.r15");
            json.put("add", new JSONArray()).put("replace", new JSONArray()).put("bytes", new JSONArray());
            json.put("manifest", new JSONObject().put("add_permissions", new JSONArray()).put("add_features", new JSONArray()));
        }

        Kit file(String list, String path, byte[] data) throws JSONException {
            files.put(path, data);
            json.getJSONArray(list).put(new JSONObject().put("path", path).put("from", path).put("sha256", Hashes.sha256(data)));
            return this;
        }

        /** Flips every bit of these runs: {offset, length}. */
        Kit bytes(String path, byte[] original, int[]... runs) throws JSONException {
            byte[] after = original.clone();
            JSONArray list = new JSONArray();
            for (int[] run : runs) {
                byte[] old = Arrays.copyOfRange(original, run[0], run[0] + run[1]), now = old.clone();
                for (int i = 0; i < now.length; i++) now[i] ^= -1;
                System.arraycopy(now, 0, after, run[0], run[1]);
                list.put(new JSONObject().put("offset", run[0]).put("old", Hashes.hex(old)).put("new", Hashes.hex(now)));
            }
            json.getJSONArray("bytes").put(new JSONObject().put("path", path).put("size", original.length)
                    .put("sha256_before", new JSONArray().put(Hashes.sha256(new byte[0])).put(Hashes.sha256(original)))
                    .put("sha256_after", Hashes.sha256(after)).put("runs", list));
            return this;
        }

        File write(File file) throws IOException {
            Map<String, byte[]> all = new LinkedHashMap<>();
            all.put("patch.json", json.toString().getBytes(StandardCharsets.UTF_8));
            all.putAll(files);
            return zip(file, all, Collections.emptyList());
        }
    }

    // --- A compiled manifest: <manifest package><uses-sdk/>[<uses-permission INTERNET/>]<application/></manifest> ---

    static byte[] manifest(boolean permission, boolean utf8) {
        String[] strings = {"name", "required", "minSdkVersion", "http://schemas.android.com/apk/res/android", "android", "manifest", "package",
                "com.readyatdawn.r15", "uses-sdk", "uses-permission", "android.permission.INTERNET", "application"};
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        ByteBuffer offsets = le(strings.length * 4);
        for (String s : strings) {
            offsets.putInt(data.size());
            byte[] text = s.getBytes(utf8 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16LE);
            data.write(s.length());
            data.write(utf8 ? s.length() : 0);
            data.write(text, 0, text.length);
            data.write(0);
            if (!utf8) data.write(0);
        }
        while (data.size() % 4 != 0) data.write(0);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        put(body, le(28).putShort((short) 1).putShort((short) 28).putInt(28 + offsets.capacity() + data.size()).putInt(strings.length)
                .putInt(0).putInt(utf8 ? 256 : 0).putInt(28 + offsets.capacity()).putInt(0));
        put(body, offsets);
        put(body, ByteBuffer.wrap(data.toByteArray()));
        put(body, le(20).putShort((short) 0x180).putShort((short) 8).putInt(20).putInt(0x01010003).putInt(0x0101028e).putInt(0x0101020c));
        put(body, le(24).putShort((short) 0x100).putShort((short) 16).putInt(24).putInt(1).putInt(-1).putInt(4).putInt(3));
        start(body, 5, new int[] {-1, 6, 7, 3, 7});
        start(body, 8, new int[] {3, 2, -1, 0x10, 29});
        end(body, 8);
        if (permission) {
            start(body, 9, new int[] {3, 0, 10, 3, 10});
            end(body, 9);
        }
        start(body, 11);
        end(body, 11);
        end(body, 5);
        put(body, le(24).putShort((short) 0x101).putShort((short) 16).putInt(24).putInt(1).putInt(-1).putInt(4).putInt(3));
        ByteBuffer all = le(8 + body.size()).putShort((short) 3).putShort((short) 8).putInt(8 + body.size());
        all.put(body.toByteArray());
        return all.array();
    }

    private static void start(ByteArrayOutputStream out, int tag, int[]... attributes) {
        int size = 36 + attributes.length * 20;
        ByteBuffer b = le(size).putShort((short) 0x102).putShort((short) 16).putInt(size).putInt(2).putInt(-1).putInt(-1).putInt(tag);
        b.putShort((short) 20).putShort((short) 20).putShort((short) attributes.length).putShort((short) 0).putShort((short) 0).putShort((short) 0);
        for (int[] a : attributes) b.putInt(a[0]).putInt(a[1]).putInt(a[2]).putShort((short) 8).put((byte) 0).put((byte) a[3]).putInt(a[4]);
        put(out, b);
    }

    private static void end(ByteArrayOutputStream out, int tag) {
        put(out, le(24).putShort((short) 0x103).putShort((short) 16).putInt(24).putInt(2).putInt(-1).putInt(-1).putInt(tag));
    }

    private static ByteBuffer le(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void put(ByteArrayOutputStream out, ByteBuffer b) {
        out.write(b.array(), 0, b.capacity());
    }

    private TestFiles() {}
}

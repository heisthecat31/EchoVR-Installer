package com.echovr.installer.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * evr-runtime-quest.zip: patch.json and the libraries it puts into the game (docs/QUEST-PARITY.md in EVR-Runtime).
 * Opening it checks everything that can be checked without the game's APK, so a bad kit is refused up front.
 */
public class PatchKit implements Closeable {
    public static final String PACKAGE = "com.readyatdawn.r15";
    private static final int MAX_JSON_BYTES = 16 * 1024 * 1024;

    /** A file that comes from the kit, new in the APK ("add") or in place of the one there ("replace"). */
    public static class FileItem {
        public final String path, sha256, from;

        FileItem(String path, String sha256, String from) {
            this.path = path;
            this.sha256 = sha256;
            this.from = from;
        }
    }

    public static class Run {
        public final long offset;
        public final byte[] before, after;

        Run(long offset, byte[] before, byte[] after) {
            this.offset = offset;
            this.before = before;
            this.after = after;
        }
    }

    /** Byte runs changed inside a file of the APK. Runs are sorted and don't overlap. */
    public static class BytePatch {
        public final String path;
        public final long size;
        public final Set<String> sha256Before;
        public final String sha256After;
        public final List<Run> runs;

        BytePatch(String path, long size, Set<String> before, String after, List<Run> runs) {
            this.path = path;
            this.size = size;
            this.sha256Before = before;
            this.sha256After = after;
            this.runs = runs;
        }
    }

    public static class Feature {
        public final String name;
        public final boolean required;

        public Feature(String name, boolean required) {
            this.name = name;
            this.required = required;
        }
    }

    public final String version, channel;
    public final Map<String, FileItem> add = new HashMap<>();
    public final Map<String, FileItem> replace = new HashMap<>();
    public final Map<String, BytePatch> bytes = new HashMap<>();
    public final List<String> addPermissions = new ArrayList<>();
    public final List<Feature> addFeatures = new ArrayList<>();
    private final ZipFile zip;

    private PatchKit(ZipFile zip, JSONObject json) throws JSONException, IOException {
        this.zip = zip;
        if (json.getInt("format") != 1) {
            throw new InstallException("This Echo VR release needs a newer installer. Update this installer, then try again.");
        }
        version = json.getString("version");
        channel = json.optString("channel", "");
        if (!PACKAGE.equals(json.getString("package"))) throw bad("it is for " + json.getString("package"));

        Set<String> paths = new HashSet<>();
        readFiles(json.optJSONArray("add"), add, paths);
        readFiles(json.optJSONArray("replace"), replace, paths);
        readBytes(json.optJSONArray("bytes"), paths);
        JSONObject manifest = json.optJSONObject("manifest");
        if (manifest != null) readManifest(manifest);
    }

    public static PatchKit open(File file) throws IOException {
        ZipFile zip;
        try {
            zip = new ZipFile(file);
        } catch (ZipException e) {
            throw new InstallException("The Echo VR release couldn't be opened. Try again.", e);
        }
        boolean ok = false;
        try {
            // Members are only ever read by name, never unpacked by it. Refuse odd names anyway.
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                ZipEntry entry = e.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) name = name.substring(0, name.length() - 1);
                if (!isSafePath(name)) throw bad("unsafe file name in it");
            }
            ZipEntry json = zip.getEntry("patch.json");
            if (json == null) throw bad("patch.json is missing");
            PatchKit kit = new PatchKit(zip, new JSONObject(readText(zip.getInputStream(json))));
            ok = true;
            return kit;
        } catch (JSONException e) {
            throw new InstallException("The Echo VR release is damaged (patch.json). Nothing was changed.", e);
        } finally {
            if (!ok) zip.close();
        }
    }

    /** Reads every library once and compares it with patch.json. */
    public void verifyFiles(CancelToken token) throws IOException {
        List<FileItem> all = new ArrayList<>(add.values());
        all.addAll(replace.values());
        byte[] buffer = new byte[65536];
        for (FileItem item : all) {
            MessageDigest digest = Hashes.sha256();
            try (InputStream in = open(item)) {
                int n;
                while ((n = in.read(buffer)) != -1) {
                    token.check();
                    digest.update(buffer, 0, n);
                }
            }
            if (!Hashes.hex(digest.digest()).equals(item.sha256)) throw bad("wrong checksum: " + item.from);
        }
    }

    public InputStream open(FileItem item) throws IOException {
        ZipEntry entry = zip.getEntry(item.from);
        if (entry == null) throw bad("missing file: " + item.from);
        return zip.getInputStream(entry);
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }

    private void readFiles(JSONArray array, Map<String, FileItem> into, Set<String> paths) throws JSONException, IOException {
        for (int i = 0; array != null && i < array.length(); i++) {
            JSONObject o = array.getJSONObject(i);
            String path = apkPath(o.getString("path"), paths);
            String from = o.getString("from");
            String sha = o.getString("sha256");
            if (!Hashes.isSha256(sha)) throw bad("bad checksum for " + path);
            ZipEntry entry = isSafePath(from) ? zip.getEntry(from) : null;
            if (entry == null || entry.isDirectory()) throw bad("missing file: " + from);
            into.put(path, new FileItem(path, sha, from));
        }
    }

    private void readBytes(JSONArray array, Set<String> paths) throws JSONException, IOException {
        for (int i = 0; array != null && i < array.length(); i++) {
            JSONObject o = array.getJSONObject(i);
            String path = apkPath(o.getString("path"), paths);
            long size = o.getLong("size");
            Set<String> before = new HashSet<>();
            JSONArray hashes = o.getJSONArray("sha256_before");
            for (int k = 0; k < hashes.length(); k++) {
                if (!Hashes.isSha256(hashes.getString(k))) throw bad("bad checksum for " + path);
                before.add(hashes.getString(k));
            }
            String after = o.getString("sha256_after");
            if (before.isEmpty() || !Hashes.isSha256(after)) throw bad("bad checksum for " + path);

            List<Run> runs = new ArrayList<>();
            JSONArray list = o.getJSONArray("runs");
            for (int k = 0; k < list.length(); k++) {
                JSONObject r = list.getJSONObject(k);
                byte[] old = Hashes.unhex(r.getString("old")), now = Hashes.unhex(r.getString("new"));
                if (old == null || now == null || old.length == 0 || old.length != now.length) throw bad("bad byte run in " + path);
                runs.add(new Run(r.getLong("offset"), old, now));
            }
            Collections.sort(runs, (a, b) -> Long.compare(a.offset, b.offset));
            long end = 0;
            for (Run r : runs) {
                if (r.offset < end || r.offset > size - r.before.length) throw bad("bad byte run in " + path);
                end = r.offset + r.before.length;
            }
            bytes.put(path, new BytePatch(path, size, before, after, runs));
        }
    }

    private void readManifest(JSONObject manifest) throws JSONException, IOException {
        JSONArray permissions = manifest.optJSONArray("add_permissions");
        for (int i = 0; permissions != null && i < permissions.length(); i++) {
            addPermissions.add(manifestName(permissions.getString(i)));
        }
        // A feature is its name, or {"name", "required"}. Not required unless it says so.
        JSONArray features = manifest.optJSONArray("add_features");
        for (int i = 0; features != null && i < features.length(); i++) {
            JSONObject o = features.optJSONObject(i);
            addFeatures.add(o == null ? new Feature(manifestName(features.getString(i)), false)
                    : new Feature(manifestName(o.getString("name")), o.optBoolean("required", false)));
        }
    }

    private static String manifestName(String name) throws InstallException {
        if (!name.matches("[A-Za-z0-9_.]{1,200}")) throw bad("bad name in its manifest changes");
        return name;
    }

    /** A path inside the APK that the kit may touch, listed once only. */
    private static String apkPath(String path, Set<String> seen) throws InstallException {
        if (!isSafePath(path) || path.startsWith("META-INF/") || path.equals("AndroidManifest.xml")) {
            throw bad("it may not change " + path);
        }
        if (!seen.add(path)) throw bad(path + " is listed twice");
        return path;
    }

    static boolean isSafePath(String path) {
        if (path.isEmpty() || path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0 || path.indexOf('\0') >= 0) return false;
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        }
        return true;
    }

    private static String readText(InputStream in) throws IOException {
        try (InputStream closing = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[65536];
            int n;
            while ((n = closing.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                if (out.size() > MAX_JSON_BYTES) throw bad("patch.json is too big");
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static InstallException bad(String why) {
        return new InstallException("The Echo VR release can't be used: " + why + ". Nothing was changed.");
    }
}

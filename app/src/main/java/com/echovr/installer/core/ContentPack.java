package com.echovr.installer.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Calendar;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.Locale;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The packs of the CDN put where the game keeps its own downloads (EVR-Runtime, runtime/quest/features/cdn/cdn_store_quest.h):
 * EVR/cdn/packs/&lt;sha256&gt;/ and a line in EVR/cdn/cdn.json. The game then has it from its first start on and doesn't
 * download it again. It checks the list against the CDN itself, so a pack that is out of date is replaced as usual.
 */
public class ContentPack {
    /** What a content pack (content-&lt;id&gt;.zip) and a posters or cosmetics pack say about themselves. */
    private static final String INDEX = "pack.json", ASSET_INDEX = "evr_cdn.json";

    /**
     * The lobby's script. Echo Combat's copy loads the lobby's Combat section, the game's own does not. "Remove Lobby Combat"
     * leaves out this one and nothing else (cdn_store_quest.cpp, kLobbyScript).
     */
    private static final String LIBRARIES = "lib/arm64-v8a/", LOBBY_SCRIPT = "libf808c072bb49da47.so";

    private final File cdnDir;

    /** @param filesDir Android/media/com.readyatdawn.r15/files */
    public ContentPack(File filesDir) {
        cdnDir = new File(filesDir, "EVR/cdn");
    }

    public boolean isInstalled(String sha256) {
        return new File(packDir(sha256), INDEX).isFile() || new File(packDir(sha256), ASSET_INDEX).isFile();
    }

    /** Whether the game has this pack, in any version: it is listed and its files are there. */
    public boolean has(String path) {
        try (InputStream in = new FileInputStream(new File(cdnDir, "cdn.json"))) {
            JSONObject packs = new JSONObject(text(in)).optJSONObject("packs");
            String sha256 = packs == null ? "" : packs.optString(path);
            return sha256.matches("[0-9a-f]{64}") && isInstalled(sha256);
        } catch (IOException | JSONException e) {
            return false;
        }
    }

    private File packDir(String sha256) {
        return new File(cdnDir, "packs/" + sha256);
    }

    /** @param zip checked against sha256 already  @param path its path on the CDN  @param folder the channel's */
    public void unpack(File zip, String path, String sha256, String folder, CancelToken token, GameData.Progress progress) throws IOException {
        File dir = packDir(sha256), tmp = new File(dir.getPath() + ".tmp");
        delete(tmp);
        try {
            if (!tmp.mkdirs()) throw new IOException("no folder");
            try (ZipFile in = new ZipFile(zip)) {
                checkIndex(in, contentId(path));
                unpackAll(in, tmp, token, progress);
            }
            delete(dir); // also a whole one: its files may be damaged
            if (!tmp.renameTo(dir)) throw new IOException("not renamed");
            list(path, sha256, folder, token);
        } finally {
            delete(tmp);
        }
    }

    /** "combat" for quest/dev/content-combat.zip; empty for posters and cosmetics. */
    private static String contentId(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return name.startsWith("content-") && name.endsWith(".zip") ? name.substring(8, name.length() - 4) : "";
    }

    private static void checkIndex(ZipFile in, String id) throws IOException {
        String name = id.isEmpty() ? ASSET_INDEX : INDEX;
        ZipEntry index = in.getEntry(name);
        if (index == null) throw new IOException("no " + name);
        if (id.isEmpty()) return;
        try (InputStream from = in.getInputStream(index)) {
            if (!id.equals(new JSONObject(text(from)).getString("id"))) throw new IOException("another pack");
        } catch (JSONException e) {
            throw new IOException(INDEX, e);
        }
    }

    private static void unpackAll(ZipFile in, File to, CancelToken token, GameData.Progress progress) throws IOException {
        String root = to.getCanonicalPath() + File.separator;
        long total = 0, done = 0;
        for (Enumeration<? extends ZipEntry> e = in.entries(); e.hasMoreElements(); ) {
            ZipEntry entry = e.nextElement();
            if (!new File(to, entry.getName()).getCanonicalPath().startsWith(root)) throw new IOException("a file that belongs somewhere else");
            total += Math.max(0, entry.getSize());
        }
        byte[] buffer = new byte[65536];
        for (Enumeration<? extends ZipEntry> e = in.entries(); e.hasMoreElements(); ) {
            ZipEntry entry = e.nextElement();
            if (entry.isDirectory()) continue;
            File out = new File(to, entry.getName()), dir = out.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no folder");
            try (InputStream from = in.getInputStream(entry); FileOutputStream file = new FileOutputStream(out)) {
                int n;
                while ((n = from.read(buffer)) != -1) {
                    token.check();
                    file.write(buffer, 0, n);
                    done += n;
                    progress.onProgress(done, total);
                }
                file.getFD().sync();
            }
        }
    }

    /** cdn.json: "wanted" and "packs" (path to sha256), and "in_use", which the loader reads before anything else. */
    private void list(String path, String sha256, String folder, CancelToken token) throws IOException {
        File file = new File(cdnDir, "cdn.json"), tmp = new File(cdnDir, "cdn.json.installer");
        JSONObject state;
        try (InputStream in = new FileInputStream(file)) {
            state = new JSONObject(text(in));
        } catch (IOException | JSONException e) {
            state = new JSONObject(); // none yet, or damaged: the game makes it anew too
        }
        try {
            JSONObject packs = object(state, "packs"), wanted = object(state, "wanted");
            packs.put(path, sha256);
            wanted.put(path, sha256);
            // After a change of the channel its packs replace the other one's; the game removes the files
            dropOthers(packs, folder);
            dropOthers(wanted, folder);
            JSONArray inUse = inUse(packs, token);
            state.put("in_use", inUse);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(state.toString(1).getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
        } catch (JSONException e) {
            throw new IOException("cdn.json", e);
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void dropOthers(JSONObject packs, String folder) {
        for (Iterator<String> it = packs.keys(); it.hasNext(); ) if (!it.next().startsWith(folder)) it.remove();
    }

    /** The content packs that are on disk, in season and not turned off by the player, as the game orders them (cdn_store_quest.cpp, ListInUse). */
    private JSONArray inUse(JSONObject packs, CancelToken token) throws IOException, JSONException {
        Calendar now = Calendar.getInstance();
        int today = (now.get(Calendar.MONTH) + 1) * 100 + now.get(Calendar.DAY_OF_MONTH);
        TreeMap<String, JSONObject> lines = new TreeMap<>();
        for (Iterator<String> it = packs.keys(); it.hasNext(); ) {
            String path = it.next(), sha256 = packs.optString(path), id = contentId(path);
            File index = new File(packDir(sha256), INDEX);
            if (id.isEmpty() || !Hashes.isSha256(sha256) || !index.isFile() || turnedOff(id)) continue;
            JSONObject pack;
            try (InputStream in = new FileInputStream(index)) {
                pack = new JSONObject(text(in));
            } catch (JSONException e) {
                continue;
            }
            if (!inSeason(pack.optJSONObject("season"), today)) continue;
            // The Christmas pack lies over every other one
            int order = id.equals("xmas") ? 1 << 30 : pack.optInt("order");
            JSONObject line = new JSONObject().put("sha256", sha256).put("pack_json_sha256", Hashes.sha256(index, token));
            if (id.equals("combat") && isOff("evr-settings.json", "combat")) line.put("part", "no_lobby").put("only", allButTheLobby(pack));
            lines.put(String.format(Locale.ROOT, "%010d %s", order, path), line);
        }
        JSONArray result = new JSONArray();
        for (JSONObject line : lines.descendingMap().values()) result.put(line);
        return result;
    }

    /** The libraries of Echo Combat without the lobby's Combat section; its terminals and effects stay. */
    private static JSONArray allButTheLobby(JSONObject pack) {
        JSONObject files = pack.optJSONObject("files");
        TreeSet<String> names = new TreeSet<>();
        if (files != null) for (Iterator<String> it = files.keys(); it.hasNext(); ) {
            String name = it.next();
            if (name.startsWith(LIBRARIES) && !name.endsWith("/" + LOBBY_SCRIPT)) names.add(name.substring(LIBRARIES.length()));
        }
        return new JSONArray(names);
    }

    /** Off as a whole: only config.json says that. "combat" in evr-settings.json is the game's "Remove Lobby Combat". */
    private boolean turnedOff(String id) {
        if (id.equals("combat")) return isOff("config.json", "combat");
        return id.equals("xmas") && (isOff("evr-settings.json", "maps") || isOff("config.json", "maps"));
    }

    private boolean isOff(String file, String key) {
        try (InputStream in = new FileInputStream(new File(cdnDir.getParentFile(), file))) {
            return Boolean.FALSE.equals(new JSONObject(text(in)).opt(key));
        } catch (IOException | JSONException e) {
            return false; // not there or not readable: on, as in the game
        }
    }

    /** {"from": "12-01", "to": "01-07"}, both included; none: always. */
    static boolean inSeason(JSONObject season, int today) {
        if (season == null) return true;
        try {
            int from = Integer.parseInt(season.optString("from").replace("-", "")), to = Integer.parseInt(season.optString("to").replace("-", ""));
            return from <= to ? today >= from && today <= to : today >= from || today <= to;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static JSONObject object(JSONObject in, String key) throws JSONException {
        if (in.optJSONObject(key) == null) in.put(key, new JSONObject());
        return in.getJSONObject(key);
    }

    private static String text(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }
}

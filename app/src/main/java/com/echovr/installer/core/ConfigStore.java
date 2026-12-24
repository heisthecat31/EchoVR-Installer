package com.echovr.installer.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Echo's configs on this headset: config.json, which the game runs on, and the saved ones to switch to. The saved ones are
 * in the form the /echo-config Discord command keeps them in (EVR-Runtime: menu/config_list.h), and the game's CHANGE
 * CONFIG lists them together with those. The rules for names and configs are that command's too.
 *
 * A config can hold the player's login: nothing here logs one or puts it into a message.
 */
public final class ConfigStore {
    public static final int MAX_CONFIGS = 4, MAX_NAME = 24, MAX_CHARS = 16000;
    private static final String[] HOSTS = {"configservice_host", "loginservice_host", "matchingservice_host",
            "transactionservice_host", "serverdb_host", "apiservice_host"}; // the first two are needed

    public static final class Entry {
        public final String name, server;
        /** The game runs on it. */
        public final boolean active;

        Entry(String name, String server, boolean active) {
            this.name = name;
            this.server = server;
            this.active = active;
        }
    }

    public static final class State {
        public final List<Entry> saved = new ArrayList<>();
        /** What config.json connects to; null when there is none (the game then writes its default at the next start). */
        public String runningServer;
        /** Whether config.json is one of the saved ones. */
        public boolean runningSaved;
    }

    private final File config, added;

    /** @param dir the game's media folder: both files are in it */
    public ConfigStore(File dir) {
        config = new File(dir, "config.json");
        added = new File(dir, "evr-configs-added.json");
    }

    public synchronized State read() throws IOException {
        State state = new State();
        String text = read(config);
        JSONObject running = parse(text);
        if (text != null) state.runningServer = running == null ? "" : server(running);
        for (JSONObject c : saved()) {
            boolean active = running != null && same(running, parse(c.optString("config")));
            state.runningSaved |= active;
            state.saved.add(new Entry(c.optString("name"), c.optString("server"), active));
        }
        return state;
    }

    /** Saves a config; one of the same name (case ignored) is replaced. Returns the name it got. */
    public synchronized String save(String name, String text) throws IOException {
        String clean = cleanName(name);
        if (clean.isEmpty()) throw new InstallException("The name needs at least one letter or number.");
        JSONObject checked = check(text);
        List<JSONObject> list = saved();
        int at = find(list, clean);
        if (at < 0 && list.size() >= MAX_CONFIGS) {
            throw new InstallException("You already have " + MAX_CONFIGS + " configs. Remove one first, or use the name of the one to replace.");
        }
        JSONObject entry = entry(clean, checked, plain(checked));
        if (at < 0) list.add(entry);
        else list.set(at, entry);
        writeSaved(list);
        return clean;
    }

    /** Puts a saved config into config.json. The one that was there is kept in the list if it isn't there yet. */
    public synchronized void use(String name) throws IOException {
        List<JSONObject> list = saved();
        int at = find(list, name);
        if (at < 0) throw new InstallException("That config isn't there any more.");
        String text = list.get(at).optString("config");
        keepRunning(list);
        write(config, text);
    }

    /** No config.json: the game writes its default one at the next start. */
    public synchronized void useDefault() throws IOException {
        keepRunning(saved());
        if (config.exists() && !config.delete()) throw notSaved(null);
    }

    /** Takes it off the list. config.json stays as it is, also when it is the same config. */
    public synchronized void remove(String name) throws IOException {
        List<JSONObject> list = saved();
        int at = find(list, name);
        if (at < 0) return;
        list.remove(at);
        writeSaved(list);
    }

    /** A name to offer for a config: its file's name, or its server for a plain config.json and pasted text. */
    public static String suggestName(String fileName, String text) {
        String name = fileName == null ? "" : cleanName(fileName.replaceAll("(?i)\\.(json|txt)$", ""));
        if (!name.isEmpty() && !name.toLowerCase(Locale.ROOT).matches("config[ _.()0-9-]*")) return name;
        JSONObject doc = parse(text);
        return doc == null ? "" : cleanName(server(doc));
    }

    /** The name as the game shows it: printable ASCII, spaces folded, at most MAX_NAME. */
    static String cleanName(String name) {
        String clean = name.trim().replaceAll("[^\\x20-\\x7e]", "").replaceAll(" +", " ").trim();
        return clean.length() > MAX_NAME ? clean.substring(0, MAX_NAME).trim() : clean;
    }

    private static JSONObject check(String text) throws InstallException {
        if (text == null || text.trim().isEmpty()) throw new InstallException("The config is empty.");
        if (text.length() > MAX_CHARS) throw new InstallException("This is too long for a config.json.");
        JSONObject doc = parse(text);
        if (doc == null) throw new InstallException("This isn't valid JSON. It has to be the whole config.json.");
        for (int i = 0; i < HOSTS.length; i++) {
            Object value = doc.opt(HOSTS[i]);
            if (value == null && i >= 2) continue;
            if (value == null || value.toString().trim().isEmpty()) throw new InstallException("The config has no " + HOSTS[i] + ".");
            if (!(value instanceof String) || !((String) value).trim().matches("(?i)(ws|wss|http|https)://.*") || host((String) value).isEmpty()) {
                throw new InstallException(HOSTS[i] + " is not a ws, wss, http or https address.");
            }
        }
        return doc;
    }

    /** host:port of the config service, never the login that can be in the address. */
    private static String server(JSONObject doc) {
        Object url = doc.opt(HOSTS[0]);
        return url instanceof String ? host((String) url) : "";
    }

    private static String host(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) return "";
        String host = url.substring(scheme + 3).trim().split("[/?#]", 2)[0];
        return host.substring(host.lastIndexOf('@') + 1);
    }

    /** Null when it is no JSON object, or more than one thing. */
    private static JSONObject parse(String text) {
        if (text == null) return null;
        try {
            JSONTokener in = new JSONTokener(text.startsWith("\ufeff") ? text.substring(1) : text);
            Object value = in.nextValue();
            return value instanceof JSONObject && in.nextClean() == 0 ? (JSONObject) value : null;
        } catch (JSONException | StackOverflowError e) {
            return null;
        }
    }

    /** Strict JSON whatever the player's text was like; Android writes every "/" as "\/", which the game needn't know. */
    private static String plain(JSONObject doc) {
        return doc.toString().replace("\\/", "/");
    }

    static boolean same(Object a, Object b) {
        if (a instanceof JSONObject && b instanceof JSONObject) {
            JSONObject x = (JSONObject) a, y = (JSONObject) b;
            if (x.length() != y.length()) return false;
            for (Iterator<String> keys = x.keys(); keys.hasNext(); ) {
                String key = keys.next();
                if (!same(x.opt(key), y.opt(key))) return false;
            }
            return true;
        }
        if (a instanceof JSONArray && b instanceof JSONArray) {
            JSONArray x = (JSONArray) a, y = (JSONArray) b;
            if (x.length() != y.length()) return false;
            for (int i = 0; i < x.length(); i++) {
                if (!same(x.opt(i), y.opt(i))) return false;
            }
            return true;
        }
        if (a instanceof Number && b instanceof Number) return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        return a != null && a.equals(b);
    }

    private void keepRunning(List<JSONObject> list) throws IOException {
        String text = read(config);
        if (text == null) return;
        JSONObject running = parse(text);
        if (running == null) { // the game can't run on it either, but it may be the player's only copy
            write(new File(config.getPath() + ".old"), text);
            return;
        }
        for (JSONObject c : list) {
            if (same(running, parse(c.optString("config")))) return;
        }
        String server = server(running), base = server.isEmpty() ? "Previous" : cleanName(server), name = base;
        for (int n = 2; find(list, name) >= 0; n++) {
            name = base.substring(0, Math.min(base.length(), MAX_NAME - 3)) + " " + n;
        }
        list.add(entry(name, running, plain(running)));
        writeSaved(list); // over MAX_CONFIGS too: never lose one
    }

    private static JSONObject entry(String name, JSONObject doc, String text) {
        try {
            return new JSONObject().put("name", name).put("server", server(doc))
                    .put("saved", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()).put("config", text);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int find(List<JSONObject> list, String name) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).optString("name").equalsIgnoreCase(name)) return i;
        }
        return -1;
    }

    private List<JSONObject> saved() throws IOException {
        List<JSONObject> list = new ArrayList<>();
        JSONObject doc = parse(read(added));
        JSONArray configs = doc == null ? null : doc.optJSONArray("configs");
        for (int i = 0; configs != null && i < configs.length(); i++) {
            JSONObject c = configs.optJSONObject(i);
            if (c != null && !c.optString("name").isEmpty() && !c.optString("config").isEmpty()) list.add(c);
        }
        return list;
    }

    private void writeSaved(List<JSONObject> list) throws IOException {
        try {
            write(added, plain(new JSONObject().put("configs", new JSONArray(list))));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Null when there is no such file. */
    private static String read(File file) throws IOException {
        if (!file.exists()) return null;
        try (InputStream in = new FileInputStream(file)) {
            return readText(in, 1 << 20);
        } catch (InstallException e) {
            throw e;
        } catch (IOException e) {
            throw new InstallException("The configs couldn't be read. Try again.", e);
        }
    }

    public static String readText(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) != -1; ) {
            out.write(buffer, 0, n);
            if (out.size() > maxBytes) throw new InstallException("This is too long for a config.json.");
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Never leaves half a file: the game may be reading it. */
    private static void write(File file, String text) throws IOException {
        File dir = file.getParentFile(), part = new File(file.getPath() + ".part");
        if (!dir.isDirectory() && !dir.mkdirs()) throw notSaved(null);
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            part.delete();
            throw notSaved(e);
        }
        try {
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            part.delete();
            throw notSaved(e);
        }
    }

    private static InstallException notSaved(IOException cause) {
        return new InstallException("The config couldn't be saved. Check the headset's free space, then try again.", cause);
    }
}

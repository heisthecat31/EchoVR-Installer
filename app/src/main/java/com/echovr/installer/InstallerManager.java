package com.echovr.installer;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.util.Log;

import com.echovr.installer.core.ApkPatcher;
import com.echovr.installer.core.ApkSigning;
import com.echovr.installer.core.CancelToken;
import com.echovr.installer.core.CdnManifest;
import com.echovr.installer.core.ConfigStore;
import com.echovr.installer.core.ContentPack;
import com.echovr.installer.core.DownloadSizes;
import com.echovr.installer.core.Downloader;
import com.echovr.installer.core.GameData;
import com.echovr.installer.core.Hashes;
import com.echovr.installer.core.InstallException;
import com.echovr.installer.core.PatchKit;
import com.echovr.installer.core.ReleaseManifest;
import com.echovr.installer.core.SideDownload;
import com.echovr.installer.core.SigningKey;
import com.echovr.installer.core.Sources;
import com.echovr.installer.core.SpacePlan;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Set;
import java.util.Map;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.Collection;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class InstallerManager {

    public interface Listener {
        void onProgress(int progress, String message);
        void onSuccess(String message);
        void onError(String message);
        void onTaskStarted();
        void onTaskFinished();
        void onUpdateAvailable(String version, String notes, String downloadUrl, String sha256);
        void onUpdateNotAvailable();
        /** The Echo VR on this headset has another signer. @param otherAccount it's only there for another account */
        void onUninstallNeeded(boolean otherAccount);
        /** Android's install dialog is open; takeFinishedInstall() says when it's done. */
        void onInstallerOpened();
        /** @param contentProblem null, or why not all of the content is there */
        void onGameReady(String contentProblem);
    }

    private static final String TAG = "InstallerManager";
    private static final String GITHUB_RELEASES_URL = "https://api.github.com/repos/heisthecat31/EchoVR-Installer/releases/latest";
    private static final File GAME_FILES_DIR = new File(Environment.getExternalStorageDirectory(), "Android/media/" + InstalledGame.PACKAGE + "/files");
    /** Outside every app's own folder, so uninstalling this app or the game leaves it alone. */
    private static final File KEY_FILE = new File(Environment.getExternalStorageDirectory(), "EchoVRInstaller/echo-vr-signing-key.pem");

    private final Context context;
    private final Listener listener;
    private final ExecutorService executorService = Executors.newSingleThreadExecutor();
    private final ExecutorService stateExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean stateWaiting = new AtomicBoolean();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Sources sources = new Sources(BuildConfig.TEST_HOST, BuildConfig.TEST_KEY);
    private final GameData gameData = new GameData(GAME_FILES_DIR);
    private final ContentPack contentPack = new ContentPack(GAME_FILES_DIR);
    private final ConfigStore configStore = new ConfigStore(GAME_FILES_DIR.getParentFile());
    private volatile CancelToken currentToken;
    private volatile long waitingSince; // when Android's install dialog was opened, 0 for not waiting
    private String ownSigner;
    private long ownSignerModified;

    public InstallerManager(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    // --- Installing the game: original APK + kit -> patched, signed, installed; then the game data ---


    private interface Step {
        void run(CancelToken token) throws Exception;
    }

    /** Runs a step in the background with its own cancel token; a failure ends up in listener.onError. */
    private void start(String title, String failed, Step step) {
        CancelToken token = new CancelToken();
        currentToken = token;
        post(token, () -> {
            listener.onTaskStarted();
            listener.onProgress(-1, title);
        });
        executorService.execute(() -> {
            try {
                step.run(token);
                token.check();
            } catch (CancelToken.CancelledException e) {
                Log.i(TAG, "Cancelled");
            } catch (InstallException e) {
                Log.w(TAG, failed + ": " + e.getMessage() + (e.getCause() != null ? " (" + e.getCause() + ")" : ""));
                fail(token, e.getMessage());
            } catch (Throwable e) { // an OutOfMemoryError too: the player has to see that it stopped
                Log.e(TAG, failed + ": " + e.getClass().getName());
                fail(token, failed + " (" + e.getClass().getSimpleName() + "). Try again.");
            }
        });
    }

    private void fail(CancelToken token, String message) {
        post(token, () -> {
            listener.onTaskFinished();
            listener.onError(message);
        });
    }

    /** Posts to the main thread, unless the task is cancelled by the time it gets there. */
    private void post(CancelToken token, Runnable action) {
        mainHandler.post(() -> {
            if (!token.isCancelled()) action.run();
        });
    }

    public void cancelCurrentTask() {
        CancelToken token = currentToken;
        if (token != null) token.cancel();
        mainHandler.post(listener::onTaskFinished);
    }

    /** The certificate hash of this headset's key, or null when it has no usable key. */
    private synchronized String ownSigner() throws IOException {
        long modified = KEY_FILE.lastModified();
        if (modified == 0) return null;
        if (modified != ownSignerModified) {
            SigningKey key = SigningKey.load(KEY_FILE);
            ownSigner = key == null ? null : key.certificateSha256();
            ownSignerModified = modified;
        }
        return ownSigner;
    }

    private boolean cannotInstallOver() throws IOException {
        String signer = InstalledGame.signerSha256(context);
        return signer != null && !signer.equals(ownSigner());
    }

    /** Whether the installed game can't be installed over: an older installer's build, or this headset's key is gone. */
    public boolean hasForeignGame() {
        try {
            return hasStorageAccess() && cannotInstallOver();
        } catch (IOException e) {
            return false; // the key is there but unreadable; installing will say so
        }
    }

    private static boolean hasStorageAccess() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager();
    }

    private static void needStorageAccess() throws InstallException {
        if (!hasStorageAccess()) throw new InstallException("The installer needs the storage permission first. Close and open it again to grant it.");
    }

    /** The whole install. Everything already downloaded is checked and used again, so tapping again continues. */
    public void installGame() {
        start("Checking...", "The install failed", token -> {
            needStorageAccess();
            if (cannotInstallOver()) {
                boolean otherAccount = InstalledGame.lastUpdateTime(context) < 0;
                post(token, () -> {
                    listener.onTaskFinished();
                    listener.onUninstallNeeded(otherAccount);
                });
                return;
            }
            deleteOldInstallerDownloads();
            boolean beta = Channel.isBeta(context);
            Downloader downloader = new Downloader(token);

            // Ask for everything small first, so a missing piece is known before a long download
            CdnManifest manifest = fetchCdnManifest(downloader);
            String storeSha = manifest.sha256(Sources.STORE_APK), dataSha = manifest.sha256(Sources.DATA_ZIP);
            if (storeSha == null) throw storeApkMissing();
            if (dataSha == null) throw new InstallException("The game data isn't on the download server at the moment. Try again later.");
            ReleaseManifest release = fetchRelease(downloader, beta);
            String kitSha = release.kitSha256;

            File store = new File(dir("base"), "echostore-" + storeSha.substring(0, 16) + ".apk");
            File kitFile = new File(dir("kit"), "evr-runtime-quest-" + kitSha.substring(0, 16) + ".zip");
            File dataZip = dataZip(dataSha);
            deleteOthers(store);
            deleteOthers(kitFile);
            deleteOthers(dataZip);
            SpacePlan.check(SpacePlan.needed(true, !gameData.isInstalled(dataSha),
                    Downloader.bytesOnDisk(store) + Downloader.bytesOnDisk(kitFile), Downloader.bytesOnDisk(dataZip)), freeBytes());

            try {
                downloader.download(sources.cdn(Sources.STORE_APK), store, storeSha, byteProgress(token, "Downloading Echo VR"));
            } catch (Downloader.HttpException e) {
                throw e.isMissing() ? storeApkMissing() : e;
            }
            downloader.download(release.kitUrl, kitFile, kitSha, byteProgress(token, "Downloading the game update"));

            File work = dir("work"), unsigned = new File(work, "unsigned.apk"), signed = new File(work, "echo-vr.apk");
            SigningKey key;
            try (PatchKit kit = PatchKit.open(kitFile)) {
                Log.i(TAG, "Patching with " + kit.version + " " + kit.channel);
                signed.delete();
                ApkPatcher.patch(store, kit, unsigned, token, percent -> post(token, () -> listener.onProgress(percent, "Preparing Echo VR\nPutting the update in")));
                token.check();
                post(token, () -> listener.onProgress(-1, "Preparing Echo VR\nSigning it for this headset"));
                key = SigningKey.loadOrCreate(KEY_FILE);
                ApkSigning.sign(unsigned, signed, key);
            } finally {
                unsigned.delete();
            }
            if (!InstalledGame.isGame(context, signed.getPath(), key.certificateSha256())) {
                signed.delete();
                throw new InstallException("Android can't read the patched game. Nothing was installed.");
            }
            post(token, () -> {
                listener.onTaskFinished();
                waitingSince = System.currentTimeMillis();
                launchApkInstaller(signed);
                listener.onInstallerOpened();
            });
        });
    }

    /** What is on the headset. */
    public static final class State {
        public final boolean installed, foreign, ready, installFinished;

        State(boolean installed, boolean foreign, boolean ready, boolean installFinished) {
            this.installed = installed;
            this.foreign = foreign;
            this.ready = ready;
            this.installFinished = installFinished;
        }
    }

    /**
     * Reads the state and hands it over on the main thread. Reading asks the package manager, lists files and may load
     * the key: with a busy storage that takes seconds, too long for the main thread. While one read waits for its turn,
     * a second request adds nothing.
     */
    public void readState(java.util.function.Consumer<State> done) {
        if (stateExecutor.isShutdown() || !stateWaiting.compareAndSet(false, true)) return;
        stateExecutor.execute(() -> {
            stateWaiting.set(false);
            long updated = InstalledGame.lastUpdateTime(context), since = waitingSince;
            boolean installed = updated >= 0, foreign = installed && hasForeignGame();
            State state = new State(installed, foreign, verifyDataInstallation(), since != 0 && updated >= since && !foreign);
            mainHandler.post(() -> done.accept(state));
        });
    }

    /** Main thread. True once, when the install that this app opened is done: time for the game data. */
    public boolean takeFinishedInstall(State state) {
        if (!state.installFinished || waitingSince == 0) return false;
        waitingSince = 0;
        return true;
    }

    /** Puts the channel picked in Settings where the game reads it. */
    public void tellGameTheChannel() {
        if (!stateExecutor.isShutdown()) stateExecutor.execute(() -> Channel.tellGame(context, GAME_FILES_DIR));
    }

    public interface ConfigChange {
        void run(ConfigStore store) throws IOException;
    }

    /**
     * Changes the game's configs, or only reads them.
     * @param done main thread: the configs, and null or what went wrong
     */
    public void configs(ConfigChange change, java.util.function.BiConsumer<ConfigStore.State, String> done) {
        if (stateExecutor.isShutdown()) return;
        stateExecutor.execute(() -> {
            ConfigStore.State now = new ConfigStore.State();
            String problem = null;
            try {
                needStorageAccess();
                change.run(configStore);
            } catch (InstallException e) {
                problem = e.getMessage();
            } catch (IOException | RuntimeException e) {
                problem = "The configs couldn't be changed. Try again.";
                Log.w(TAG, "Configs: " + e.getClass().getName()); // its message could hold a part of a config
            }
            try {
                now = configStore.read();
            } catch (IOException | RuntimeException e) {
                if (problem == null) problem = "The configs couldn't be read. Try again.";
            }
            ConfigStore.State state = now;
            String message = problem;
            mainHandler.post(() -> done.accept(state, message));
        });
    }

    /** What an install downloads. Main thread, and called back there once the servers have answered. */
    public void readDownloadSizes(java.util.function.Consumer<DownloadSizes> done) {
        boolean beta = Channel.isBeta(context);
        new Thread(() -> {
            DownloadSizes sizes = DownloadSizes.ask(new Downloader(new CancelToken()), sources, beta, contentPack);
            mainHandler.post(() -> {
                if (Channel.isBeta(context) == beta) done.accept(sizes);
            });
        }).start();
    }

    /** @param again download and unpack even when it's all there */
    public void installGameData(boolean again) {
        start("Checking the game data...", "The game data couldn't be installed", token -> {
            needStorageAccess();
            // Android has its own copy of the game by now
            new File(dir("work"), "echo-vr.apk").delete();
            Downloader downloader = new Downloader(token);
            CdnManifest manifest = fetchCdnManifest(downloader);
            String sha = manifest.sha256(Sources.DATA_ZIP);
            if (sha == null) throw new InstallException("The game data isn't on the download server at the moment. Try again later.");
            boolean needData = again || !gameData.isInstalled(sha);
            File zip = dataZip(sha);
            deleteOthers(zip);
            if (needData) SpacePlan.check(SpacePlan.needed(false, true, 0, Downloader.bytesOnDisk(zip)), freeBytes());

            // Everything else of the picked channel beside it. Without a pack (no room, no luck) the player is told; the
            // game downloads it later itself.
            String packProblem = null, folder = Sources.packs(Channel.isBeta(context));
            Map<String, String> packs = manifest.packs(folder);
            packs.entrySet().removeIf(pack -> !again && contentPack.isInstalled(pack.getValue()) && contentPack.has(pack.getKey()));
            File packDir = dir("packs");
            deleteDirectory(context.getExternalFilesDir("combat")); // up to 6.2
            Map<String, File> packZips = new LinkedHashMap<>();
            List<SideDownload.Item> items = new ArrayList<>();
            long packBytes = 0, havePacks = 0;
            for (Map.Entry<String, String> pack : packs.entrySet()) {
                File file = new File(packDir, pack.getValue() + ".zip");
                long size = Math.max(0, downloader.size(sources.cdn(pack.getKey())));
                packZips.put(pack.getKey(), file);
                items.add(new SideDownload.Item(sources.cdn(pack.getKey()), file, pack.getValue(), size));
                packBytes += size;
                havePacks += Downloader.bytesOnDisk(file);
            }
            deleteOthers(packDir, packs.values());
            if (!items.isEmpty() && freeBytes() < SpacePlan.neededWithPacks(needData, needData ? Downloader.bytesOnDisk(zip) : 0, packBytes, havePacks)) {
                packProblem = "There isn't enough free space.";
                items.clear();
            }
            SideDownload side = null;
            if (!items.isEmpty()) {
                side = new SideDownload(token, items, byteProgress(token, needData ? "Downloading game data and content" : "Downloading content"));
            }
            if (needData) {
                try {
                    downloader.download(sources.cdn(Sources.DATA_ZIP), zip, sha, side != null ? side::mainMoved : byteProgress(token, "Downloading game data"));
                } catch (IOException | RuntimeException e) {
                    if (side != null) side.cancel();
                    throw e;
                }
            }
            Set<File> ready = side == null ? Collections.emptySet() : side.await();
            token.check();
            if (needData) {
                gameData.unpack(zip, sha, token, byteProgress(token, "Unpacking game data")::onProgress);
                zip.delete();
            }
            if (side != null && ready.size() < items.size()) {
                Log.w(TAG, "Content: " + side.failure());
                packProblem = "A download failed.";
            }
            for (Map.Entry<String, File> pack : packZips.entrySet()) {
                if (!ready.contains(pack.getValue())) continue;
                try {
                    contentPack.unpack(pack.getValue(), pack.getKey(), packs.get(pack.getKey()), folder, token, byteProgress(token, "Unpacking content")::onProgress);
                    pack.getValue().delete();
                } catch (CancelToken.CancelledException e) {
                    throw e;
                } catch (IOException e) {
                    Log.w(TAG, pack.getKey() + ": " + e);
                    packProblem = "A part of it couldn't be unpacked.";
                }
            }
            Channel.tellGame(context, GAME_FILES_DIR);
            String problem = packProblem;
            post(token, () -> {
                listener.onTaskFinished();
                listener.onGameReady(problem);
            });
        });
    }

    private CdnManifest fetchCdnManifest(Downloader downloader) throws IOException {
        return CdnManifest.parse(downloader.text(sources.manifest(), CdnManifest.MAX_BYTES));
    }

    /** Signed, or it is no release: there is no way around it, also not the .sha256 file that older installers use. */
    private ReleaseManifest fetchRelease(Downloader downloader, boolean beta) throws IOException {
        try {
            return ReleaseManifest.open(downloader.text(sources.releaseManifest(beta), ReleaseManifest.MAX_BYTES), sources.releaseKey(), beta);
        } catch (Downloader.HttpException e) {
            if (!e.isMissing()) throw e;
            throw new InstallException(beta
                    ? "There is no beta release for Quest yet. Try again later, or switch to Stable in Settings."
                    : "There is no stable release for Quest yet. Try again later, or switch to Beta in Settings.");
        }
    }

    private static InstallException storeApkMissing() {
        return new InstallException("The original Echo VR app isn't on the download server yet, so it can't be installed at the moment. "
                + "Nothing was changed on your headset. Try again later.");
    }

    /** Posts only when the percentage moves: a message for every 64 KB would flood the main thread. */
    private Downloader.Progress byteProgress(CancelToken token, String title) {
        int[] shown = {-1};
        return (done, total) -> {
            int percent = total > 0 ? (int) (done * 100 / total) : 0;
            if (percent == shown[0]) return;
            shown[0] = percent;
            String text = title + "\n" + (done >> 20) + " MB of " + (total >> 20) + " MB";
            post(token, () -> listener.onProgress(percent, text));
        };
    }

    private File dir(String name) throws InstallException {
        File dir = context.getExternalFilesDir(name);
        if (dir == null) throw new InstallException("The headset's storage isn't available. Restart the headset and try again.");
        return dir;
    }

    private File dataZip(String sha) throws InstallException {
        return new File(dir("data"), "data-" + sha.substring(0, 16) + ".zip");
    }

    /** Other versions of a download in the same folder. */
    private static void deleteOthers(File keep) {
        File[] files = keep.getParentFile().listFiles();
        if (files == null) return;
        for (File f : files) if (!f.getName().startsWith(keep.getName())) f.delete();
    }

    /** Zips of packs that are not (or no longer) to be downloaded. */
    private static void deleteOthers(File dir, Collection<String> sha256s) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) if (sha256s.stream().noneMatch(f.getName()::startsWith)) f.delete();
    }

    /** Up to 5.x: a prebuilt APK and its data zip, up to 1.1 GB that nothing reads any more. */
    private void deleteOldInstallerDownloads() {
        deleteDirectory(context.getExternalFilesDir("apk"));
        deleteDirectory(context.getExternalFilesDir("downloads"));
    }

    private static long freeBytes() {
        return new StatFs(Environment.getExternalStorageDirectory().getPath()).getAvailableBytes();
    }

    public boolean verifyDataInstallation() {
        return gameData.isInstalled();
    }

    private void launchApkInstaller(File apkFile) {
        try {
            FileUtil.launchApkInstaller(context, apkFile);
        } catch (Exception e) {
            listener.onError("Could not launch installer.");
        }
    }

    public void clearCache() {
        mainHandler.post(listener::onTaskStarted);
        executorService.execute(() -> {
            deleteDirectory(context.getExternalFilesDir(null));
            mainHandler.post(() -> {
                listener.onTaskFinished();
                listener.onSuccess("Cache cleared.");
            });
        });
    }

    private void deleteDirectory(File dir) {
        if (dir != null && dir.isDirectory()) {
            File[] children = dir.listFiles();
            if (children != null) {
                for (File child : children) deleteDirectory(child);
            }
        }
        if (dir != null) dir.delete();
    }

    public void checkForUpdates(String currentVersion) {
        checkForUpdates(currentVersion, false);
    }

    /**
     * @param silent when true (e.g. an automatic startup check), stays quiet unless an
     *               update is actually found - no progress UI, no "no updates" toast/error.
     */
    public void checkForUpdates(String currentVersion, boolean silent) {
        if (!silent) mainHandler.post(listener::onTaskStarted);
        executorService.execute(() -> {
            try {
                URL url = new URL(GITHUB_RELEASES_URL);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestProperty("User-Agent", "EchoVR-Installer");
                conn.setConnectTimeout(10000);

                BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                StringBuilder response = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) response.append(line);
                reader.close();

                JSONObject json = new JSONObject(response.toString());
                String remoteVerName = json.getString("name");
                String notes = json.optString("body", "");

                String downloadUrl = "", sha256 = "";
                JSONArray assets = json.getJSONArray("assets");
                for (int i=0; i<assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    if (asset.getString("name").endsWith(".apk")) {
                        downloadUrl = asset.getString("browser_download_url");
                        sha256 = asset.optString("digest", "").replace("sha256:", "");
                        break;
                    }
                }

                String finalUrl = downloadUrl, finalSha256 = sha256;
                mainHandler.post(() -> {
                    if (!silent) listener.onTaskFinished();
                    if (isNewVersion(currentVersion, remoteVerName)) {
                        listener.onUpdateAvailable(remoteVerName, notes, finalUrl, finalSha256);
                    } else if (!silent) {
                        listener.onUpdateNotAvailable();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (!silent) {
                        listener.onTaskFinished();
                        listener.onError("Update check failed");
                    }
                });
            }
        });
    }

    public void downloadAndInstallUpdate(String url, String version, String sha256) {
        start("Downloading Update " + version, "The update download failed", token -> {
            if (!Hashes.isSha256(sha256)) throw new InstallException("The update has no checksum, so it can't be checked. Try again later.");
            File apk = new File(dir("updates"), "installer-" + sha256.substring(0, 16) + ".apk");
            deleteOthers(apk);
            new Downloader(token).download(url, apk, sha256, byteProgress(token, "Downloading Update " + version));
            post(token, () -> {
                listener.onTaskFinished();
                launchApkInstaller(apk);
            });
        });
    }

    private boolean isNewVersion(String current, String remote) {
        String currentVersion = current.replaceAll("[^0-9.]", "");
        String remoteVersion = remote.replaceAll("[^0-9.]", "");

        Log.d("InstallerManager", "Current Version: " + currentVersion);
        Log.d("InstallerManager", "Remote Version: " + remoteVersion);

        if (currentVersion.isEmpty() || remoteVersion.isEmpty()) {
            return false;
        }

        String[] currentParts = currentVersion.split("\\.");
        String[] remoteParts = remoteVersion.split("\\.");

        int length = Math.max(currentParts.length, remoteParts.length);
        for (int i = 0; i < length; i++) {
            int currentPart = i < currentParts.length ? Integer.parseInt(currentParts[i]) : 0;
            int remotePart = i < remoteParts.length ? Integer.parseInt(remoteParts[i]) : 0;

            if (remotePart > currentPart) {
                return true;
            }
            if (remotePart < currentPart) {
                return false;
            }
        }
        return false;
    }

    public void shutdown() {
        CancelToken token = currentToken;
        if (token != null) token.cancel();
        executorService.shutdown();
        stateExecutor.shutdown();
    }
}

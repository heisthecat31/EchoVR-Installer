package com.echovr.installer;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.echovr.installer.core.DownloadSizes;


public class MainActivity extends AppCompatActivity implements InstallerManager.Listener {

    private InstallerManager manager;
    private SharedPreferences prefs;

    // UI Elements
    private View gameSelectionLayout, mainContentLayout;
    private TextView statusText;
    private Button downloadButton, reinstallButton, repairButton, grantPermissionsButton, launchEchoVRButton;
    private View uninstallEchoVRButton;
    private View helpButtonGame, helpButtonMain;
    private AlertDialog progressDialog;

    private static final String PREFS_NAME = "EchoVRInstallerPrefs";
    private static final String ECHO_VR_PACKAGE = InstalledGame.PACKAGE;
    private static final String OLD_INSTALLER_PACKAGE = "com.echovr.installer";
    private static final String CURRENT_VERSION = BuildConfig.VERSION_NAME;
    private boolean installAfterUninstall = false;
    private ConfigsDialog configsDialog;
    private DownloadSizes sizes;

    // Permissions Launchers
    private final ActivityResultLauncher<Intent> manageStorageLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (Environment.isExternalStorageManager()) checkState();
                }
            }
    );

    private final ActivityResultLauncher<Intent> installPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> checkPermissions()
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setupFullscreenTransparent();
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        manager = new InstallerManager(this, this);
        manager.checkForUpdates(CURRENT_VERSION, true);
        configsDialog = new ConfigsDialog(this, manager);

        initializeViews();
        refreshSizes();
        manager.tellGameTheChannel(); // a pick from before the game was told
        checkInstallPermission();
        offerOldInstallerRemoval();

        // On Quest the system install/uninstall dialogs open as separate panels and this activity stays
        // resumed behind them, so onResume() never fires afterwards - refresh when Echo VR changes instead.
        IntentFilter packageFilter = new IntentFilter();
        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        packageFilter.addDataScheme("package");
        ContextCompat.registerReceiver(this, packageChangeReceiver, packageFilter, ContextCompat.RECEIVER_EXPORTED);
    }

    private final BroadcastReceiver packageChangeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            Uri data = intent.getData();
            if (data != null && ECHO_VR_PACKAGE.equals(data.getSchemeSpecificPart()) && !isFinishing() && !isDestroyed()) {
                checkState();
                // The old build is gone: go on with the install the player asked for
                if (installAfterUninstall && !isPackageInstalled(ECHO_VR_PACKAGE)) {
                    installAfterUninstall = false;
                    manager.installGame();
                }
            }
        }
    };

    /**
     * Up to 4.8 the installer was "com.echovr.installer", signed with a debug key. This build has a new
     * key, so it's a new package: the old app's self-update installs it alongside rather than over it.
     * Remove the old one here (Android always asks the user to confirm uninstalling another app).
     */
    private void offerOldInstallerRemoval() {
        if (!isPackageInstalled(OLD_INSTALLER_PACKAGE)) return;
        new AlertDialog.Builder(this)
                .setTitle("Remove Old Installer")
                .setMessage("You're on the new Echo VR Installer. The old one is still on this headset and won't get updates any more.\n\n" +
                        "Remove it now? Echo VR and your game data stay as they are.")
                .setPositiveButton("REMOVE", (d, w) -> uninstallPackage(OLD_INSTALLER_PACKAGE))
                .setNegativeButton("LATER", null)
                .show();
    }

    private void setupFullscreenTransparent() {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);

        getWindow().setStatusBarColor(Color.TRANSPARENT);

        getWindow().setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
    }

    @SuppressLint("SetTextI18n")
    private void initializeViews() {
        gameSelectionLayout = findViewById(R.id.gameSelectionLayout);
        mainContentLayout = findViewById(R.id.mainContentLayout);
        statusText = findViewById(R.id.statusText);

        downloadButton = findViewById(R.id.downloadButton);
        reinstallButton = findViewById(R.id.reinstallButton);
        repairButton = findViewById(R.id.repairButton);
        grantPermissionsButton = findViewById(R.id.grantPermissionsButton);
        launchEchoVRButton = findViewById(R.id.launchEchoVRButton);
        uninstallEchoVRButton = findViewById(R.id.viewLobbyLinkButton);

        // Options
        findViewById(R.id.newPlayerOption).setOnClickListener(v -> showNewPlayerDialog());

        // Actions
        downloadButton.setOnClickListener(v -> {
            if (state != null && state.foreign) onUninstallNeeded(false);
            else manager.installGameData(false);
        });
        findViewById(R.id.configsButton).setOnClickListener(v -> configsDialog.show());
        reinstallButton.setOnClickListener(v -> showConfirmDialog("Reinstall Game Data", "This downloads all game data and content again (" + DownloadSizes.text(sizes.data) + ").", () -> manager.installGameData(true)));
        repairButton.setOnClickListener(v -> showConfirmDialog("Repair Echo VR",
                "This installs Echo VR again, from the channel picked in Settings (" + (Channel.isBeta(this) ? "beta" : "stable")
                        + "). Your game data stays; content that is missing or new is downloaded after that.\n\nYou don't need this for updates: Echo VR updates itself.", () -> manager.installGame()));
        grantPermissionsButton.setOnClickListener(v -> openAppPermissions());
        launchEchoVRButton.setOnClickListener(v -> launchEchoVR());

        // Uninstall Action. Game data lives in Echo VR's own media folder, which Android removes with the
        // app - and only once the uninstall is actually confirmed, so cancelling the system prompt keeps it.
        uninstallEchoVRButton.setOnClickListener(v -> showConfirmDialog("Uninstall Echo VR",
                "This uninstalls Echo VR, and its game data and configs go with it. This can't be undone.\n\nAre you sure you want to proceed?",
                () -> {
                    installAfterUninstall = false; // left over if an earlier "Uninstall & Continue" was cancelled
                    uninstallEchoVR();
                }));

        // Utility Buttons
        View.OnClickListener clearCache = v -> showConfirmDialog("Clear Cache", "Delete temporary files? This does not affect installed game data.", () -> manager.clearCache());
        View.OnClickListener checkUpdates = v -> manager.checkForUpdates(CURRENT_VERSION);

        View clearCacheButtonGame = findViewById(R.id.clearCacheButtonGame);
        View clearCacheButtonMain = findViewById(R.id.clearCacheButtonMain);
        clearCacheButtonGame.setOnClickListener(clearCache);
        clearCacheButtonMain.setOnClickListener(clearCache);

        View checkUpdatesButtonGame = findViewById(R.id.checkUpdatesButtonGame);
        View checkUpdatesButtonMain = findViewById(R.id.checkUpdatesButtonMain);
        checkUpdatesButtonGame.setOnClickListener(checkUpdates);
        checkUpdatesButtonMain.setOnClickListener(checkUpdates);

        helpButtonGame = findViewById(R.id.helpButtonGame);
        helpButtonMain = findViewById(R.id.helpButtonMain);
        View.OnClickListener help = v -> showHelpDialog();
        helpButtonGame.setOnClickListener(help);
        helpButtonMain.setOnClickListener(help);

        View settingsButtonGame = findViewById(R.id.settingsButtonGame);
        View settingsButtonMain = findViewById(R.id.settingsButtonMain);
        View.OnClickListener settings = v -> showSettingsDialog();
        settingsButtonGame.setOnClickListener(settings);
        settingsButtonMain.setOnClickListener(settings);
    }

    private void showSettingsDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_settings, null);
        TextView stable = view.findViewById(R.id.channelStable);
        TextView beta = view.findViewById(R.id.channelBeta);
        TextView description = view.findViewById(R.id.channelDescription);

        AlertDialog dialog = new AlertDialog.Builder(this).setView(view).create();
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);

        Runnable render = () -> {
            boolean isBeta = Channel.isBeta(this);
            styleSegment(stable, !isBeta);
            styleSegment(beta, isBeta);
            description.setText((isBeta
                    ? "Get new Echo VR builds as soon as they're out. They may have bugs."
                    : "Get Echo VR builds once they've been tested.")
                    + (isPackageInstalled(ECHO_VR_PACKAGE) ? " Echo VR offers you the switch the next time it starts." : ""));
        };
        View.OnClickListener pick = v -> {
            Channel.setBeta(this, v == beta);
            manager.tellGameTheChannel();
            render.run();
            refreshSizes();
        };
        stable.setOnClickListener(pick);
        beta.setOnClickListener(pick);
        render.run();

        view.findViewById(R.id.settingsDone).setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    private void styleSegment(TextView segment, boolean selected) {
        segment.setBackgroundResource(selected ? R.drawable.segment_selected_background : 0);
        segment.setTextColor(getColor(selected ? R.color.echo_text : R.color.echo_text_faint));
    }

    /** The channels differ in what they download. */
    private void refreshSizes() {
        showSizes(DownloadSizes.usual(Channel.isBeta(this)));
        manager.readDownloadSizes(this::showSizes);
    }

    @SuppressLint("SetTextI18n")
    private void showSizes(DownloadSizes now) {
        if (isFinishing() || isDestroyed()) return;
        sizes = now;
        ((TextView) findViewById(R.id.downloadSizeText)).setText("App " + DownloadSizes.text(now.app) + ", game data " + DownloadSizes.text(now.data));
        if (state != null) showButtons();
    }

    /** The game data is there, but not everything else of the picked channel. */
    private boolean contentMissing() {
        return state.installed && !state.foreign && state.ready && sizes.missingPacks > 0;
    }

    private String downloadDataText() {
        if (contentMissing()) return "Download Missing Content (" + DownloadSizes.text(sizes.missingPacks) + ")";
        return "Download Game Data (" + DownloadSizes.text(sizes.data) + ")";
    }

    // --- DIALOGS ---

    private InstallerManager.State state; // as last read; null until the first read is done

    private void checkState() {
        manager.readState(this::showState);
    }

    private void showState(InstallerManager.State now) {
        if (isFinishing() || isDestroyed()) return;
        state = now;
        boolean isInstalled = now.installed;
        gameSelectionLayout.setVisibility(isInstalled ? View.GONE : View.VISIBLE);
        mainContentLayout.setVisibility(isInstalled ? View.VISIBLE : View.GONE);
        helpButtonGame.setVisibility(isInstalled ? View.GONE : View.VISIBLE);
        helpButtonMain.setVisibility(isInstalled ? View.VISIBLE : View.GONE);
        if (!isInstalled) return;

        showButtons();
        if (manager.takeFinishedInstall(now)) manager.installGameData(false);
    }

    private void showButtons() {
        if (!state.installed) return;
        boolean foreign = state.foreign, ready = state.ready;
        if (foreign) setStatus("●  Old build", false);
        else if (contentMissing()) setStatus("●  Content missing", false);
        else if (ready) setStatus("●  Ready to play", true);
        else setStatus("●  Game data missing", false);

        downloadButton.setText(foreign ? "Move To The New Echo VR" : downloadDataText());
        downloadButton.setVisibility(foreign || !ready || contentMissing() ? View.VISIBLE : View.GONE);
        reinstallButton.setVisibility(ready && !foreign ? View.VISIBLE : View.GONE);
        repairButton.setVisibility(foreign ? View.GONE : View.VISIBLE);
        grantPermissionsButton.setVisibility(ready ? View.VISIBLE : View.GONE);
        launchEchoVRButton.setVisibility(ready ? View.VISIBLE : View.GONE);
        uninstallEchoVRButton.setVisibility(View.VISIBLE);
    }

    private void setStatus(String text, boolean good) {
        statusText.setText(text);
        statusText.setTextColor(getColor(good ? R.color.echo_good : R.color.echo_warn));
        statusText.setBackgroundResource(good ? R.drawable.chip_good_background : R.drawable.chip_warn_background);
    }

    // --- InstallerManager Callbacks ---

    @Override
    public void onProgress(int progress, String message) {
        if (progressDialog == null || !progressDialog.isShowing()) {
            showProgressDialog(message);
        }

        TextView percent = progressDialog.findViewById(R.id.dialogProgressPercent);
        ProgressBar bar = progressDialog.findViewById(R.id.dialogProgressBar);

        setProgressMessage(progressDialog.getWindow().getDecorView(), message);
        if (percent != null) {
            percent.setVisibility(progress >= 0 ? View.VISIBLE : View.GONE);
            percent.setText(progress + "%");
        }
        if (bar != null) {
            if (progress >= 0) {
                bar.setIndeterminate(false);
                bar.setProgress(progress);
            } else {
                bar.setIndeterminate(true);
            }
        }
    }

    /** A progress message's first line is the popup's title; anything after it is the detail line. */
    private void setProgressMessage(View root, String message) {
        TextView title = root.findViewById(R.id.dialogProgressTitle);
        TextView detail = root.findViewById(R.id.dialogProgressText);
        int newline = message.indexOf('\n');
        if (title != null) title.setText(newline < 0 ? message : message.substring(0, newline));
        if (detail != null) {
            detail.setVisibility(newline < 0 ? View.GONE : View.VISIBLE);
            if (newline >= 0) detail.setText(message.substring(newline + 1));
        }
    }

    @Override
    public void onSuccess(String message) {
        if (isFinishing() || isDestroyed()) return;
        dismissProgressDialog();
        checkState();
        new AlertDialog.Builder(this).setTitle("Success").setMessage(message).setPositiveButton("OK", null).show();
    }

    @Override
    public void onError(String message) {
        if (isFinishing() || isDestroyed()) return;
        dismissProgressDialog();
        checkState();
        new AlertDialog.Builder(this).setTitle("Error").setMessage(message).setPositiveButton("OK", null).show();
    }

    @Override
    public void onTaskStarted() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    public void onTaskFinished() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        dismissProgressDialog();
    }

    @Override
    public void onInstallerOpened() {
        startPolling();
    }

    @Override
    public void onUninstallNeeded(boolean otherAccount) {
        if (isFinishing() || isDestroyed()) return;
        if (otherAccount) {
            onError("An Echo VR from another source is still installed for another account on this headset, so this one can't be installed. "
                    + "Switch to the headset's main account and use Uninstall Echo VR there (it removes it for every account), then install again.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("One Uninstall First")
                .setMessage("The Echo VR on this headset came from an older installer, or this headset's Echo VR key was lost. "
                        + "Android won't install the new one over it, so the old one has to be uninstalled once.\n\n"
                        + "Its game data and configs go with it. The game data is downloaded again (" + DownloadSizes.text(sizes.data) + ").\n\n"
                        + "The install goes on by itself after you confirm.")
                .setPositiveButton("UNINSTALL & CONTINUE", (d, w) -> {
                    installAfterUninstall = true;
                    uninstallEchoVR();
                })
                .setNegativeButton("LATER", null)
                .show();
    }

    /** Android requires a human tap to grant another app's permissions, so this ends on Echo VR's App Info page. */
    @Override
    public void onGameReady(String contentProblem) {
        if (isFinishing() || isDestroyed()) return;
        refreshSizes();
        checkState();
        if (contentProblem != null) {
            new AlertDialog.Builder(this)
                    .setTitle("Some Content Is Missing")
                    .setMessage("Echo VR and its game data are installed, but not all of its content (such as Echo Combat). " + contentProblem
                            + "\n\nTap Download Missing Content to try again. Otherwise the game downloads it while you play and has it from the next start on.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Echo VR Is Installed")
                .setMessage("One last step: Echo VR needs its own permissions, Microphone for voice chat and storage. "
                        + "Tap Permissions to open its App Info page and allow them, then come back and tap Launch Echo VR.\n\n"
                        + "From now on Echo VR updates itself with the UPDATES popup in the game. You don't need this installer again.")
                .setPositiveButton("PERMISSIONS", (d, w) -> openAppPermissions())
                .setNegativeButton("DONE", null)
                .show();
    }

    @Override
    public void onUpdateAvailable(String version, String notes, String url, String sha256) {
        String displayNotes = notes.length() > 500 ? notes.substring(0, 500) + "..." : notes;
        new AlertDialog.Builder(this)
                .setTitle("Update Available: " + version)
                .setMessage(displayNotes + "\n\nWould you like to download and install the update now?")
                .setPositiveButton("DOWNLOAD UPDATE", (d, w) -> manager.downloadAndInstallUpdate(url, version, sha256))
                .setNegativeButton("LATER", null)
                .show();
    }

    @Override
    public void onUpdateNotAvailable() {
        Toast.makeText(this, "No updates available", Toast.LENGTH_SHORT).show();
    }

    // --- Permissions ---

    private void checkInstallPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(this)
                    .setTitle("Permission Required")
                    .setMessage("This app needs permission to install APK files. Please grant the 'Install unknown apps' permission to continue.")
                    .setPositiveButton("Grant", (d, w) -> {
                        installPermissionLauncher.launch(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                    })
                    .setNegativeButton("Exit", (d, w) -> finish())
                    .setCancelable(false)
                    .show();
        } else {
            checkPermissions();
        }
    }

    private void checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                new AlertDialog.Builder(this)
                        .setTitle("Storage Permission Required")
                        .setMessage("This app needs storage permission to download and install game files.")
                        .setPositiveButton("Grant Permission", (d, w) -> {
                            try {
                                manageStorageLauncher.launch(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
                            } catch (Exception e) {
                                manageStorageLauncher.launch(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                            }
                        })
                        .setNegativeButton("Exit", (d, w) -> finish())
                        .setCancelable(false)
                        .show();
            } else {
                checkState();
            }
        } else {
            if (ActivityCompat.checkSelfPermission(this, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, STORAGE_PERMISSION_REQUEST_CODE);
            } else {
                checkState();
            }
        }
        checkNotificationPermission();
    }

    private static final int STORAGE_PERMISSION_REQUEST_CODE = 100;
    private static final int NOTIFICATION_PERMISSION_REQUEST_CODE = 101;

    private void checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ActivityCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION_REQUEST_CODE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (requestCode == STORAGE_PERMISSION_REQUEST_CODE) {
            if (granted) {
                checkState();
            } else {
                Toast.makeText(this, "Permission denied. App cannot function.", Toast.LENGTH_SHORT).show();
            }
        }
        // NOTIFICATION_PERMISSION_REQUEST_CODE is optional - background installs still work
        // without it, just without a visible progress notification. Nothing to do either way.
    }


    private void showProgressDialog(String message) {
        showProgressDialog(message, true);
    }

    /**
     * @param cancelable whether to offer a Cancel button wired to the download-based managers'
     *                    own cancel() methods - wrong to show for a flow those managers aren't
     *                    actually running (e.g. the tester bundle install), since tapping it
     *                    would dismiss the dialog without actually stopping anything.
     */
    private void showProgressDialog(String message, boolean cancelable) {
        runOnUiThread(() -> {
            if (progressDialog != null && progressDialog.isShowing()) return;
            View view = getLayoutInflater().inflate(R.layout.dialog_progress, null);
            setProgressMessage(view, message);
            progressDialog = new AlertDialog.Builder(this).setView(view).setCancelable(false).create();
            progressDialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            View cancel = view.findViewById(R.id.dialogCancelButton);
            if (cancelable) {
                cancel.setOnClickListener(v -> manager.cancelCurrentTask());
            } else {
                cancel.setVisibility(View.GONE);
            }
            progressDialog.show();
        });
    }

    private void dismissProgressDialog() {
        runOnUiThread(() -> {
            if (progressDialog != null && progressDialog.isShowing()) progressDialog.dismiss();
        });
    }

    private void showNewPlayerDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("Install Echo VR");

        LinearLayout mainLayout = new LinearLayout(this);
        mainLayout.setOrientation(LinearLayout.VERTICAL);
        mainLayout.setPadding(50, 40, 50, 30);
        mainLayout.setBackgroundColor(Color.parseColor("#FF111928"));

        TextView instruction = new TextView(this);
        instruction.setText("Downloads Echo VR and its game data (" + DownloadSizes.text(sizes.app + sizes.data) + ") and sets it up on this headset. Android asks you to confirm the install once.\n\nYou only do this once: later updates come inside the game.");
        instruction.setTextColor(Color.parseColor("#EEF3F8"));
        instruction.setTextSize(14);
        instruction.setGravity(Gravity.CENTER);
        instruction.setPadding(0, 0, 0, 25);
        mainLayout.addView(instruction);

        Button installBtn = dialogButton("INSTALL ECHO VR", R.drawable.button_background);
        mainLayout.addView(installBtn);

        Button cancelBtn = dialogButton("CANCEL", R.drawable.button_background_secondary);
        mainLayout.addView(cancelBtn);

        builder.setView(mainLayout);
        AlertDialog dialog = builder.create();
        dialog.getWindow().setBackgroundDrawableResource(R.drawable.dialog_background);

        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        installBtn.setOnClickListener(v -> {
            dialog.dismiss();
            manager.installGame();
        });
        dialog.show();
    }

    private Button dialogButton(String label, int backgroundRes) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(Color.parseColor("#EEF3F8"));
        button.setBackground(getResources().getDrawable(backgroundRes));
        button.setPadding(40, 20, 40, 20);
        button.setTextSize(14);
        button.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 0, 0, 15);
        button.setLayoutParams(params);
        return button;
    }

    private void showHelpDialog() {
        String message = "If you're experiencing issues:\n\n" +
                "1. If links don't work, restart your device or switch WiFi networks.\n\n" +
                "2. If game crashes when opening:\n" +
                "   - Ensure all permissions for Echo VR are granted\n" +
                "   - Reinstall game data\n" +
                "   - Restart headset after doing both\n\n" +
                "3. If it still crashes:\n" +
                "   - Tap 'Repair Echo VR'\n" +
                "   - Or uninstall Echo VR, then tap 'Install Echo VR'\n" +
                "   - Restart device\n\n" +
                "4. Echo VR updates itself: look for the UPDATES popup in the game.\n\n" +
                "5. Keep the EchoVRInstaller folder in the headset's storage. It holds the key that lets a repair install over your Echo VR.";
        new AlertDialog.Builder(this)
                .setTitle("Troubleshooting Guide")
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    private void showConfirmDialog(String title, String msg, Runnable action) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("Yes", (d, w) -> action.run())
                .setNegativeButton("No", null)
                .show();
    }

    private void openAppPermissions() {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + ECHO_VR_PACKAGE));
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Error opening settings", Toast.LENGTH_SHORT).show();
        }
    }

    private void launchEchoVR() {
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage(ECHO_VR_PACKAGE);
            if (intent != null) startActivity(intent);
            else Toast.makeText(this, "Echo VR not installed", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Error launching Echo VR", Toast.LENGTH_SHORT).show();
        }
    }
    
    private void uninstallEchoVR() {
        uninstallPackage(ECHO_VR_PACKAGE);
    }

    /**
     * A Quest with several accounts has a separate Android user per account, and a plain uninstall only
     * removes the app for the current one - the APK stays on the headset for the others, so a differently
     * signed build can't be installed afterwards. Ask for all users instead; Android only allows that from
     * the headset's main user, so other profiles still get a plain uninstall.
     */
    private void uninstallPackage(String pkg) {
        try {
            Intent uninstallIntent = new Intent(Intent.ACTION_DELETE);
            uninstallIntent.setData(Uri.parse("package:" + pkg));
            uninstallIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            UserManager userManager = (UserManager) getSystemService(USER_SERVICE);
            if (userManager != null && userManager.isSystemUser()) {
                // Intent.EXTRA_UNINSTALL_ALL_USERS - hidden from the SDK, but the system uninstaller honours it.
                uninstallIntent.putExtra("android.intent.extra.UNINSTALL_ALL_USERS", true);
            }
            startActivity(uninstallIntent);
        } catch (ActivityNotFoundException e) {
            Log.e("Uninstall", "Could not launch uninstall dialog.", e);
            Toast.makeText(this, "Could not open uninstaller.", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean isPackageInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private boolean hasFilePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager();
        return ActivityCompat.checkSelfPermission(this, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private String getCurrentVersion() {
        return CURRENT_VERSION;
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkState();

        // PackageManager can take a while to settle after returning from the system
        // installer, and focus bounces between us/the installer/Echo VR/etc. repeatedly
        // during that flow - each bounce used to cancel the poll before its delay ever
        // elapsed, so it could go a full 30s+ without ever firing once. Don't cancel on
        // pause: keep an already-scheduled poll running in the background regardless of
        // whether this Activity is currently visible, and only start a new polling run if
        // one isn't already in flight (so repeated resumes don't keep resetting it to 0).
        if (!settled()) startPolling();
    }

    private boolean settled() {
        return state != null && state.installed && state.ready;
    }

    private void startPolling() {
        resumePollAttempts = 0;
        if (pollingActive) return;
        pollingActive = true;
        resumePollHandler.postDelayed(this::pollInstallState, RESUME_POLL_INTERVAL_MS);
    }

    private final Handler resumePollHandler = new Handler(Looper.getMainLooper());
    private boolean pollingActive;
    private int resumePollAttempts;
    private static final int RESUME_POLL_MAX_ATTEMPTS = 20;
    private static final long RESUME_POLL_INTERVAL_MS = 1500;

    private void pollInstallState() {
        checkState();
        resumePollAttempts++;
        if (settled() || resumePollAttempts >= RESUME_POLL_MAX_ATTEMPTS) {
            pollingActive = false;
            return;
        }
        resumePollHandler.postDelayed(this::pollInstallState, RESUME_POLL_INTERVAL_MS);
    }

    @Override
    protected void onDestroy() {
        resumePollHandler.removeCallbacksAndMessages(null);
        unregisterReceiver(packageChangeReceiver);
        manager.shutdown();
        super.onDestroy();
    }
}
package com.echovr.installer;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import com.echovr.installer.core.ConfigStore;
import com.echovr.installer.core.InstallException;

import java.io.IOException;
import java.io.InputStream;

/** Echo Configs: add config.json files and switch between them. The game lists the same ones under CHANGE CONFIG. */
final class ConfigsDialog {
    private final MainActivity activity;
    private final InstallerManager manager;
    private final ActivityResultLauncher<String[]> filePicker;
    private View view; // while it is open

    /** In onCreate: a file picker has to be registered before the activity starts. */
    ConfigsDialog(MainActivity activity, InstallerManager manager) {
        this.activity = activity;
        this.manager = manager;
        filePicker = activity.registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onFile);
    }

    void show() {
        View root = activity.getLayoutInflater().inflate(R.layout.dialog_configs, null);
        AlertDialog dialog = open(root);
        dialog.setOnDismissListener(d -> {
            if (view == root) view = null;
        });
        view = root;
        root.findViewById(R.id.configsAddFile).setOnClickListener(v -> {
            try {
                filePicker.launch(new String[]{"*/*"}); // not every file app knows .json
            } catch (ActivityNotFoundException e) {
                Toast.makeText(activity, "There is no file picker on this headset. Use Paste.", Toast.LENGTH_LONG).show();
            }
        });
        root.findViewById(R.id.configsPaste).setOnClickListener(v -> showAdd(null, ""));
        root.findViewById(R.id.configsDefault).setOnClickListener(v -> new AlertDialog.Builder(activity)
                .setTitle("Use Echo's Default")
                .setMessage("Echo VR goes back to the config it comes with (EchoVRCE) at its next start. The one in use now stays in this list.")
                .setPositiveButton("USE DEFAULT", (d, w) -> change(ConfigStore::useDefault, "Default config set. " + NEXT_START))
                .setNegativeButton("CANCEL", null)
                .show());
        root.findViewById(R.id.configsDone).setOnClickListener(v -> dialog.dismiss());
        change(store -> { }, null);
    }

    private static final String NEXT_START = "If Echo VR is running, close it and start it again.";

    private AlertDialog open(View root) {
        AlertDialog dialog = new AlertDialog.Builder(activity).setView(root).create();
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.show();
        return dialog;
    }

    private boolean gone() {
        return activity.isFinishing() || activity.isDestroyed();
    }

    /** @param success shown when it worked, or null */
    private void change(InstallerManager.ConfigChange change, String success) {
        manager.configs(change, (state, problem) -> {
            if (gone()) return;
            render(state);
            if (problem != null) new AlertDialog.Builder(activity).setTitle("Error").setMessage(problem).setPositiveButton("OK", null).show();
            else if (success != null) Toast.makeText(activity, success, Toast.LENGTH_LONG).show();
        });
    }

    @SuppressLint("SetTextI18n")
    private void render(ConfigStore.State state) {
        if (view == null) return;
        ViewGroup list = view.findViewById(R.id.configsList);
        list.removeAllViews();
        if (state.runningServer != null && !state.runningSaved) {
            addRow(list, "Config in use", state.runningServer.isEmpty() ? "Can't be read" : state.runningServer, true, null);
        } else if (state.runningServer == null) {
            addRow(list, "Echo's default", "EchoVRCE", true, null);
        }
        for (ConfigStore.Entry e : state.saved) addRow(list, e.name, e.server, e.active, e.name);
        view.findViewById(R.id.configsDefault).setVisibility(state.runningServer == null ? View.GONE : View.VISIBLE);
    }

    /** @param saved the saved config's name, or null for one that is only in use */
    private void addRow(ViewGroup list, String name, String server, boolean active, String saved) {
        View row = activity.getLayoutInflater().inflate(R.layout.row_config, list, false);
        ((TextView) row.findViewById(R.id.configName)).setText(name);
        ((TextView) row.findViewById(R.id.configServer)).setText(server);
        row.findViewById(R.id.configActive).setVisibility(active ? View.VISIBLE : View.GONE);
        View use = row.findViewById(R.id.configUse), remove = row.findViewById(R.id.configRemove);
        use.setVisibility(active ? View.GONE : View.VISIBLE);
        remove.setVisibility(saved == null ? View.INVISIBLE : View.VISIBLE);
        if (saved != null) {
            use.setOnClickListener(v -> change(store -> store.use(saved), "Switched to " + saved + ". " + NEXT_START));
            remove.setOnClickListener(v -> new AlertDialog.Builder(activity)
                    .setTitle("Remove " + saved)
                    .setMessage(active ? "This takes it off the list. Echo VR stays on it until you switch." : "This deletes the config from this headset.")
                    .setPositiveButton("REMOVE", (d, w) -> change(store -> store.remove(saved), null))
                    .setNegativeButton("CANCEL", null)
                    .show());
        }
        list.addView(row);
    }

    private void onFile(Uri uri) {
        if (uri == null) return; // closed without picking one
        String[] read = new String[2];
        manager.configs(store -> {
            try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException();
                read[1] = ConfigStore.readText(in, ConfigStore.MAX_CHARS * 4);
            } catch (InstallException e) {
                throw e;
            } catch (IOException | SecurityException e) {
                throw new InstallException("That file couldn't be read.");
            }
            read[0] = fileName(uri);
        }, (state, problem) -> {
            if (gone()) return;
            if (problem != null) new AlertDialog.Builder(activity).setTitle("Error").setMessage(problem).setPositiveButton("OK", null).show();
            else showAdd(read[1], ConfigStore.suggestName(read[0], read[1]));
        });
    }

    private String fileName(Uri uri) {
        try (Cursor c = activity.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            return c != null && c.moveToFirst() ? c.getString(0) : null;
        } catch (RuntimeException e) { // another app's provider: anything can happen; the name is only a suggestion
            return null;
        }
    }

    /** @param fileText the picked file's text, or null to paste one */
    private void showAdd(String fileText, String suggested) {
        View root = activity.getLayoutInflater().inflate(R.layout.dialog_add_config, null);
        EditText name = root.findViewById(R.id.addConfigName), text = root.findViewById(R.id.addConfigText);
        TextView error = root.findViewById(R.id.addConfigError);
        name.setText(suggested);
        text.setVisibility(fileText == null ? View.VISIBLE : View.GONE);
        AlertDialog dialog = open(root);
        root.findViewById(R.id.addConfigCancel).setOnClickListener(v -> dialog.dismiss());
        View.OnClickListener save = v -> {
            boolean use = v.getId() == R.id.addConfigSaveUse;
            String config = fileText != null ? fileText : text.getText().toString();
            String typed = name.getText().toString();
            String as = typed.trim().isEmpty() ? ConfigStore.suggestName(null, config) : typed;
            manager.configs(store -> {
                String saved = store.save(as, config);
                if (use) store.use(saved);
            }, (state, problem) -> {
                if (gone()) return;
                render(state);
                if (problem != null) { // stays open: nothing typed is lost
                    error.setText(problem);
                    error.setVisibility(View.VISIBLE);
                    return;
                }
                dialog.dismiss();
                Toast.makeText(activity, use ? "Saved and switched. " + NEXT_START : "Saved. Switch to it here or with CHANGE CONFIG in the game.", Toast.LENGTH_LONG).show();
            });
        };
        root.findViewById(R.id.addConfigSave).setOnClickListener(save);
        root.findViewById(R.id.addConfigSaveUse).setOnClickListener(save);
    }
}

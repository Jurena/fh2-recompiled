package com.forzahorizon2.android;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import static com.forzahorizon2.android.AppLanguage.tr;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Safe one-way importer ("Import from FH2 Recompiled") that lets players migrate from the
 * upstream app (com.forzahorizon2.android) without deleting any source files.
 *
 * Supports three sources cleanly:
 * 1. Shared/public storage (no root needed): jogos/ForzaHorizon2, fh2_shaders.nfsp,
 *    auto-backups/exports in jogos/ForzaHorizon2-saves*, and jogos/fh2-logs.
 * 2. Manual backup/export folder picked by the user (ACTION_OPEN_DOCUMENT_TREE).
 * 3. Optional root-assisted read from /data/user/0/com.forzahorizon2.android/files/fh2/user (and user/cache).
 */
final class LegacyImporter {
    private static final String TAG = "FH2Import";
    private static final String UPSTREAM_USER_DIR = "/data/user/0/com.forzahorizon2.android/files/fh2/user";
    private static final String UPSTREAM_CACHE_DIR = "/data/user/0/com.forzahorizon2.android/files/fh2/user/cache";

    interface Callback {
        void onComplete(String summary);
        void onPickBackupFolder();
    }

    static final class Detected {
        File gamePath;
        boolean gameIsIso;
        File shaderFile;
        File saveFolder;
        boolean saveFromRoot;
        File pipelineFile;
        boolean pipelineFromRoot;
        File logsFolder;
        boolean rootAvailable;
        long saveBytes;
        long pipelineBytes;
        long logsBytes;
    }

    private LegacyImporter() {
    }

    static boolean isRootAvailable() {
        String[] suPaths = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/vendor/bin/su"};
        for (String p : suPaths) {
            if (new File(p).exists()) return true;
        }
        return false;
    }

    static Detected scan(Context context, File manualFolder, boolean tryRoot) {
        Detected d = new Detected();
        d.rootAvailable = isRootAvailable();

        // 1. Game (links in place)
        if (manualFolder != null && manualFolder.isDirectory()) {
            GameFolderDiscovery.Match m = GameFolderDiscovery.discover(context, manualFolder);
            if (m != null) {
                d.gamePath = m.path;
                d.gameIsIso = m.isIso;
            }
        }
        if (d.gamePath == null) {
            File legacyGame = new File(Environment.getExternalStorageDirectory(), MainActivity.GAME_FOLDER_NAME);
            GameFolderDiscovery.Match m = GameFolderDiscovery.discover(context, legacyGame);
            if (m != null) {
                d.gamePath = m.path;
                d.gameIsIso = m.isIso;
            }
        }

        // 2. Shaders (fh2_shaders.nfsp)
        if (manualFolder != null && manualFolder.isDirectory()) {
            File direct = new File(manualFolder, "fh2_shaders.nfsp");
            if (direct.isFile()) d.shaderFile = direct;
        }
        if (d.shaderFile == null && d.gamePath != null) {
            File auto = GameFolderDiscovery.shaderLibraryFor(d.gamePath, MainActivity.gameRoot());
            if (auto != null && auto.isFile()) d.shaderFile = auto;
        }

        // 3. Game Saves (manual folder > exports > auto-backups > optional root)
        if (manualFolder != null && manualFolder.isDirectory() && SaveTransfer.hasSave(manualFolder)) {
            d.saveFolder = manualFolder;
            d.saveBytes = AppStorageMover.computeDirSize(manualFolder);
        }
        if (d.saveFolder == null) {
            File[] candidates = {AppPaths.defaultExportsDir(), AppPaths.defaultBackupsDir()};
            for (File root : candidates) {
                File[] dirs = root.listFiles(f -> f.isDirectory() && SaveTransfer.hasSave(f));
                if (dirs == null || dirs.length == 0) continue;
                Arrays.sort(dirs, (a, b) -> b.getName().compareTo(a.getName()));
                d.saveFolder = dirs[0];
                d.saveBytes = AppStorageMover.computeDirSize(dirs[0]);
                break;
            }
        }
        if (d.saveFolder == null && tryRoot && d.rootAvailable) {
            if (rootExists(UPSTREAM_USER_DIR)) {
                d.saveFolder = new File(UPSTREAM_USER_DIR);
                d.saveFromRoot = true;
            }
        }

        // 4. Shader Pipeline (nfsmw_nativo_pipelines.bin lives in user/cache/)
        if (manualFolder != null && manualFolder.isDirectory()) {
            File p1 = new File(manualFolder, "nfsmw_nativo_pipelines.bin");
            File p2 = new File(manualFolder, "user/cache/nfsmw_nativo_pipelines.bin");
            File p3 = new File(manualFolder, "fh2/user/cache/nfsmw_nativo_pipelines.bin");
            File p4 = new File(manualFolder, "cache/nfsmw_nativo_pipelines.bin");
            File p5 = new File(manualFolder, "fh2/cache/nfsmw_nativo_pipelines.bin");
            for (File cand : new File[] {p1, p2, p3, p4, p5}) {
                if (cand.isFile()) {
                    d.pipelineFile = cand;
                    d.pipelineBytes = cand.length();
                    break;
                }
            }
        }
        if (d.pipelineFile == null && tryRoot && d.rootAvailable) {
            String remote = UPSTREAM_CACHE_DIR + "/nfsmw_nativo_pipelines.bin";
            if (rootExists(remote)) {
                d.pipelineFile = new File(remote);
                d.pipelineFromRoot = true;
            }
        }

        // 5. Logs
        if (manualFolder != null && manualFolder.isDirectory()) {
            File l1 = new File(manualFolder, "logs");
            File l2 = new File(manualFolder, "fh2-logs");
            if (hasLogs(l1)) {
                d.logsFolder = l1;
                d.logsBytes = AppStorageMover.computeDirSize(l1);
            } else if (hasLogs(l2)) {
                d.logsFolder = l2;
                d.logsBytes = AppStorageMover.computeDirSize(l2);
            } else if (hasLogs(manualFolder)) {
                d.logsFolder = manualFolder;
                d.logsBytes = AppStorageMover.computeDirSize(manualFolder);
            }
        }
        if (d.logsFolder == null) {
            File defLogs = AppPaths.defaultLogsDir();
            if (hasLogs(defLogs)) {
                d.logsFolder = defLogs;
                d.logsBytes = AppStorageMover.computeDirSize(defLogs);
            }
        }
        return d;
    }

    private static boolean hasLogs(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File[] files = dir.listFiles(f -> f.isFile() && f.getName().endsWith(".log"));
        return files != null && files.length > 0;
    }

    static void showDialog(Context context, File manualFolder, boolean tryRoot, Callback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            Detected d = scan(context, manualFolder, tryRoot);
            main.post(() -> buildAndShowDialog(context, d, manualFolder, tryRoot, callback));
        }, "fh2 legacy scan").start();
    }

    private static void buildAndShowDialog(Context context, Detected d, File manualFolder,
                                           boolean tryRoot, Callback callback) {
        int pad = Math.round(18 * context.getResources().getDisplayMetrics().density);
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(pad, pad / 2, pad, pad / 2);

        TextView intro = new TextView(context);
        intro.setText(tr(R.string.legacy_intro));
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        intro.setTextColor(0xFFB8B8C2);
        intro.setPadding(0, 0, 0, pad / 2);
        panel.addView(intro);

        CheckBox cbGame = addCheckRow(context, panel, tr(R.string.legacy_item_game),
                d.gamePath != null ? d.gamePath.getAbsolutePath() : tr(R.string.legacy_item_game_missing),
                d.gamePath != null);

        CheckBox cbShaders = addCheckRow(context, panel, tr(R.string.legacy_item_shaders),
                d.shaderFile != null ? d.shaderFile.getAbsolutePath() + " (" + AppStorageMover.formatBytes(d.shaderFile.length()) + ")"
                        : tr(R.string.legacy_item_shaders_missing),
                d.shaderFile != null);

        CheckBox cbSave = addCheckRow(context, panel, tr(R.string.legacy_item_save),
                d.saveFolder != null
                        ? (d.saveFromRoot ? tr(R.string.legacy_root_prefix, d.saveFolder.getAbsolutePath())
                                : d.saveFolder.getAbsolutePath() + " (" + AppStorageMover.formatBytes(d.saveBytes) + ")")
                        : tr(R.string.legacy_item_private_missing),
                d.saveFolder != null);

        CheckBox cbPipeline = addCheckRow(context, panel, tr(R.string.legacy_item_pipeline),
                d.pipelineFile != null
                        ? (d.pipelineFromRoot ? tr(R.string.legacy_root_prefix, d.pipelineFile.getAbsolutePath())
                                : d.pipelineFile.getAbsolutePath() + " (" + AppStorageMover.formatBytes(d.pipelineBytes) + ")")
                        + "\n" + tr(R.string.legacy_item_pipeline_note)
                        : tr(R.string.legacy_item_pipeline_desc) + "\n" + tr(R.string.legacy_item_private_missing),
                d.pipelineFile != null);

        CheckBox cbLogs = addCheckRow(context, panel, tr(R.string.legacy_item_logs),
                d.logsFolder != null ? d.logsFolder.getAbsolutePath() + " (" + AppStorageMover.formatBytes(d.logsBytes) + ")"
                        : tr(R.string.legacy_item_logs_missing),
                d.logsFolder != null);

        AlertDialog.Builder builder = new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(tr(R.string.legacy_title))
                .setView(panel)
                .setPositiveButton(tr(R.string.legacy_import_selected), (dialog, which) -> {
                    boolean wantGame = cbGame.isChecked() && d.gamePath != null;
                    boolean wantShaders = cbShaders.isChecked() && d.shaderFile != null;
                    boolean wantSave = cbSave.isChecked() && d.saveFolder != null;
                    boolean wantPipeline = cbPipeline.isChecked() && d.pipelineFile != null;
                    boolean wantLogs = cbLogs.isChecked() && d.logsFolder != null;
                    if (!wantGame && !wantShaders && !wantSave && !wantPipeline && !wantLogs) {
                        callback.onComplete(tr(R.string.legacy_nothing_selected));
                        return;
                    }
                    if (wantSave && SaveTransfer.hasSave(AppPaths.userRoot(context))) {
                        new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle(tr(R.string.legacy_overwrite_title))
                                .setMessage(tr(R.string.legacy_overwrite_message))
                                .setPositiveButton(tr(R.string.legacy_overwrite_yes), (d2, w2) ->
                                        executeImport(context, d, wantGame, wantShaders, true, wantPipeline, wantLogs, callback))
                                .setNegativeButton(tr(R.string.legacy_overwrite_skip), (d2, w2) ->
                                        executeImport(context, d, wantGame, wantShaders, false, wantPipeline, wantLogs, callback))
                                .show();
                        return;
                    }
                    executeImport(context, d, wantGame, wantShaders, wantSave, wantPipeline, wantLogs, callback);
                })
                .setNeutralButton(tr(R.string.legacy_pick_backup), (dialog, which) -> callback.onPickBackupFolder())
                .setNegativeButton(tr(R.string.cancel), null);

        if (!tryRoot && d.rootAvailable && (d.saveFolder == null || d.pipelineFile == null)) {
            builder.setTitle(tr(R.string.legacy_title_root));
            TextView rootNote = new TextView(context);
            rootNote.setText(tr(R.string.legacy_root_tip));
            rootNote.setTextColor(Menu.AMBER);
            rootNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            rootNote.setPadding(0, pad / 3, 0, 0);
            rootNote.setOnClickListener(v -> showDialog(context, manualFolder, true, callback));
            panel.addView(rootNote);
        }
        builder.show();
    }

    private static CheckBox addCheckRow(Context context, LinearLayout parent, String title,
                                        String detail, boolean available) {
        CheckBox cb = new CheckBox(context);
        cb.setText(title);
        cb.setChecked(available);
        cb.setEnabled(available);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        parent.addView(cb);

        TextView tv = new TextView(context);
        tv.setText(detail);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTextColor(available ? 0xFFA4D4B4 : 0xFF7D7D88);
        int indent = Math.round(32 * context.getResources().getDisplayMetrics().density);
        tv.setPadding(indent, 0, 0, Math.round(8 * context.getResources().getDisplayMetrics().density));
        parent.addView(tv);
        return cb;
    }

    private static void executeImport(Context context, Detected d,
                                      boolean wantGame, boolean wantShaders, boolean wantSave,
                                      boolean wantPipeline, boolean wantLogs, Callback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            List<String> done = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            if (wantGame && d.gamePath != null) {
                if (d.gameIsIso) {
                    GameOptions.setCommit(context, GameOptions.GAME_ISO, d.gamePath.getAbsolutePath());
                    GameOptions.setCommit(context, GameOptions.GAME_FOLDER, "");
                } else {
                    GameOptions.setCommit(context, GameOptions.GAME_FOLDER, d.gamePath.getAbsolutePath());
                    GameOptions.setCommit(context, GameOptions.GAME_ISO, "");
                }
                done.add(tr(R.string.legacy_done_game));
            }
            if (wantShaders && d.shaderFile != null) {
                GameOptions.setCommit(context, GameOptions.SHADER_PATH, d.shaderFile.getAbsolutePath());
                done.add(tr(R.string.legacy_done_shaders));
            }
            if (wantSave && d.saveFolder != null) {
                try {
                    if (d.saveFromRoot) {
                        copyRootSaves(d.saveFolder.getAbsolutePath(), AppPaths.userRoot(context));
                    } else {
                        SaveTransfer.importFrom(context, d.saveFolder);
                        File toml = new File(d.saveFolder, "fh2.toml");
                        if (toml.isFile()) {
                            AppStorageMover.copyAndVerifyFile(toml, new File(AppPaths.userRoot(context), "fh2.toml"));
                        }
                    }
                    done.add(tr(R.string.legacy_done_saves));
                } catch (Exception e) {
                    Log.w(TAG, "Save import failed", e);
                    errors.add(tr(R.string.legacy_err_saves, e.getMessage()));
                }
            }
            if (wantPipeline && d.pipelineFile != null) {
                try {
                    File dst = new File(AppPaths.userRoot(context), "cache/nfsmw_nativo_pipelines.bin");
                    if (d.pipelineFromRoot) {
                        copyRootFile(d.pipelineFile.getAbsolutePath(), dst);
                    } else {
                        AppStorageMover.copyAndVerifyFile(d.pipelineFile, dst);
                    }
                    done.add(tr(R.string.legacy_done_pipeline));
                } catch (Exception e) {
                    Log.w(TAG, "Pipeline import failed", e);
                    errors.add(tr(R.string.legacy_err_pipeline, e.getMessage()));
                }
            }
            if (wantLogs && d.logsFolder != null) {
                try {
                    File dstLogs = AppPaths.logsDir(context);
                    dstLogs.mkdirs();
                    File[] logs = d.logsFolder.listFiles(f -> f.isFile() && f.getName().endsWith(".log"));
                    int count = 0;
                    if (logs != null) {
                        for (File f : logs) {
                            File dst = new File(dstLogs, f.getName());
                            if (!f.getAbsolutePath().equals(dst.getAbsolutePath())) {
                                AppStorageMover.copyAndVerifyFile(f, dst);
                                count++;
                            }
                        }
                    }
                    done.add(count > 0 ? tr(R.string.legacy_done_logs, count) : tr(R.string.legacy_done_logs_same));
                } catch (Exception e) {
                    errors.add(tr(R.string.legacy_err_logs, e.getMessage()));
                }
            }
            StringBuilder summary = new StringBuilder();
            if (!done.isEmpty()) summary.append(String.join(" · ", done));
            if (!errors.isEmpty()) {
                if (summary.length() > 0) summary.append("\n");
                summary.append(tr(R.string.legacy_errors, String.join("; ", errors)));
            }
            String text = summary.length() > 0 ? summary.toString() : tr(R.string.legacy_nothing_imported);
            main.post(() -> callback.onComplete(text));
        }, "fh2 legacy import").start();
    }

    private static boolean rootExists(String path) {
        try {
            Process p = new ProcessBuilder("su", "-c", "test -e \"" + path + "\"").start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void copyRootFile(String remotePath, File localDst) throws IOException, InterruptedException {
        File parent = localDst.getParentFile();
        if (parent != null) parent.mkdirs();
        Process p = new ProcessBuilder("su", "-c", "cat \"" + remotePath + "\"").start();
        try (InputStream in = p.getInputStream();
             FileOutputStream out = new FileOutputStream(localDst)) {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.getFD().sync();
        }
        int code = p.waitFor();
        if (code != 0) throw new IOException("su cat exited " + code);
    }

    private static void copyRootSaves(String remoteUserDir, File localUserDir) throws IOException, InterruptedException {
        localUserDir.mkdirs();
        String cmd = "cp -r \"" + remoteUserDir + "/\"* \"" + localUserDir.getAbsolutePath() + "/\"";
        Process p = new ProcessBuilder("su", "-c", cmd).start();
        int code = p.waitFor();
        if (code != 0) throw new IOException("su copy exited " + code);
    }
}

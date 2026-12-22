package com.forzahorizon2.android;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.util.TypedValue;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.forzahorizon2.android.AppLanguage.tr;

/**
 * Safely migrates saves/user data or app files (cache/backups/logs) between locations:
 * 1. Check destination is writable and has sufficient free space (StatFs).
 * 2. If destination already contains compatible files, prompt: Use existing / Overwrite / Cancel.
 * 3. Copy recursively on a background thread reporting file count and bytes.
 * 4. Verify every file's relative path and exact byte size matches.
 * 5. Commit the new preference ONLY after 100% verification succeeds.
 * 6. Delete the old directory only after commit succeeds (safe rollback on any failure).
 */
final class AppStorageMover {
    interface ProgressListener {
        void onProgress(String phase, int filesDone, int totalFiles, long bytesDone, long totalBytes);
    }

    interface Callback {
        void onDone(boolean success, String message);
    }

    private static final class FileEntry {
        final File source;
        final String relPath;
        final long size;

        FileEntry(File source, String relPath, long size) {
            this.source = source;
            this.relPath = relPath;
            this.size = size;
        }
    }

    private AppStorageMover() {
    }

    static boolean isWritableDirectory(File dir) {
        if (dir == null) return false;
        if (!dir.exists() && !dir.mkdirs()) return false;
        if (!dir.isDirectory()) return false;
        File probe = new File(dir, ".fh2_write_probe_" + System.nanoTime());
        try {
            if (!probe.createNewFile()) return false;
            return probe.delete();
        } catch (IOException e) {
            return false;
        }
    }

    static long freeBytes(File dir) {
        try {
            File target = dir;
            while (target != null && !target.exists()) {
                target = target.getParentFile();
            }
            if (target == null) return -1;
            StatFs fs = new StatFs(target.getAbsolutePath());
            return fs.getAvailableBytes();
        } catch (IllegalArgumentException e) {
            return -1;
        }
    }

    static boolean hasCompatibleUserData(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File[] children = dir.listFiles();
        if (children == null) return false;
        for (File c : children) {
            String n = c.getName();
            if ((c.isDirectory() && (n.matches("[0-9A-Fa-f]{16}") || "achievements".equals(n)))
                    || (c.isFile() && "fh2.toml".equals(n))) {
                return true;
            }
        }
        return false;
    }

    static boolean hasCompatibleAppData(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File cache = new File(dir, "cache");
        File logs = new File(dir, "logs");
        File backups = new File(dir, "backups");
        return hasFiles(cache) || hasFiles(logs) || hasFiles(backups);
    }

    private static boolean hasFiles(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File[] children = dir.listFiles();
        return children != null && children.length > 0;
    }

    /** Copies src file to dst and verifies exact byte size match. */
    static void copyAndVerifyFile(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("mkdir " + parent);
        }
        byte[] buf = new byte[256 * 1024];
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.getFD().sync();
        }
        if (!dst.isFile() || dst.length() != src.length()) {
            throw new IOException("Size mismatch for " + dst.getName()
                    + " (expected " + src.length() + ", got " + dst.length() + ")");
        }
    }

    static long computeDirSize(File dir) {
        if (dir == null || !dir.exists()) return 0;
        if (dir.isFile()) return dir.length();
        long sum = 0;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) sum += computeDirSize(c);
        }
        return sum;
    }

    static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
        return String.format(Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private static void collectEntries(File root, File current, List<FileEntry> out) {
        if (current == null || !current.exists()) return;
        File[] children = current.listFiles();
        if (children == null) return;
        String rootPath = root.getAbsolutePath();
        for (File c : children) {
            if (c.isDirectory()) {
                collectEntries(root, c, out);
            } else if (c.isFile()) {
                String path = c.getAbsolutePath();
                String rel = path.startsWith(rootPath + File.separator)
                        ? path.substring(rootPath.length() + 1)
                        : c.getName();
                out.add(new FileEntry(c, rel, c.length()));
            }
        }
    }

    /**
     * Interactive safe move for user saves (`userRoot`).
     * Passing `newDir == null` resets to internal default (`AppPaths.defaultUserRoot`).
     */
    static void moveUserRoot(Context context, File newDir, Callback callback) {
        File oldDir = AppPaths.userRoot(context);
        File targetDir = newDir != null ? newDir : AppPaths.defaultUserRoot(context);
        String prefValue = newDir != null ? newDir.getAbsolutePath() : "";
        if (samePath(oldDir, targetDir)) {
            callback.onDone(true, tr(R.string.storage_already_using, targetDir.getAbsolutePath()));
            return;
        }
        if (!isWritableDirectory(targetDir)) {
            callback.onDone(false, tr(R.string.storage_not_writable, targetDir.getAbsolutePath()));
            return;
        }
        if (hasCompatibleUserData(targetDir)) {
            new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(tr(R.string.storage_existing_saves_title))
                    .setMessage(tr(R.string.storage_existing_saves_msg, targetDir.getAbsolutePath()))
                    .setPositiveButton(tr(R.string.storage_btn_use_existing), (d, w) -> {
                        GameOptions.setCommit(context, GameOptions.SAVES_PATH, prefValue);
                        callback.onDone(true, tr(R.string.storage_switched_saves, targetDir.getAbsolutePath()));
                    })
                    .setNeutralButton(tr(R.string.storage_btn_replace), (d, w) ->
                            runPairMove(context, tr(R.string.storage_moving_saves),
                                    new File[] {oldDir}, new File[] {targetDir},
                                    GameOptions.SAVES_PATH, prefValue, true, callback))
                    .setNegativeButton(tr(R.string.cancel), (d, w) -> callback.onDone(false, tr(R.string.storage_cancelled)))
                    .show();
            return;
        }
        runPairMove(context, tr(R.string.storage_moving_saves),
                new File[] {oldDir}, new File[] {targetDir},
                GameOptions.SAVES_PATH, prefValue, false, callback);
    }

    /**
     * Interactive safe move for app files (`cache/`, `logs/`, `backups/`).
     * Passing `newBase == null` resets to defaults (internal cache + jogos/fh2-logs + jogos/ForzaHorizon2-saves).
     */
    static void moveAppDataRoot(Context context, File newBase, Callback callback) {
        File oldCache = AppPaths.cacheRoot(context);
        File oldLogs = AppPaths.logsDir(context);
        File oldBackups = AppPaths.backupsDir(context);
        File newCache = newBase != null ? new File(newBase, "cache") : AppPaths.defaultCacheRoot(context);
        File newLogs = newBase != null ? new File(newBase, "logs") : AppPaths.defaultLogsDir();
        File newBackups = newBase != null ? new File(newBase, "backups") : AppPaths.defaultBackupsDir();
        File targetCheck = newBase != null ? newBase : AppPaths.defaultCacheRoot(context);
        String prefValue = newBase != null ? newBase.getAbsolutePath() : "";

        if (samePath(oldCache, newCache) && samePath(oldLogs, newLogs)) {
            callback.onDone(true, tr(R.string.storage_already_default_app));
            return;
        }
        if (!isWritableDirectory(targetCheck)) {
            callback.onDone(false, tr(R.string.storage_not_writable, targetCheck.getAbsolutePath()));
            return;
        }
        if (newBase != null && hasCompatibleAppData(newBase)) {
            new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(tr(R.string.storage_existing_app_title))
                    .setMessage(tr(R.string.storage_existing_app_msg, newBase.getAbsolutePath()))
                    .setPositiveButton(tr(R.string.storage_btn_use_existing), (d, w) -> {
                        GameOptions.setCommit(context, GameOptions.APP_DATA_PATH, prefValue);
                        callback.onDone(true, tr(R.string.storage_switched_app, newBase.getAbsolutePath()));
                    })
                    .setNeutralButton(tr(R.string.storage_btn_replace), (d, w) ->
                            runPairMove(context, tr(R.string.storage_moving_app),
                                    new File[] {oldCache, oldLogs, oldBackups},
                                    new File[] {newCache, newLogs, newBackups},
                                    GameOptions.APP_DATA_PATH, prefValue, true, callback))
                    .setNegativeButton(tr(R.string.cancel), (d, w) -> callback.onDone(false, tr(R.string.storage_cancelled)))
                    .show();
            return;
        }
        runPairMove(context, tr(R.string.storage_moving_app),
                new File[] {oldCache, oldLogs, oldBackups},
                new File[] {newCache, newLogs, newBackups},
                GameOptions.APP_DATA_PATH, prefValue, false, callback);
    }

    private static boolean samePath(File a, File b) {
        try {
            return a.getCanonicalPath().equals(b.getCanonicalPath());
        } catch (IOException e) {
            return a.getAbsolutePath().equals(b.getAbsolutePath());
        }
    }

    private static void runPairMove(Context context, String title,
                                    File[] oldDirs, File[] newDirs,
                                    String prefKey, String prefValue,
                                    boolean destHadFiles, Callback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        int pad = Math.round(20 * context.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, pad / 2);
        TextView statusText = new TextView(context);
        statusText.setText(tr(R.string.storage_preparing));
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        ProgressBar bar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setMax(100);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bp.topMargin = pad / 2;
        box.addView(statusText);
        box.addView(bar, bp);

        AlertDialog dialog = new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setView(box)
                .setCancelable(false)
                .create();
        dialog.show();

        new Thread(() -> {
            List<File> createdFiles = new ArrayList<>();
            try {
                // 1. Enumerate files and check space
                int totalFiles = 0;
                long totalBytes = 0;
                List<List<FileEntry>> batches = new ArrayList<>();
                for (int i = 0; i < oldDirs.length; i++) {
                    List<FileEntry> list = new ArrayList<>();
                    collectEntries(oldDirs[i], oldDirs[i], list);
                    batches.add(list);
                    totalFiles += list.size();
                    for (FileEntry e : list) totalBytes += e.size;
                }
                long needed = totalBytes + 16L * 1024 * 1024;
                long avail = freeBytes(newDirs[0]);
                if (avail >= 0 && avail < needed) {
                    throw new IOException(tr(R.string.storage_no_space, formatBytes(needed), formatBytes(avail)));
                }

                // 2. Copy all files
                int filesDone = 0;
                long bytesDone = 0;
                final int finalTotalFiles = totalFiles;
                final long finalTotalBytes = totalBytes;
                for (int i = 0; i < oldDirs.length; i++) {
                    if (!newDirs[i].exists() && !newDirs[i].mkdirs()) {
                        throw new IOException(tr(R.string.could_not_create) + newDirs[i].getAbsolutePath());
                    }
                    for (FileEntry e : batches.get(i)) {
                        File dst = new File(newDirs[i], e.relPath);
                        if (!destHadFiles && !dst.exists()) {
                            createdFiles.add(dst);
                        }
                        copyAndVerifyFile(e.source, dst);
                        filesDone++;
                        bytesDone += e.size;
                        final int fd = filesDone;
                        final long bd = bytesDone;
                        main.post(() -> {
                            bar.setIndeterminate(false);
                            int pct = finalTotalBytes > 0 ? (int) Math.min(100, bd * 100 / finalTotalBytes) : 100;
                            bar.setProgress(pct);
                            statusText.setText(tr(R.string.storage_copying, fd, finalTotalFiles,
                                    formatBytes(bd), formatBytes(finalTotalBytes)));
                        });
                    }
                }

                // 3. Full verification pass (relative path + exact byte size)
                main.post(() -> statusText.setText(tr(R.string.storage_verifying)));
                for (int i = 0; i < oldDirs.length; i++) {
                    for (FileEntry e : batches.get(i)) {
                        File dst = new File(newDirs[i], e.relPath);
                        if (!dst.isFile()) {
                            throw new IOException(tr(R.string.storage_verify_missing, e.relPath));
                        }
                        if (dst.length() != e.size) {
                            throw new IOException(tr(R.string.storage_verify_size, e.relPath));
                        }
                    }
                }

                // 4. Commit new preference ONLY after 100% verification
                GameOptions.setCommit(context, prefKey, prefValue);

                // 5. Delete old directories after commit succeeds
                main.post(() -> statusText.setText(tr(R.string.storage_cleaning)));
                for (int i = 0; i < oldDirs.length; i++) {
                    if (oldDirs[i].exists() && !samePath(oldDirs[i], newDirs[i])) {
                        GameActivity.deleteTree(oldDirs[i]);
                    }
                }

                final int copiedCount = filesDone;
                final long copiedBytes = bytesDone;
                main.post(() -> {
                    dialog.dismiss();
                    callback.onDone(true, tr(R.string.storage_moved_ok, copiedCount, formatBytes(copiedBytes)));
                });
            } catch (Exception err) {
                // Roll back newly created destination files so nothing half-copied remains
                for (File f : createdFiles) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                main.post(() -> {
                    dialog.dismiss();
                    callback.onDone(false, tr(R.string.storage_move_failed, err.getMessage()));
                });
            }
        }, "fh2 storage mover").start();
    }
}

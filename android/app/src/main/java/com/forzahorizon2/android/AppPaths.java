package com.forzahorizon2.android;

import android.content.Context;
import android.os.Environment;

import java.io.File;

/**
 * Single source of truth for all app-managed storage paths (saves, shader/pipeline caches,
 * automatic save backups, exports, and session logs).
 *
 * NOTE: GPU drivers (gpu_drivers/) and hooks (gpu_hooks/) MUST remain in private internal
 * storage (context.getFilesDir()), because Android / libadrenotools refuses to dlopen() .so
 * libraries from /sdcard or external storage.
 */
final class AppPaths {
    private AppPaths() {
    }

    static File defaultAppRoot(Context context) {
        return new File(context.getFilesDir(), "fh2");
    }

    static File defaultUserRoot(Context context) {
        return new File(defaultAppRoot(context), "user");
    }

    static File defaultCacheRoot(Context context) {
        return new File(defaultAppRoot(context), "cache");
    }

    static File defaultLogsDir() {
        return new File(Environment.getExternalStorageDirectory(), "jogos/fh2-logs");
    }

    static File defaultBackupsDir() {
        return new File(Environment.getExternalStorageDirectory(), MainActivity.GAME_FOLDER_NAME + "-saves");
    }

    static File defaultExportsDir() {
        return new File(Environment.getExternalStorageDirectory(),
                MainActivity.GAME_FOLDER_NAME + "-saves-exportados");
    }

    /** True if the user configured a custom saves/user data root. */
    static boolean isCustomUserRoot(Context context) {
        String custom = GameOptions.get(context, GameOptions.SAVES_PATH).trim();
        return !custom.isEmpty();
    }

    /** True if the user configured a custom app files/cache/logs root. */
    static boolean isCustomAppDataRoot(Context context) {
        String custom = GameOptions.get(context, GameOptions.APP_DATA_PATH).trim();
        return !custom.isEmpty();
    }

    /** Saves, profile folder, achievements, and fh2.toml. */
    static File userRoot(Context context) {
        String custom = GameOptions.get(context, GameOptions.SAVES_PATH).trim();
        if (!custom.isEmpty()) {
            File dir = new File(custom);
            if (dir.isAbsolute()) {
                return dir;
            }
        }
        return defaultUserRoot(context);
    }

    /** Optional custom base folder for cache/, logs/, backups/, and exports/; null when using defaults. */
    static File customAppDataRoot(Context context) {
        String custom = GameOptions.get(context, GameOptions.APP_DATA_PATH).trim();
        if (!custom.isEmpty()) {
            File dir = new File(custom);
            if (dir.isAbsolute()) {
                return dir;
            }
        }
        return null;
    }

    /** Pipeline and shader caches (nfsmw_nativo_pipelines.bin, Vulkan caches). */
    static File cacheRoot(Context context) {
        File custom = customAppDataRoot(context);
        return custom != null ? new File(custom, "cache") : defaultCacheRoot(context);
    }

    /** Session logs (fh2_<date>_<time>.log and _uso.log). */
    static File logsDir(Context context) {
        File custom = customAppDataRoot(context);
        return custom != null ? new File(custom, "logs") : defaultLogsDir();
    }

    /** Automatic pre-launch save backups. */
    static File backupsDir(Context context) {
        File custom = customAppDataRoot(context);
        return custom != null ? new File(custom, "backups") : defaultBackupsDir();
    }

    /** Manual save exports. */
    static File exportsDir(Context context) {
        File custom = customAppDataRoot(context);
        return custom != null ? new File(custom, "exports") : defaultExportsDir();
    }

    /** Ensures the core runtime directories exist and returns true if userRoot & cacheRoot are ready. */
    static boolean ensureRuntimeDirs(Context context) {
        File u = userRoot(context);
        File c = cacheRoot(context);
        File l = logsDir(context);
        u.mkdirs();
        c.mkdirs();
        l.mkdirs();
        return u.isDirectory() && c.isDirectory();
    }

    /** Human-readable path label for UI rows. */
    static String describeUserRoot(Context context) {
        File root = userRoot(context);
        return (isCustomUserRoot(context) ? "Custom: " : "Internal (default): ") + root.getAbsolutePath();
    }

    /** Human-readable path label for UI rows. */
    static String describeAppDataRoot(Context context) {
        File custom = customAppDataRoot(context);
        if (custom != null) {
            return "Custom: " + custom.getAbsolutePath();
        }
        return "Default (internal cache + jogos/fh2-logs)";
    }
}

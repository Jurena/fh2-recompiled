package com.forzahorizon2.android;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.widget.Toast;

import static com.forzahorizon2.android.AppLanguage.tr;

import java.io.File;

/**
 * Exported trampoline activity for pinned home-screen shortcuts and frontend launchers
 * (Cocoon, Avalon, ES-DE, etc.). Validates that storage permission and game files exist, then
 * launches GameActivity directly (isolated :game process) and finishes immediately so Back
 * never bounces to MainActivity.
 */
public final class LaunchGameActivity extends Activity {
    static final String ACTION_LAUNCH_GAME = "com.forzahorizon2.android.ACTION_LAUNCH_GAME";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (canDirectLaunch()) {
            Diagnostics.recordLaunch(this);
            Intent game = new Intent(this, GameActivity.class);
            game.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(game);
            finish();
            return;
        }
        Toast.makeText(this, tr(R.string.shortcut_needs_game), Toast.LENGTH_LONG).show();
        Intent launcher = new Intent(this, MainActivity.class);
        launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(launcher);
        finish();
    }

    private boolean canDirectLaunch() {
        boolean hasAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? Environment.isExternalStorageManager()
                : checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED;
        if (!hasAccess) return false;
        File iso = GameIso.chosen(this);
        if (iso != null && iso.isFile()) return true;
        File folder = MainActivity.resolvedGameRoot(this);
        return GameFolderDiscovery.isValidExtractedFolder(folder);
    }
}

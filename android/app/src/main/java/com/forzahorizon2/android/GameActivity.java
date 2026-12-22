package com.forzahorizon2.android;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import static com.forzahorizon2.android.AppLanguage.tr;


import org.libsdl.app.SDLActivity;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

public final class GameActivity extends SDLActivity
        implements TouchControlsView.Host, InputManager.InputDeviceListener, SensorEventListener {
    private static final String TAG = "FH2";
    private static final String SETTINGS = "fh2.toml";

    private String gameRoot;
    private String userRoot;
    private String cacheRoot;
    private TouchControlsView controls;
    private LinearLayout toolbar;
    private InputManager inputManager;
    private SensorManager sensorManager;
    private Sensor gravity;

    private static native float nativeFps();
    // Images presented to the screen since the start (present_frame_gen: twice the game's frames).
    private static native long nativePresentedFrames();
    private static native float nativeFrameMs();
    private static native float nativeFrameGenHoldMs();
    private static native float nativeFrameGenGpuMs();
    private static native void nativeSetFrameGen(boolean enabled, int multiplier);
    // Relative HDR (android_hdr.cpp): the display's current HDR/SDR ratio, for the presenter's highlights.
    private static native void nativeSetHdrHeadroom(float ratio);
    /** The screen's width / height when the picture is stretched to it, 0 when it is not (app/src/fh2_tela.cpp). */
    private static native void nativeSetScreenAspect(float aspect);

    // Relative HDR's listener of the display's HDR/SDR ratio while the game is in front (null otherwise).
    private Display hdrDisplay;
    private java.util.function.Consumer<Display> hdrRatioListener;

    private final Handler clock = new Handler(Looper.getMainLooper());
    private boolean stretched = true;
    // The old stretch: the whole screen without widening the world (aspect 0), as before 0.4.5. A quick fix for
    // screens narrower than 16:9, where the widened mode pushes the minimap and speedometer off the sides.
    private boolean stretchedLegacy;
    private LinearLayout hudOverlay;
    private TextView fpsLabel;
    private TextView latencyLabel;
    private FrametimeGraphView graphView;
    private TextView usageLabel;
    private View quickMenuView;
    private View[] quickMenuFirstFocus = new View[1];
    private boolean quickMenuOpen = false;
    private String activeOverlayMode = GameOptions.OVERLAY_OFF;
    private boolean initialFrameGenEnabled;
    private int initialFrameGenMultiplier;
    private volatile boolean pendingFrameGenEnabled;
    private volatile int pendingFrameGenMultiplier;
    private boolean benchUsage;
    private SecondScreenPresentation secondScreen;
    private DisplayManager displayManager;
    private DisplayManager.DisplayListener displayListener;
    private boolean exitingGame = false;
    // Last sampled telemetry strings for live mode switches / second screen sync.
    private volatile String lastUsageText = "GPU --  CPU --  RAM --";
    private volatile String lastPowerText = "PWR --";
    private volatile float lastFps = -1f;
    private volatile float lastFrameMs = -1f;
    private volatile float lastScreenRate = -1f;
    // When the mouse's pointer capture was last asked for.
    private long lastMouseCapture;
    // A mouse was used since the last one was unplugged.
    private boolean mouseSeen;
    // How often the pointer capture is asked for again, so that it stays on the game's surface.
    private static final long MOUSE_CAPTURE_INTERVAL = 250;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLanguage.wrap(base));
    }

    @Override
    protected void onCreate(Bundle state) {
        if (state != null) {
            // Configuration changes do not recreate this screen (configChanges in the manifest), so a saved state
            // means the process died (the game closed, or Android reclaimed it) and Android brought the game screen
            // back by itself. The game cannot resume from there, and one that closes while loading would reopen in
            // a loop: go back to the launcher instead.
            Log.w(TAG, "Tela do jogo recriada depois que o processo morreu: volta ao launcher");
            super.onCreate(state);
            finish();
            return;
        }
        // The extracted folder or the disc image itself (GameIso): the SDK mounts either.
        gameRoot = GameIso.gameDataRoot(this).getAbsolutePath();
        userRoot = AppPaths.userRoot(this).getAbsolutePath();
        cacheRoot = AppPaths.cacheRoot(this).getAbsolutePath();
        AppPaths.ensureRuntimeDirs(this);
        new File(userRoot).mkdirs();
        new File(cacheRoot).mkdirs();
        // The native side keeps fh2.toml, the pipeline cache and its logs in the "executable folder", which
        // for app_process would be /system/bin (see GetExecutableFolder in filesystem_posix.cpp).
        try {
            Os.setenv("REX_APP_FOLDER", userRoot, true);
        } catch (ErrnoException e) {
            Log.w(TAG, "REX_APP_FOLDER", e);
        }
        installSettings();
        backUpSaves();
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        super.onCreate(state);
        useWholeScreen();
        hideSystemBars();

        ViewGroup root = findViewById(android.R.id.content);
        controls = new TouchControlsView(this);
        controls.setHost(this);
        root.addView(controls, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.FILL));
        toolbar = buildToolbar();
        toolbar.setVisibility(View.GONE);
        // In the middle of the screen, the one area the default layout leaves free, so no control hides under it.
        FrameLayout.LayoutParams barParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(toolbar, barParams);
        stretched = controls.stretch;
        stretchedLegacy = controls.stretchLegacy;
        layoutSurface();
        // Track initial FG state for "Restart required" badge in Quick Menu
        initialFrameGenEnabled = GameOptions.flag(this, GameOptions.FRAME_GEN);
        initialFrameGenMultiplier = GameOptions.frameGenMultiplier(this);
        pendingFrameGenEnabled = initialFrameGenEnabled;
        pendingFrameGenMultiplier = initialFrameGenMultiplier;

        // The bench's fh2.uso forces full Performance overlay for that run.
        benchUsage = getIntent() != null && getIntent().getBooleanExtra("fh2.uso", false);
        activeOverlayMode = benchUsage ? GameOptions.OVERLAY_PERF : GameOptions.overlayMode(this);

        hudOverlay = new LinearLayout(this);
        hudOverlay.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        lp.setMargins(dp(12), dp(12), 0, 0);
        root.addView(hudOverlay, lp);

        fpsLabel = overlayLabel(tr(R.string.overlay_fps_placeholder));
        hudOverlay.addView(fpsLabel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        latencyLabel = overlayLabel("");
        latencyLabel.setTextColor(0xFF7DD3FC);
        latencyLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        latencyLabel.setVisibility(View.GONE);
        LinearLayout.LayoutParams latp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        latp.topMargin = dp(2);
        hudOverlay.addView(latencyLabel, latp);

        graphView = new FrametimeGraphView(this);
        graphView.setDualMode(GameOptions.isPacedTelemetry(this));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(dp(210), dp(72));
        gp.topMargin = dp(4);
        hudOverlay.addView(graphView, gp);

        usageLabel = overlayLabel(tr(R.string.overlay_usage_placeholder) + "\n" + tr(R.string.overlay_power_placeholder));
        LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        up.topMargin = dp(2);
        hudOverlay.addView(usageLabel, up);

        // Quick Menu overlay for top screen (used when Second Screen is OFF or unavailable)
        quickMenuView = InGameMenuOverlay.buildTopScreenOverlay(this, quickMenuActions, quickMenuFirstFocus);
        quickMenuView.setVisibility(View.GONE);
        root.addView(quickMenuView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.FILL));

        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        setupDisplayListener();
        syncSecondScreen();
        applyOverlayMode();
        startFpsSampler();
        startUsageMonitor();
        // "Gravar perfil de desempenho (root)": once, in this game, then the option turns itself off.
        if (GameOptions.flag(this, GameOptions.ROOT_PROFILE)) {
            GameOptions.flag(this, GameOptions.ROOT_PROFILE, false);
            RootDiagnostics.profileLater(android.os.Process.myPid(), sessionLogBase(), 60);
        }

        inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            gravity = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY);
            if (gravity == null) {
                gravity = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            }
        }
    }

    /*
     * Safety copy of the player's progress before the game runs: the profile folders (16 hex digits, the XUID, with
     * the saves of every title inside) and achievements, about 8 MB. To Internal storage/jogos/ForzaHorizon2-saves/
     * <date>, keeping the first one and the newest SAVE_BACKUPS. A failure only logs: it never stops the game.
     */
    private static final int SAVE_BACKUPS = 10;

    private void backUpSaves() {
        File[] entries = new File(userRoot).listFiles(f -> f.isDirectory() &&
                (f.getName().matches("[0-9A-Fa-f]{16}") || f.getName().equals("achievements")));
        if (entries == null || entries.length == 0) {
            return;
        }
        File backups = AppPaths.backupsDir(this);
        String stamp = new java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.ROOT)
                .format(new java.util.Date());
        File target = new File(backups, stamp);
        try {
            SaveTransfer.hideFromGallery(backups);
            for (File entry : entries) {
                SaveTransfer.copyEntry(entry, new File(target, entry.getName()));
            }
            File[] old = backups.listFiles(File::isDirectory);
            if (old != null && old.length > SAVE_BACKUPS + 1) {
                java.util.Arrays.sort(old);  // the names are dates, so they sort by age
                // The first copy is never deleted: it is the progress from before any of the later runs.
                for (int i = 1; i < old.length - SAVE_BACKUPS; i++) {
                    deleteTree(old[i]);
                }
            }
            Log.i(TAG, "Cópia do save em " + target);
        } catch (IOException e) {
            Log.w(TAG, "Não foi possível copiar o save para " + target, e);
        }
    }

    static void copyTree(File source, File target) throws IOException {
        copyTree(source, target, f -> true);
    }

    /** Like copyTree, but skips the files and folders `keep` rejects. */
    static void copyTree(File source, File target, java.io.FileFilter keep) throws IOException {
        if (!keep.accept(source)) return;
        if (source.isDirectory()) {
            if (!target.mkdirs() && !target.isDirectory()) {
                throw new IOException("mkdir " + target);
            }
            File[] children = source.listFiles();
            if (children != null) {
                for (File child : children) {
                    copyTree(child, new File(target, child.getName()), keep);
                }
            }
        } else {
            java.nio.file.Files.copy(source.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    // SDL picks an orientation from the window size when it creates its window; the game is landscape only.
    @Override
    public void setOrientationBis(int w, int h, boolean resizable, String hint) {
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    // The image and the controls use all of the panel, camera cutout included, at its highest refresh rate
    // when the FPS limit asks for more than 60.
    private void useWholeScreen() {
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        int fps = Integer.parseInt(GameOptions.get(this, GameOptions.FPS));
        if (fps <= 0) {
            fps = 240;  // "Unlimited": the fastest mode the panel has.
        } else if (GameOptions.flag(this, GameOptions.FRAME_GEN)) {
            fps *= GameOptions.frameGenMultiplier(this);  // ZeroFG 1.3 MFG: 2x / 3x / 4x (capped to panel max below)
        }
        Log.i(TAG, "useWholeScreen: fpsLimit=" + fps);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Display display = getWindowManager().getDefaultDisplay();
            Display.Mode current = display.getMode();
            Log.i(TAG, "useWholeScreen: current display mode=" + current.getPhysicalWidth() + "x" +
                    current.getPhysicalHeight() + " @" + current.getRefreshRate() + " Hz");
            Display.Mode best = null;
            for (Display.Mode mode : display.getSupportedModes()) {
                Log.i(TAG, "useWholeScreen: available mode=" + mode.getPhysicalWidth() + "x" +
                        mode.getPhysicalHeight() + " @" + mode.getRefreshRate() + " Hz id=" + mode.getModeId());
                if (mode.getPhysicalWidth() != current.getPhysicalWidth()) {
                    continue;
                }
                // The lowest mode that still shows every frame the game makes.
                if (mode.getRefreshRate() + 0.5f >= fps &&
                        (best == null || mode.getRefreshRate() < best.getRefreshRate())) {
                    best = mode;
                }
            }
            if (best != null) {
                Log.i(TAG, "useWholeScreen: selected mode=" + best.getPhysicalWidth() + "x" +
                        best.getPhysicalHeight() + " @" + best.getRefreshRate() + " Hz id=" + best.getModeId());
                attrs.preferredDisplayModeId = best.getModeId();
            } else {
                // Fallback: Free (ou um alvo acima do que o painel suporta) - escolhe o modo de refresh mais
                // alto da mesma largura física, para não deixar a tela presa em 60 Hz.
                Display.Mode fastest = null;
                for (Display.Mode mode : display.getSupportedModes()) {
                    if (mode.getPhysicalWidth() != current.getPhysicalWidth()) {
                        continue;
                    }
                    if (fastest == null || mode.getRefreshRate() > fastest.getRefreshRate()) {
                        fastest = mode;
                    }
                }
                if (fastest != null) {
                    Log.w(TAG, "useWholeScreen: NO mode >=" + fps + " Hz at " +
                            current.getPhysicalWidth() + "px width; falling back to fastest mode " +
                            fastest.getPhysicalWidth() + "x" + fastest.getPhysicalHeight() +
                            " @" + fastest.getRefreshRate() + " Hz id=" + fastest.getModeId());
                    attrs.preferredDisplayModeId = fastest.getModeId();
                } else {
                    Log.w(TAG, "useWholeScreen: NO display mode found >=" + fps + " Hz at " +
                            current.getPhysicalWidth() + "px width; display stays at " +
                            current.getRefreshRate() + " Hz");
                }
            }
        }
        getWindow().setAttributes(attrs);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyGameStateAndFrameRate(fps);
    }

    // Tells Android 13+ (API 33+) we are actively playing so the scheduler/thermal governor keeps
    // clocks steady, and tells SurfaceFlinger (API 30+) our exact source frame rate so 30/60 Hz
    // cadence does not oscillate on 120 Hz panels like the AYN Thor Pro.
    private void applyGameStateAndFrameRate(int targetFps) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                android.app.GameManager gm = getSystemService(android.app.GameManager.class);
                if (gm != null) {
                    gm.setGameState(new android.app.GameState(false,
                            android.app.GameState.MODE_GAMEPLAY_INTERRUPTIBLE));
                    Log.i(TAG, "GameManager.setGameState: GAMEPLAY_INTERRUPTIBLE");
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "GameManager.setGameState", e);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mSurface != null && targetFps > 0 && targetFps <= 120) {
            try {
                android.view.SurfaceHolder holder = mSurface.getHolder();
                android.view.Surface surface = holder != null ? holder.getSurface() : null;
                if (surface != null && surface.isValid()) {
                    surface.setFrameRate((float) targetFps,
                            android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                            android.view.Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
                    Log.i(TAG, "Surface.setFrameRate: " + targetFps + " Hz FIXED_SOURCE");
                }
            } catch (Throwable e) {
                Log.w(TAG, "Surface.setFrameRate", e);
            }
        }
    }

    /*
     * The status and navigation bars hidden, the image and the controls under where they were. SDL hides them with
     * the deprecated setSystemUiVisibility flags, which some phones ignore or undo (POCO F6 with HyperOS: a black
     * status-bar-high band over the top of the game, controls and FPS included, and the gesture pill shown). Android
     * 11+ gets the current API; earlier versions keep SDL's flags. Applied again on every return to focus, after SDL.
     */
    private void hideSystemBars() {
        android.view.Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
            android.view.WindowInsetsController bars = window.getInsetsController();
            if (bars != null) {
                bars.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                bars.hide(android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars());
            }
            WindowManager.LayoutParams attrs = window.getAttributes();
            if (attrs.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS) {
                attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                window.setAttributes(attrs);
            }
        }
        // What the system really did, once it has settled, in the session's usage log.
        window.getDecorView().postDelayed(this::logScreenInsets, 500);
    }

    private String lastScreenInsets;

    // "[tela]" line in <session>_uso.log when it changes: whether the bars are visible, the room they take, the
    // cutout. A report from a phone where the band is still there then says why.
    private void logScreenInsets() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        android.view.WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
        if (insets == null) return;
        android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
        android.view.DisplayCutout cutout = insets.getDisplayCutout();
        View decor = getWindow().getDecorView();
        String line = "[tela] janela " + decor.getWidth() + "x" + decor.getHeight()
                + ", barra de status " + (insets.isVisible(android.view.WindowInsets.Type.statusBars()) ? "VISÍVEL" : "escondida")
                + ", navegação " + (insets.isVisible(android.view.WindowInsets.Type.navigationBars()) ? "VISÍVEL" : "escondida")
                + ", espaço das barras topo " + bars.top + " baixo " + bars.bottom + " esq " + bars.left + " dir " + bars.right
                + ", recorte " + (cutout == null ? "nenhum" : "topo " + cutout.getSafeInsetTop() + " baixo "
                + cutout.getSafeInsetBottom() + " esq " + cutout.getSafeInsetLeft() + " dir " + cutout.getSafeInsetRight());
        if (line.equals(lastScreenInsets)) return;
        lastScreenInsets = line;
        Log.i(TAG, line);
        try (java.io.FileWriter writer = new java.io.FileWriter(sessionLogBase() + "_uso.log", true)) {
            writer.write(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date())
                    + "  " + line + "\n");
        } catch (IOException ignored) {
            // Logcat has it.
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        // The game asks for the pointer capture again when the app comes back to the front; the
        // surface has to have it too, so the next mouse event asks for it again.
        lastMouseCapture = 0;
        if (inputManager != null) {
            inputManager.registerInputDeviceListener(this, null);
            refreshGamepads();
        }
        updateTiltListener();
        applyStretch(controls.stretch, controls.stretchLegacy);
        startRelativeHdr();
        syncSecondScreen();
        applyOverlayMode();
    }

    /*
     * Relative HDR (GameOptions.hdrRelative, present_hdr_relative in the presenter). The game's surface asks Android
     * for HDR headroom above the SDR white, and the display's ratio, which follows the brightness slider and the ambient
     * light, reaches the presenter whenever it changes: the highlights go up to the peak the display gives right now.
     */
    @android.annotation.TargetApi(35)
    private void startRelativeHdr() {
        if (Build.VERSION.SDK_INT < 35 || hdrRatioListener != null || !GameOptions.hdrRelative(this)) return;
        if (mSurface != null) mSurface.setDesiredHdrHeadroom(GameOptions.HDR_DESIRED_HEADROOM);
        hdrDisplay = getWindowManager().getDefaultDisplay();
        hdrRatioListener = display -> sendHdrHeadroom(display.getHdrSdrRatio());
        hdrDisplay.registerHdrSdrRatioChangedListener(getMainExecutor(), hdrRatioListener);
        sendHdrHeadroom(hdrDisplay.getHdrSdrRatio());
    }

    @android.annotation.TargetApi(35)
    private void stopRelativeHdr() {
        if (Build.VERSION.SDK_INT < 35 || hdrRatioListener == null) return;
        hdrDisplay.unregisterHdrSdrRatioChangedListener(hdrRatioListener);
        hdrRatioListener = null;
        hdrDisplay = null;
    }

    private static void sendHdrHeadroom(float ratio) {
        try {
            nativeSetHdrHeadroom(ratio);
        } catch (UnsatisfiedLinkError e) {
            // The game's library did not load (SDL shows its own error).
        }
    }

    private void applyStretch(boolean stretch, boolean legacy) {
        stretched = stretch;
        stretchedLegacy = legacy;
        if (mLayout != null) {
            mLayout.requestLayout();
            resizeSurface(mLayout.getWidth(), mLayout.getHeight());
        }
    }

    /*
     * Display size and aspect, as NFSMW-Recompiled-Mobile does (GameActivity.ajustarSuperficie):
     *  - the view is the screen rectangle the game takes: the largest 16:9 that fits, centred on black, or the
     *    whole screen when stretched;
     *  - the buffer is the pixels presented: 720x480, 1280x720 or the view's own. Android's compositor scales it to
     *    the view for free, so 720x480 in a 16:9 view is anamorphic, like the Xbox 360's widescreen 480p.
     * The presenter fills the whole buffer (present_letterbox=false, GameOptions.arguments).
     *
     * SDL adds its surface with WRAP_CONTENT, and a SurfaceView with setFixedSize in WRAP_CONTENT measures as its
     * buffer (SurfaceView.onMeasure): the view shrank to a corner. So the view always gets an exact size here.
     */
    private void layoutSurface() {
        if (mSurface == null || mLayout == null) {
            return;
        }
        mLayout.setBackgroundColor(Color.BLACK);
        String resolution = getIntent() != null ? getIntent().getStringExtra("fh2.resolucao") : null;
        int[] buffer = GameOptions.bufferSize(resolution != null ? resolution
                                                                 : GameOptions.get(this, GameOptions.RESOLUTION));
        if (buffer[0] > 0) {
            mSurface.getHolder().setFixedSize(buffer[0], buffer[1]);
        } else {
            mSurface.getHolder().setSizeFromLayout();
        }
        // The real room Android leaves (camera cutout, system bars) is only known at layout, and may change.
        mLayout.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> resizeSurface(r - l, b - t));
    }

    private int lastWidth = -1;
    private int lastHeight = -1;
    private boolean lastStretched;
    private boolean lastStretchedLegacy;

    private void resizeSurface(int width, int height) {
        if (width <= 0 || height <= 0 || (width == lastWidth && height == lastHeight && stretched == lastStretched
                && stretchedLegacy == lastStretchedLegacy)) {
            return;
        }
        lastWidth = width;
        lastHeight = height;
        lastStretched = stretched;
        lastStretchedLegacy = stretchedLegacy;
        boolean fill = stretched || stretchedLegacy;
        int w = width;
        int h = height;
        if (!fill) {
            if (width * 9 > height * 16) {
                w = height * 16 / 9;
            } else {
                h = width * 9 / 16;
            }
        }
        android.widget.RelativeLayout.LayoutParams lp = new android.widget.RelativeLayout.LayoutParams(w, h);
        lp.addRule(android.widget.RelativeLayout.CENTER_IN_PARENT);
        // A layout change made from its own listener only applies on the next pass: post it.
        mLayout.post(() -> mSurface.setLayoutParams(lp));
        Log.i(TAG, "Superfície: vista " + w + "x" + h
                + (stretchedLegacy ? " (esticada, antiga)" : stretched ? " (esticada)" : " (16:9)"));
        // Stretched, the game draws its world with the view's aspect into the 16:9 image, so it is not distorted.
        // The old stretch leaves the game at 16:9 and lets the stretch distort it.
        try {
            nativeSetScreenAspect(stretched && !stretchedLegacy ? (float) w / h : 0f);
        } catch (UnsatisfiedLinkError e) {
            // The game's library did not load (SDL shows its own error).
        }
    }

    private TextView overlayLabel(String text) {
        TextView label = new TextView(this);
        label.setTextColor(Color.WHITE);
        label.setBackgroundColor(0x99000000);
        label.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        label.setPadding(dp(6), dp(3), dp(6), dp(3));
        label.setText(text);
        return label;
    }

    // ---- Quick Menu, Overlays & AYN Thor Second Screen -----------------------------------------------------

    private final InGameMenuOverlay.Actions quickMenuActions = new InGameMenuOverlay.Actions() {
        @Override
        public String getOverlayMode() {
            return activeOverlayMode;
        }

        @Override
        public void setOverlayMode(String mode) {
            activeOverlayMode = mode;
            GameOptions.setOverlayMode(GameActivity.this, mode, true);
            applyOverlayMode();
            if (secondScreen != null) secondScreen.refreshLayout();
        }

        @Override
        public boolean isFrameGenEnabled() {
            return pendingFrameGenEnabled;
        }

        @Override
        public void setFrameGenEnabled(boolean enabled) {
            pendingFrameGenEnabled = enabled;
            if (!enabled) {
                lastScreenRate = -1f;
            }
            GameOptions.flagCommit(GameActivity.this, GameOptions.FRAME_GEN, enabled);
            applyFrameGenLive();
            useWholeScreen();
            if (secondScreen != null) secondScreen.refreshLayout();
        }

        @Override
        public int getFrameGenMultiplier() {
            return pendingFrameGenMultiplier;
        }

        @Override
        public void setFrameGenMultiplier(int multiplier) {
            int clamped = Math.max(2, Math.min(4, multiplier));
            pendingFrameGenMultiplier = clamped;
            GameOptions.setCommit(GameActivity.this, GameOptions.FRAME_GEN_MULTIPLIER, String.valueOf(clamped));
            applyFrameGenLive();
            useWholeScreen();
            if (secondScreen != null) secondScreen.refreshLayout();
        }

        @Override
        public void onResume() {
            closeQuickMenu();
        }

        @Override
        public void onRestart() {
            quitOrRestartGame(true);
        }

        @Override
        public void onQuit() {
            quitOrRestartGame(false);
        }
    };

    private void applyFrameGenLive() {
        try {
            nativeSetFrameGen(pendingFrameGenEnabled, pendingFrameGenMultiplier);
        } catch (UnsatisfiedLinkError e) {
            // Library not loaded yet.
        }
    }

    private boolean isSecondScreenActive() {
        return secondScreen != null && secondScreen.isShowing();
    }

    private void setupDisplayListener() {
        if (displayManager == null || displayListener != null) return;
        displayListener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int displayId) {
                clock.post(() -> {
                    syncSecondScreen();
                    applyOverlayMode();
                });
            }

            @Override
            public void onDisplayRemoved(int displayId) {
                clock.post(() -> {
                    syncSecondScreen();
                    applyOverlayMode();
                });
            }

            @Override
            public void onDisplayChanged(int displayId) {
                // Keep presentation alive across refresh changes.
            }
        };
        displayManager.registerDisplayListener(displayListener, clock);
    }

    private void syncSecondScreen() {
        if (isFinishing() || isDestroyed() || exitingGame) return;
        boolean enabled = GameOptions.flag(this, GameOptions.USE_SECOND_SCREEN);
        Display secondary = enabled ? SecondScreenPresentation.findSecondaryDisplay(this) : null;
        if (secondary == null) {
            dismissSecondScreen();
            return;
        }
        if (secondScreen != null && secondScreen.getDisplay() != null
                && secondScreen.getDisplay().getDisplayId() == secondary.getDisplayId()
                && secondScreen.isShowing()) {
            return;
        }
        dismissSecondScreen();
        try {
            SecondScreenPresentation p = new SecondScreenPresentation(this, secondary, quickMenuActions);
            p.show();
            secondScreen = p;
            Log.i(TAG, "Second screen active: displayId=" + secondary.getDisplayId()
                    + " (" + secondary.getName() + ")");
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not show second screen presentation; falling back to top screen", e);
            secondScreen = null;
        }
    }

    private void dismissSecondScreen() {
        if (secondScreen != null) {
            try {
                if (secondScreen.isShowing()) secondScreen.dismiss();
            } catch (RuntimeException ignored) {
            }
            secondScreen = null;
        }
    }

    private void applyOverlayMode() {
        if (hudOverlay == null) return;
        boolean onSecond = isSecondScreenActive();
        boolean isOff = GameOptions.OVERLAY_OFF.equals(activeOverlayMode);
        boolean showGraph = GameOptions.OVERLAY_GRAPH.equals(activeOverlayMode)
                || GameOptions.OVERLAY_PERF.equals(activeOverlayMode);
        boolean showPerf = GameOptions.OVERLAY_PERF.equals(activeOverlayMode);

        // When AYN Thor bottom screen is active, keep the top 1920x1080 screen 100% unobstructed.
        if (onSecond || isOff) {
            hudOverlay.setVisibility(View.GONE);
        } else {
            hudOverlay.setVisibility(View.VISIBLE);
            fpsLabel.setVisibility(View.VISIBLE);
            if (!pendingFrameGenEnabled && latencyLabel != null) {
                latencyLabel.setVisibility(View.GONE);
            }
            graphView.setDualMode(GameOptions.isPacedTelemetry(this));
            graphView.setVisibility(showGraph ? View.VISIBLE : View.GONE);
            usageLabel.setVisibility(showPerf ? View.VISIBLE : View.GONE);
            usageLabel.setText(lastUsageText + "\n" + lastPowerText);
        }
        if (secondScreen != null) {
            secondScreen.refreshLayout();
        }
    }

    private void toggleQuickMenu() {
        if (isSecondScreenActive()) {
            secondScreen.setMenuExpanded(!secondScreen.isMenuExpanded());
            quickMenuOpen = secondScreen.isMenuExpanded();
            return;
        }
        if (quickMenuOpen) {
            closeQuickMenu();
        } else {
            openQuickMenu();
        }
    }

    private void openQuickMenu() {
        quickMenuOpen = true;
        if (isSecondScreenActive()) {
            secondScreen.setMenuExpanded(true);
            return;
        }
        if (quickMenuView != null) {
            ViewGroup cardScroll = (ViewGroup) ((ViewGroup) quickMenuView).getChildAt(0);
            LinearLayout card = (LinearLayout) cardScroll.getChildAt(0);
            InGameMenuOverlay.populateControls(this, card, quickMenuActions, quickMenuFirstFocus, true);
            quickMenuView.setVisibility(View.VISIBLE);
            quickMenuView.bringToFront();
            if (quickMenuFirstFocus[0] != null) {
                quickMenuFirstFocus[0].requestFocus();
            }
        }
    }

    private void closeQuickMenu() {
        quickMenuOpen = false;
        if (secondScreen != null) {
            secondScreen.setMenuExpanded(false);
        }
        if (quickMenuView != null) {
            quickMenuView.setVisibility(View.GONE);
        }
        if (mSurface != null) {
            mSurface.requestFocus();
        }
    }

    /**
     * Cleanly closes the :game process so 100% of RAM, Vulkan state, and guest threads are
     * released. Passes quick-menu prefs back via Intent extras so MainActivity stays in sync.
     */
    private void quitOrRestartGame(boolean restart) {
        if (exitingGame) return;
        exitingGame = true;
        closeQuickMenu();
        dismissSecondScreen();

        GameOptions.setOverlayMode(this, activeOverlayMode, true);
        GameOptions.flagCommit(this, GameOptions.FRAME_GEN, pendingFrameGenEnabled);
        GameOptions.setCommit(this, GameOptions.FRAME_GEN_MULTIPLIER, String.valueOf(pendingFrameGenMultiplier));

        // Brief save-safety beat before launching MainActivity and tearing down :game.
        Intent launcher = new Intent(this, MainActivity.class);
        launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        launcher.putExtra("fh2.sync_overlay", activeOverlayMode);
        launcher.putExtra("fh2.sync_fg", pendingFrameGenEnabled);
        launcher.putExtra("fh2.sync_fg_mult", pendingFrameGenMultiplier);
        if (restart) {
            launcher.putExtra("fh2.restart_game", true);
        }
        clock.postDelayed(() -> {
            try {
                startActivity(launcher);
            } catch (RuntimeException e) {
                Log.w(TAG, "Failed to launch MainActivity", e);
            }
            finish();
            clock.postDelayed(() -> {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(0);
            }, 150);
        }, 120);
    }

    // GPU, CPU and RAM use: on the overlay / second screen every second, and in the session's usage log
    // (<session>_uso.log, next to the game log) every 5 seconds in any case.
    private void startUsageMonitor() {
        UsageMonitor monitor = new UsageMonitor(this);
        String usageLog = sessionLogBase() + "_uso.log";
        Thread reader = new Thread(() -> {
            int tick = 0;
            ScreenRate screenRate = new ScreenRate();
            while (!isFinishing() && !isDestroyed() && !exitingGame) {
                String text = monitor.sample();
                monitor.sampleClocks();
                float fps;
                try {
                    fps = nativeFps();
                } catch (UnsatisfiedLinkError e) {
                    fps = -1;
                }
                String power = monitor.power(fps);
                lastUsageText = text;
                lastPowerText = power;
                clock.post(() -> {
                    if (usageLabel != null && GameOptions.OVERLAY_PERF.equals(activeOverlayMode)
                            && !isSecondScreenActive()) {
                        usageLabel.setText(text + "\n" + power);
                    }
                    if (secondScreen != null && secondScreen.isShowing()) {
                        secondScreen.updateUsage(text, power);
                    }
                });
                if (++tick % 5 == 0) {
                    float screen = pendingFrameGenEnabled ? screenRate.sample() : -1;
                    String line = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT)
                            .format(new java.util.Date()) +
                            String.format(java.util.Locale.ROOT, "  %.1f fps  ", fps) +
                            (screen >= 0 ? String.format(java.util.Locale.ROOT, "tela %.1f fps  ", screen) : "") +
                            text + "  " + power +
                            monitor.clocksLine() + "\n";
                    try (java.io.FileWriter writer = new java.io.FileWriter(usageLog, true)) {
                        writer.write(line);
                    } catch (IOException ignored) {
                        // No log, the overlay still works.
                    }
                    Log.i("fh2", "[uso] " + line.trim());
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "fh2 uso");
        reader.setDaemon(true);
        reader.start();
    }

    private String sessionLogBase;

    // AppPaths.logsDir (default: Internal storage/jogos/fh2-logs)/fh2_<date>_<time>. Keeps the newest 40 files.
    private String sessionLogBase() {
        if (sessionLogBase == null) {
            File dir = AppPaths.logsDir(this);
            dir.mkdirs();
            File[] old = dir.listFiles();
            if (old != null && old.length > 40) {
                java.util.Arrays.sort(old, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
                for (int i = 0; i < old.length - 40; i++) {
                    old[i].delete();
                }
            }
            sessionLogBase = new File(dir, "fh2_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                    java.util.Locale.ROOT).format(new java.util.Date())).getPath();
        }
        return sessionLogBase;
    }

    // Images presented per second since the previous sample, from nativePresentedFrames; -1 on the first sample.
    private static final class ScreenRate {
        private long frames = -1;
        private long nanos;

        float sample() {
            long nowFrames;
            try {
                nowFrames = nativePresentedFrames();
            } catch (UnsatisfiedLinkError e) {
                return -1;
            }
            long now = System.nanoTime();
            float rate = frames < 0 || now == nanos ? -1 : (nowFrames - frames) * 1e9f / (now - nanos);
            frames = nowFrames;
            nanos = now;
            return rate;
        }
    }

    // High-frequency FPS + frametime sampler feeding both the top-screen overlay/graph and SecondScreenPresentation.
    private void startFpsSampler() {
        ScreenRate screenRate = new ScreenRate();
        clock.post(new Runnable() {
            private String last = "";
            private int labelTick = 0;

            @Override
            public void run() {
                if (isFinishing() || isDestroyed() || exitingGame) return;
                boolean isOff = GameOptions.OVERLAY_OFF.equals(activeOverlayMode);
                float fps;
                float ms;
                float holdMs;
                float fgGpuMs;
                try {
                    fps = nativeFps();
                    ms = nativeFrameMs();
                    holdMs = pendingFrameGenEnabled ? nativeFrameGenHoldMs() : -1f;
                    fgGpuMs = pendingFrameGenEnabled ? nativeFrameGenGpuMs() : -1f;
                } catch (UnsatisfiedLinkError e) {
                    fps = ms = holdMs = fgGpuMs = -1f;
                }
                lastFps = fps;
                lastFrameMs = ms;
                float pacedMs = (pendingFrameGenEnabled && pendingFrameGenMultiplier > 1 && ms > 0f)
                        ? (ms / pendingFrameGenMultiplier) : -1f;
                boolean needGraph = GameOptions.OVERLAY_GRAPH.equals(activeOverlayMode)
                        || GameOptions.OVERLAY_PERF.equals(activeOverlayMode);
                if (ms > 0f && needGraph) {
                    if (!isSecondScreenActive() && graphView != null) {
                        graphView.addSample(ms, pacedMs);
                    }
                }
                // Update text labels every ~500 ms (or immediately if second screen active for smooth graph).
                if (++labelTick % 2 == 1) {
                    float screen = pendingFrameGenEnabled ? screenRate.sample() : -1;
                    lastScreenRate = screen;
                    if (!isSecondScreenActive() && !isOff) {
                        if (fpsLabel != null) {
                            String text = fps < 0 ? tr(R.string.overlay_fps_placeholder)
                                    : screen >= 0 ? String.format(java.util.Locale.ROOT, "%.0f \u2192 %.0f FPS \u00B7 %.1f ms", fps, screen, ms)
                                    : String.format(java.util.Locale.ROOT, "%.0f FPS \u00B7 %.1f ms", fps, ms);
                            if (!text.equals(last)) {
                                fpsLabel.setText(text);
                                last = text;
                            }
                        }
                        if (latencyLabel != null) {
                            if (pendingFrameGenEnabled && holdMs >= 0f) {
                                String lat = fgGpuMs >= 0f
                                        ? tr(R.string.fg_latency_hold_and_gpu, holdMs, fgGpuMs)
                                        : tr(R.string.fg_latency_hold_only, holdMs);
                                latencyLabel.setText(lat);
                                latencyLabel.setVisibility(View.VISIBLE);
                            } else {
                                latencyLabel.setVisibility(View.GONE);
                            }
                        }
                    }
                }
                if (!isOff && secondScreen != null && secondScreen.isShowing()) {
                    secondScreen.updateFps(fps, ms, lastScreenRate, holdMs, fgGpuMs);
                }
                clock.postDelayed(this, 250);
            }
        });
    }

    @Override
    protected void onPause() {
        stopRelativeHdr();
        if (inputManager != null) {
            inputManager.unregisterInputDeviceListener(this);
        }
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
        if (controls.isEditing()) {
            controls.setEditing(false);
        }
        super.onPause();
    }

    @Override
    protected String[] getArguments() {
        List<String> args = new ArrayList<>();
        args.add("--game_data_root=" + gameRoot);
        // Look for fh2_shaders.nfsp using SHADER_PATH override first, then next to the game folder/ISO.
        File shaderLib = GameFolderDiscovery.shaderLibraryFor(this, new File(gameRoot), MainActivity.gameRoot());
        File shaderDir = shaderLib != null ? shaderLib.getParentFile() : GameFolderDiscovery.shaderDirFor(new File(gameRoot));
        if (shaderDir == null) shaderDir = MainActivity.resolvedGameRoot(this);
        args.add("--fh2_nativo_biblioteca_dir=" + shaderDir.getAbsolutePath());
        args.add("--user_data_root=" + userRoot);
        args.add("--cache_root=" + cacheRoot);
        // The launcher's options win over fh2.toml.
        args.addAll(GameOptions.arguments(this));
        args.add("--log_file=" + sessionLogBase() + ".log");
        // Test bench (MainActivity.startBenchIfAsked): each option replaces the one of the same name.
        String[] extra = getIntent() != null ? getIntent().getStringArrayExtra("fh2.args") : null;
        if (extra != null) {
            for (String option : extra) {
                int eq = option.indexOf('=');
                String name = eq > 0 ? option.substring(0, eq + 1) : option;
                args.removeIf(a -> a.equals(option) || (eq > 0 && a.startsWith(name)));
                args.add(option);
            }
        }
        writeSessionHeader(args);
        return args.toArray(new String[0]);
    }

    // The session's settings at the top of its game log (written before the game opens it, which then appends)
    // and of its usage log: device, every launcher and touch-control option the player set, and the arguments
    // the game really got.
    private void writeSessionHeader(List<String> args) {
        StringBuilder header = new StringBuilder();
        header.append("===== partida ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                java.util.Locale.ROOT).format(new java.util.Date())).append(" =====\n");
        try {
            header.append(Diagnostics.summary(this));
        } catch (RuntimeException e) {
            header.append("aparelho: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        }
        header.append("-- opções do launcher\n");
        for (java.util.Map.Entry<String, ?> option :
                new java.util.TreeMap<>(GameOptions.prefs(this).getAll()).entrySet()) {
            header.append(option.getKey()).append(" = ").append(option.getValue()).append('\n');
        }
        header.append("-- controles de toque\n");
        for (java.util.Map.Entry<String, ?> option : new java.util.TreeMap<>(
                getSharedPreferences("fh2_controls", MODE_PRIVATE).getAll()).entrySet()) {
            String value = String.valueOf(option.getValue());
            // The layout of each control is long and says nothing about performance.
            header.append(option.getKey()).append(" = ")
                    .append(value.length() > 60 ? value.substring(0, 60) + "…" : value).append('\n');
        }
        // The user's fh2.toml (files/fh2/user), which the native side loads before the command line: a cvar left
        // in it wins over the code's default, and the app's folder cannot be read from adb on a release build.
        header.append("-- fh2.toml do usuário\n");
        File settings = new File(userRoot, SETTINGS);
        try {
            for (String line : new String(readAll(new FileInputStream(settings)),
                    java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) header.append(trimmed).append('\n');
            }
        } catch (IOException e) {
            header.append("(não lido: ").append(e.getMessage()).append(")\n");
        }
        header.append("-- argumentos do jogo\n");
        for (String argument : args) {
            header.append(argument).append('\n');
        }
        header.append("=====\n");
        for (String path : new String[] {sessionLogBase() + ".log", sessionLogBase() + "_uso.log"}) {
            try (java.io.FileWriter writer = new java.io.FileWriter(path, true)) {
                writer.write(header.toString());
            } catch (IOException ignored) {
                // No log; the game still starts.
            }
        }
        Log.i("fh2", header.toString());
    }

    // ---- Physical gamepads ---------------------------------------------------------------------------------

    private static boolean isGamepad(InputDevice device) {
        if (device == null || device.isVirtual()) {
            return false;
        }
        int sources = device.getSources();
        return (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    /*
     * A keyboard or a mouse: the game always reads them as a controller (the SDK's MnK driver), so they are found
     * the way a gamepad is. Phones list keyboards of their own: the volume and power keys, the fingerprint reader
     * and the virtual keyboard of "adb shell input". None of them types letters, which is what a real keyboard
     * does; the one that does and is not a gamepad is the player's.
     */
    private static boolean isKeyboard(InputDevice device) {
        if (device == null || device.isVirtual() || isGamepad(device)) {
            return false;
        }
        return (device.getSources() & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD &&
                device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC;
    }

    private static boolean isMouse(InputDevice device) {
        if (device == null || device.isVirtual()) {
            return false;
        }
        return (device.getSources() & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE;
    }

    /*
     * Connected, and not only used: a keyboard or a mouse built into the device (a tablet's cover keyboard, a
     * laptop's touchpad) is taken when it is used, not because it is there. Android 10 tells them apart; before
     * it, only use counts.
     */
    private static boolean isExternal(InputDevice device) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && device.isExternal();
    }

    private void refreshGamepads() {
        boolean any = false;
        boolean anyKeyboard = false;
        boolean anyMouse = false;
        for (int id : inputManager.getInputDeviceIds()) {
            InputDevice device = inputManager.getInputDevice(id);
            any |= isGamepad(device);
            anyKeyboard |= (isKeyboard(device) || isMouse(device)) && isExternal(device);
            anyMouse |= isMouse(device);
        }
        if (any) {
            controls.onGamepadActive();
        } else {
            controls.onGamepadGone();
        }
        if (anyKeyboard) {
            controls.onKeyboardActive();
        } else {
            controls.onKeyboardGone();
        }
        if (!anyMouse) {
            mouseSeen = false;
        }
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        refreshGamepads();
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        refreshGamepads();
    }

    @Override
    public void onInputDeviceChanged(int deviceId) {
        refreshGamepads();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                toggleQuickMenu();
            }
            return true;
        }
        if (quickMenuOpen && !isSecondScreenActive()) {
            // Keep D-pad/A/B focus inside the Quick Menu card instead of leaking to SDL.
            if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B
                    && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                closeQuickMenu();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (isGamepad(event.getDevice())) {
            controls.onGamepadActive();
        } else if (isKeyboard(event.getDevice()) && !event.isSystem()) {
            controls.onKeyboardActive();
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        toggleQuickMenu();
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (isGamepad(event.getDevice())) {
            controls.onGamepadActive();
        }
        if (TouchControlsView.isMouse(event)) {
            // A mouse: the game reads it, and the touch pad gets out of the way.
            onMouseUsed();
            return deliverMouseToSurface(event);
        }
        return super.dispatchGenericMotionEvent(event);
    }

    // ---- The mouse -----------------------------------------------------------------------------------------

    /*
     * The touch pad is drawn over the game's surface, so a mouse that moves over the screen goes to the pad
     * and never reaches the game. The activity hands the mouse to the surface, which is where SDL waits for
     * it (the surface's own touch and motion listeners).
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (TouchControlsView.isMouse(event)) {
            onMouseUsed();
            if (mSurface != null) {
                requestMouseCapture();
                return mSurface.dispatchTouchEvent(event);
            }
            return false;
        }
        return super.dispatchTouchEvent(event);
    }

    /** The mouse's movement, to the game's surface. */
    private boolean deliverMouseToSurface(MotionEvent event) {
        if (mSurface == null) {
            return false;
        }
        requestMouseCapture();
        return mSurface.dispatchGenericMotionEvent(event);
    }

    /** A mouse moved or clicked: the touch pad gets out of the way, and the mouse is the game's from now on. */
    private void onMouseUsed() {
        mouseSeen = true;
        controls.onKeyboardActive();
    }

    /*
     * The pointer capture (Android 8 and later) is what makes the mouse report movement instead of a
     * position, and so the camera follows it. The game asks for it too, but on the layout above the
     * surface, and the surface is the view that reads the mouse: the capture is asked for here, and asked
     * for again from time to time, so that it is the surface's and not the layout's. Only once a mouse was
     * used: without one the pointer stays as it is.
     */
    private void requestMouseCapture() {
        if (mSurface == null || !mouseSeen) {
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastMouseCapture < MOUSE_CAPTURE_INTERVAL) {
            return;
        }
        lastMouseCapture = now;
        try {
            mSurface.requestPointerCapture();
        } catch (RuntimeException e) {
            // Not every device allows it: the mouse then moves the camera by the distance it travels.
            Log.w(TAG, "requestPointerCapture: " + e);
        }
    }

    @Override
    public boolean onCapturedMouse(MotionEvent event) {
        // The pad holds the capture: the game's surface is under it and reads the mouse.
        return mSurface != null && mSurface.onCapturedPointerEvent(event);
    }

    // ---- Tilt steering -------------------------------------------------------------------------------------

    private void updateTiltListener() {
        if (sensorManager == null || gravity == null) {
            return;
        }
        sensorManager.unregisterListener(this);
        if (controls.tiltSteering) {
            sensorManager.registerListener(this, gravity, SensorManager.SENSOR_DELAY_GAME);
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        // The "up" of the world in screen coordinates; turning the phone like a wheel rotates it.
        float gx = event.values[0], gy = event.values[1];
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        float ux, uy;
        if (rotation == Surface.ROTATION_270) {
            ux = -gx;
            uy = -gy;
        } else {
            ux = gx;
            uy = gy;
        }
        double degrees = Math.toDegrees(Math.atan2(uy, ux));
        controls.setTilt((float) (degrees / 30.0));
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    // ---- Layout editor -------------------------------------------------------------------------------------

    @Override
    public void onEditModeChanged(boolean editing) {
        toolbar.setVisibility(editing ? View.VISIBLE : View.GONE);
    }

    private LinearLayout buildToolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);
        bar.setPadding(dp(10), dp(6), dp(10), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6121A22);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x55FFFFFF);
        bar.setBackground(bg);

        TextView hint = new TextView(this);
        hint.setText(tr(R.string.tap_a_control_to_pick_it));
        hint.setTextColor(0xCCFFFFFF);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setGravity(Gravity.CENTER);
        bar.addView(hint);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(toolButton(tr(R.string.size_smaller), v -> controls.resizeSelected(1f / 1.12f)));
        row.addView(toolButton(tr(R.string.size_larger), v -> controls.resizeSelected(1.12f)));
        row.addView(toolButton(tr(R.string.show_hide), v -> controls.toggleSelectedVisible()));
        row.addView(toolButton(tr(R.string.settings), v -> showSettings()));
        row.addView(toolButton(tr(R.string.reset), v -> confirmReset()));
        Button done = toolButton(tr(R.string.done), v -> controls.setEditing(false));
        ((GradientDrawable) done.getBackground()).setColor(0xFFE07B00);
        row.addView(done);
        bar.addView(row);
        return bar;
    }

    private Button toolButton(String label, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF2A3440);
        bg.setCornerRadius(dp(10));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), dp(6), dp(4), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(onClick);
        return b;
    }

    private void confirmReset() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(tr(R.string.reset_the_controls))
                .setMessage(tr(R.string.put_every_control_back_in_its))
                .setPositiveButton(tr(R.string.reset), (d, w) -> controls.resetLayout())
                .setNegativeButton(tr(R.string.cancel), null)
                .show();
    }

    private void showSettings() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(8), dp(20), dp(8));

        View stretchToggle = toggle(tr(R.string.image_stretched_to_the_whole_screen), controls.stretch, on -> {
            controls.stretch = on;
            applyStretch(on, controls.stretchLegacy);
        });
        stretchToggle.setEnabled(!controls.stretchLegacy);
        panel.addView(stretchToggle);
        panel.addView(toggle(tr(R.string.old_stretch), controls.stretchLegacy, on -> {
            controls.stretchLegacy = on;
            stretchToggle.setEnabled(!on);
            applyStretch(controls.stretch, on);
        }));
        panel.addView(toggle(tr(R.string.vibrate_on_touch), controls.haptics, on -> controls.haptics = on));
        panel.addView(toggle(tr(R.string.hide_the_controls_when_a_gamepad), controls.hideWithGamepad,
                on -> controls.hideWithGamepad = on));
        panel.addView(toggle(tr(R.string.steer_by_tilting_the_phone), controls.tiltSteering, on -> {
            controls.tiltSteering = on;
            updateTiltListener();
        }));
        panel.addView(slider(tr(R.string.tilt_sensitivity), 50, 250,
                Math.round(controls.tiltSensitivity * 100), v -> controls.tiltSensitivity = v / 100f));
        panel.addView(toggle(tr(R.string.steer_with_arrows), controls.steeringArrows,
                on -> controls.setSteeringArrows(on)));
        panel.addView(slider(tr(R.string.arrow_steering_strength), 40, 100,
                Math.round(controls.arrowLock * 100), v -> controls.arrowLock = v / 100f));
        panel.addView(slider(tr(R.string.controls_opacity), 15, 100,
                Math.round(controls.opacity * 100), v -> {
                    controls.opacity = v / 100f;
                    controls.invalidate();
                }));

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(tr(R.string.controls_settings))
                .setView(panel)
                .setPositiveButton(tr(R.string.close), (d, w) -> controls.save())
                .setOnDismissListener(d -> controls.save())
                .show();
    }

    private interface OnToggle {
        void set(boolean on);
    }

    private interface OnValue {
        void set(int value);
    }

    private View toggle(String label, boolean value, OnToggle onToggle) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        s.setChecked(value);
        s.setPadding(0, dp(8), 0, dp(8));
        s.setOnCheckedChangeListener((v, on) -> onToggle.set(on));
        return s;
    }

    private View slider(String label, int min, int max, int value, OnValue onValue) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(8), 0, dp(4));
        TextView title = new TextView(this);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        box.addView(title);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, value - min)));
        title.setText(label + ": " + value + "%");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                title.setText(label + ": " + (progress + min) + "%");
                onValue.set(progress + min);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        box.addView(bar);
        return box;
    }

    @Override
    protected void onDestroy() {
        if (displayManager != null && displayListener != null) {
            displayManager.unregisterDisplayListener(displayListener);
            displayListener = null;
        }
        dismissSecondScreen();
        clock.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ---- Settings file -------------------------------------------------------------------------------------

    // Copies the Android settings from the APK. A copy the player edited is kept: it is only replaced while
    // it is still the one a previous APK installed.
    private void installSettings() {
        File target = new File(userRoot, SETTINGS);
        SharedPreferences prefs = getSharedPreferences("fh2", MODE_PRIVATE);
        try {
            byte[] bundled = readAll(getAssets().open(SETTINGS));
            String bundledHash = sha256(bundled);
            String installedHash = prefs.getString("settings_sha256", "");
            if (target.isFile()) {
                String currentHash = sha256(readAll(new FileInputStream(target)));
                if (currentHash.equals(bundledHash) || !currentHash.equals(installedHash)) {
                    return;
                }
            }
            try (OutputStream out = new FileOutputStream(target)) {
                out.write(bundled);
            }
            prefs.edit().putString("settings_sha256", bundledHash).apply();
        } catch (IOException | NoSuchAlgorithmException e) {
            Log.w(TAG, "Não foi possível instalar " + SETTINGS, e);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            for (int n; (n = stream.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String sha256(byte[] data) throws NoSuchAlgorithmException {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}

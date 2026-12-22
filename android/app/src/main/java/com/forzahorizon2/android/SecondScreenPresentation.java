package com.forzahorizon2.android;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

import static com.forzahorizon2.android.AppLanguage.tr;

/**
 * Dedicated companion Presentation for secondary OLED/display panels (e.g. AYN Thor bottom panel).
 *
 * - Pure #000000 AMOLED background to minimize burn-in and power draw.
 * - FLAG_NOT_FOCUSABLE keeps SDL/gamepad input focus on the primary game window.
 * - Explicit tappable "Menu" pill opens/closes the quick controls directly on the companion screen.
 */
final class SecondScreenPresentation extends Presentation {
    private final InGameMenuOverlay.Actions actions;
    private TextView modeLabel;
    private TextView statusPill;
    private TextView menuPill;
    private TextView fpsBig;
    private TextView frametimeText;
    private TextView latencyText;
    private TextView usageText;
    private TextView powerText;
    private TextView minimalHint;
    private LinearLayout telemetryCard;
    private FrametimeGraphView graphView;
    private LinearLayout menuCard;
    private LinearLayout menuContainer;
    private boolean menuExpanded = false;
    private float lastScreenRate = -1f;

    SecondScreenPresentation(Context outerContext, Display display, InGameMenuOverlay.Actions actions) {
        super(outerContext, display);
        this.actions = actions;
    }

    /**
     * Finds the first valid, non-default, non-private secondary presentation display.
     * Returns null on single-screen devices.
     */
    static Display findSecondaryDisplay(Context context) {
        DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return null;
        Display[] displays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (displays == null) return null;
        for (Display d : displays) {
            if (d == null) continue;
            if (d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
            if (!d.isValid()) continue;
            if ((d.getFlags() & Display.FLAG_PRIVATE) != 0) continue;
            return d;
        }
        return null;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window window = getWindow();
        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            window.setStatusBarColor(Color.BLACK);
            window.setNavigationBarColor(Color.BLACK);
        }

        ScrollView rootScroll = new ScrollView(getContext());
        rootScroll.setBackgroundColor(Color.BLACK);
        rootScroll.setFillViewport(true);
        rootScroll.setVerticalScrollBarEnabled(false);

        LinearLayout root = new LinearLayout(getContext());
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        int pad = dp(20);
        root.setPadding(pad, dp(16), pad, dp(18));

        // Header bar: glanceable active mode + FG status pill + explicit Menu pill (no static branding)
        LinearLayout header = new LinearLayout(getContext());
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(12));

        modeLabel = new TextView(getContext());
        modeLabel.setTextColor(0xFF9A9AA6);
        modeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        modeLabel.setTypeface(Typeface.DEFAULT_BOLD);
        modeLabel.setLetterSpacing(0.06f);
        header.addView(modeLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        statusPill = new TextView(getContext());
        statusPill.setTextColor(Color.WHITE);
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusPill.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0xFF16161C);
        pillBg.setCornerRadius(dp(10));
        pillBg.setStroke(dp(1), 0x44E6007E);
        statusPill.setBackground(pillBg);
        header.addView(statusPill);

        menuPill = new TextView(getContext());
        menuPill.setText(tr(R.string.second_screen_menu_btn));
        menuPill.setTextColor(Color.WHITE);
        menuPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        menuPill.setTypeface(Typeface.DEFAULT_BOLD);
        menuPill.setPadding(dp(12), dp(4), dp(12), dp(4));
        GradientDrawable menuPillBg = new GradientDrawable();
        menuPillBg.setColor(0xFF23232C);
        menuPillBg.setCornerRadius(dp(10));
        menuPillBg.setStroke(dp(1), 0x55FFFFFF);
        menuPill.setBackground(menuPillBg);
        menuPill.setOnClickListener(v -> setMenuExpanded(!menuExpanded));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mp.leftMargin = dp(8);
        header.addView(menuPill, mp);
        root.addView(header);

        // Minimal burn-in-safe dim hint (when Overlay Mode = Off and menu collapsed)
        minimalHint = new TextView(getContext());
        minimalHint.setText(tr(R.string.second_screen_tap_hint));
        minimalHint.setTextColor(0xFF42424C);
        minimalHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        minimalHint.setGravity(Gravity.CENTER);
        minimalHint.setPadding(dp(16), dp(36), dp(16), dp(36));
        minimalHint.setOnClickListener(v -> setMenuExpanded(true));
        root.addView(minimalHint);

        // Telemetry card (AMOLED dark)
        telemetryCard = new LinearLayout(getContext());
        telemetryCard.setOrientation(LinearLayout.VERTICAL);
        telemetryCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFF0E0E12);
        cardBg.setCornerRadius(dp(16));
        cardBg.setStroke(dp(1), 0x22FFFFFF);
        telemetryCard.setBackground(cardBg);
        telemetryCard.setOnClickListener(v -> setMenuExpanded(!menuExpanded));

        LinearLayout fpsRow = new LinearLayout(getContext());
        fpsRow.setOrientation(LinearLayout.HORIZONTAL);
        fpsRow.setGravity(Gravity.BOTTOM);
        fpsBig = new TextView(getContext());
        fpsBig.setText(tr(R.string.overlay_fps_placeholder));
        fpsBig.setTextColor(Color.WHITE);
        fpsBig.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        fpsBig.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        fpsRow.addView(fpsBig);

        frametimeText = new TextView(getContext());
        frametimeText.setText(tr(R.string.overlay_ms_placeholder));
        frametimeText.setTextColor(Menu.ACCENT_TEXT);
        frametimeText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        frametimeText.setTypeface(Typeface.MONOSPACE);
        frametimeText.setPadding(0, 0, 0, dp(3));
        fpsRow.addView(frametimeText);
        telemetryCard.addView(fpsRow);

        latencyText = new TextView(getContext());
        latencyText.setTextColor(0xFF7DD3FC);
        latencyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        latencyText.setTypeface(Typeface.MONOSPACE);
        latencyText.setPadding(0, dp(4), 0, 0);
        latencyText.setVisibility(View.GONE);
        telemetryCard.addView(latencyText);

        graphView = new FrametimeGraphView(getContext());
        graphView.setDualMode(GameOptions.isPacedTelemetry(getContext()));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(126));
        gp.topMargin = dp(10);
        telemetryCard.addView(graphView, gp);

        usageText = new TextView(getContext());
        usageText.setText(tr(R.string.overlay_usage_placeholder));
        usageText.setTextColor(0xFFDADAE2);
        usageText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        usageText.setTypeface(Typeface.MONOSPACE);
        usageText.setPadding(0, dp(10), 0, 0);
        telemetryCard.addView(usageText);

        powerText = new TextView(getContext());
        powerText.setText(tr(R.string.overlay_power_placeholder));
        powerText.setTextColor(0xFF9E9EAA);
        powerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        powerText.setTypeface(Typeface.MONOSPACE);
        powerText.setPadding(0, dp(4), 0, 0);
        telemetryCard.addView(powerText);

        LinearLayout.LayoutParams tcp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tcp.bottomMargin = dp(14);
        root.addView(telemetryCard, tcp);

        // Quick menu card
        menuCard = new LinearLayout(getContext());
        menuCard.setOrientation(LinearLayout.VERTICAL);
        menuCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable menuBg = new GradientDrawable();
        menuBg.setColor(0xFF121218);
        menuBg.setCornerRadius(dp(16));
        menuBg.setStroke(dp(1), 0x44E6007E);
        menuCard.setBackground(menuBg);

        menuContainer = new LinearLayout(getContext());
        menuContainer.setOrientation(LinearLayout.VERTICAL);
        menuCard.addView(menuContainer);
        root.addView(menuCard, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        rootScroll.addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(rootScroll);

        refreshLayout();
    }

    void setMenuExpanded(boolean expanded) {
        this.menuExpanded = expanded;
        refreshLayout();
    }

    boolean isMenuExpanded() {
        return menuExpanded;
    }

    void refreshLayout() {
        if (telemetryCard == null || menuCard == null) return;
        String mode = actions.getOverlayMode();
        boolean fg = actions.isFrameGenEnabled();
        int mult = actions.getFrameGenMultiplier();
        updateStatusPill(fg, mult, lastScreenRate);

        String modeText;
        if (GameOptions.OVERLAY_PERF.equals(mode)) modeText = tr(R.string.overlay_mode_perf).toUpperCase(Locale.getDefault());
        else if (GameOptions.OVERLAY_GRAPH.equals(mode)) modeText = tr(R.string.overlay_mode_graph).toUpperCase(Locale.getDefault());
        else if (GameOptions.OVERLAY_FPS.equals(mode)) modeText = tr(R.string.overlay_mode_fps).toUpperCase(Locale.getDefault());
        else modeText = tr(R.string.second_screen_mode_idle).toUpperCase(Locale.getDefault());
        modeLabel.setText(modeText);

        boolean isOff = GameOptions.OVERLAY_OFF.equals(mode);
        boolean showGraph = GameOptions.OVERLAY_GRAPH.equals(mode) || GameOptions.OVERLAY_PERF.equals(mode);
        boolean showPerf = GameOptions.OVERLAY_PERF.equals(mode);

        minimalHint.setVisibility(isOff && !menuExpanded ? View.VISIBLE : View.GONE);
        telemetryCard.setVisibility(isOff ? View.GONE : View.VISIBLE);
        graphView.setDualMode(GameOptions.isPacedTelemetry(getContext()));
        graphView.setVisibility(showGraph ? View.VISIBLE : View.GONE);
        usageText.setVisibility(showPerf ? View.VISIBLE : View.GONE);
        powerText.setVisibility(showPerf ? View.VISIBLE : View.GONE);
        if (!fg) {
            latencyText.setVisibility(View.GONE);
        }

        menuPill.setText(menuExpanded ? tr(R.string.close) : tr(R.string.second_screen_menu_btn));
        if (menuExpanded) {
            menuCard.setVisibility(View.VISIBLE);
            InGameMenuOverlay.populateControls(getContext(), menuContainer, actions, null, false);
        } else {
            menuCard.setVisibility(View.GONE);
        }
    }

    private void updateStatusPill(boolean fg, int mult, float screenRate) {
        if (statusPill == null) return;
        if (!fg) {
            statusPill.setText(tr(R.string.second_screen_fg_off));
        } else if (screenRate >= 1f) {
            statusPill.setText(tr(R.string.second_screen_fg_hz, mult, screenRate));
        } else {
            statusPill.setText(tr(R.string.second_screen_fg_mult, mult));
        }
    }

    void updateFps(float fps, float ms, float screenRate, float holdMs, float fgGpuMs) {
        if (fpsBig == null) return;
        lastScreenRate = screenRate;
        boolean fg = actions.isFrameGenEnabled();
        int mult = actions.getFrameGenMultiplier();
        updateStatusPill(fg, mult, screenRate);

        String mode = actions.getOverlayMode();
        if (GameOptions.OVERLAY_OFF.equals(mode)) return;
        if (fps < 0) {
            fpsBig.setText(tr(R.string.overlay_fps_placeholder));
            frametimeText.setText(tr(R.string.overlay_ms_placeholder));
            latencyText.setVisibility(View.GONE);
            return;
        }
        if (fg && screenRate >= 0) {
            fpsBig.setText(String.format(Locale.ROOT, "%.0f \u2192 %.0f FPS", fps, screenRate));
        } else {
            fpsBig.setText(String.format(Locale.ROOT, "%.0f FPS", fps));
        }
        frametimeText.setText(String.format(Locale.ROOT, " \u00B7 %.1f ms", ms));

        if (fg && holdMs >= 0f) {
            String lat = fgGpuMs >= 0f
                    ? tr(R.string.fg_latency_hold_and_gpu, holdMs, fgGpuMs)
                    : tr(R.string.fg_latency_hold_only, holdMs);
            latencyText.setText(lat);
            latencyText.setVisibility(View.VISIBLE);
        } else {
            latencyText.setVisibility(View.GONE);
        }

        boolean showGraph = GameOptions.OVERLAY_GRAPH.equals(mode) || GameOptions.OVERLAY_PERF.equals(mode);
        if (graphView != null && showGraph && ms > 0f) {
            float pacedMs = (fg && mult > 1) ? (ms / mult) : -1f;
            graphView.addSample(ms, pacedMs);
        }
    }

    void updateUsage(String usage, String power) {
        if (usageText != null && usage != null) {
            usageText.setText(usage);
        }
        if (powerText != null && power != null) {
            powerText.setText(power);
        }
    }

    private int dp(int v) {
        return Math.round(v * getContext().getResources().getDisplayMetrics().density);
    }
}

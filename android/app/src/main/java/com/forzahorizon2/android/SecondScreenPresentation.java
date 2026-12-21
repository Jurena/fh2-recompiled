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

/**
 * Dedicated companion Presentation for the AYN Thor secondary OLED panel (1080x1240).
 *
 * Key design choices from dual-screen Android recomp practice:
 * - Pure #000000 AMOLED background to save battery and prevent distraction/burn-in.
 * - FLAG_NOT_FOCUSABLE kept set so SDL/gamepad input focus NEVER leaves the top game window.
 * - Explicit touch listeners let the player tap Quick Menu controls directly on the bottom screen.
 * - When gameplay is active, shows live telemetry (matching Overlay Mode) keeping the top
 *   1920x1080 screen 100% unobstructed.
 */
final class SecondScreenPresentation extends Presentation {
    private final InGameMenuOverlay.Actions actions;
    private TextView statusPill;
    private TextView fpsBig;
    private TextView frametimeText;
    private TextView usageText;
    private TextView powerText;
    private TextView minimalHint;
    private LinearLayout telemetryCard;
    private FrametimeGraphView graphView;
    private LinearLayout menuCard;
    private LinearLayout menuContainer;
    private boolean menuExpanded = false;

    SecondScreenPresentation(Context outerContext, Display display, InGameMenuOverlay.Actions actions) {
        super(outerContext, display);
        this.actions = actions;
    }

    /**
     * Finds the first valid, non-default, non-private secondary presentation display
     * (e.g. AYN Thor bottom 1080x1240 panel). Returns null on single-screen devices.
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
        root.setPadding(pad, dp(18), pad, dp(18));

        // Header bar
        LinearLayout header = new LinearLayout(getContext());
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(12));

        TextView brand = new TextView(getContext());
        brand.setText("FH2 RECOMPILED  ·  THOR EDITION");
        brand.setTextColor(Menu.ACCENT_TEXT);
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        brand.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC));
        brand.setLetterSpacing(0.05f);
        header.addView(brand, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        statusPill = new TextView(getContext());
        statusPill.setTextColor(Color.WHITE);
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusPill.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0xFF1E1E24);
        pillBg.setCornerRadius(dp(10));
        pillBg.setStroke(dp(1), 0x44E6007E);
        statusPill.setBackground(pillBg);
        header.addView(statusPill);
        root.addView(header);

        // Minimal dim hint (when Overlay Mode = Off and menu collapsed)
        minimalHint = new TextView(getContext());
        minimalHint.setText("Top screen unobstructed\nTap here or press Back for quick menu");
        minimalHint.setTextColor(0xFF4A4A54);
        minimalHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        minimalHint.setGravity(Gravity.CENTER);
        minimalHint.setPadding(dp(16), dp(28), dp(16), dp(28));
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
        fpsBig.setText("-- FPS");
        fpsBig.setTextColor(Color.WHITE);
        fpsBig.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        fpsBig.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        fpsRow.addView(fpsBig);

        frametimeText = new TextView(getContext());
        frametimeText.setText("  -- ms");
        frametimeText.setTextColor(Menu.ACCENT_TEXT);
        frametimeText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        frametimeText.setTypeface(Typeface.MONOSPACE);
        frametimeText.setPadding(dp(8), 0, 0, dp(4));
        fpsRow.addView(frametimeText);
        telemetryCard.addView(fpsRow);

        graphView = new FrametimeGraphView(getContext());
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(120));
        gp.topMargin = dp(10);
        telemetryCard.addView(graphView, gp);

        usageText = new TextView(getContext());
        usageText.setText("GPU --   CPU --   RAM --");
        usageText.setTextColor(0xFFDADAE2);
        usageText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        usageText.setTypeface(Typeface.MONOSPACE);
        usageText.setPadding(0, dp(10), 0, 0);
        telemetryCard.addView(usageText);

        powerText = new TextView(getContext());
        powerText.setText("PWR --");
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
        statusPill.setText(fg ? "FG " + actions.getFrameGenMultiplier() + "\u00D7" : "NATIVE");

        boolean isOff = GameOptions.OVERLAY_OFF.equals(mode);
        boolean showGraph = GameOptions.OVERLAY_GRAPH.equals(mode) || GameOptions.OVERLAY_PERF.equals(mode);
        boolean showPerf = GameOptions.OVERLAY_PERF.equals(mode);

        minimalHint.setVisibility(isOff && !menuExpanded ? View.VISIBLE : View.GONE);
        telemetryCard.setVisibility(isOff ? View.GONE : View.VISIBLE);
        graphView.setVisibility(showGraph ? View.VISIBLE : View.GONE);
        usageText.setVisibility(showPerf ? View.VISIBLE : View.GONE);
        powerText.setVisibility(showPerf ? View.VISIBLE : View.GONE);

        if (menuExpanded) {
            menuCard.setVisibility(View.VISIBLE);
            InGameMenuOverlay.populateControls(getContext(), menuContainer, actions, null, false);
        } else {
            menuCard.setVisibility(View.GONE);
        }
    }

    void updateFps(float fps, float ms, float screenRate) {
        if (fpsBig == null) return;
        String mode = actions.getOverlayMode();
        if (GameOptions.OVERLAY_OFF.equals(mode)) return;
        if (fps < 0) {
            fpsBig.setText("-- FPS");
            frametimeText.setText("  -- ms");
            return;
        }
        if (screenRate >= 0) {
            fpsBig.setText(String.format(java.util.Locale.ROOT, "%.0f \u2192 %.0f", fps, screenRate));
        } else {
            fpsBig.setText(String.format(java.util.Locale.ROOT, "%.0f FPS", fps));
        }
        frametimeText.setText(String.format(java.util.Locale.ROOT, "  %.1f ms", ms));
        boolean showGraph = GameOptions.OVERLAY_GRAPH.equals(mode) || GameOptions.OVERLAY_PERF.equals(mode);
        if (graphView != null && showGraph && ms > 0f) {
            graphView.addSample(ms);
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

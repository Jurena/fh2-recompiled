package com.forzahorizon2.android;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static com.forzahorizon2.android.AppLanguage.tr;

/**
 * Shared quick-menu controller UI used both inside GameActivity's top-screen Back overlay
 * and on the companion secondary display (SecondScreenPresentation).
 *
 * Does not pause gameplay. Touch AND gamepad/D-pad friendly with visible focus highlights.
 */
final class InGameMenuOverlay {
    interface Actions {
        String getOverlayMode();
        void setOverlayMode(String mode);
        boolean isFrameGenEnabled();
        void setFrameGenEnabled(boolean enabled);
        int getFrameGenMultiplier();
        void setFrameGenMultiplier(int multiplier);
        void onResume();
        void onRestart();
        void onQuit();
    }

    private InGameMenuOverlay() {
    }

    static View buildTopScreenOverlay(Context context, Actions actions, View[] firstFocusOut) {
        int dp12 = dp(context, 12);
        int dp16 = dp(context, 16);
        int dp20 = dp(context, 20);

        FrameLayout backdrop = new FrameLayout(context);
        backdrop.setBackgroundColor(0xAA000000);
        backdrop.setClickable(true);
        backdrop.setFocusable(false);
        backdrop.setOnClickListener(v -> actions.onResume());

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp20, dp16, dp20, dp16);
        card.setClickable(true);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xF5141418);
        cardBg.setCornerRadius(dp(context, 18));
        cardBg.setStroke(dp(context, 1), 0x33FFFFFF);
        card.setBackground(cardBg);

        populateControls(context, card, actions, firstFocusOut, true);
        scroll.addView(card, new FrameLayout.LayoutParams(
                dp(context, 420), FrameLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                dp(context, 420), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        cp.setMargins(dp12, dp12, dp12, dp12);
        backdrop.addView(scroll, cp);
        return backdrop;
    }

    static void populateControls(Context context, LinearLayout container, Actions actions,
                                 View[] firstFocusOut, boolean showHeader) {
        container.removeAllViews();
        int dp6 = dp(context, 6);
        int dp8 = dp(context, 8);
        int dp10 = dp(context, 10);

        if (showHeader) {
            LinearLayout brandRow = new LinearLayout(context);
            brandRow.setOrientation(LinearLayout.HORIZONTAL);
            brandRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView title = new TextView(context);
            title.setText(tr(R.string.brand_title));
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            title.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC));
            title.setLetterSpacing(0.05f);
            brandRow.addView(title);

            TextView badge = new TextView(context);
            badge.setText(tr(R.string.brand_badge));
            badge.setTextColor(Menu.ACCENT_TEXT);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setPadding(dp(context, 6), dp(context, 2), dp(context, 6), dp(context, 2));
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setColor(0x28E6007E);
            badgeBg.setCornerRadius(dp(context, 6));
            badge.setBackground(badgeBg);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bp.leftMargin = dp(context, 8);
            brandRow.addView(badge, bp);
            container.addView(brandRow);

            TextView subtitle = new TextView(context);
            subtitle.setText(tr(R.string.quick_menu_title));
            subtitle.setTextColor(Color.WHITE);
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            subtitle.setTypeface(Typeface.DEFAULT_BOLD);
            subtitle.setPadding(0, dp(context, 2), 0, dp10);
            container.addView(subtitle);
        }

        // 1. Close Menu (does not pause gameplay)
        Button closeBtn = actionButton(context, tr(R.string.quick_menu_close), 0xFFE6007E, Color.WHITE,
                v -> actions.onResume());
        container.addView(closeBtn, fullRowParams(context, 0, dp8));
        if (firstFocusOut != null && firstFocusOut.length > 0) {
            firstFocusOut[0] = closeBtn;
        }

        // 2. Overlay Mode (live)
        container.addView(sectionLabel(context, tr(R.string.quick_menu_overlay_section)));
        String currentMode = actions.getOverlayMode();
        LinearLayout modeRow = new LinearLayout(context);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] modeLabels = {
                tr(R.string.overlay_mode_off),
                tr(R.string.overlay_mode_fps),
                tr(R.string.overlay_mode_graph),
                tr(R.string.overlay_mode_perf)
        };
        String[] modeValues = {GameOptions.OVERLAY_OFF, GameOptions.OVERLAY_FPS,
                GameOptions.OVERLAY_GRAPH, GameOptions.OVERLAY_PERF};
        for (int i = 0; i < modeLabels.length; i++) {
            final String value = modeValues[i];
            boolean selected = value.equals(currentMode);
            Button pill = pillButton(context, modeLabels[i], selected, v -> {
                actions.setOverlayMode(value);
                populateControls(context, container, actions, firstFocusOut, showHeader);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, dp(context, 36), i == 2 || i == 3 ? 1.25f : 0.9f);
            if (i > 0) lp.leftMargin = dp6;
            modeRow.addView(pill, lp);
        }
        container.addView(modeRow, fullRowParams(context, 0, dp10));

        // 3. Frame Generation (On / Off, live)
        boolean fgOn = actions.isFrameGenEnabled();
        container.addView(sectionLabel(context, tr(R.string.quick_menu_fg_section)));
        LinearLayout fgRow = new LinearLayout(context);
        fgRow.setOrientation(LinearLayout.HORIZONTAL);
        Button fgOff = pillButton(context, tr(R.string.quick_menu_fg_off), !fgOn, v -> {
            actions.setFrameGenEnabled(false);
            populateControls(context, container, actions, firstFocusOut, showHeader);
        });
        Button fgOnBtn = pillButton(context, tr(R.string.quick_menu_fg_on), fgOn, v -> {
            actions.setFrameGenEnabled(true);
            populateControls(context, container, actions, firstFocusOut, showHeader);
        });
        LinearLayout.LayoutParams halfA = new LinearLayout.LayoutParams(0, dp(context, 36), 1f);
        LinearLayout.LayoutParams halfB = new LinearLayout.LayoutParams(0, dp(context, 36), 1f);
        halfB.leftMargin = dp6;
        fgRow.addView(fgOff, halfA);
        fgRow.addView(fgOnBtn, halfB);
        container.addView(fgRow, fullRowParams(context, 0, dp8));

        // 4. Multiplier (2x / 3x / 4x)
        int mult = actions.getFrameGenMultiplier();
        container.addView(sectionLabel(context, tr(R.string.quick_menu_mult_section)));
        LinearLayout multRow = new LinearLayout(context);
        multRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] mults = {2, 3, 4};
        for (int i = 0; i < mults.length; i++) {
            final int m = mults[i];
            Button pill = pillButton(context, m + "\u00D7", mult == m, v -> {
                actions.setFrameGenMultiplier(m);
                populateControls(context, container, actions, firstFocusOut, showHeader);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(context, 36), 1f);
            if (i > 0) lp.leftMargin = dp6;
            multRow.addView(pill, lp);
        }
        container.addView(multRow, fullRowParams(context, 0, dp10));

        // 5. Restart Game & Quit to Launcher
        LinearLayout bottomRow = new LinearLayout(context);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        Button restartBtn = actionButton(context, tr(R.string.quick_menu_restart), 0xFF2A2A32, Color.WHITE,
                v -> actions.onRestart());
        Button quitBtn = actionButton(context, tr(R.string.quick_menu_quit), 0xFF5A1E24, 0xFFFFB4B0,
                v -> actions.onQuit());
        LinearLayout.LayoutParams ba = new LinearLayout.LayoutParams(0, dp(context, 40), 1f);
        LinearLayout.LayoutParams bb = new LinearLayout.LayoutParams(0, dp(context, 40), 1f);
        bb.leftMargin = dp8;
        bottomRow.addView(restartBtn, ba);
        bottomRow.addView(quitBtn, bb);
        container.addView(bottomRow, fullRowParams(context, dp(context, 4), 0));
    }

    private static TextView sectionLabel(Context context, String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(Menu.SECONDARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLetterSpacing(0.08f);
        tv.setPadding(0, dp(context, 4), 0, dp(context, 4));
        return tv;
    }

    private static LinearLayout.LayoutParams fullRowParams(Context context, int top, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = top;
        lp.bottomMargin = bottom;
        return lp;
    }

    private static Button pillButton(Context context, String text, boolean selected,
                                     View.OnClickListener listener) {
        Button b = new Button(context);
        b.setText(text);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setTextColor(selected ? Color.WHITE : 0xFFCCCCD4);
        b.setPadding(dp(context, 4), 0, dp(context, 4), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        b.setBackground(focusableBg(context, selected ? 0xFFE6007E : 0xFF26262E,
                selected ? 0xFFFF5AAE : 0xFF363640, dp(context, 10)));
        b.setOnClickListener(listener);
        return b;
    }

    private static Button actionButton(Context context, String text, int fillColor, int textColor,
                                       View.OnClickListener listener) {
        Button b = new Button(context);
        b.setText(text);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(textColor);
        b.setPadding(dp(context, 10), 0, dp(context, 10), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        b.setBackground(focusableBg(context, fillColor, fillColor, dp(context, 12)));
        b.setOnClickListener(listener);
        return b;
    }

    private static StateListDrawable focusableBg(Context context, int normalColor,
                                                 int focusedColor, float radius) {
        StateListDrawable states = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(focusedColor);
        focused.setCornerRadius(radius);
        focused.setStroke(dp(context, 2), Color.WHITE);
        states.addState(new int[] {android.R.attr.state_focused}, focused);

        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(focusedColor);
        pressed.setCornerRadius(radius);
        pressed.setStroke(dp(context, 1), 0x88FFFFFF);
        states.addState(new int[] {android.R.attr.state_pressed}, pressed);

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(normalColor);
        normal.setCornerRadius(radius);
        states.addState(new int[] {}, normal);
        return states;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}

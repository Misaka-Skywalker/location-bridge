package org.locationbridge.source;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.Locale;

public final class PairDeviceActivity extends Activity {
    static final String REPAIR_TARGET = "repair_target";
    static final String REPAIR_LABEL = "repair_label";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status, countdown, recoveryHint;
    private Button usb, wifi, setup, stopWaiting;
    private String displayedNonce;
    private String repairTarget, repairLabel;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        Language.init(this);
        if (getIntent().hasExtra(REPAIR_TARGET)) {
            repairTarget = getIntent().getStringExtra(REPAIR_TARGET);
            if (!SetupCommand.validTarget(SetupCommand.WIFI_REPAIR, repairTarget)) { finish(); return; }
            repairLabel = getIntent().getStringExtra(REPAIR_LABEL);
            if (repairLabel == null || repairLabel.isEmpty()) repairLabel = repairTarget;
        }
        getWindow().setStatusBarColor(McduPanel.BODY);
        getWindow().setNavigationBarColor(McduPanel.BODY);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(McduPanel.BODY);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(16), dp(20), dp(16));
        TextView title = label(body, repairTarget == null ? SetupText.Key.PAIR_NEW : SetupText.Key.WIFI_REPAIR, 24);
        title.setAccessibilityHeading(true);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        if (repairTarget != null) label(body, repairLabel, 16);
        status = label(body, repairTarget == null ? SetupText.Key.CHOOSE_TRANSPORT : SetupText.Key.READY, 16);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setTextColor(McduPanel.AMBER);
        countdown = label(body, SetupText.Key.WAIT_TIME_LEFT, 15);
        stopWaiting = button(body, SetupText.Key.RECOVER_CONFIRM, () -> {
            SetupRunner.abandonPair(this, displayedNonce);
            refresh();
        });
        styleButton(stopWaiting, McduPanel.AMBER);
        recoveryHint = label(body, SetupText.Key.RECOVER_DESC, 15);
        setup = button(body, SetupText.Key.TITLE, () -> {
            getSharedPreferences("setup_wizard", MODE_PRIVATE).edit().putBoolean("active", true).apply();
            boolean update = "update_required".equals(SetupRunner.state(this))
                    && checkSelfPermission(TermuxBridge.PERMISSION) == PackageManager.PERMISSION_GRANTED;
            startActivity(new Intent(this, SetupActivity.class).putExtra(SetupActivity.OPEN_COMPONENTS, update));
        });
        if (repairTarget == null) {
            usb = button(body, SetupText.Key.USB_PAIR, () -> pair("usb_pair"));
            label(body, SetupText.Key.PAIR_DESC, 15);
            wifi = button(body, SetupText.Key.WIFI_PAIR, () -> pair("wifi_pair"));
        } else {
            wifi = button(body, SetupText.Key.WIFI_REPAIR, this::confirmWifiRepair);
        }
        label(body, SetupText.Key.WIFI_DESC, 15);
        Button back = button(body, SetupText.Key.RETURN_HOME, this::finish);
        styleButton(back, McduPanel.WHITE);
        scroll.addView(body);
        setContentView(scroll);
    }
    @Override protected void onResume() {
        super.onResume();
        if (status != null) refresh();
    }
    @Override protected void onPause() {
        handler.removeCallbacksAndMessages(null);
        super.onPause();
    }
    private void refresh() {
        handler.removeCallbacksAndMessages(null);
        SetupRunner.PairProgress progress = SetupRunner.pairProgress(this, repairTarget);
        SetupFlow flow = progress.flow;
        boolean permitted = checkSelfPermission(TermuxBridge.PERMISSION) == PackageManager.PERMISSION_GRANTED;
        boolean busy = flow.state == SetupFlow.State.RUNNING;
        boolean ready = permitted && flow.canPair();
        if (usb != null) usb.setEnabled(ready);
        wifi.setEnabled(ready);
        SetupText.Key message = busy ? progress.waitingMessage : flow.pairMessage(permitted);
        if (repairTarget != null && message == SetupText.Key.CHOOSE_TRANSPORT) message = SetupText.Key.READY;
        String value = text(message);
        SetupText.Key lastResult = flow.lastPairMessage();
        if (!busy && lastResult != null && lastResult != message)
            value += "\n" + format(SetupText.Key.LAST_PAIR_RESULT, text(lastResult));
        if (!value.contentEquals(status.getText())) status.setText(value);
        boolean needsSetup = !permitted || !flow.installed || message == SetupText.Key.PERMISSION_ERROR
                || message == SetupText.Key.PACKAGES_ERROR || message == SetupText.Key.RUNTIME_ERROR;
        setup.setText(text(message == SetupText.Key.UPDATE_REQUIRED ? SetupText.Key.REPAIR : SetupText.Key.TITLE));
        setup.setVisibility(!busy && needsSetup ? View.VISIBLE : View.GONE);
        displayedNonce = progress.nonce;
        stopWaiting.setVisibility(displayedNonce != null ? View.VISIBLE : View.GONE);
        recoveryHint.setVisibility(stopWaiting.getVisibility());
        countdown.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (busy) {
            long seconds = progress.remainingSeconds;
            String time = String.format(locale(), "%d:%02d", seconds / 60, seconds % 60);
            countdown.setText(format(SetupText.Key.WAIT_TIME_LEFT, time));
            if (displayedNonce != null) PairReceipt.check(this, displayedNonce);
            handler.postDelayed(this::refresh, 1000);
        }
    }
    private void confirmWifiRepair() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(text(SetupText.Key.WIFI_REPAIR))
                .setMessage(format(SetupText.Key.WIFI_REPAIR_CONFIRM, repairLabel))
                .setPositiveButton(text(SetupText.Key.CONFIRM_PAIRING), (dialog, which) -> pair(SetupCommand.WIFI_REPAIR))
                .setNegativeButton(TargetPickerText.get(Language.code(), TargetPickerText.Key.CANCEL), null)
                .show();
    }
    private void pair(String action) {
        try {
            SetupRunner.start(this, action, repairTarget == null ? "" : repairTarget);
        } catch (IOException | RuntimeException ignored) { /* SetupRunner records the failure for refresh(). */ }
        refresh();
    }
    private Locale locale() { return Locale.forLanguageTag(Language.code()); }
    private String format(SetupText.Key key, String value) { return String.format(locale(), text(key), value); }
    private String text(SetupText.Key key) { return SetupText.get(Language.code(), key); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(LinearLayout body, SetupText.Key key, int size) {
        return label(body, text(key), size);
    }
    private TextView label(LinearLayout body, String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(size == 15 ? McduPanel.MUTED : McduPanel.WHITE);
        view.setTextSize(size);
        view.setPadding(0, dp(6), 0, dp(12));
        body.addView(view);
        return view;
    }
    private Button button(LinearLayout body, SetupText.Key key, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text(key));
        button.setOnClickListener(v -> action.run());
        button.setMinHeight(dp(48));
        button.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        styleButton(button, McduPanel.CYAN);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(4), 0, dp(4));
        body.addView(button, params);
        return button;
    }
    private void styleButton(Button button, int color) {
        int[][] states = { new int[]{-android.R.attr.state_enabled}, new int[]{} };
        button.setTextColor(new ColorStateList(states, new int[]{0xff75838c, color}));
        StateListDrawable surfaces = new StateListDrawable();
        surfaces.addState(states[0], surface(0xff1b242a, 0xff354149));
        surfaces.addState(states[1], surface(0xff29333b, 0xff4c5b66));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0xff52636e), surfaces, null));
        button.setPadding(dp(16), dp(10), dp(16), dp(10));
    }
    private GradientDrawable surface(int color, int border) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(4));
        shape.setStroke(dp(1), border);
        return shape;
    }
}

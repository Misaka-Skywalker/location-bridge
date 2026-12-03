package org.locationbridge.source;

import android.app.Activity;
import android.content.Intent;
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
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status, countdown, recoveryHint;
    private Button usb, wifi, setup, stopWaiting;
    private String displayedNonce;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        Language.init(this);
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
        TextView title = label(body, SetupText.Key.PAIR_NEW, 24);
        title.setAccessibilityHeading(true);
        status = label(body, SetupText.Key.CHOOSE_TRANSPORT, 16);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        countdown = label(body, SetupText.Key.WAIT_TIME_LEFT, 15);
        stopWaiting = button(body, SetupText.Key.RECOVER_CONFIRM, () -> {
            SetupRunner.abandonPair(this, displayedNonce);
            refresh();
        });
        recoveryHint = label(body, SetupText.Key.RECOVER_DESC, 15);
        setup = button(body, SetupText.Key.TITLE, () -> {
            getSharedPreferences("setup_wizard", MODE_PRIVATE).edit().putBoolean("active", true).apply();
            boolean update = "update_required".equals(SetupRunner.state(this))
                    && checkSelfPermission(TermuxBridge.PERMISSION) == PackageManager.PERMISSION_GRANTED;
            startActivity(new Intent(this, SetupActivity.class).putExtra(SetupActivity.OPEN_COMPONENTS, update));
        });
        usb = button(body, SetupText.Key.USB_PAIR, () -> pair("usb_pair"));
        label(body, SetupText.Key.PAIR_DESC, 15);
        wifi = button(body, SetupText.Key.WIFI_PAIR, () -> pair("wifi_pair"));
        label(body, SetupText.Key.WIFI_DESC, 15);
        button(body, SetupText.Key.RETURN_HOME, this::finish);
        scroll.addView(body);
        setContentView(scroll);
    }
    @Override protected void onResume() {
        super.onResume();
        refresh();
    }
    @Override protected void onPause() {
        handler.removeCallbacksAndMessages(null);
        super.onPause();
    }
    private void refresh() {
        handler.removeCallbacksAndMessages(null);
        SetupRunner.PairProgress progress = SetupRunner.pairProgress(this);
        SetupFlow flow = progress.flow;
        boolean permitted = checkSelfPermission(TermuxBridge.PERMISSION) == PackageManager.PERMISSION_GRANTED;
        boolean busy = flow.state == SetupFlow.State.RUNNING;
        boolean ready = permitted && flow.canPair();
        usb.setEnabled(ready);
        wifi.setEnabled(ready);
        SetupText.Key message = busy ? progress.waitingMessage : flow.pairMessage(permitted);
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
    private void pair(String action) {
        try {
            SetupRunner.start(this, action, "");
        } catch (IOException | RuntimeException ignored) { /* SetupRunner records the failure for refresh(). */ }
        refresh();
    }
    private Locale locale() { return Locale.forLanguageTag(Language.code()); }
    private String format(SetupText.Key key, String value) { return String.format(locale(), text(key), value); }
    private String text(SetupText.Key key) { return SetupText.get(Language.code(), key); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(LinearLayout body, SetupText.Key key, int size) {
        TextView view = new TextView(this);
        view.setText(text(key));
        view.setTextColor(McduPanel.WHITE);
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
        body.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }
}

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

public final class PairDeviceActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private Button usb, wifi, setup;
    private boolean attempted, dispatchFailed;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        Language.init(this);
        attempted = saved != null && saved.getBoolean("attempted");
        dispatchFailed = saved != null && saved.getBoolean("dispatchFailed");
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
        setup = button(body, SetupText.Key.TITLE, () -> {
            attempted = false;
            dispatchFailed = false;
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
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("attempted", attempted);
        out.putBoolean("dispatchFailed", dispatchFailed);
    }
    private void refresh() {
        handler.removeCallbacksAndMessages(null);
        SetupFlow flow = new SetupFlow(SetupRunner.state(this), SetupRunner.installed(this));
        boolean permitted = checkSelfPermission(TermuxBridge.PERMISSION) == PackageManager.PERMISSION_GRANTED;
        boolean busy = flow.state == SetupFlow.State.RUNNING;
        boolean ready = permitted && flow.canPair();
        usb.setEnabled(ready);
        wifi.setEnabled(ready);
        SetupText.Key message = flow.pairMessage(attempted, permitted);
        if (dispatchFailed && ready) message = SetupText.Key.FAILED;
        String value = text(message);
        if (!value.contentEquals(status.getText())) status.setText(value);
        boolean needsSetup = !permitted || !flow.installed || message == SetupText.Key.PERMISSION_ERROR
                || message == SetupText.Key.PACKAGES_ERROR || message == SetupText.Key.RUNTIME_ERROR;
        setup.setText(text(message == SetupText.Key.UPDATE_REQUIRED ? SetupText.Key.REPAIR : SetupText.Key.TITLE));
        setup.setVisibility(!busy && needsSetup ? View.VISIBLE : View.GONE);
        if (busy) handler.postDelayed(this::refresh, 1000);
    }
    private void pair(String action) {
        attempted = true;
        dispatchFailed = false;
        try {
            SetupRunner.start(this, action, "");
        } catch (IOException | RuntimeException error) {
            dispatchFailed = true;
        }
        refresh();
    }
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

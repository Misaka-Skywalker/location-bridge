package org.locationbridge.source;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowInsets;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Guided setup. Operations remain in Termux; this screen does not store device identifiers. */
public final class SetupActivity extends Activity {
    static final String OPEN_COMPONENTS = "open_components";
    private static final int BG=0xff101820, FG=0xffe9f2f4, MUTED=0xffb8c7cc;
    private static final String COMMAND="mkdir -p ~/.termux && touch ~/.termux/termux.properties && sed -i -e '/^[[:space:]]*allow-external-apps[[:space:]]/d' -e '/^[[:space:]]*allow-external-apps[=:]/d' ~/.termux/termux.properties && printf '\\nallow-external-apps=true\\n' >> ~/.termux/termux.properties && if command -v termux-reload-settings >/dev/null 2>&1; then termux-reload-settings; fi";
    private final Handler handler=new Handler(Looper.getMainLooper());
    private int step;
    private String udid="";
    private EditText target;
    private TextView status;
    private Button locationButton, systemLocationButton, termuxButton, apiButton, permissionButton, appSettingsButton, installButton, usbButton, wifiButton, recoverButton, nextButton;
    private Button rePairButton, cancelRePairButton;
    private boolean rePairConfirming;
    private final Runnable poll=new Runnable() {
        @Override public void run() { refreshStatus(); handler.postDelayed(this,1000); }
    };
    @Override public void onCreate(Bundle state) {
        super.onCreate(state); Language.init(this);
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(BG);
        if(state!=null) { step=state.getInt("step",0); udid=state.getString("udid",""); }
        else if (getIntent().getBooleanExtra(OPEN_COMPONENTS,false)) step=3;
        showStep();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        saveTarget(); state.putInt("step",step); state.putString("udid",udid); super.onSaveInstanceState(state);
    }
    @Override protected void onResume() { super.onResume(); handler.removeCallbacks(poll); handler.post(poll); }
    @Override protected void onPause() { handler.removeCallbacks(poll); super.onPause(); }
    @Override protected void onDestroy() {
        if (isFinishing()) {
            SetupRunner.cancelRePair(this);
            getSharedPreferences("setup_wizard",MODE_PRIVATE).edit().putBoolean("active",false).apply();
        }
        super.onDestroy();
    }
    private String setupText(SetupText.Key key) { return SetupText.get(Language.code(),key); }
    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color) {
        TextView v=new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color); v.setPadding(0,dp(8),0,dp(8)); return v;
    }
    private Button addButton(LinearLayout container,SetupText.Key label,Runnable action) {
        Button b=new Button(this); b.setAllCaps(false); b.setText(setupText(label)); b.setOnClickListener(v->action.run());
        container.addView(b,new LinearLayout.LayoutParams(-1,-2)); return b;
    }
    private void showStep() {
        target=null; status=null;
        locationButton=systemLocationButton=termuxButton=apiButton=permissionButton=appSettingsButton=installButton=usbButton=wifiButton=recoverButton=nextButton=null;
        rePairButton=cancelRePairButton=null;
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((view,insets)->{ android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()); view.setPadding(bars.left,bars.top,bars.right,bars.bottom); return insets; });
        ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true);
        LinearLayout body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(20),dp(16),dp(20),dp(16));
        TextView title=text(setupText(SetupText.Key.TITLE),24,FG); title.setAccessibilityHeading(true); body.addView(title);
        SetupText.Key[] headings={SetupText.Key.LOCATION_TITLE,SetupText.Key.PACKAGES_TITLE,SetupText.Key.ACCESS_TITLE,SetupText.Key.CONFIG_TITLE}; SetupText.Key[] descriptions={SetupText.Key.LOCATION_DESC,SetupText.Key.PACKAGES_DESC,SetupText.Key.ACCESS_DESC,SetupText.Key.CONFIG_DESC};
        TextView heading=text(setupText(headings[step]),20,FG); heading.setAccessibilityHeading(true); body.addView(heading);
        body.addView(text(setupText(descriptions[step]),16,MUTED));
        if(step==0) {
            status=text("",16,FG); body.addView(status);
            locationButton=addButton(body,SetupText.Key.ALLOW_LOCATION,()->requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},1));
            systemLocationButton=addButton(body,SetupText.Key.OPEN_LOCATION,()->open(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
        } else if(step==1) {
            status=text("",16,FG); body.addView(status);
            termuxButton=addButton(body,SetupText.Key.GET_TERMUX,()->url("https://f-droid.org/packages/com.termux/"));
            apiButton=addButton(body,SetupText.Key.GET_API,()->url("https://f-droid.org/packages/com.termux.api/"));
            addButton(body,SetupText.Key.OPEN_TERMUX,this::openTermux);
        } else if(step==2) {
            status=text("",16,FG); body.addView(status);
            permissionButton=addButton(body,SetupText.Key.ALLOW_TERMUX,()->requestPermissions(new String[]{TermuxBridge.PERMISSION},2));
            appSettingsButton=addButton(body,SetupText.Key.APP_SETTINGS,()->open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName()))));
            TextView command=text(COMMAND,14,FG); command.setTextIsSelectable(true); body.addView(command);
            addButton(body,SetupText.Key.COPY_COMMAND,()->{ ((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Termux",COMMAND)); Toast.makeText(this,setupText(SetupText.Key.COPIED),Toast.LENGTH_LONG).show(); });
            addButton(body,SetupText.Key.OPEN_TERMUX,this::openTermux);
        } else {
            target=new EditText(this); target.setSingleLine(true); target.setTextColor(FG); target.setHintTextColor(MUTED); target.setHint(setupText(SetupText.Key.UDID_HINT)); target.setContentDescription(setupText(SetupText.Key.UDID_HINT)); target.setText(udid); body.addView(target,new LinearLayout.LayoutParams(-1,-2));
            body.addView(text(setupText(SetupText.Key.PAIR_DESC),16,MUTED));
            body.addView(text(setupText(SetupText.Key.WIFI_DESC),16,MUTED));
            status=text("",16,FG); status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE); body.addView(status);
            installButton=addButton(body,SetupText.Key.INSTALL,()->run("install"));
            rePairButton=addButton(body,SetupText.Key.LOCAL_REPAIR,this::showRePair);
            cancelRePairButton=addButton(body,SetupText.Key.LOCAL_REPAIR_CANCEL,this::cancelRePair);
            addButton(body,SetupText.Key.OPEN_TERMUX,this::openTermux);
            usbButton=addButton(body,SetupText.Key.USB_PAIR,()->run("usb_pair"));
            wifiButton=addButton(body,SetupText.Key.WIFI_PAIR,()->run("wifi_pair"));
            recoverButton=addButton(body,SetupText.Key.RECOVER,()->new android.app.AlertDialog.Builder(this)
                    .setTitle(setupText(SetupText.Key.RECOVER)).setMessage(setupText(SetupText.Key.RECOVER_DESC))
                    .setPositiveButton(setupText(SetupText.Key.RECOVER_CONFIRM),(dialog,which)->{SetupRunner.abandon(this); refreshStatus();})
                    .setNegativeButton(setupText(SetupText.Key.BACK),null).show());
        }
        scroll.addView(body); root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout nav=new LinearLayout(this); nav.setPadding(dp(12),dp(4),dp(12),dp(8)); nav.setGravity(Gravity.CENTER);
        if(step>0) { Button back=new Button(this); back.setAllCaps(false); back.setText(setupText(SetupText.Key.BACK)); back.setOnClickListener(v->{saveTarget(); if(step==3) SetupRunner.cancelRePair(this); step--;showStep();}); nav.addView(back,new LinearLayout.LayoutParams(0,-2,1)); }
        nextButton=new Button(this); nextButton.setAllCaps(false); nextButton.setText(setupText(step==3?exitLabel():SetupText.Key.NEXT)); nextButton.setOnClickListener(v->{saveTarget();if(step==3) finish();else {step++;showStep();}}); nav.addView(nextButton,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(nav); setContentView(root); refreshStatus();
    }
    private SetupText.Key exitLabel() {
        return getIntent().hasExtra(OPEN_COMPONENTS) ? SetupText.Key.DONE : SetupText.Key.RETURN_HOME;
    }
    private void saveTarget() { if(target!=null) udid=target.getText().toString().trim(); }
    private void run(String action) {
        SetupFlow flow=new SetupFlow(SetupRunner.state(this),SetupRunner.installed(this));
        if ("install".equals(action) ? !flow.canInstall() : !flow.canPair()) return;
        saveTarget();
        try { SetupRunner.start(this,action,udid); }
        catch(Exception e) { Toast.makeText(this,setupText(SetupText.Key.FAILED),Toast.LENGTH_LONG).show(); }
        refreshStatus();
    }
    private void showRePair() {
        if (rePairConfirming) return;
        SetupRecovery.RePair.Review review = SetupRunner.rePairReview(this);
        if (review != null) {
            String message = String.format(Language.locale(), setupText(SetupText.Key.LOCAL_REPAIR_COMPARE),
                    review.previousFingerprint, review.newFingerprint);
            new AlertDialog.Builder(this)
                    .setTitle(setupText(SetupText.Key.LOCAL_REPAIR_REVIEW))
                    .setMessage(message)
                    .setPositiveButton(setupText(SetupText.Key.LOCAL_REPAIR_CONFIRM), (dialog, which) -> stopForRePair(review))
                    .setNegativeButton(setupText(SetupText.Key.LOCAL_REPAIR_CANCEL), (dialog, which) -> cancelRePair())
                    .setOnCancelListener(dialog -> cancelRePair()).show();
        } else if (!SetupRunner.rePairActive(this)) {
            new AlertDialog.Builder(this)
                    .setTitle(setupText(SetupText.Key.LOCAL_REPAIR))
                    .setMessage(setupText(SetupText.Key.LOCAL_REPAIR_DESC))
                    .setPositiveButton(setupText(SetupText.Key.LOCAL_REPAIR), (dialog, which) -> {
                        try { SetupRunner.startRePair(this); }
                        catch (Exception error) { toast(SetupText.Key.FAILED); }
                        refreshStatus();
                    }).setNegativeButton(setupText(SetupText.Key.BACK), null).show();
        }
    }

    private void cancelRePair() {
        SetupRunner.cancelRePair(this);
        refreshStatus();
    }

    private void stopForRePair(SetupRecovery.RePair.Review review) {
        if (SetupRunner.rePairReview(this) != review) {
            toast(SetupText.Key.EXPIRED);
            refreshStatus();
            return;
        }
        LocationService service = LocationService.instance;
        if (service != null && service.isLogging()) {
            toast(SetupText.Key.LOCAL_REPAIR_LOG_ACTIVE);
            return;
        }
        rePairConfirming = true;
        try { stopService(new Intent(this, LocationService.class)); }
        catch (RuntimeException error) {
            rePairConfirming = false;
            toast(SetupText.Key.LOCAL_REPAIR_STOP_FAILED);
            return;
        }
        finishRePair(review, SystemClock.elapsedRealtime() + 3000);
    }

    private void finishRePair(SetupRecovery.RePair.Review review, long deadline) {
        if (isFinishing() || isDestroyed()) return;
        if (SetupRunner.rePairReview(this) != review) toast(SetupText.Key.EXPIRED);
        else if (LocationService.instance == null) {
            toast(SetupRunner.confirmRePair(this, review) ? SetupText.Key.LOCAL_REPAIR_SAVED : SetupText.Key.LOCAL_REPAIR_SAVE_FAILED);
        } else if (SystemClock.elapsedRealtime() < deadline) {
            handler.postDelayed(() -> finishRePair(review, deadline), 100);
            return;
        } else toast(SetupText.Key.LOCAL_REPAIR_STOP_FAILED);
        rePairConfirming = false;
        refreshStatus();
    }

    private void toast(SetupText.Key message) {
        Toast.makeText(this, setupText(message), Toast.LENGTH_LONG).show();
    }

    private void refreshStatus() {
        if(status==null) return;
        String value;
        if(step==0) {
            boolean granted=checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;
            boolean enabled=((LocationManager)getSystemService(LOCATION_SERVICE)).isLocationEnabled();
            value=setupText(granted?SetupText.Key.LOCATION_ALLOWED:SetupText.Key.LOCATION_MISSING)+"\n"+
                    setupText(enabled?SetupText.Key.LOCATION_ON:SetupText.Key.LOCATION_OFF);
            locationButton.setVisibility(granted?View.GONE:View.VISIBLE);
            systemLocationButton.setVisibility(enabled?View.GONE:View.VISIBLE);
        } else if(step==1) {
            PackageManager pm=getPackageManager(); boolean found;
            try { pm.getPackageInfo("com.termux",0); pm.getPackageInfo("com.termux.api",0); found=pm.checkSignatures("com.termux","com.termux.api")==PackageManager.SIGNATURE_MATCH; }
            catch(PackageManager.NameNotFoundException e) { found=false; }
            value=setupText(found?SetupText.Key.PACKAGES_OK:SetupText.Key.PACKAGES_BAD);
            termuxButton.setVisibility(found?View.GONE:View.VISIBLE);
            apiButton.setVisibility(found?View.GONE:View.VISIBLE);
        } else if(step==2) {
            boolean granted=checkSelfPermission(TermuxBridge.PERMISSION)==PackageManager.PERMISSION_GRANTED;
            value=setupText(granted?SetupText.Key.PERMISSION_GRANTED:SetupText.Key.PERMISSION_DENIED);
            permissionButton.setVisibility(granted?View.GONE:View.VISIBLE);
            appSettingsButton.setVisibility(granted?View.GONE:View.VISIBLE);
        } else if(step==3) {
            SetupRunner.PairProgress progress=SetupRunner.pairProgress(this);
            SetupFlow flow=progress.flow;
            if (progress.nonce!=null) PairReceipt.check(this,progress.nonce);
            SetupText.Key rePairStatus = SetupRunner.rePairStatus(this);
            boolean rePairing = rePairStatus != null;
            boolean reviewReady = rePairStatus == SetupText.Key.LOCAL_REPAIR_READY;
            value=setupText(SetupText.Key.STATUS)+setupText(rePairing ? rePairStatus : flow.state.text);
            boolean paired = AuthProtocol.isHex64(getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE)
                    .getString(MainActivity.TOKEN, null));
            rePairButton.setVisibility(paired ? View.VISIBLE : View.GONE);
            rePairButton.setText(setupText(reviewReady ? SetupText.Key.LOCAL_REPAIR_REVIEW : SetupText.Key.LOCAL_REPAIR));
            rePairButton.setEnabled(!rePairConfirming && (reviewReady || (!rePairing && flow.canInstall())));
            cancelRePairButton.setVisibility(rePairing ? View.VISIBLE : View.GONE);
            installButton.setText(setupText(flow.installed?SetupText.Key.REPAIR:SetupText.Key.INSTALL));
            recoverButton.setVisibility(!rePairing && flow.state==SetupFlow.State.RUNNING?View.VISIBLE:View.GONE);
            usbButton.setVisibility(!rePairing && flow.installed?View.VISIBLE:View.GONE);
            wifiButton.setVisibility(!rePairing && flow.installed?View.VISIBLE:View.GONE);
            installButton.setEnabled(!rePairing && flow.canInstall());
            usbButton.setEnabled(!rePairing && flow.canPair()); wifiButton.setEnabled(!rePairing && flow.canPair());
            nextButton.setText(setupText(flow.completed()?SetupText.Key.DONE:exitLabel()));
        } else return;
        if(!value.contentEquals(status.getText())) status.setText(value);
    }
    private void url(String address) { open(new Intent(Intent.ACTION_VIEW,Uri.parse(address))); }
    private void openTermux() { Intent i=getPackageManager().getLaunchIntentForPackage("com.termux"); if(i!=null) open(i); else Toast.makeText(this,setupText(SetupText.Key.PACKAGES_BAD),Toast.LENGTH_LONG).show(); }
    private void open(Intent intent) { try { startActivity(intent); } catch(RuntimeException e) { Toast.makeText(this,setupText(SetupText.Key.FAILED),Toast.LENGTH_LONG).show(); } }
}

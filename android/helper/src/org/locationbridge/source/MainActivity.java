package org.locationbridge.source;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.*;
import android.provider.Settings;
import android.view.View;
import android.widget.*;
import org.json.JSONObject;
import java.util.ArrayList;
import java.io.File;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Date;
import java.text.DateFormat;

public final class MainActivity extends Activity {
    private DashboardPanel panel;
    private boolean pro, panelPaired;
    private String instrumentPage="POS";
    private McduPanel.Memory instrumentMemory;
    private static final String DISPLAY="dashboard", PRO="pro";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean bridgeStart;
    private long bridgeDeadline;
    private String bridgeAuth;
    private String candidateToken;
    private boolean returnToSetupAfterCandidate;
    private TermuxCommand pendingTermuxCommand;
    private TermuxCommand resumePickerCommand;
    private boolean pendingDirectoryPermission, resumeDirectoryView;
    private boolean resumed;
    private int pickerGeneration;
    private android.app.AlertDialog pickerDialog;
    private static final int TERMUX_PERMISSION_REQUEST=24;
    private static final int EXPORT_LOG_REQUEST=25;
    private static final int DIRECTORY_PERMISSION_REQUEST=26;
    private String exportLogName;
    private boolean pendingLogStart;
    private String shownLogError;
    static final String PREFS = "location_bridge_pairing";
    static final String TOKEN = "token";
    private final Runnable refresh = new Runnable() {
        @Override public void run() { updateStatus(); handler.postDelayed(this, 1000); }
    };
    @Override public void onCreate(Bundle state) {
        super.onCreate(state); Language.init(this);
        if (state != null) {
            exportLogName=state.getString("export_log_name"); pendingLogStart=state.getBoolean("pending_log_start");
            pendingDirectoryPermission=state.getBoolean("pending_directory_permission");
            String pending=state.getString("pending_termux_command");
            if(pending!=null) try { pendingTermuxCommand=TermuxCommand.valueOf(pending); } catch(IllegalArgumentException ignored) { }
        }
        receiveCandidate(getIntent());
        receiveBridgeStart(getIntent());
        Object retained=getLastNonConfigurationInstance();
        instrumentMemory=retained instanceof McduPanel.Memory?(McduPanel.Memory)retained:new McduPanel.Memory();
        pro=getSharedPreferences(DISPLAY,MODE_PRIVATE).getBoolean(PRO,false);
        LauncherIcon.sync(this,pro);
        if(state!=null) instrumentPage=state.getString("instrument_page","POS");
        buildPanel();
        if (AuthProtocol.isHex64(candidateToken)) confirmPairing();
        else returnToSetupIfNeeded();
        if (bridgeStart) {
            if (fineGranted()) startLocation(true);
            else requestPermissionsIfNeeded();
        }
    }
    @Override public Object onRetainNonConfigurationInstance(){return instrumentMemory;}
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("instrument_page", instrumentPage);
        state.putString("export_log_name", exportLogName);
        state.putBoolean("pending_log_start", pendingLogStart);
        state.putBoolean("pending_directory_permission", pendingDirectoryPermission);
        if(pendingTermuxCommand!=null) state.putString("pending_termux_command",pendingTermuxCommand.name());
    }
    private boolean isPaired() {
        return AuthProtocol.isHex64(getSharedPreferences(PREFS,MODE_PRIVATE).getString(TOKEN,null));
    }
    private void buildPanel() {
        panelPaired=isPaired();
        ScrollView scroll=new ScrollView(this);
        if(pro) {
            McduPanel instrument=new McduPanel(this,this::runPanelAction,panelPaired,instrumentPage,page->{
                instrumentPage=page;
                scroll.scrollTo(0,0);
            });
            instrument.attachMemory(instrumentMemory);
            panel=instrument;
        } else {
            panel=new NormalPanel(this,this::runPanelAction,panelPaired);
        }
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(panel,new ScrollView.LayoutParams(-1,-2));
        FrameLayout root=new FrameLayout(this);
        int body=pro?McduPanel.BODY:NormalPanel.BODY;
        root.setBackgroundColor(body);
        getWindow().setStatusBarColor(body);
        getWindow().setNavigationBarColor(body);
        int light=android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        int limit=Math.round((pro?524:640)*getResources().getDisplayMetrics().density);
        int width=getResources().getDisplayMetrics().widthPixels>limit?limit:-1;
        root.addView(scroll,new FrameLayout.LayoutParams(width,-1,android.view.Gravity.CENTER_HORIZONTAL));
        setContentView(root);
        android.view.WindowInsetsController controller=getWindow().getInsetsController();
        if(controller!=null) controller.setSystemBarsAppearance(pro?0:light,light);
        // Respect status/navigation bars on devices enforcing edge-to-edge layouts.
        root.setOnApplyWindowInsetsListener((view,insets)->{
            android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars());
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            return insets;
        });
        updatePairStatus();updateStatus();
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent);
        receiveCandidate(intent);
        updatePairStatus();
        if (AuthProtocol.isHex64(candidateToken)) confirmPairing();
        else returnToSetupIfNeeded();
        receiveBridgeStart(intent);
        if (bridgeStart) {
            if (fineGranted()) startLocation(true); else requestPermissionsIfNeeded();
        }
    }
    private boolean validBridgeStart() {
        String token = getSharedPreferences(PREFS, MODE_PRIVATE).getString(TOKEN, null);
        if (!AuthProtocol.isHex64(token) || SetupRunner.rePairActive(this)) return false;
        try {
            return new AuthProtocol(token).verifyStart(bridgeDeadline, SystemClock.elapsedRealtime(), bridgeAuth);
        } catch (Exception e) { return false; }
    }
    private void receiveBridgeStart(Intent intent) {
        boolean requested = intent.getBooleanExtra("bridge_start", false);
        bridgeDeadline = intent.getLongExtra("bridge_deadline", 0);
        bridgeAuth = intent.getStringExtra("bridge_auth");
        intent.removeExtra("bridge_auth");
        intent.removeExtra("bridge_start");
        intent.removeExtra("bridge_deadline");
        bridgeStart = requested && validBridgeStart();
        if (!bridgeStart) bridgeAuth = null;
    }
    private void receiveCandidate(Intent intent) {
        String offered = intent.getStringExtra("pairing_token");
        intent.removeExtra("pairing_token");
        if (offered == null) return;
        if (getSharedPreferences(PREFS, MODE_PRIVATE).contains(TOKEN)) {
            candidateToken = null;
            returnToSetupAfterCandidate = true;
            if (SetupRunner.rePairActive(this)) SetupRunner.offerRePairKey(this, offered);
            else Toast.makeText(this, Language.tr("已完成配对，不会更换当前密钥"), Toast.LENGTH_LONG).show();
        } else if (AuthProtocol.isHex64(offered)) {
            candidateToken = offered;
        } else {
            candidateToken = null;
            Toast.makeText(this, Language.tr("配对请求无效"), Toast.LENGTH_LONG).show();
        }
    }
    private void updatePairStatus() {
        if (panel == null) return;
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(TOKEN, null);
        if (AuthProtocol.isHex64(saved)) panel.pairing("");
        else if (AuthProtocol.isHex64(candidateToken)) panel.pairing(pairingFingerprint(candidateToken, false));
        else panel.pairing(Language.tr("尚未配对"));
    }
    private void returnToSetupIfNeeded() {
        if (returnToSetupAfterCandidate && getSharedPreferences("setup_wizard",MODE_PRIVATE).getBoolean("active",false)) {
            startActivity(new Intent(this,SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
        returnToSetupAfterCandidate=false;
    }
    private String pairingFingerprint(String token, boolean paired) {
        try {
            return Language.tr(paired ? "已配对，指纹：" : "待确认配对，指纹：") + AuthProtocol.fingerprint(token);
        } catch (Exception e) { return Language.tr("无法获取密钥指纹"); }
    }
    private void confirmPairing() {
        SharedPreferences preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (preferences.contains(TOKEN)) {
            candidateToken = null;
            android.app.AlertDialog.Builder dialog = new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert))
                    .setTitle(Language.tr("Termux 配对信息"))
                    .setMessage(pairingFingerprint(preferences.getString(TOKEN,null),true))
                    .setNegativeButton(Language.tr("返回"), null);
            if (AuthProtocol.isHex64(preferences.getString(TOKEN, null)))
                dialog.setPositiveButton(setupText(SetupText.Key.LOCAL_REPAIR), (d, w) -> openSetup(true));
            dialog.show();
        } else if (candidateToken == null) {
            Toast.makeText(this, Language.tr("请先从 Termux 发起配对"), Toast.LENGTH_LONG).show();
        } else {
            String offered=candidateToken;
            new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert))
                    .setTitle(setupText(SetupText.Key.CONFIRM_PAIRING))
                    .setMessage(setupText(SetupText.Key.FINGERPRINT_DESC)+"\n\n"+pairingFingerprint(offered,false))
                    .setPositiveButton(setupText(SetupText.Key.CONFIRM_PAIRING),(dialog,which)->{
                        if (preferences.contains(TOKEN) || !offered.equals(candidateToken)) return;
                        boolean saved=preferences.edit().putString(TOKEN,offered).commit();
                        if(saved) candidateToken=null;
                        Toast.makeText(this,saved?Language.tr("配对成功"):Language.tr("配对信息保存失败"),Toast.LENGTH_LONG).show();
                        updatePairStatus();
                        if(saved) buildPanel();
                        if(saved && getSharedPreferences("setup_wizard",MODE_PRIVATE).getBoolean("active",false)) {
                            Intent resume=new Intent(this,SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                            startActivity(resume);
                        }
                    }).setNegativeButton(Language.tr("取消"),null).show();
        }
        updatePairStatus();
    }
    private void runPanelAction(String action) {
        switch(action) {
            case "RUN": startLocation(false); break;
            case "STOP": stopService(new Intent(this,LocationService.class));handler.postDelayed(this::updateStatus,150);break;
            case "AUTH": requestPermissionsIfNeeded();break;
            case "PAIR": confirmPairing();break;
            case "SETUP_WIZARD": openSetup();break;
            case "PAIR_NEW": openPairDevice();break;
            case "LOC": startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));break;
            case "MODE":
                pro=!pro;
                getSharedPreferences(DISPLAY,MODE_PRIVATE).edit().putBoolean(PRO,pro).apply();
                buildPanel();
                LauncherIcon.sync(this,pro);
                break;
            case "DISPLAY":
                pickerBuilder().setTitle(DashboardText.get("界面模式"))
                        .setSingleChoiceItems(new String[]{DashboardText.get("普通模式"), DashboardText.get("专业模式")},
                            pro?1:0,(dialog,index)->{
                                dialog.dismiss();
                                if((index==1)!=pro) runPanelAction("MODE");
                            }).setNegativeButton(Language.tr("返回"),null).show();
                break;
            case "SETTINGS":
                boolean paired=getSharedPreferences(PREFS,MODE_PRIVATE).contains(TOKEN);
                String[] labels={setupText(SetupText.Key.TITLE),DashboardText.get("界面模式"),Language.tr("测试日志"),Language.tr("定位和通知权限"),Language.tr(paired?"Termux 配对信息":"与 Termux 配对"),Language.tr("系统定位设置"),SourceSettings.title(),"ALIGN ON REF",Language.tr("GNSS 连续跟踪"),Language.tr("通过 USB 连接"),Language.tr("通过 Wi-Fi 连接"),pickerText(TargetPickerText.Key.PAIRED),setupText(SetupText.Key.PAIR_NEW),pickerText(TargetPickerText.Key.LINK_TEST),Language.tr("Termux 启动设置"),Language.tr("语言")};
                String[] actions={"SETUP_WIZARD","DISPLAY","LOG","AUTH","PAIR","LOC","SOURCE_SETTINGS","ALIGN_REF","TRACK","TERM","CONNECT_WIFI","PAIRED_DEVICES","PAIR_NEW","LINK_TEST","TERM_HELP","LANG"};
                new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert))
                        .setTitle(DashboardText.get("设置"))
                        .setItems(labels,(dialog,index)->runPanelAction(actions[index]))
                        .setNegativeButton(Language.tr("返回"),null).show();
                break;
            case "SOURCE_SETTINGS": SourceSettings.show(this, this::updateStatus); break;
            case "ALIGN_REF": ReferenceDialog.show(this,this::updateStatus); break;
            case "LOG": showFlightLog(); break;
            case "TRACK":
                boolean tracking=getSharedPreferences("native_gnss",MODE_PRIVATE).getBoolean("full_tracking",true);
                new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert))
                        .setTitle(Language.tr("GNSS 连续跟踪"))
                        .setSingleChoiceItems(new String[]{Language.tr("启用：优先连续观测，功耗较高"),Language.tr("关闭：由系统控制跟踪策略")},tracking?0:1,(dialog,index)->{
                            boolean on=index==0;
                            LocationService current=LocationService.instance;
                            if(current!=null) current.setFullTrackingEnabled(on);
                            else getSharedPreferences("native_gnss",MODE_PRIVATE).edit().putBoolean("full_tracking",on).apply();
                            dialog.dismiss();updateStatus();
                        }).setNegativeButton(Language.tr("返回"),null).show();
                break;
            case "LANG":
                new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert))
                        .setTitle(Language.tr("语言"))
                        .setSingleChoiceItems(LanguageCatalog.names(), LanguageCatalog.index(Language.code()), (dialog,index)->{
                            Language.set(this,index);
                            dialog.dismiss();
                            buildPanel();
                            if (LocationService.instance != null) LocationService.instance.refreshNotification();
                            BleReceiverService.refreshNotification();
                        }).setNegativeButton(Language.tr("返回"),null).show();
                break;
            case "BLE": startActivity(new Intent(this,BleReceiverActivity.class));break;
            case "PAIRED_DEVICES": requestDirectoryView();break;
            case "LINK_TEST": requestBridgeCommand(TermuxCommand.TEST_AUTO);break;
            case "CONNECT": requestBridgeCommand(TermuxCommand.AUTO);break;
            case "TERM": requestBridgeCommand(TermuxCommand.USB);break;
            case "CONNECT_WIFI": requestBridgeCommand(TermuxCommand.WIFI);break;
            case "DISCONNECT": requestBridgeCommand(TermuxCommand.STOP);break;
            case "BRIDGE_STATUS": requestBridgeCommand(TermuxCommand.STATUS);break;
            case "TERM_HELP": showTermuxHelp();break;
            case "DR":
                boolean enabled=!getSharedPreferences("native_inertial",MODE_PRIVATE).getBoolean("enabled",true);
                LocationService service=LocationService.instance;
                if(service!=null) service.setInertialEnabled(enabled);
                else getSharedPreferences("native_inertial",MODE_PRIVATE).edit().putBoolean("enabled",enabled).apply();
                Toast.makeText(this,enabled?Language.tr("已启用惯性推算"):Language.tr("已停用惯性推算"),Toast.LENGTH_SHORT).show();
                updateStatus();break;
        }
    }
    private String setupText(SetupText.Key key) { return SetupText.get(Language.code(),key); }
    private void openPairDevice() { startActivity(new Intent(this,PairDeviceActivity.class)); }
    private void openSetup() { openSetup(false); }
    private void openSetup(boolean components) {
        getSharedPreferences("setup_wizard",MODE_PRIVATE).edit().putBoolean("active",true).apply();
        Intent intent = new Intent(this, SetupActivity.class);
        if (components) intent.putExtra(SetupActivity.OPEN_COMPONENTS, true);
        startActivity(intent);
    }
    private void openTermux() {
        Intent terminal=getPackageManager().getLaunchIntentForPackage("com.termux");
        if(terminal!=null) startActivity(terminal);
        else Toast.makeText(this,Language.tr("请先安装 Termux"),Toast.LENGTH_LONG).show();
    }
    private void showTermuxHelp() {
        new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert))
                .setTitle(Language.tr("Termux 启动设置"))
                .setMessage(Language.tr("首次使用前，需授予定位助手在 Termux 中运行命令的权限，并在 Termux 中开启外部应用调用。此权限允许访问 Termux 环境与文件；本助手仅运行固定的桥接脚本。完成这项一次性设置后，即可直接点击“连接设备”，无需使用桌面小组件。"))
                .setPositiveButton(Language.tr("检查启动接口"),(d,w)->requestBridgeCommand(TermuxCommand.STATUS))
                .setNeutralButton(Language.tr("仅打开 Termux"),(d,w)->openTermux())
                .setNegativeButton(Language.tr("返回"),null).show();
    }
    private void requestBridgeCommand(TermuxCommand command) {
        if(command.isStart() && !AuthProtocol.isHex64(getSharedPreferences(PREFS,MODE_PRIVATE).getString(TOKEN,null))) {
            openSetup(); return;
        }
        if(getPackageManager().getLaunchIntentForPackage("com.termux")==null) {
            Toast.makeText(this,Language.tr("请先安装 Termux"),Toast.LENGTH_LONG).show();return;
        }
        if(checkSelfPermission(TermuxBridge.PERMISSION)!=PackageManager.PERMISSION_GRANTED) {
            new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert))
                    .setTitle(Language.tr("允许调用 Termux"))
                    .setMessage(Language.tr("点击“连接设备”需要“在 Termux 中运行命令”权限。该权限允许定位助手访问 Termux 环境与文件；本助手仅运行固定的桥接启动、停止和状态脚本。"))
                    .setPositiveButton(Language.tr("继续授权"),(d,w)->{
                        pendingTermuxCommand=command;
                        requestPermissions(new String[]{TermuxBridge.PERMISSION},TERMUX_PERMISSION_REQUEST);
                    }).setNegativeButton(Language.tr("取消"),null).show();
            return;
        }
        if(command.isStart() || command==TermuxCommand.STOP) {
            if(!resumed) { resumePickerCommand=command; return; }
            queryTargets(command); return;
        }
        launchBridge(command,null);
    }
    private void launchBridge(TermuxCommand command, java.util.List<String> ids) {
        launchBridge(command, ids, null);
    }
    private void launchBridge(TermuxCommand command, java.util.List<String> ids, String expectedRun) {
        String error=TermuxBridge.launch(this,command,ids==null ? java.util.Collections.emptyList() : ids,expectedRun);
        if(error!=null) Toast.makeText(this,Language.tr(error.equals("busy")?"启动请求已发送，请稍候":error.equals("permission_required")?"请授予 Termux 命令权限":error.equals("missing_termux")?"请先安装 Termux":"无法调用 Termux，请检查启动设置"),Toast.LENGTH_LONG).show();
        updateStatus();
    }
    private String pickerText(TargetPickerText.Key key) { return TargetPickerText.get(Language.code(),key); }
    private android.app.AlertDialog.Builder pickerBuilder() {
        return new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert));
    }
    private void requestDirectoryView() {
        if(getPackageManager().getLaunchIntentForPackage("com.termux")==null) {
            Toast.makeText(this,Language.tr("请先安装 Termux"),Toast.LENGTH_LONG).show(); return;
        }
        if(checkSelfPermission(TermuxBridge.PERMISSION)!=PackageManager.PERMISSION_GRANTED) {
            pickerBuilder().setTitle(Language.tr("允许调用 Termux"))
                .setMessage(pickerText(TargetPickerText.Key.DIRECTORY_PERMISSION))
                .setPositiveButton(Language.tr("继续授权"),(d,w)->{
                    pendingDirectoryPermission=true;
                    requestPermissions(new String[]{TermuxBridge.PERMISSION},DIRECTORY_PERMISSION_REQUEST);
                }).setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null).show();
            return;
        }
        if(!resumed) { resumeDirectoryView=true; return; }
        queryDirectory((devices,activeRun,error)->{
            if(error!=null) { showDirectoryFailure(error,()->requestDirectoryView()); return; }
            ArrayList<TargetDirectory.Device> paired=new ArrayList<>();
            if(devices!=null) for(TargetDirectory.Device device:devices)
                if(device!=null && device.id!=null && !device.id.isEmpty() && (device.usb || device.wifi)) paired.add(device);
            String[] labels=new String[paired.size()]; fillTargetLabels(paired,labels);
            android.app.AlertDialog.Builder builder=pickerBuilder().setTitle(pickerText(TargetPickerText.Key.PAIRED))
                .setPositiveButton(pickerText(TargetPickerText.Key.ADD_DEVICE),(d,w)->openPairDevice())
                .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null);
            if(labels.length==0) builder.setMessage(pickerText(TargetPickerText.Key.NO_PAIRED));
            else builder.setMessage(android.text.TextUtils.join("\n\n",labels));
            ArrayList<TargetDirectory.Device> wifi=new ArrayList<>();
            for(TargetDirectory.Device device:paired) if(device.wifi) wifi.add(device);
            if(!wifi.isEmpty()) builder.setNeutralButton(setupText(SetupText.Key.WIFI_REPAIR),
                    (d,w)->chooseWifiRepairTarget(wifi));
            pickerDialog=builder.show();
        });
    }
    private void chooseWifiRepairTarget(ArrayList<TargetDirectory.Device> devices) {
        String[] labels=new String[devices.size()]; fillTargetLabels(devices,labels);
        pickerDialog=pickerBuilder().setTitle(setupText(SetupText.Key.WIFI_REPAIR_CHOOSE))
                .setItems(labels,(dialog,index)->startActivity(new Intent(this,PairDeviceActivity.class)
                        .putExtra(PairDeviceActivity.REPAIR_TARGET,devices.get(index).id)
                        .putExtra(PairDeviceActivity.REPAIR_LABEL,labels[index])))
                .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null).show();
    }
    private void showDirectoryFailure(String error,Runnable retry) {
        android.app.AlertDialog.Builder builder=pickerBuilder().setMessage(pickerText(TargetPickerText.Key.ERROR))
            .setPositiveButton(pickerText(TargetPickerText.Key.RETRY),(d,w)->retry.run())
            .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null);
        if("directory_unavailable".equals(error)) builder.setNeutralButton(pickerText(TargetPickerText.Key.UPDATE),(d,w)->openSetup());
        pickerDialog=builder.show();
    }
    private void queryTargets(TermuxCommand command) {
        queryDirectory((devices,activeRun,error)->{
            if(error!=null) { showTargetFailure(command,error); return; }
            ArrayList<TargetDirectory.Device> choices=new ArrayList<>();
            ArrayList<TargetDirectory.Device> active=new ArrayList<>();
            ArrayList<TargetDirectory.Device> stoppable=new ArrayList<>();
            if(devices!=null) for(TargetDirectory.Device device:devices) {
                if(device==null || device.id==null || device.id.isEmpty()) continue;
                if(TargetPickerPolicy.active(device.state)) active.add(device);
                if(TargetPickerPolicy.stoppable(device.state)) stoppable.add(device);
                if(command!=TermuxCommand.STOP && TargetPickerPolicy.supports(command.transport().toUpperCase(Locale.ROOT),device.usb,device.wifi)) choices.add(device);
            }
            JSONObject snapshot=BridgeStatusReceiver.snapshot(this);
            String phase=snapshot.optString("phase");
            boolean legacyActive=snapshot.optBoolean("fresh") && (phase.equals("connecting") || phase.equals("connected") || phase.equals("reconnecting") || phase.equals("stopping"));
            if(command==TermuxCommand.STOP) {
                if(activeRun==null && stoppable.isEmpty() && !legacyActive) {
                    pickerDialog=pickerBuilder().setMessage(pickerText(TargetPickerText.Key.NO_ACTIVE))
                        .setPositiveButton(pickerText(TargetPickerText.Key.RETRY),(d,w)->queryTargets(command))
                        .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null).show();
                } else showStopTargets(stoppable,activeRun);
                return;
            }
            if (command.isTest() && activeRun == null && (!active.isEmpty() || legacyActive)) {
                pickerDialog=pickerBuilder().setTitle(pickerText(TargetPickerText.Key.LINK_TEST))
                    .setMessage(LinkTestText.legacy(Language.code()))
                    .setPositiveButton(pickerText(TargetPickerText.Key.MANAGE),(d,w)->showStopTargets(stoppable,activeRun))
                    .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null).show();
                return;
            }
            if(!command.isTest() && (activeRun!=null || !active.isEmpty() || legacyActive)) {
                showActiveTargets(active,stoppable,legacyActive?phase:null,activeRun); return;
            }
            if(choices.isEmpty()) {
                pickerDialog=pickerBuilder().setMessage(pickerText(TargetPickerText.Key.EMPTY))
                    .setPositiveButton(setupText(SetupText.Key.PAIR_NEW),(d,w)->openPairDevice())
                    .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null).show();
                return;
            }
            if (command.isTest()) {
                String[] labels=new String[choices.size()];
                fillTargetLabels(choices,labels);
                pickerDialog=LinkTestDialog.show(pickerBuilder(), choices, labels, activeRun,
                        selected -> launchSelected(command,selected,activeRun));
                return;
            }
            if(choices.size()==1) { launchSelected(command,choices,null); return; }
            showStartTargets(command,choices);
        });
    }
    private void queryDirectory(TargetDirectory.Callback callback) {
        final int generation=++pickerGeneration;
        if(pickerDialog!=null) { pickerDialog.dismiss(); pickerDialog=null; }
        pickerDialog=pickerBuilder().setMessage(pickerText(TargetPickerText.Key.WAIT))
            .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),(d,w)->pickerGeneration++)
            .setOnCancelListener(d->pickerGeneration++).show();
        TargetDirectory.query(this,(devices,activeRun,error)->handler.post(()->{
            if(!resumed || isFinishing() || isDestroyed() || generation!=pickerGeneration) return;
            if(pickerDialog!=null) { pickerDialog.dismiss(); pickerDialog=null; }
            callback.result(devices,activeRun,error);
        }));
    }
    private void showTargetFailure(TermuxCommand command,String error) {
        android.app.AlertDialog.Builder builder=pickerBuilder().setMessage(pickerText(TargetPickerText.Key.ERROR))
            .setPositiveButton(pickerText(TargetPickerText.Key.RETRY),(d,w)->queryTargets(command))
            .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null);
        if(command==TermuxCommand.STOP && "directory_unavailable".equals(error)) {
            pickerDialog=pickerBuilder().setTitle(pickerText(TargetPickerText.Key.ERROR))
                .setItems(new String[]{pickerText(TargetPickerText.Key.RETRY),pickerText(TargetPickerText.Key.UPDATE),pickerText(TargetPickerText.Key.STOP_ALL)},(d,index)->{
                    if(index==0) queryTargets(command); else if(index==1) openSetup(); else launchBridge(TermuxCommand.STOP,null);
                }).setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null).show();
            return;
        }
        if(command==TermuxCommand.STOP) builder.setNeutralButton(pickerText(TargetPickerText.Key.STOP_ALL),(d,w)->launchBridge(TermuxCommand.STOP,null));
        else if("directory_unavailable".equals(error)) builder.setNeutralButton(pickerText(TargetPickerText.Key.UPDATE),(d,w)->openSetup());
        pickerDialog=builder.show();
    }
    private String targetLabel(TargetDirectory.Device device) {
        String state=targetState(device.state);
        return TargetPickerPolicy.deviceLabel(device.name,device.id,device.usb,device.wifi)+(state.isEmpty()?"":"  ·  "+state);
    }
    private String targetState(String state) {
        if(state==null) return "";
        TargetPickerText.Key key;
        switch(state) {
            case "idle": key=TargetPickerText.Key.IDLE; break;
            case "connecting": key=TargetPickerText.Key.CONNECTING; break;
            case "connected": key=TargetPickerText.Key.CONNECTED; break;
            case "stopping": key=TargetPickerText.Key.STOPPING; break;
            case "stopped": key=TargetPickerText.Key.STOPPED; break;
            case "error": key=TargetPickerText.Key.ERROR_STATE; break;
            case "clear_pending": key=TargetPickerText.Key.CLEAR_PENDING; break;
            default: return "";
        }
        return pickerText(key);
    }
    private void fillTargetLabels(ArrayList<TargetDirectory.Device> choices,String[] labels) {
        for(int i=0;i<labels.length;i++) {
            TargetDirectory.Device device=choices.get(i);
            labels[i]=targetLabel(device);
            for(int j=0;j<choices.size();j++) if(i!=j && TargetPickerPolicy.shortId(device.id).equals(TargetPickerPolicy.shortId(choices.get(j).id))) {
                labels[i]+="  ·  "+device.id; break;
            }
        }
    }
    private void showActiveTargets(ArrayList<TargetDirectory.Device> active,ArrayList<TargetDirectory.Device> stoppable,String legacyPhase,String activeRun) {
        String[] labels=new String[active.size()]; fillTargetLabels(active,labels);
        StringBuilder message=new StringBuilder();
        for(String label:labels) message.append(label).append("\n");
        if(labels.length==0 && legacyPhase!=null) {
            String state=targetState(legacyPhase.equals("reconnecting")?"connecting":legacyPhase);
            if(!state.isEmpty()) message.append(state).append("\n");
        }
        if(message.length()>0) message.append("\n");
        message.append(pickerText(TargetPickerText.Key.ACTIVE_HINT));
        pickerDialog=pickerBuilder().setTitle(pickerText(TargetPickerText.Key.ACTIVE_TITLE))
            .setMessage(message.toString())
            .setPositiveButton(pickerText(TargetPickerText.Key.MANAGE),(d,w)->showStopTargets(stoppable,activeRun))
            .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null).show();
    }
    private void showStopTargets(ArrayList<TargetDirectory.Device> choices,String activeRun) {
        String[] labels=new String[choices.size()];
        fillTargetLabels(choices,labels);
        android.app.AlertDialog.Builder builder=pickerBuilder().setTitle(pickerText(TargetPickerText.Key.STOP_TITLE))
            .setNeutralButton(pickerText(TargetPickerText.Key.STOP_ALL),(d,w)->launchBridge(TermuxCommand.STOP,null,activeRun))
            .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null);
        if(labels.length>1) builder.setItems(labels,(d,index)->launchBridge(TermuxCommand.STOP,java.util.Collections.singletonList(choices.get(index).id),activeRun));
        else if(labels.length==1) builder.setMessage(labels[0]).setPositiveButton(pickerText(TargetPickerText.Key.STOP_ONE),(d,w)->launchBridge(TermuxCommand.STOP,java.util.Collections.singletonList(choices.get(0).id),activeRun));
        else builder.setMessage(pickerText(TargetPickerText.Key.NO_ACTIVE));
        pickerDialog=builder.show();
    }
    private void showStartTargets(TermuxCommand command,ArrayList<TargetDirectory.Device> choices) {
        String[] labels=new String[choices.size()];
        fillTargetLabels(choices,labels);
        if("usb".equals(command.transport())) {
            pickerDialog=pickerBuilder().setTitle(pickerText(TargetPickerText.Key.USB_HINT))
                .setItems(labels,(d,index)->launchSelected(command,java.util.Collections.singletonList(choices.get(index)),null))
                .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null).show();
            return;
        }
        boolean[] selected=new boolean[choices.size()];
        pickerDialog=pickerBuilder().setTitle(pickerText(TargetPickerText.Key.SELECT)+"\n"+pickerText(TargetPickerText.Key.MULTI_HINT))
            .setMultiChoiceItems(labels,selected,(d,index,checked)->selected[index]=checked)
            .setPositiveButton(pickerText(TargetPickerText.Key.CONNECT),null)
            .setNegativeButton(pickerText(TargetPickerText.Key.CANCEL),null).create();
        pickerDialog.setOnShowListener(d->pickerDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            ArrayList<TargetDirectory.Device> picked=new ArrayList<>();
            for(int i=0;i<selected.length;i++) if(selected[i]) picked.add(choices.get(i));
            TargetPickerText.Key problem=null;
            if(picked.isEmpty()) problem=TargetPickerText.Key.NONE;
            else if(picked.size()>8) problem=TargetPickerText.Key.TOO_MANY;
            else if(picked.size()>1) for(TargetDirectory.Device device:picked) if(!device.wifi) { problem=TargetPickerText.Key.NEED_WIFI; break; }
            if(problem!=null) { Toast.makeText(this,pickerText(problem),Toast.LENGTH_LONG).show(); return; }
            pickerDialog.dismiss(); launchSelected(command,picked,null);
        }));
        pickerDialog.show();
    }
    private void launchSelected(TermuxCommand command,java.util.List<TargetDirectory.Device> choices,String replaceRun) {
        TargetDirectory.Device first=choices.get(0);
        String mode=TargetPickerPolicy.transport(command.transport().toUpperCase(Locale.ROOT),first.usb,first.wifi,choices.size());
        TermuxCommand actual=TermuxCommand.valueOf(TargetPickerPolicy.commandName(command.isTest(),mode));
        ArrayList<String> ids=new ArrayList<>();
        for(TargetDirectory.Device device:choices) ids.add(device.id);
        launchBridge(actual,ids,replaceRun);
    }
    private boolean fineGranted() { return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED; }
    private void requestPermissionsIfNeeded() {
        ArrayList<String> permissions = new ArrayList<>();
        if (!fineGranted()) { permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION); permissions.add(Manifest.permission.ACCESS_FINE_LOCATION); }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!permissions.isEmpty()) requestPermissions(permissions.toArray(new String[0]), 1);
        else if (bridgeStart) startLocation(true);
        else Toast.makeText(this,Language.tr("定位和通知权限均已授予"),Toast.LENGTH_SHORT).show();
    }
    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if(requestCode==DIRECTORY_PERMISSION_REQUEST) {
            boolean pending=pendingDirectoryPermission; pendingDirectoryPermission=false;
            if(pending && checkSelfPermission(TermuxBridge.PERMISSION)==PackageManager.PERMISSION_GRANTED) requestDirectoryView();
            else if(checkSelfPermission(TermuxBridge.PERMISSION)!=PackageManager.PERMISSION_GRANTED)
                Toast.makeText(this,Language.tr("未获得权限；可在系统应用权限设置中允许运行 Termux 命令"),Toast.LENGTH_LONG).show();
            return;
        }
        if(requestCode==TERMUX_PERMISSION_REQUEST) {
            TermuxCommand command=pendingTermuxCommand;pendingTermuxCommand=null;
            if(command!=null && checkSelfPermission(TermuxBridge.PERMISSION)==PackageManager.PERMISSION_GRANTED)
                requestBridgeCommand(command);
            else Toast.makeText(this,Language.tr(checkSelfPermission(TermuxBridge.PERMISSION)==PackageManager.PERMISSION_GRANTED?"授权完成，请再次点击“连接设备”":"未获得权限；可在系统应用权限设置中允许运行 Termux 命令"),Toast.LENGTH_LONG).show();
            return;
        }
        if(requestCode==1 && pendingLogStart) {
            pendingLogStart=false;
            if(fineGranted()) startFlightLog();
            else Toast.makeText(this,Language.tr("需要精确位置权限才能记录测试日志"),Toast.LENGTH_LONG).show();
            updateStatus(); return;
        }
        // After an external launch requiring permission, stay on this page for a clear user action.
        bridgeStart = false;
        bridgeAuth = null;
        updateStatus();
    }
    private void startLocation(boolean returnToTermux) {
        if (!AuthProtocol.isHex64(getSharedPreferences(PREFS, MODE_PRIVATE).getString(TOKEN, null))) {
            Toast.makeText(this, Language.tr("请先前往“设置 → 与 Termux 配对”"), Toast.LENGTH_LONG).show();
            return;
        }
        if (returnToTermux && !validBridgeStart()) {
            bridgeStart = false;
            bridgeAuth = null;
            Toast.makeText(this, Language.tr("启动请求已过期，请重新启动定位桥"), Toast.LENGTH_LONG).show();
            return;
        }
        if (!fineGranted()) { requestPermissionsIfNeeded(); return; }
        LocationManager manager = (LocationManager)getSystemService(LOCATION_SERVICE);
        if (!manager.isLocationEnabled()) {
            Toast.makeText(this, Language.tr("请先开启系统定位"), Toast.LENGTH_LONG).show(); return;
        }
        try {
            Intent serviceIntent = new Intent(this, LocationService.class);
            if (returnToTermux) serviceIntent.putExtra("bridge_deadline", bridgeDeadline);
            startForegroundService(serviceIntent);
            if (returnToTermux) bridgeAuth = null;
            if (returnToTermux) returnToTermuxWhenReady(30);
        } catch (RuntimeException e) { Toast.makeText(this, Language.tr("启动失败：") + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show(); }
    }
    private void showFlightLog() {
        LocationService service=LocationService.instance;
        boolean recording=service!=null && service.isLogging();
        String[] choices=recording
                ? new String[]{Language.tr("停止记录")}
                : new String[]{Language.tr("开始记录"),Language.tr("导出已保存的日志")};
        new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert))
                .setTitle(Language.tr("测试日志")+"\n\n"+Language.tr("测试日志包含经纬度和运动数据，除非您主动导出，否则仅保存在本机。"))
                .setItems(choices,(dialog,index)->{
                    if(recording) {
                        LocationService current=LocationService.instance;
                        if(current!=null) current.requestLogStop();
                        Toast.makeText(this,Language.tr("正在停止记录，请在保存完成后导出"),Toast.LENGTH_SHORT).show();
                    } else if(index==0) startFlightLog();
                    else listFlightLogs();
                }).setNegativeButton(Language.tr("返回"),null).show();
    }
    private void startFlightLog() {
        if(!fineGranted()) { pendingLogStart=true; requestPermissionsIfNeeded(); return; }
        LocationManager manager=(LocationManager)getSystemService(LOCATION_SERVICE);
        if(!manager.isLocationEnabled()) { Toast.makeText(this,Language.tr("请先开启系统定位"),Toast.LENGTH_LONG).show(); return; }
        try {
            shownLogError=null;
            startForegroundService(new Intent(this,LocationService.class).setAction(LocationService.RECORD_START));
            handler.postDelayed(this::updateStatus,200);
        } catch(RuntimeException e) { Toast.makeText(this,Language.tr("启动失败：")+e.getClass().getSimpleName(),Toast.LENGTH_LONG).show(); }
    }
    private void listFlightLogs() {
        LocationService service=LocationService.instance;
        if(service!=null && service.isLogging()) {
            Toast.makeText(this,Language.tr("请先停止记录并等待保存完成"),Toast.LENGTH_LONG).show(); return;
        }
        File directory=new File(getFilesDir(),"test-logs");
        new Thread(()->{
            File[] files=FlightLogStore.recordings(directory);
            handler.post(()->{
                if(isFinishing() || isDestroyed()) return;
                LocationService current=LocationService.instance;
                if(current!=null && current.isLogging()) {
                    Toast.makeText(this,Language.tr("请先停止记录并等待保存完成"),Toast.LENGTH_LONG).show(); return;
                }
                if(files==null || files.length==0) { Toast.makeText(this,Language.tr("暂无已保存的测试日志"),Toast.LENGTH_LONG).show(); return; }
                String[] names=new String[files.length];
                for(int i=0;i<files.length;i++) names[i]=flightLogLabel(files[i].getName());
                new android.app.AlertDialog.Builder(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Dialog_Alert))
                        .setTitle(Language.tr("选择要导出的日志"))
                        .setItems(names,(dialog,index)->{
                            exportLogName=files[index].getName();
                            Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType("application/x-ndjson").putExtra(Intent.EXTRA_TITLE,exportLogName);
                            try { startActivityForResult(intent,EXPORT_LOG_REQUEST); }
                            catch(ActivityNotFoundException e) { exportLogName=null; Toast.makeText(this,Language.tr("无法打开系统文件选择器"),Toast.LENGTH_LONG).show(); }
                        }).setNegativeButton(Language.tr("返回"),null).show();
            });
        },"flight-log-list").start();
    }
    private String flightLogLabel(String name) {
        String prefix="flight-log-";
        int end=name.indexOf('-',prefix.length()+1);
        try {
            long started=Long.parseLong(name.substring(prefix.length(),end));
            DateFormat format=DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.MEDIUM,
                    Language.locale());
            return format.format(new Date(started))+"\n"+name;
        } catch(RuntimeException error) { return name; }
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode!=EXPORT_LOG_REQUEST) return;
        String selected=exportLogName; exportLogName=null;
        if(resultCode!=RESULT_OK || data==null || data.getData()==null) return;
        if(selected==null) { Toast.makeText(this,Language.tr("找不到所选日志，请重试"),Toast.LENGTH_LONG).show(); return; }
        LocationService current=LocationService.instance;
        if(current!=null && current.isLogging()) { Toast.makeText(this,Language.tr("请先停止记录并等待保存完成"),Toast.LENGTH_LONG).show(); return; }
        android.net.Uri destination=data.getData();
        android.content.Context app=getApplicationContext();
        new Thread(()->{
            boolean success=false;
            try {
                File source=null;
                File[] files=FlightLogStore.recordings(new File(app.getFilesDir(),"test-logs"));
                if(files!=null) for(File file:files) if(file.getName().equals(selected)) { source=file; break; }
                if(source==null) throw new java.io.IOException("Missing log");
                try(OutputStream out=app.getContentResolver().openOutputStream(destination,"w")) {
                    if(out==null) throw new java.io.IOException("Cannot open destination");
                    FlightLogStore.copyCompleteLines(source,out);
                    out.flush();
                }
                success=true;
            } catch(Exception ignored) { }
            final boolean result=success;
            new Handler(Looper.getMainLooper()).post(()->Toast.makeText(app,Language.tr(result?"日志导出完成":"日志导出失败，请重试"),Toast.LENGTH_LONG).show());
        },"flight-log-export").start();
    }
    private void returnToTermuxWhenReady(int attempts) {
        LocationService service = LocationService.instance;
        if (service != null && service.isReady()) {
            Intent termux = getPackageManager().getLaunchIntentForPackage("com.termux");
            if (termux != null) startActivity(termux);
        } else if (attempts > 0) {
            handler.postDelayed(() -> returnToTermuxWhenReady(attempts - 1), 100);
        } else {
            Toast.makeText(this, Language.tr("定位服务未启动，请检查系统定位和权限"), Toast.LENGTH_LONG).show();
        }
    }
    private void updateStatus() {
        if(panel==null) return;
        LocationService service=LocationService.instance;
        boolean enabled=getSharedPreferences("native_inertial",MODE_PRIVATE).getBoolean("enabled",true);
        JSONObject bridge=BridgeStatusReceiver.snapshot(this);
        panel.commandStatus(TermuxBridge.snapshot(this));
        panel.recording(service != null && service.isLogging());
        String logError=service == null ? null : service.logError();
        if(logError != null && !logError.isEmpty() && !logError.equals(shownLogError)) {
            shownLogError=logError;
            Toast.makeText(this,Language.tr("测试日志写入失败，请检查存储空间"),Toast.LENGTH_LONG).show();
        }
        JSONObject snapshot=null;
        boolean failed=false;
        if(service!=null) {
            try { snapshot=service.snapshot(); }
            catch(Exception error) {
                failed=true;
                snapshot=new JSONObject(java.util.Collections.singletonMap("running",true));
            }
        }
        panel.render(snapshot,fineGranted(),enabled,bridge,
                failed?Language.tr("定位状态读取失败，请停止定位后重新启动"):null);
    }
    @Override protected void onResume() {
        super.onResume(); resumed=true;
        if(panelPaired!=isPaired()) buildPanel();
        handler.post(refresh);
        if(resumeDirectoryView) {
            resumeDirectoryView=false;
            handler.post(()->{ if(resumed) requestDirectoryView(); });
        }
        if(resumePickerCommand!=null) {
            TermuxCommand command=resumePickerCommand; resumePickerCommand=null;
            handler.post(()->{ if(resumed) requestBridgeCommand(command); });
        }
    }
    @Override protected void onPause() {
        resumed=false; pickerGeneration++;
        if(pickerDialog!=null) { pickerDialog.dismiss(); pickerDialog=null; }
        handler.removeCallbacks(refresh); super.onPause();
    }
}

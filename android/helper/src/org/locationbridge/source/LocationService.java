package org.locationbridge.source;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.hardware.GeomagneticField;
import android.location.*;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import android.os.*;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LocationService extends Service {
    static final String STOP = "org.locationbridge.source.STOP";
    static final String RECORD_START = "org.locationbridge.source.RECORD_START";
    static volatile LocationService instance;
    private static final int PORT = 18766;
    private static final int MAX_LINE = 16384;
    private final String session = UUID.randomUUID().toString();
    private final String[] names = {"fused", "gps", "network"};
    private final NativeLocationPolicy policy = new NativeLocationPolicy(this::discardAid);
    private final AdaptiveLocationProfile profile = new AdaptiveLocationProfile();
    private final NativeAltitude nativeAltitude = new NativeAltitude();
    private final GnssAltitude gnssAltitude = new GnssAltitude();
    private final DeadReckoning deadReckoning = new DeadReckoning();
    private final PositionPublication publication = new PositionPublication();
    private SourcePreferences sourcePreferences=SourcePreferences.AUTO;
    private final Map<String,Long> lastManualRejection = new HashMap<>();
    private boolean fixedMount;
    private NativeMotionSensors motion;
    private NativeGnssMonitor gnss;
    private JSONObject gnssMotion;
    private boolean inertialEnabled;
    private final Map<String, String> errors = new HashMap<>();
    private final Map<String, LocationListener> listeners = new HashMap<>();
    private final Map<String, Long> providerEpochs = new HashMap<>(), retryAfter = new HashMap<>();
    private final Map<String, Integer> retrySeconds = new HashMap<>();
    private final Map<String, Boolean> usable = new HashMap<>();
    private final Map<String, Long> requestedIntervals = new HashMap<>();
    private long requestIntervalMillis=500;
    private final Handler health = new Handler(Looper.getMainLooper());
    private final Runnable checkProviders = new Runnable() {
        @Override public void run() {
            if (!running) return;
            maintainProviders();
            health.postDelayed(this, 2000);
        }
    };
    private volatile boolean running;
    private volatile ServerSocket server;
    private Socket bridgeClient;
    private final BridgeServiceLease bridgeLease = new BridgeServiceLease();
    private final Runnable bridgeTimeout = this::checkBridgeTimeout;
    private int latestStartId;
    private LocationManager manager;
    private long sequence, lastReferenceAlignment, lastOrdinaryGps;
    private FlightLogStore logs;
    private FlightLogDiagnostics diagnostics;
    private final ExecutorService logControl = Executors.newSingleThreadExecutor();
    private PowerManager.WakeLock recordingLock;
    private volatile boolean recording, saving;
    private boolean destroyed;
    private final Runnable logTick = new Runnable() {
        @Override public void run() {
            if (!recording || destroyed) return;
            if (!logs.isRecording()) { requestLogStop(); return; }
            recordNavigation(BridgeStatusReceiver.snapshot(LocationService.this));
            health.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate() {
        super.onCreate(); Language.init(this);
        instance = this;
        logs = new FlightLogStore(new File(getFilesDir(), "test-logs"));
        recordingLock = ((PowerManager)getSystemService(POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocationBridge:FlightLog");
        manager = (LocationManager) getSystemService(LOCATION_SERVICE);
        gnss = new NativeGnssMonitor(this);
        inertialEnabled = getSharedPreferences("native_inertial", MODE_PRIVATE).getBoolean("enabled", true);
        setSourcePreferences(SourceSettings.load(this));
        motion = new NativeMotionSensors(this, new NativeMotionSensors.Listener() {
            @Override public void onSample(long elapsed, double east, double north, double magnitude, double angularSpeed,
                                           float[] calibrationPose, double[] turnRates, boolean leveledRaw, float[] restPose,double force) {
                synchronized (LocationService.this) {
                    if (running && inertialEnabled) {
                        deadReckoning.setUncertaintyGrowthScale(motion.uncertaintyGrowthScale());
                        long now=SystemClock.elapsedRealtimeNanos();
                        boolean advanced=deadReckoning.acceleration(elapsed,east,north,magnitude,angularSpeed,calibrationPose,
                                turnRates==null?Double.NaN:turnRates[0],turnRates==null?Double.NaN:turnRates[1],
                                turnRates==null?Double.NaN:turnRates[2],leveledRaw,restPose,force,now);
                        if (advanced) applyNmeaVelocity(elapsed,now);
                    }
                }
            }
            @Override public void onInvalidated(String reason) {
                synchronized (LocationService.this) {
                    if (inertialEnabled) deadReckoning.invalidate(reason,SystemClock.elapsedRealtimeNanos());
                }
            }
        });
    }
    @Override public synchronized int onStartCommand(Intent intent, int flags, int startId) {
        latestStartId = startId;
        if (intent != null && STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        long deadline = intent == null ? 0 : intent.getLongExtra("bridge_deadline", 0);
        long now = SystemClock.elapsedRealtime();
        if (deadline != 0 && (deadline <= now || deadline - now > 9000)) {
            if (!running) stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean logStart = intent != null && RECORD_START.equals(intent.getAction());
        String token = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE).getString(MainActivity.TOKEN, null);
        if (!logStart && !AuthProtocol.isHex64(token)) {
            if (!running) stopSelf(startId);
            return START_NOT_STICKY;
        }
        try {
            if (!running) {
                createNotification(!logStart);
                running = true;
                gnss.start(fullTrackingEnabled());
                if (inertialEnabled) motion.start();
                maintainProviders();
                health.postDelayed(checkProviders, 2000);
            }
            if (logStart) requestLogStart();
            else {
                if (bridgeLease.expired(SystemClock.elapsedRealtime())) closeBridgeSocket();
                if (server == null) {
                    AuthProtocol auth = new AuthProtocol(token);
                    ServerSocket listener = openBridgeSocket();
                    server = listener;
                    new Thread(() -> serve(listener, auth), "locationbridge-socket").start();
                }
                bridgeLease.start(deadline);
                scheduleBridgeTimeout();
            }
        } catch (Exception e) {
            errors.put("service", e.getClass().getSimpleName());
            if (!isLogging()) stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    private static ServerSocket openBridgeSocket() throws IOException {
        ServerSocket listener = new ServerSocket();
        try {
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress("127.0.0.1", PORT), 8);
            return listener;
        } catch (IOException | RuntimeException error) {
            try { listener.close(); } catch (IOException ignored) { }
            throw error;
        }
    }

    // Socket identity and its lease are changed together under the service monitor.
    private void closeBridgeSocket() { closeBridgeSocket(null); }
    private void closeBridgeSocket(Socket replying) {
        ServerSocket listener = server;
        server = null;
        Socket client = bridgeClient;
        bridgeClient = null;
        bridgeLease.clear();
        health.removeCallbacks(bridgeTimeout);
        if (listener != null) try { listener.close(); } catch (IOException ignored) { }
        if (client != null && client != replying) try { client.close(); } catch (IOException ignored) { }
    }

    private void scheduleBridgeTimeout() {
        health.removeCallbacks(bridgeTimeout);
        long deadline = bridgeLease.deadlineMillis();
        if (deadline != 0) health.postDelayed(bridgeTimeout, Math.max(0, deadline - SystemClock.elapsedRealtime()));
    }

    private synchronized void checkBridgeTimeout() {
        if (!expireBridgeIfDue()) scheduleBridgeTimeout();
    }

    private boolean expireBridgeIfDue() {
        if (!bridgeLease.expired(SystemClock.elapsedRealtime())) return false;
        closeBridgeSocket();
        finishBridgeStop();
        return true;
    }

    private synchronized void finishBridgeStop() {
        if (destroyed || server != null) return;
        if (isLogging()) createNotification();
        else stopSelf(latestStartId);
    }

    private synchronized void bridgeSocketFailed(ServerSocket listener) {
        if (server != listener) return;
        closeBridgeSocket();
        finishBridgeStop();
    }

    void refreshNotification() { createNotification(); }
    boolean isLogging() { return recording || saving; }
    String logError() { return logs == null ? null : logs.error(); }

    // Lifecycle and callbacks run on the main looper. Only opening and draining files can block.
    private void requestLogStart() {
        if (isLogging() || destroyed) return;
        diagnostics = new FlightLogDiagnostics();
        recording = true;
        recordingLock.acquire();
        long utc = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtimeNanos();
        logControl.execute(() -> {
            boolean opened = logs.start(utc,elapsed);
            if (opened) {
                try {
                    android.content.pm.PackageInfo app = getPackageManager().getPackageInfo(getPackageName(),0);
                    logs.offer(new JSONObject().put("type","session_info").put("app_version",app.versionName)
                            .put("version_code",app.getLongVersionCode()).put("epu_model",InertialEpu.MODEL).toString());
                } catch (android.content.pm.PackageManager.NameNotFoundException | org.json.JSONException ignored) { }
            }
            health.post(() -> {
                if (!recording || destroyed) return;
                if (!opened) { requestLogStop(); return; }
                motion.setLogSink(logs::offer);
                motion.start();
                createNotification();
                logTick.run();
            });
        });
    }
    void requestLogStop() { finishRecording("user"); }
    private void finishRecording(String reason) {
        if (!recording) return;
        saving = true;
        recording = false;
        motion.setLogSink(null);
        health.removeCallbacks(logTick);
        if (!inertialEnabled && !destroyed) motion.stop();
        long wall = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtimeNanos();
        logControl.execute(() -> {
            logs.offer("{\"type\":\"recording_stop\",\"reason\":\"" + reason + "\",\"elapsed_ns\":" + elapsed + "}");
            logs.stop(wall, elapsed);
            health.post(() -> {
                saving = false;
                if (recordingLock.isHeld()) recordingLock.release();
                if (destroyed) return;
                if (server == null) {
                    if (logError() != null) android.widget.Toast.makeText(this,
                            Language.tr("测试日志写入失败，请检查存储空间"),android.widget.Toast.LENGTH_LONG).show();
                    stopSelf(latestStartId);
                } else createNotification();
            });
        });
    }
    private synchronized void recordNavigation(JSONObject bridge) {
        long now = SystemClock.elapsedRealtimeNanos();
        try {
            long anchor = deadReckoning.lastAnchorNanos();
            DeadReckoning.Prediction ins = inertialEnabled ? deadReckoning.observeEstimate(now) : null;
            JSONObject sources = new JSONObject();
            for (String name : names) sources.put(name,errors.containsKey(name) ? errors.get(name) : policy.sourceReason(name,now));
            Selector.Fix fix = policy.currentFix(now);
            PositionPublication.Output published=publication.lastOutput();
            JSONObject state = new JSONObject().put("type","navigation").put("elapsed_ns",now)
                    .put("utc_ms",System.currentTimeMillis()).put("ins_enabled",inertialEnabled)
                    .put("ins_state",inertialEnabled ? deadReckoning.observeReason(now) : "disabled")
                    .put("last_anchor_ns",anchor>0 ? anchor : JSONObject.NULL)
                    .put("last_anchor_kind",deadReckoning.lastAnchorKind())
                    .put("ins",ins==null ? JSONObject.NULL : inertialPositionJson(ins))
                    .put("last_correction",correctionJson(deadReckoning.lastDeviation()))
                    .put("source_preferences",sourcePreferencesJson())
                    .put("selected_source",fix==null ? JSONObject.NULL : fix.source)
                    .put("selected_fix_ns",fix==null ? JSONObject.NULL : fix.elapsed)
                    .put("last_published",published==null?JSONObject.NULL:positionJson(published))
                    .put("inertial_handover_rejected",publication.handoverRejected() || policy.superseded(ins))
                    .put("early_ins_handover",publication.earlyHandoverActive())
                    .put("turn_check",ins==null?"unavailable":deadReckoning.turnCheckState())
                    .put("turn_suppressed",ins!=null && deadReckoning.turnSuppressed())
                    .put("turn_candidate_deg_s",ins==null?0:deadReckoning.turnCandidateDegreesPerSecond())
                    .put("diagnostics",new JSONObject(diagnostics.snapshot()))
                    .put("bridge",new JSONObject(bridge,bridge.optBoolean("fresh")
                            ? new String[]{"fresh","report_age_ms","sent_elapsed_ms","phase","worker_state",
                                    "source","last_sequence","fix_age_ms","issue"}
                            : new String[]{"fresh","report_age_ms"}))
                    .put("providers",sources).put("motion",motion.snapshot()).put("gnss",gnss.snapshot(now));
            logs.offer(state.toString());
        } catch (org.json.JSONException error) { logs.offer(null); }
    }
    private void recordFix(Selector.Fix f, Location loc, boolean anchored, long received,String rejection) {
        if (!recording || !logs.isRecording()) return;
        try {
            DeadReckoning.Deviation d = deadReckoning.lastDeviation();
            logs.offer(new JSONObject().put("type",rejection==null?"fix":"gps_rejected").put("source",f.source)
                    .put("reason",rejection)
                    .put("elapsed_ns",f.elapsed).put("received_ns",received).put("utc_ms",f.timestamp).put("latitude",f.latitude)
                    .put("longitude",f.longitude).put("accuracy_m",f.accuracy)
                    .put("altitude_m",loc.hasAltitude()?finiteOrNull(loc.getAltitude()):JSONObject.NULL)
                    .put("speed_m_s",loc.hasSpeed()?finiteOrNull(loc.getSpeed()):JSONObject.NULL)
                    .put("speed_accuracy_m_s",loc.hasSpeedAccuracy()?finiteOrNull(loc.getSpeedAccuracyMetersPerSecond()):JSONObject.NULL)
                    .put("bearing_deg",loc.hasBearing()?finiteOrNull(loc.getBearing()):JSONObject.NULL)
                    .put("bearing_accuracy_deg",loc.hasBearingAccuracy()?finiteOrNull(loc.getBearingAccuracyDegrees()):JSONObject.NULL)
                    .put("anchor_applied",anchored).put("anchor_kind",anchored?deadReckoning.lastAnchorKind():JSONObject.NULL)
                    .put("correction",anchored && d!=null && d.elapsed==f.elapsed ?
                            correctionJson(d) : JSONObject.NULL).toString());
        } catch (org.json.JSONException error) { logs.offer(null); }
    }
    private void createNotification() { createNotification(server != null); }
    private void createNotification(boolean bridgeSocket) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("location", Language.tr("定位助手"), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stop = new Intent(this, LocationService.class).setAction(STOP);
        PendingIntent stopAction = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, "location")
                .setContentTitle(Language.tr("定位助手运行中")).setContentText(Language.tr(recording ?
                    "正在记录测试日志" : bridgeSocket ? "正在向 Termux 提供本机位置" : "正在采集本机位置"))
                .setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentIntent(open)
                .setOngoing(true).addAction(new Notification.Action.Builder(null, Language.tr("停止"), stopAction).build()).build();
        startForeground(41, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
    }
    private boolean permitsNmeaAid() {
        return running && !destroyed && inertialEnabled && !sourcePreferences.rejected("gps")
                && !sourcePreferences.rejected("inertial") && providerIssue("gps")==null;
    }

    private void applyNmeaVelocity(long throughNanos,long now) {
        if (lastOrdinaryGps==0 || now<lastOrdinaryGps || now-lastOrdinaryGps<=1_500_000_000L) return;
        NmeaMotionConfirm.Velocity sample=gnss.takeNmeaVelocity(throughNanos,now);
        if (sample==null) return;
        if (permitsNmeaAid()) deadReckoning.observeNmeaVelocity(sample,now);
        else gnss.setNmeaRequested(false);
    }

    private String providerIssue(String name) {
        if (sourcePreferences.rejected(name)) return "manual_rejection";
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return "permission_missing";
        try {
            if (manager.getProvider(name) == null) return "provider_unavailable";
            return manager.isProviderEnabled(name) ? null : "provider_disabled";
        } catch (RuntimeException e) { return e.getClass().getSimpleName(); }
    }
    private void withdraw(String name, String reason, long now) {
        if ("gps".equals(name)) { lastOrdinaryGps=0; gnss.setNmeaRequested(false); }
        LocationListener listener=listeners.remove(name);
        requestedIntervals.remove(name);
        if (listener != null || Boolean.TRUE.equals(usable.get(name))) {
            providerEpochs.put(name,providerEpochs.getOrDefault(name,0L)+1);
            policy.remove(name,now);
            nativeAltitude.remove(name);
            deadReckoning.forgetReference(name);
            if ("gps".equals(name)) {
                gnssAltitude.clear();
                if ("permission_missing".equals(reason)) deadReckoning.invalidate(reason,now);
                gnssMotion=null;
                profile.clearMotion();
                publication.clearGpsMotion();
            }
        }
        usable.put(name,false);errors.put(name,reason);
        if (listener != null) try { manager.removeUpdates(listener); } catch (RuntimeException ignored) { }
    }
    private synchronized void maintainProviders() {
        if (!running) return;
        if (expireBridgeIfDue() && !isLogging()) return;
        long now=SystemClock.elapsedRealtimeNanos();
        gnss.setNmeaRequested(permitsNmeaAid());
        gnss.refreshAvailability();
        policy.setAgingRate(profile.agingRate(now));
        Selector.Fix current=policy.selected(now);
        requestIntervalMillis=profile.updateIntervalMillis(current!=null && now-current.elapsed<=2_000_000_000L,now);
        for (String name : names) {
            String issue=providerIssue(name);
            if (issue != null) { withdraw(name,issue,now); continue; }
            if (Boolean.FALSE.equals(usable.get(name))) {
                policy.remove(name,now); // Re-enabled sources must provide a new post-enable fix.
                retryAfter.remove(name);retrySeconds.remove(name);
            }
            usable.put(name,true);
            if (!listeners.containsKey(name) && now>=retryAfter.getOrDefault(name,0L)) subscribe(name,now);
            else if (listeners.containsKey(name) && requestedIntervals.getOrDefault(name,0L)!=intervalFor(name)) {
                try {
                    manager.requestLocationUpdates(name,requestFor(name),getMainExecutor(),listeners.get(name));
                    requestedIntervals.put(name,intervalFor(name));
                } catch (RuntimeException ignored) { /* Keep the original subscription if an OEM rejects a cadence update. */ }
            }
        }
    }
    private long intervalFor(String name) { return "network".equals(name)?1000:requestIntervalMillis; }
    private LocationRequest requestFor(String name) {
        return new LocationRequest.Builder(intervalFor(name))
                .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).setMinUpdateIntervalMillis(500L)
                .setMinUpdateDistanceMeters(0f).setMaxUpdateDelayMillis(0L).build();
    }
    private void subscribe(final String name, long now) {
        final long epoch=providerEpochs.getOrDefault(name,0L)+1;
        providerEpochs.put(name,epoch);
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location location) { receive(name,location,epoch); }
            @Override public void onProviderDisabled(String provider) {
                synchronized (LocationService.this) {
                    if (running && providerEpochs.getOrDefault(name,0L)==epoch)
                        withdraw(name,"provider_disabled",SystemClock.elapsedRealtimeNanos());
                }
            }
        };
        try {
            manager.requestLocationUpdates(name, requestFor(name), getMainExecutor(), listener);
            listeners.put(name, listener);
            requestedIntervals.put(name,intervalFor(name));
            errors.remove(name);retryAfter.remove(name);retrySeconds.remove(name);
        } catch (RuntimeException e) {
            providerEpochs.put(name,epoch+1);
            try { manager.removeUpdates(listener); } catch (RuntimeException ignored) { }
            errors.put(name,e.getClass().getSimpleName());
            int seconds=Math.min(30,retrySeconds.getOrDefault(name,0)==0?2:retrySeconds.get(name)*2);
            retrySeconds.put(name,seconds);retryAfter.put(name,now+seconds*1_000_000_000L);
        }
    }
    private void discardAid(String source) {
        nativeAltitude.remove(source);
        deadReckoning.forgetReference(source);
        if ("gps".equals(source)) gnssAltitude.clear();
    }
    private synchronized void receive(String name, Location loc, long epoch) {
        if (!running || providerEpochs.getOrDefault(name,0L)!=epoch || !listeners.containsKey(name)) return;
        long now = SystemClock.elapsedRealtimeNanos();
        policy.setAgingRate(profile.agingRate(now));
        String issue=providerIssue(name);
        if (issue != null) {
            if (recording) diagnostics.callback(name,now,loc.getElapsedRealtimeNanos(),
                    loc.hasAccuracy()?loc.getAccuracy():Double.NaN,"provider_issue");
            withdraw(name,issue,now);
            return;
        }
        if (!loc.hasAccuracy()) {
            if (recording) diagnostics.callback(name,now,loc.getElapsedRealtimeNanos(),Double.NaN,"no_accuracy");
            policy.remove(name,now);nativeAltitude.remove(name);
            deadReckoning.forgetReference(name);
            if ("gps".equals(name)) {
                gnssAltitude.clear();
                publication.clearGpsMotion();
            }
            return;
        }
        Selector.Fix f = new Selector.Fix(name, loc.getLatitude(), loc.getLongitude(), loc.getAccuracy(),
                loc.getElapsedRealtimeNanos(), loc.isMock(), loc.getTime(), sequence + 1);
        double speed=loc.hasSpeed()?loc.getSpeed():Double.NaN;
        double speedAccuracy=loc.hasSpeedAccuracy()?loc.getSpeedAccuracyMetersPerSecond():Double.NaN;
        double bearing=loc.hasBearing()?loc.getBearing():Double.NaN;
        double bearingAccuracy=loc.hasBearingAccuracy()?loc.getBearingAccuracyDegrees():Double.NaN;
        DeadReckoning.Prediction reference=inertialEnabled ? deadReckoning.observeEstimate(now):null;
        if (publication.blocks(reference)) reference=null;
        boolean accepted=policy.offer(f,now,reference,speed,speedAccuracy,bearing,bearingAccuracy);
        if (recording) diagnostics.callback(name,now,f.elapsed,f.accuracy,policy.lastOfferReason(name));
        if (!accepted) {
            String reason=policy.lastOfferReason(name);
            if ("gps".equals(name) && ("track_conflict".equals(reason) || "jump".equals(reason)
                    || "invalid".equals(reason) || "inaccurate".equals(reason)))
                gnss.discardNmeaThrough(now);
            if ("gps".equals(name) && ("track_conflict".equals(reason) || "velocity_only".equals(reason)
                    || "reacquiring".equals(reason) || "jump".equals(reason))) {
                if ("velocity_only".equals(reason) && inertialEnabled)
                    deadReckoning.observeSparseVelocity(f,speed,bearing,now);
                recordFix(f,loc,false,now,reason);
            }
            if ("track_conflict".equals(reason) && "gps".equals(name)) discardAid(name);
            if ("jump".equals(reason) || "inaccurate".equals(reason) || "invalid".equals(reason)) {
                nativeAltitude.remove(name);
                deadReckoning.forgetReference(name);
                if ("gps".equals(name)) {
                    gnssAltitude.clear();
                    publication.clearGpsMotion();
                }
            }
            return;
        }
        sequence++;
        boolean anchored=false;
        nativeAltitude.update(name,loc.isMock(),loc.getElapsedRealtimeNanos(),now,
                loc.getLatitude(),loc.getLongitude(),loc.hasAltitude(),loc.getAltitude(),
                loc.hasVerticalAccuracy(),loc.getVerticalAccuracyMeters());
        if ("gps".equals(name)) {
            lastOrdinaryGps=Math.max(lastOrdinaryGps,f.elapsed);
            gnssAltitude.update(loc.getProvider(), loc.isMock(), loc.getElapsedRealtimeNanos(), now,
                    loc.getLatitude(), loc.getLongitude(), loc.hasAltitude(), loc.getAltitude(),
                    loc.hasVerticalAccuracy(), loc.getVerticalAccuracyMeters());
            publication.observeGpsMotion(f.elapsed,now,speed,speedAccuracy,bearing,bearingAccuracy,f.accuracy);
            if (f.accuracy<=50) profile.observeGpsMotion(speed,speedAccuracy,f.elapsed,now);
            boolean hasHeight=loc.hasAltitude() && Double.isFinite(loc.getAltitude());
            double height=hasHeight?loc.getAltitude():0;
            MagneticField field=fieldAt(f.latitude,f.longitude,height,f.timestamp);
            double declination=field.declination;
            Double magneticBearing=MagneticCourse.fromTrue(bearing,declination);
            try {
                gnssMotion=new JSONObject().put("elapsed_realtime_nanos",f.elapsed)
                    .put("speed_m_s",finiteOrNull(speed)).put("speed_accuracy_m_s",finiteOrNull(speedAccuracy))
                    .put("bearing_deg",finiteOrNull(bearing)).put("bearing_accuracy_deg",finiteOrNull(bearingAccuracy))
                    .put("magnetic_bearing_deg",magneticBearing==null?JSONObject.NULL:magneticBearing)
                    .put("magnetic_declination_deg",finiteOrNull(declination))
                    .put("declination_source",field.model)
                    .put("declination_altitude_assumed",!hasHeight);
            } catch (Exception ignored) { gnssMotion=null; }
            if (inertialEnabled) {
                boolean ready=motion.setReference(f.latitude,f.longitude,height,f.timestamp,f.elapsed,hasHeight,
                        declination,field.model);
                anchored=ready && deadReckoning.anchor(f,speed,speedAccuracy,bearing,bearingAccuracy,now,hasHeight?height:Double.NaN);
                if (anchored && !loc.isMock() && f.accuracy<=50) gnss.observeNmeaClock(f.timestamp,f.elapsed,now);
                if (!anchored) deadReckoning.observeReference(f,speed,speedAccuracy,bearing,bearingAccuracy,now);
            }
        } else if (inertialEnabled) {
            deadReckoning.observeReference(f,speed,speedAccuracy,bearing,bearingAccuracy,now);
        }
        recordFix(f,loc,anchored,now,null);
    }
    private static final class MagneticField {
        final double declination;
        final String model;
        MagneticField(double degrees,double horizontal,String model) {
            declination=horizontal>=2000 && Math.abs(degrees)<=180?degrees:Double.NaN;
            this.model=model;
        }
    }
    private static MagneticField fieldAt(double lat,double lon,double height,long utc) {
        WorldMagneticModel.Field field=WorldMagneticModel.field(lat,lon,height,WorldMagneticModel.year(utc));
        if (field!=null) return new MagneticField(field.declination,field.horizontal,"WMM2025");
        try {
            GeomagneticField system=new GeomagneticField((float)lat,(float)lon,(float)height,utc);
            return new MagneticField(system.getDeclination(),system.getHorizontalStrength(),"android_geomagnetic_model");
        } catch (RuntimeException error) { return new MagneticField(Double.NaN,0,"unavailable"); }
    }
    synchronized boolean canAlign() {
        return running && !destroyed && inertialEnabled && !sourcePreferences.rejected("inertial")
                && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    ==android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
    synchronized Selector.Fix referenceCandidate() {
        return policy.referenceCandidate(SystemClock.elapsedRealtimeNanos());
    }
    synchronized boolean alignOnReference(double lat,double lon,Selector.Fix suggested) {
        if (!canAlign() || !(Math.abs(lat)<=85 && Math.abs(lon)<=180)) return false;
        long now=SystemClock.elapsedRealtimeNanos(), utc=System.currentTimeMillis();
        if (suggested!=null && (now<suggested.elapsed || now-suggested.elapsed>120*Selector.SECOND
                || sourcePreferences.rejected(suggested.source))) return false;
        MagneticField field=fieldAt(lat,lon,0,utc);
        if (!Double.isFinite(field.declination)) return false;
        InertialBias.Calibration calibration=motion.calibration(now,field.declination);
        InitialRestHold.Calibration rest=motion.restCalibration(now,field.declination);
        if (!motion.setReference(lat,lon,0,utc,now,false,field.declination,field.model)) return false;
        double accuracy=suggested==null?1000:Math.max(100,suggested.accuracy);
        if (!deadReckoning.alignOnReference(lat,lon,accuracy,now,utc,calibration,rest)) return false;
        lastReferenceAlignment=now;
        gnss.resetNmeaClock();
        policy.alignOnReference(now);
        publication.alignOnReference();
        gnssAltitude.clear();
        nativeAltitude.clear();
        profile.clearMotion();
        gnssMotion=null;
        if (recording && logs.isRecording()) {
            try {
                logs.offer(new JSONObject().put("type","align_on_ref").put("elapsed_ns",now).put("utc_ms",utc)
                        .put("source",suggested==null?"manual":suggested.source)
                        .put("zero_speed_assumed",true).put("bias_fitted",calibration!=null).put("rest_fitted",rest!=null)
                        .put("declination_source",field.model).put("magnetic_declination_deg",field.declination).toString());
            } catch (org.json.JSONException error) { logs.offer(null); }
        }
        return true;
    }
    private static Object finiteOrNull(double value) { return Double.isFinite(value)?value:JSONObject.NULL; }
    boolean fullTrackingEnabled() { return getSharedPreferences("native_gnss",MODE_PRIVATE).getBoolean("full_tracking",true); }
    synchronized void setFullTrackingEnabled(boolean enabled) {
        getSharedPreferences("native_gnss",MODE_PRIVATE).edit().putBoolean("full_tracking",enabled).apply();
        if (running) { gnss.stop(); gnss.start(enabled); }
    }
    synchronized void setSourcePreferences(SourcePreferences preferences) {
        long now=SystemClock.elapsedRealtimeNanos();
        for (int i=0;i<4;i++) {
            String source=SourcePreferences.sourceAt(i);
            if (!sourcePreferences.rejected(source) && preferences.rejected(source))
                lastManualRejection.put(source,now);
        }
        sourcePreferences=preferences;
        fixedMount=SourceSettings.fixedMount(this);
        deadReckoning.setFixedMount(fixedMount);
        policy.setSourcePreferences(preferences,now);
        publication.setSourcePreferences(preferences);
        if (running) maintainProviders();
    }
    private JSONObject sourcePreferencesJson() throws org.json.JSONException {
        JSONObject rejected=new JSONObject();
        JSONObject lastRejected=new JSONObject();
        for (int i=0;i<4;i++) {
            String source=SourcePreferences.sourceAt(i);
            rejected.put(source,sourcePreferences.rejected(source));
            Long time=lastManualRejection.get(source);
            lastRejected.put(source,time==null?JSONObject.NULL:time);
        }
        return new JSONObject().put("preferred",sourcePreferences.preferred).put("rejected",rejected)
                .put("last_rejected_elapsed_realtime_nanos",lastRejected)
                .put("fixed_mount",fixedMount);
    }
    synchronized void setInertialEnabled(boolean enabled) {
        getSharedPreferences("native_inertial", MODE_PRIVATE).edit().putBoolean("enabled",enabled).apply();
        if (inertialEnabled && !enabled) lastManualRejection.put("inertial",SystemClock.elapsedRealtimeNanos());
        inertialEnabled=enabled;
        gnss.setNmeaRequested(permitsNmeaAid());
        deadReckoning.invalidate(enabled?"waiting_gnss":"disabled",SystemClock.elapsedRealtimeNanos());
        if (running && (enabled || recording)) motion.start(); else motion.stop();
    }
    boolean isReady() { return running && server != null; }
    private JSONObject provider(String name) throws Exception {
        boolean available = false, enabled = false;
        String error;
        synchronized(this) { error = errors.get(name); }
        try {
            available = manager.getProvider(name) != null;
            if (available) enabled = manager.isProviderEnabled(name);
        } catch (RuntimeException e) { error = e.getClass().getSimpleName(); }
        return new JSONObject().put("available", available).put("enabled", enabled)
                .put("requested_interval_ms",requestedIntervals.containsKey(name)?requestedIntervals.get(name):JSONObject.NULL)
                .put("error", error == null ? JSONObject.NULL : error)
                .put("registered",listeners.containsKey(name)).put("sample_state",policy.sourceReason(name,SystemClock.elapsedRealtimeNanos()));
    }
    synchronized JSONObject snapshot() throws Exception { return snapshot(running,"ui"); }
    private JSONObject snapshot(boolean available,String caller) throws Exception {
        long now = SystemClock.elapsedRealtimeNanos();
        policy.setAgingRate(profile.agingRate(now));
        deadReckoning.setUncertaintyGrowthScale(motion.uncertaintyGrowthScale());
        JSONObject providers = new JSONObject();
        for (String name : names) {
            String issue=providerIssue(name);
            if (available && issue != null) withdraw(name,issue,now);
            providers.put(name, provider(name));
        }
        DeadReckoning.Prediction estimate=available && inertialEnabled?deadReckoning.estimate(now):null;
        PositionPublication.Output output=available ? publication.selectFrom(policy,estimate,now) : null;
        Selector.Fix f = available ? policy.currentFix(now) : null;
        if (recording) diagnostics.poll(caller,now,output,publication.earlyHandoverActive());
        JSONObject result = new JSONObject().put("protocol", 1).put("session_id", session)
                .put("running", available).put("elapsed_realtime_nanos", now).put("providers", providers)
                .put("source_preferences",sourcePreferencesJson())
                .put("selection",new JSONObject().put("reason",available?policy.reason(now):"stopped")
                    .put("rejected_count",policy.rejectedCount()).put("switch_count",policy.switchCount()));
        Object sample = JSONObject.NULL;
        if (output != null) sample = positionJson(output);
        Object nativeSample=JSONObject.NULL;
        if (f != null) nativeSample=new JSONObject().put("sequence", f.sequence).put("source", f.source)
                .put("latitude", f.latitude).put("longitude", f.longitude).put("accuracy_m", f.accuracy)
                .put("elapsed_realtime_nanos", f.elapsed).put("timestamp_ms", f.timestamp)
                .put("is_mock", false).put("coordinate_system", "WGS84");
        GnssAltitude.Reading altitude = f != null ? gnssAltitude.fresh(now) : null;
        Object altitudeJson = JSONObject.NULL;
        if (altitude != null && altitude.hasAltitude) {
            altitudeJson = new JSONObject().put("source", "gps").put("datum", "WGS84_ellipsoid")
                    .put("altitude_m", altitude.altitude).put("elapsed_realtime_nanos", altitude.elapsed)
                    .put("vertical_accuracy_m", altitude.verticalAccuracy == null ? JSONObject.NULL : altitude.verticalAccuracy);
        }
        NativeAltitude.Reading height=available ? nativeAltitude.fresh(now,f) : null;
        Object heightJson=JSONObject.NULL;
        if (height != null) heightJson=new JSONObject().put("source",height.source).put("datum","WGS84_ellipsoid")
                .put("altitude_m",height.altitude).put("elapsed_realtime_nanos",height.elapsed)
                .put("vertical_accuracy_m",height.verticalAccuracy==null?JSONObject.NULL:height.verticalAccuracy);
        long anchorTime=deadReckoning.lastAnchorNanos();
        JSONObject inertial=new JSONObject().put("enabled",inertialEnabled)
                .put("last_reference_alignment_elapsed_realtime_nanos",lastReferenceAlignment>0
                        ?lastReferenceAlignment:JSONObject.NULL)
                .put("last_anchor_kind",deadReckoning.lastAnchorKind())
                .put("reference_aligned",inertialEnabled && deadReckoning.referenceAligned())
                .put("last_anchor_elapsed_realtime_nanos",inertialEnabled && anchorTime>0 ? anchorTime : JSONObject.NULL)
                .put("maximum_horizon_s",JSONObject.NULL).put("time_limit_enabled",false)
                .put("position",estimate==null?JSONObject.NULL:inertialPositionJson(estimate))
                .put("last_correction",inertialEnabled?correctionJson(deadReckoning.lastDeviation()):JSONObject.NULL)
                .put("reason",inertialEnabled?deadReckoning.reason(now):"disabled")
                .put("active",output!=null && output.prediction!=null)
                .put("handover_rejected",publication.handoverRejected() || policy.superseded(estimate))
                .put("sensors",motion.snapshot());
        Object velocity=gnssMotion;
        if (gnssMotion==null || now-gnssMotion.optLong("elapsed_realtime_nanos")>10_000_000_000L) velocity=JSONObject.NULL;
        return result.put("sample", sample).put("native_sample",nativeSample).put("gnss_motion",velocity)
                .put("gnss_diagnostics",gnss.snapshot(now))
                .put("adaptive",new JSONObject().put("requested_interval_ms",requestIntervalMillis)
                    .put("aging_penalty_m_s",profile.agingRate(now)))
                .put("inertial",inertial).put("gnss_altitude", altitudeJson).put("altitude",heightJson);
    }
    private JSONObject positionJson(PositionPublication.Output out) throws org.json.JSONException {
        Selector.Fix f=out.measured;
        DeadReckoning.Prediction p=out.prediction;
        JSONObject sample=new JSONObject().put("sequence",out.sequence)
                .put("source",out.source)
                .put("latitude",f!=null?out.position.latitude:p.latitude)
                .put("longitude",f!=null?out.position.longitude:p.longitude)
                .put("accuracy_m",f!=null?f.accuracy:p.epuMeters)
                .put("elapsed_realtime_nanos",out.elapsed)
                .put("timestamp_ms",f!=null?f.timestamp:p.timestampMillis)
                .put("is_mock",false).put("coordinate_system","WGS84");
        if (p!=null && sourcePreferences.prefers("inertial")) sample.put("manual_ins_priority",true);
        if (out.positionFilter!=null) sample.put("position_filter",out.positionFilter);
        if (Double.isFinite(out.filteredSpeed)) sample.put("speed_m_s",out.filteredSpeed)
                .put("bearing_deg",out.filteredSpeed>.2?out.filteredCourse:JSONObject.NULL);
        if (p!=null && p.referenceAlignment) sample.put("anchor_kind","align_on_ref").put("zero_speed_assumed",true)
                .put("initial_rest_state",p.initialRestState);
        if (p!=null) sample.put("accuracy_kind","model_estimate").put("epu_model",InertialEpu.MODEL)
                .put("anchor_source",p.referenceAlignment?"reference":"gps")
                .put("anchor_elapsed_realtime_nanos",p.anchorElapsed).put("prediction_age_ms",p.predictionAgeMillis)
                .put("speed_m_s",p.speedMetersPerSecond).put("bearing_deg",p.bearingDegrees)
                .put("turn_assist_deg_s",p.turnRateDegreesPerSecond).put("speed_check",p.speedCheck)
                .put("position_aid_source",p.positionAidSource==null?JSONObject.NULL:p.positionAidSource)
                .put("position_aid_elapsed_ns",p.positionAidElapsed>0?p.positionAidElapsed:JSONObject.NULL)
                .put("fused_velocity_update_ns",p.velocityAidElapsed>0?p.velocityAidElapsed:JSONObject.NULL)
                .put("acceleration_coasting",p.accelerationCoasting).put("acceleration_coasted_ms",p.accelerationCoastedMillis);
        return sample;
    }
    private JSONObject inertialPositionJson(DeadReckoning.Prediction p) throws org.json.JSONException {
        long velocityTime=deadReckoning.lastGnssVelocityNanos();
        long nmeaTime=deadReckoning.lastNmeaVelocityNanos();
        return new JSONObject().put("latitude",p.latitude).put("longitude",p.longitude)
                .put("anchor_source",p.referenceAlignment?"reference":"gps")
                .put("zero_speed_assumed",p.referenceAlignment)
                .put("initial_rest_state",p.initialRestState)
                .put("gnss_velocity_update_ns",velocityTime>0?velocityTime:JSONObject.NULL)
                .put("nmea_velocity_update_ns",nmeaTime>0?nmeaTime:JSONObject.NULL)
                .put("phone_motion_filtered",deadReckoning.handlingPhone())
                .put("accuracy_m",p.epuMeters).put("accuracy_kind","model_estimate")
                .put("epu_model",InertialEpu.MODEL).put("selection_uncertainty_m",p.uncertaintyMeters)
                .put("speed_m_s",p.speedMetersPerSecond).put("bearing_deg",p.bearingDegrees)
                .put("turn_assist_deg_s",p.turnRateDegreesPerSecond).put("speed_check",p.speedCheck)
                .put("position_aid_source",p.positionAidSource==null?JSONObject.NULL:p.positionAidSource)
                .put("position_aid_elapsed_ns",p.positionAidElapsed>0?p.positionAidElapsed:JSONObject.NULL)
                .put("fused_velocity_update_ns",p.velocityAidElapsed>0?p.velocityAidElapsed:JSONObject.NULL)
                .put("elapsed_realtime_nanos",p.elapsed).put("anchor_elapsed_realtime_nanos",p.anchorElapsed)
                .put("prediction_age_ms",p.predictionAgeMillis)
                .put("acceleration_coasting",p.accelerationCoasting).put("acceleration_coasted_ms",p.accelerationCoastedMillis);
    }
    private Object correctionJson(DeadReckoning.Deviation d) throws org.json.JSONException {
        if(d==null) return JSONObject.NULL;
        return new JSONObject().put("reference_source","gps").put("elapsed_realtime_nanos",d.elapsed)
                .put("east_m",d.eastMeters).put("north_m",d.northMeters).put("distance_m",d.distanceMeters)
                .put("reference_accuracy_m",d.referenceAccuracyMeters).put("prediction_age_ms",d.predictionAgeMillis);
    }
    private void serve(ServerSocket listener, AuthProtocol auth) {
        byte[] requestBuffer=new byte[MAX_LINE];
        while (running && server == listener) {
            Socket accepted;
            try {
                accepted = listener.accept();
            } catch (IOException e) {
                if (server == listener) health.post(() -> bridgeSocketFailed(listener));
                break;
            }
            try (Socket client = accepted) {
                synchronized (this) {
                    if (!running || server != listener) break;
                    bridgeClient = client;
                }
                long deadline = SystemClock.elapsedRealtime() + 2000;
                String line=BridgeRequestReader.read(client,requestBuffer,deadline,SystemClock::elapsedRealtime);
                if (line==null) continue;
                JSONObject request = new JSONObject(line);
                Object nonceValue = request.opt("nonce"), opValue = request.opt("operation"), macValue = request.opt("mac");
                if (!(nonceValue instanceof String) || !(opValue instanceof String) || !(macValue instanceof String)) continue;
                String nonce = (String)nonceValue, command = (String)opValue;
                if (!auth.verify(nonce, command, (String)macValue)) continue;
                boolean stopping = command.equals("stop");
                boolean external = command.equals("external_snapshot");
                JSONObject response;
                synchronized (this) {
                    if (!running || server != listener) break;
                    long now = SystemClock.elapsedRealtime();
                    boolean live;
                    switch (command) {
                        case "activate": live = bridgeLease.activate(now); break;
                        case "snapshot": live = bridgeLease.poll(now); break;
                        default: live = !bridgeLease.expired(now);
                    }
                    if (!live || stopping) {
                        // Let the client receive the signed terminal reply after detaching the listener.
                        closeBridgeSocket(client);
                        health.post(this::finishBridgeStop);
                    }
                    if (!live && external) break;
                    response = external ? null : snapshot(live && (!stopping || isLogging()),
                            command.equals("snapshot")?"socket":"control");
                    if (stopping) response.put("running",false);
                }
                if (external) response = ExternalBleSnapshot.snapshot(this);
                if (command.equals("snapshot") && response.getBoolean("running"))
                    response.put("external",BleReceiverService.positionSnapshot(this));
                String payload = response.toString();
                String mac = auth.sign("response\n" + nonce + "\n" + payload);
                JSONObject reply = new JSONObject().put("nonce", nonce).put("payload", payload).put("mac", mac);
                byte[] data = (reply.toString() + "\n").getBytes(StandardCharsets.UTF_8);
                if (data.length <= MAX_LINE && SystemClock.elapsedRealtime() < deadline) {
                    client.getOutputStream().write(data);
                    client.getOutputStream().flush();
                }
            } catch (Exception e) {
                if (!running || server != listener) break;
            } finally {
                synchronized (this) {
                    if (bridgeClient == accepted) bridgeClient = null;
                }
            }
        }
    }
    @Override public synchronized void onDestroy() {
        destroyed = true;
        running = false;
        health.removeCallbacksAndMessages(null);
        finishRecording("service_stopped");
        logControl.shutdown();
        if (recordingLock.isHeld()) recordingLock.release();
        closeBridgeSocket();
        for (LocationListener listener : listeners.values()) {
            try { manager.removeUpdates(listener); } catch (RuntimeException ignored) { }
        }
        listeners.clear();
        gnssAltitude.clear();
        nativeAltitude.clear();
        gnss.stop();
        profile.clearMotion();
        motion.stop();
        deadReckoning.invalidate("stopped",SystemClock.elapsedRealtimeNanos());
        if (instance == this) instance = null;
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}

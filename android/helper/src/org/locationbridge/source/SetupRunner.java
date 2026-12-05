package org.locationbridge.source;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Dispatches the installer shipped in the signed APK and consumes only its exit code and key fingerprint. */
final class SetupRunner {
    private static final String PREFS="termux_setup_result";
    private static final ComponentName SERVICE=new ComponentName("com.termux","com.termux.app.RunCommandService");
    private static volatile String cachedDigest;
    private static final Pattern FINGERPRINT=Pattern.compile("(?m)^LB_SETUP_FINGERPRINT=([0-9a-f]{12})\\s*$");

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
    }
    private static String assetDigest(Context context) {
        String cached=cachedDigest;
        if(cached!=null) return cached;
        try(InputStream in=context.getAssets().open("bridge-setup.tar.gz")) {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            byte[] buffer=new byte[8192]; int n;
            while((n=in.read(buffer))!=-1) digest.update(buffer,0,n);
            StringBuilder result=new StringBuilder(64);
            for(byte value:digest.digest()) result.append(String.format(java.util.Locale.ROOT,"%02x",value & 255));
            cachedDigest=result.toString(); return cachedDigest;
        } catch(Exception e) { return null; }
    }
    private static String currentFingerprint(Context context) {
        String key=context.getSharedPreferences(MainActivity.PREFS,Context.MODE_PRIVATE).getString(MainActivity.TOKEN,null);
        try { return AuthProtocol.isHex64(key)?AuthProtocol.fingerprint(key):null; }
        catch(Exception e) { return null; }
    }
    static boolean installed(Context context) {
        SharedPreferences p=prefs(context);
        return SetupRecovery.current(p.getBoolean("installed",false),p.getString("asset_digest",null),assetDigest(context),
                p.getString("fingerprint",null),currentFingerprint(context));
    }
    private static String view(Context context, SharedPreferences p, String state) {
        return SetupRecovery.view(state,p.getBoolean("installed",false),p.getString("asset_digest",null),assetDigest(context),
                p.getString("fingerprint",null),currentFingerprint(context));
    }
    static synchronized String state(Context context) {
        SharedPreferences p = prefs(context);
        return view(context, p, expire(p, SystemClock.elapsedRealtime()));
    }
    static final class PairProgress {
        final SetupFlow flow;
        final SetupText.Key waitingMessage;
        final long remainingSeconds;
        final String nonce;

        PairProgress(SetupFlow flow, SetupText.Key waitingMessage, long remainingSeconds, String nonce) {
            this.flow = flow;
            this.waitingMessage = waitingMessage;
            this.remainingSeconds = remainingSeconds;
            this.nonce = nonce;
        }
    }
    static synchronized PairProgress pairProgress(Context context) {
        return pairProgress(context, null);
    }
    static synchronized PairProgress pairProgress(Context context, String repairTarget) {
        SharedPreferences p = prefs(context);
        long now = SystemClock.elapsedRealtime();
        String state = expire(p, now);
        String lastResult = repairTarget == null || repairTarget.equals(p.getString("pair_repair_target", null))
                ? lastPairState(p) : null;
        SetupFlow flow = new SetupFlow(view(context, p, state), installed(context), lastResult);
        if (!"running".equals(state)) return new PairProgress(flow, null, 0, null);
        String action = p.getString("action", "");
        long start = p.getLong("start", 0);
        boolean targeted = p.getBoolean("targeted", true); // Legacy requests may have a target.
        String nonce = SetupRecovery.isPair(action) ? p.getString("nonce", null) : null;
        return new PairProgress(flow, SetupFlow.waitMessage(action, targeted, now - start),
                SetupRecovery.remainingSeconds(action, targeted, start, now), nonce);
    }
    private static String lastPairState(SharedPreferences p) {
        String result = p.getString("pair_state", null);
        if (result != null) return result;
        // A request from a previous app version used the shared state for its final result.
        String state = p.getString("state", "idle");
        if (SetupRecovery.isPair(p.getString("action", "")) && !"running".equals(state) && !"idle".equals(state))
            return state;
        return null;
    }
    private static SharedPreferences.Editor recordPairTarget(SharedPreferences.Editor editor, String action, String udid) {
        if (SetupRecovery.isPair(action))
            editor.putString("pair_repair_target", SetupCommand.WIFI_REPAIR.equals(action) ? udid : null);
        return editor;
    }
    private static SharedPreferences.Editor finished(SharedPreferences p, String action, String state) {
        return p.edit().putString("action", action).putString("state", state)
                .putString("pair_state", SetupRecovery.isPair(action) ? state : lastPairState(p))
                .remove("nonce").remove("pending_digest").remove("targeted");
    }
    private static String expire(SharedPreferences p, long now) {
        String state = p.getString("state", "idle");
        String action = p.getString("action", "");
        if (!SetupRecovery.expired(state, action, p.getBoolean("targeted", true), p.getLong("start", 0), now))
            return state;
        finished(p, action, "expired").commit();
        return "expired";
    }
    /** Abandons only the result capability; the Termux process and its shell lock remain intact. */
    static synchronized void abandon(Context context) {
        SharedPreferences p = prefs(context);
        if (!"running".equals(expire(p, SystemClock.elapsedRealtime()))) return;
        String action = p.getString("action", "");
        finished(p, action, SetupRecovery.isPair(action) ? "abandoned" : "expired").commit();
    }
    static synchronized void abandonPair(Context context, String displayedNonce) {
        SharedPreferences p = prefs(context);
        String state = expire(p, SystemClock.elapsedRealtime());
        String action = p.getString("action", "");
        if (SetupRecovery.canAbandonPair(state, action, p.getString("nonce", null), displayedNonce))
            finished(p, action, "abandoned").commit();
    }
    private static String payload(Context context) throws IOException {
        try(InputStream in=context.getAssets().open("bridge-setup.tar.gz");
            ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[8192];
            int n;
            while ((n=in.read(buffer))!=-1) out.write(buffer,0,n);
            // A single exec argument on Android must fit the kernel's per-argument limit.
            if (out.size()>90000) throw new IOException("setup asset exceeds command size");
            return Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP);
        }
    }
    static synchronized void start(Context context,String action,String udid) throws IOException {
        SharedPreferences p=prefs(context);
        if ("running".equals(expire(p, SystemClock.elapsedRealtime()))) return;
        if (!SetupCommand.validAction(action)) throw new IllegalArgumentException("unknown setup action");
        if (SetupRecovery.isPair(action) && !installed(context)) return;
        try {
            String failure = checkPrerequisites(context, action, udid);
            if (failure == null) dispatch(context, p, action, udid);
            else recordPairTarget(finished(p, action, failure), action, udid).commit();
        } catch (IOException | RuntimeException error) {
            recordPairTarget(finished(p, action, "failed"), action, udid).commit();
            throw error;
        }
    }
    private static String checkPrerequisites(Context context, String action, String udid) {
        if (!SetupCommand.validTarget(action, udid)) return "target";
        if (context.checkSelfPermission(TermuxBridge.PERMISSION) != PackageManager.PERMISSION_GRANTED)
            return "permission";
        PackageManager pm = context.getPackageManager();
        try {
            pm.getServiceInfo(SERVICE, 0);
            return pm.checkSignatures("com.termux", "com.termux.api") == PackageManager.SIGNATURE_MATCH
                    ? null : "packages";
        } catch (PackageManager.NameNotFoundException error) {
            return "packages";
        }
    }
    private static void dispatch(Context context, SharedPreferences p, String action, String udid) throws IOException {
        String encoded=payload(context);
        String digest=assetDigest(context);
        if (digest==null) throw new IOException("cannot verify setup asset");
        String nonce=UUID.randomUUID().toString();
        Intent result=new Intent(context,TermuxResultReceiver.class)
            .setData(Uri.parse("locationbridge-setup://result/"+nonce));
        PendingIntent callback=PendingIntent.getBroadcast(context,0,result,PendingIntent.FLAG_ONE_SHOT|PendingIntent.FLAG_MUTABLE);
        Intent request=new Intent("com.termux.RUN_COMMAND").setComponent(SERVICE)
            .putExtra("com.termux.RUN_COMMAND_PATH","/data/data/com.termux/files/usr/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS",new String[]{"-c",SetupCommand.EXTRACT,"bridge-setup",encoded,action,udid,nonce})
            .putExtra("com.termux.RUN_COMMAND_WORKDIR","/data/data/com.termux/files/home")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND",false)
            .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION","0")
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT",callback);
        SharedPreferences.Editor issued=p.edit().putString("state","running").putString("action",action).putString("nonce",nonce)
                .putString("pair_state", lastPairState(p)).putBoolean("targeted", !udid.isEmpty())
                .putLong("start",SystemClock.elapsedRealtime()).putString("pending_digest",digest);
        if ("install".equals(action)) issued.putBoolean("installed",false);
        if (!recordPairTarget(issued, action, udid).commit()) {
            callback.cancel(); throw new IOException("could not save setup request");
        }
        try {
            if(context.startService(request)==null) throw new IllegalStateException("missing Termux service");
        } catch(RuntimeException error) {
            callback.cancel(); finished(p, action, "permission").commit(); return;
        }
        try {
            Intent terminal=context.getPackageManager().getLaunchIntentForPackage("com.termux");
            if (terminal!=null) context.startActivity(terminal.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch(RuntimeException ignored) {
            // The user can return to the session from the Termux notification.
        }
    }
    private static boolean awaitingResult(SharedPreferences p, String nonce) {
        return "running".equals(expire(p, SystemClock.elapsedRealtime()))
                && SetupRecovery.accepts(p.getString("nonce", null), nonce);
    }
    static synchronized void applyPairReceipt(Context context, String nonce, int exitCode) {
        SharedPreferences p = prefs(context);
        String action = p.getString("action", "");
        if (SetupRecovery.isPair(action) && awaitingResult(p, nonce))
            finished(p, action, SetupCommand.result(action, exitCode)).commit();
    }
    static synchronized void receive(Context context,Intent intent) {
        Uri uri=intent.getData();
        SharedPreferences p=prefs(context);
        if (uri==null || !"result".equals(uri.getHost()) || uri.getPathSegments().size()!=1 ||
                !awaitingResult(p, uri.getLastPathSegment())) return;
        String action=p.getString("action",null), state="failed", fingerprint=null;
        try {
            Bundle b=intent.getBundleExtra("result");
            if(b!=null && b.get("err") instanceof Integer) {
                if(b.getInt("err")!=-1) state="permission";
                else if(b.get("exitCode") instanceof Integer) {
                    state=SetupCommand.result(action,b.getInt("exitCode"));
                    if("installed".equals(state)) {
                        Matcher m=FINGERPRINT.matcher(b.getString("stdout",""));
                        if(m.find()) fingerprint=m.group(1);
                        else state="pairing";
                    }
                }
            }
        } catch(RuntimeException ignored) { state="failed"; }
        SharedPreferences.Editor update=finished(p, action, state);
        if(fingerprint!=null) update.putString("fingerprint",fingerprint).putString("asset_digest",p.getString("pending_digest",null)).putBoolean("installed",true);
        update.commit();
    }
}

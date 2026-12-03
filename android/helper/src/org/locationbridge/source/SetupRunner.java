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
    static String state(Context context) {
        SharedPreferences p=prefs(context); String state=p.getString("state","idle");
        if(SetupRecovery.expired(state,p.getString("action",""),p.getLong("start",0),SystemClock.elapsedRealtime())) return "expired";
        return SetupRecovery.view(state,p.getBoolean("installed",false),p.getString("asset_digest",null),assetDigest(context),
                p.getString("fingerprint",null),currentFingerprint(context));
    }
    /** Abandons only the result capability; the Termux process and its shell lock remain intact. */
    static synchronized void abandon(Context context) {
        SharedPreferences p=prefs(context);
        if("running".equals(p.getString("state","idle")))
            p.edit().putString("state","expired").remove("nonce").remove("pending_digest").commit();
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
        if ("running".equals(state(context))) return;
        if (!SetupCommand.validAction(action)) throw new IllegalArgumentException("unknown setup action");
        String failure=null;
        if (!SetupCommand.validTarget(udid)) failure="target";
        else if (context.checkSelfPermission(TermuxBridge.PERMISSION)!=PackageManager.PERMISSION_GRANTED) failure="permission";
        else {
            try {
                PackageManager pm=context.getPackageManager();
                pm.getServiceInfo(SERVICE,0);
                if(pm.checkSignatures("com.termux","com.termux.api")!=PackageManager.SIGNATURE_MATCH) failure="packages";
            } catch(PackageManager.NameNotFoundException e) { failure="packages"; }
        }
        if (failure!=null) { p.edit().putString("state",failure).remove("nonce").apply(); return; }
        String encoded=payload(context);
        String digest=assetDigest(context);
        if (digest==null) throw new IOException("cannot verify setup asset");
        String nonce=UUID.randomUUID().toString();
        Intent result=new Intent(context,TermuxResultReceiver.class)
            .setData(Uri.parse("locationbridge-setup://result/"+nonce));
        PendingIntent callback=PendingIntent.getBroadcast(context,0,result,PendingIntent.FLAG_ONE_SHOT|PendingIntent.FLAG_MUTABLE);
        Intent request=new Intent("com.termux.RUN_COMMAND").setComponent(SERVICE)
            .putExtra("com.termux.RUN_COMMAND_PATH","/data/data/com.termux/files/usr/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS",new String[]{"-c",SetupCommand.EXTRACT,"bridge-setup",encoded,action,udid})
            .putExtra("com.termux.RUN_COMMAND_WORKDIR","/data/data/com.termux/files/home")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND",false)
            .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION","0")
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT",callback);
        SharedPreferences.Editor issued=p.edit().putString("state","running").putString("action",action).putString("nonce",nonce)
                .putLong("start",SystemClock.elapsedRealtime()).putString("pending_digest",digest);
        if ("install".equals(action)) issued.putBoolean("installed",false);
        if (!issued.commit()) {
            callback.cancel(); throw new IOException("could not save setup request");
        }
        try {
            if(context.startService(request)==null) throw new IllegalStateException("missing Termux service");
        } catch(RuntimeException error) {
            callback.cancel(); p.edit().putString("state","permission").remove("nonce").apply(); return;
        }
        Intent terminal=context.getPackageManager().getLaunchIntentForPackage("com.termux");
        if (terminal!=null) {
            try { context.startActivity(terminal.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch(RuntimeException ignored) { /* The user can return to the session from the Termux notification. */ }
        }
    }
    static synchronized void receive(Context context,Intent intent) {
        Uri uri=intent.getData();
        SharedPreferences p=prefs(context);
        if (uri==null || !"result".equals(uri.getHost()) || uri.getPathSegments().size()!=1 ||
                !SetupRecovery.accepts(p.getString("nonce",null),uri.getLastPathSegment())) return;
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
        SharedPreferences.Editor update=p.edit().putString("state",state).remove("nonce").remove("pending_digest");
        if(fingerprint!=null) update.putString("fingerprint",fingerprint).putString("asset_digest",p.getString("pending_digest",null)).putBoolean("installed",true);
        update.commit();
    }
}

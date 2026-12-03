package org.locationbridge.source;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;

/** Reads the exit code left by a finished pairing when the terminal callback is delayed. */
final class PairReceipt {
    static final String SCHEME = "locationbridge-pair-receipt";
    private static final String HOME = "/data/data/com.termux/files/home";
    private static final long PROBE_INTERVAL_MS = 10000;
    private static String lastNonce;
    private static long lastProbe;
    private static PendingIntent pending;

    static void check(Context context, String nonce) {
        if (nonce == null) return;
        long now = SystemClock.elapsedRealtime();
        if (nonce.equals(lastNonce) && now - lastProbe < PROBE_INTERVAL_MS) return;
        if (pending != null) pending.cancel();
        lastProbe = now;
        lastNonce = nonce;
        Uri uri = new Uri.Builder().scheme(SCHEME).authority("result").appendPath(nonce).build();
        pending = PendingIntent.getBroadcast(context, 0, new Intent(context, TermuxResultReceiver.class).setData(uri),
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
        Intent query = new Intent("com.termux.RUN_COMMAND")
                .setComponent(new ComponentName("com.termux", "com.termux.app.RunCommandService"))
                .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{
                        "-c", "if [[ -f \"$1\" ]]; then cat -- \"$1\"; fi", "read-pair-result",
                        HOME + "/location-bridge/service/pair-results/" + nonce})
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pending);
        try {
            if (context.startService(query) != null) return;
        } catch (RuntimeException ignored) {
            // The primary Termux callback and the bounded wait stay available.
        }
        pending.cancel();
        pending = null;
    }

    static void receive(Context context, Intent intent) {
        Uri uri = intent.getData();
        if (uri == null || !"result".equals(uri.getHost()) || uri.getPathSegments().size() != 1) return;
        Bundle result = intent.getBundleExtra("result");
        if (result == null || result.getInt("err", 0) != -1 || result.getInt("exitCode", -1) != 0) return;
        int code = SetupCommand.pairReceiptExitCode(result.getString("stdout"));
        if (code >= 0) SetupRunner.applyPairReceipt(context, uri.getLastPathSegment(), code);
    }
}

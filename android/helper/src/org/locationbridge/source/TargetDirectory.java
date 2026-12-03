package org.locationbridge.source;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Reads the private Termux pairing directory through a short-lived one-shot result. */
final class TargetDirectory {
    private static final String TERMUX_HOME = "/data/data/com.termux/files/home";
    private static final String UNAVAILABLE = "directory_unavailable";
    private static final long TIMEOUT_MS = 35000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // Both Activity actions and broadcast callbacks run on the main thread.
    private static final HashMap<String, Request> requests = new HashMap<>();

    static final class Device {
        final String id, name, state;
        final boolean usb, wifi;

        Device(String id, String name, boolean usb, boolean wifi, String state) {
            this.id = id;
            this.name = name;
            this.usb = usb;
            this.wifi = wifi;
            this.state = state;
        }
    }

    interface Callback {
        void result(List<Device> devices, String activeRun, String error);
    }

    private static final class Request {
        final Callback callback;
        final PendingIntent result;
        final long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
        final Runnable timeout;

        Request(String id, PendingIntent result, Callback callback) {
            this.result = result;
            this.callback = callback;
            timeout = () -> finish(id, Collections.emptyList(), null, UNAVAILABLE);
        }
    }

    static void query(Activity context, Callback callback) {
        if (context.checkSelfPermission(TermuxBridge.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            callback.result(Collections.emptyList(), null, "permission_required");
            return;
        }
        String id = UUID.randomUUID().toString();
        Uri uri = Uri.parse("locationbridge-targets://result/" + id);
        PendingIntent reply = PendingIntent.getBroadcast(context, 0,
                new Intent(context, TermuxResultReceiver.class).setData(uri),
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
        Request request = new Request(id, reply, callback);
        requests.put(id, request);
        MAIN.postDelayed(request.timeout, TIMEOUT_MS);
        Intent intent = new Intent("com.termux.RUN_COMMAND")
                .setComponent(new ComponentName("com.termux", "com.termux.app.RunCommandService"))
                .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/python")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{TERMUX_HOME + "/location-bridge/list-targets.py"})
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_HOME)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", reply);
        try {
            if (context.startService(intent) == null) finish(id, Collections.emptyList(), null, UNAVAILABLE);
        } catch (RuntimeException e) {
            finish(id, Collections.emptyList(), null, UNAVAILABLE);
        }
    }

    private static void finish(String id, List<Device> devices, String activeRun, String error) {
        Request request = requests.remove(id);
        if (request == null) return;
        MAIN.removeCallbacks(request.timeout);
        request.result.cancel();
        request.callback.result(devices, activeRun, error);
    }

    private static JSONObject parse(String output) throws JSONException {
        if (output == null || output.length() > 65000) throw new JSONException("Invalid directory size");
        JSONTokener reader=new JSONTokener(output);
        Object document=reader.nextValue();
        if (!(document instanceof JSONObject) || reader.nextClean()!=0) throw new JSONException("Invalid directory");
        JSONObject root = (JSONObject)document;
        if (root.getInt("version") != 1) throw new JSONException("Unsupported schema");
        return root;
    }

    private static List<Device> readDevices(JSONObject root) throws JSONException {
        JSONArray rows = root.getJSONArray("devices");
        if (rows.length() > 256) throw new JSONException("Directory too large");
        List<Device> entries = new ArrayList<>();
        HashSet<String> ids = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String id = row.getString("id");
            if (!TermuxCommand.validId(id) || !ids.add(id.toLowerCase(Locale.ROOT)))
                throw new JSONException("Invalid device identifier");
            String name = row.getString("name").replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").trim();
            if (name.length() > 120) name = name.substring(0, 120);
            String state = row.getString("state");
            if (!java.util.Arrays.asList("idle","connecting","connected","stopping","stopped","error","clear_pending").contains(state))
                throw new JSONException("Invalid device state");
            entries.add(new Device(id, name, row.getBoolean("usb"), row.getBoolean("wifi"), state));
        }
        return Collections.unmodifiableList(entries);
    }

    static void receive(Intent intent) {
        Uri uri = intent.getData();
        if (uri == null || !"result".equals(uri.getHost()) || uri.getPathSegments().size() != 1) return;
        String id = uri.getLastPathSegment();
        Request request = requests.get(id);
        if (request == null) return;
        List<Device> devices = Collections.emptyList();
        String error = UNAVAILABLE;
        String activeRun = null;
        try {
            Bundle result = intent.getBundleExtra("result");
            if (SystemClock.elapsedRealtime() <= request.deadline && result != null &&
                    result.getInt("err", 0) == -1 && result.getInt("exitCode", -1) == 0) {
                JSONObject root = parse(result.getString("stdout"));
                if (!root.isNull("active_run")) {
                    String run = root.getString("active_run");
                    if (!TermuxCommand.validRun(run)) throw new JSONException("Invalid active run");
                    activeRun = run;
                }
                devices = readDevices(root);
                error = null;
            }
        } catch (JSONException | RuntimeException ignored) {
            // An incomplete result cannot authorize a partial selection.
        }
        finish(id, devices, activeRun, error);
    }
}

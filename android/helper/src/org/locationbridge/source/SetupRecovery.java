package org.locationbridge.source;

/** Pure rules for request expiry, result isolation and installation freshness. */
final class SetupRecovery {
    private static final long INSTALL_TIMEOUT_MS = 20 * 60_000;
    // setup-target.py: runtime, USB enumeration/role, permission, confirmation, cleanup, and result delivery.
    private static final long USB_TIMEOUT_MS = 220_000;
    // Wi-Fi: 15s runtime check, at most 153s for the pairing subprocess, then 80s for record validation.
    private static final long WIFI_DISCOVERY_CUTOFF_MS = 168_000;
    private static final long WIFI_TIMEOUT_MS = 260_000;
    private static final long WIFI_EXISTING_RECORD_TIMEOUT_MS = 80_000;

    private static long wifiLookupMillis(String action, boolean targeted) {
        return targeted || SetupCommand.WIFI_REPAIR.equals(action) ? WIFI_EXISTING_RECORD_TIMEOUT_MS : 0;
    }
    static boolean wifiDiscoveryMayBeActive(String action, boolean targeted, long elapsed) {
        return elapsed < WIFI_DISCOVERY_CUTOFF_MS + wifiLookupMillis(action, targeted);
    }
    static long remainingSeconds(String action, boolean targeted, long start, long now) {
        if (start <= 0 || now < start) return 0;
        long timeout = INSTALL_TIMEOUT_MS;
        if ("usb_pair".equals(action)) timeout = USB_TIMEOUT_MS;
        if (isWifiPair(action)) timeout = WIFI_TIMEOUT_MS + wifiLookupMillis(action, targeted);
        return Math.max(0, (timeout - (now - start) + 999) / 1000);
    }
    static boolean expired(String state, String action, boolean targeted, long start, long now) {
        return "running".equals(state) && remainingSeconds(action, targeted, start, now) == 0;
    }
    static boolean isPair(String action) {
        return "usb_pair".equals(action) || isWifiPair(action);
    }
    static boolean isWifiPair(String action) { return "wifi_pair".equals(action) || SetupCommand.WIFI_REPAIR.equals(action); }
    static boolean canAbandonPair(String state, String action, String currentNonce, String displayedNonce) {
        return "running".equals(state) && isPair(action) && accepts(currentNonce, displayedNonce);
    }
    static boolean accepts(String currentNonce,String receivedNonce) {
        return currentNonce!=null && currentNonce.equals(receivedNonce);
    }
    static boolean current(boolean installed,String savedDigest,String assetDigest,String savedFingerprint,String currentFingerprint) {
        return installed && savedDigest!=null && !savedDigest.isEmpty() && savedDigest.equals(assetDigest)
                && savedFingerprint!=null && !savedFingerprint.isEmpty() && savedFingerprint.equals(currentFingerprint);
    }
    static String view(String state,boolean installed,String savedDigest,String assetDigest,String savedFingerprint,String currentFingerprint) {
        if (!installed || "running".equals(state)) return state;
        if (savedDigest==null || savedDigest.isEmpty() || !savedDigest.equals(assetDigest)) return "update_required";
        if (savedFingerprint==null || savedFingerprint.isEmpty() || !savedFingerprint.equals(currentFingerprint)) return "key_changed";
        return state;
    }
}

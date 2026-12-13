package org.locationbridge.source;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure rules for request expiry, result isolation and installation freshness. */
final class SetupRecovery {
    private static final long INSTALL_TIMEOUT_MS = 20 * 60_000;
    private static final long REPAIR_REVIEW_TIMEOUT_MS = 5 * 60_000;
    private static final Pattern INSTALL_FINGERPRINT = Pattern.compile("(?m)^LB_SETUP_FINGERPRINT=([0-9a-f]{12})[ \\t]*$");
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
    static String installFingerprint(String transcript) {
        if (transcript == null) return null;
        Matcher fields = INSTALL_FINGERPRINT.matcher(transcript);
        if (!fields.find()) return null;
        String fingerprint = fields.group(1);
        while (fields.find()) if (!fingerprint.equals(fields.group(1))) return null;
        return fingerprint;
    }
    static String fingerprint(String key) {
        if (!AuthProtocol.isHex64(key)) return null;
        try { return AuthProtocol.fingerprint(key); }
        catch (Exception error) { return null; }
    }

    /** In-memory authorization created only by a local setup action. */
    static final class RePair {
        final String nonce;
        private final String previousKey, previousFingerprint;
        private final long issued;
        private long verified;
        private String expectedFingerprint, candidate;
        private Review approvedOffer;
        private boolean mismatch;

        static final class Review {
            final String previousFingerprint, newFingerprint;
            private final String key;

            private Review(String previousFingerprint, String newFingerprint, String key) {
                this.previousFingerprint = previousFingerprint;
                this.newFingerprint = newFingerprint;
                this.key = key;
            }
        }

        RePair(String nonce, String previousKey, long now) {
            this.nonce = nonce;
            this.previousKey = previousKey;
            previousFingerprint = fingerprint(previousKey);
            issued = now;
        }

        boolean live(long now) {
            if (expectedFingerprint == null) return now >= issued && now - issued < INSTALL_TIMEOUT_MS;
            return now >= verified && now - verified < REPAIR_REVIEW_TIMEOUT_MS;
        }

        boolean verify(String receivedNonce, String resultFingerprint, long now) {
            if (!accepts(nonce, receivedNonce) || !live(now) || expectedFingerprint != null
                    || resultFingerprint == null || !resultFingerprint.matches("[0-9a-f]{12}")) return false;
            expectedFingerprint = resultFingerprint;
            verified = now;
            String offered = candidate;
            candidate = null;
            if (offered != null) offer(offered, now);
            return true;
        }

        boolean offer(String key, long now) {
            if (!live(now) || previousFingerprint == null) return false;
            String offeredFingerprint = fingerprint(key);
            if (offeredFingerprint == null) return false;
            if (expectedFingerprint == null) {
                candidate = key;
                return true;
            }
            if (!expectedFingerprint.equals(offeredFingerprint)) {
                mismatch = true;
                return false;
            }
            if (!unchanged() && approvedOffer == null)
                approvedOffer = new Review(previousFingerprint, expectedFingerprint, key);
            return true;
        }

        boolean unchanged() { return previousFingerprint != null && previousFingerprint.equals(expectedFingerprint); }
        boolean verified() { return expectedFingerprint != null; }
        boolean mismatch() { return mismatch; }

        Review review(String currentKey, long now) {
            return live(now) && previousKey.equals(currentKey) ? approvedOffer : null;
        }

        String approvedKey(Review displayed, String currentKey, long now) {
            return displayed != null && review(currentKey, now) == displayed ? displayed.key : null;
        }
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

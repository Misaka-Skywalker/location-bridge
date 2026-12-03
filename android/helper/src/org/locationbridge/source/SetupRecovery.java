package org.locationbridge.source;

/** Pure rules for request expiry, result isolation and installation freshness. */
final class SetupRecovery {
    static final long INSTALL_TIMEOUT_MS=20*60*1000L, PAIR_TIMEOUT_MS=10*60*1000L;
    static boolean expired(String state,String action,long start,long now) {
        if (!"running".equals(state)) return false;
        long age=now-start;
        return age<0 || age>("install".equals(action)?INSTALL_TIMEOUT_MS:PAIR_TIMEOUT_MS);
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

package org.locationbridge.source;

/** Pure setup presentation policy shared by the activity and its tests. */
final class SetupFlow {
    enum State {
        IDLE("idle", SetupText.Key.READY), RUNNING("running", SetupText.Key.RUNNING),
        INSTALLED("installed", SetupText.Key.INSTALLED), USB_PAIRED("usb_paired", SetupText.Key.USB_PAIRED),
        WIFI_PAIRED("wifi_paired", SetupText.Key.WIFI_PAIRED), WIFI_REPAIRED("wifi_repaired", SetupText.Key.WIFI_REPAIRED),
        WIFI_REPAIR_TARGET("wifi_repair_target", SetupText.Key.WIFI_REPAIR_TARGET),
        WIFI_REPAIR_MISSING("wifi_repair_missing", SetupText.Key.WIFI_REPAIR_MISSING), FAILED("failed", SetupText.Key.FAILED),
        BUSY("busy", SetupText.Key.BUSY), PERMISSION("permission", SetupText.Key.PERMISSION_ERROR),
        PACKAGES("packages", SetupText.Key.PACKAGES_ERROR), RUNTIME("runtime", SetupText.Key.RUNTIME_ERROR),
        TARGET("target", SetupText.Key.TARGET_ERROR), USB("usb", SetupText.Key.USB_ERROR),
        TRUST("trust", SetupText.Key.TRUST_ERROR), PAIRING("pairing", SetupText.Key.PAIRING_ERROR),
        NETWORK("network", SetupText.Key.NETWORK_ERROR), ARCH("arch", SetupText.Key.ARCH_ERROR),
        EXPIRED("expired", SetupText.Key.EXPIRED), ABANDONED("abandoned", SetupText.Key.PAIR_STOPPED),
        UPDATE_REQUIRED("update_required", SetupText.Key.UPDATE_REQUIRED),
        KEY_CHANGED("key_changed", SetupText.Key.KEY_CHANGED), ALREADY_PAIRED("already_paired", SetupText.Key.ALREADY_PAIRED);
        final String wire;
        final SetupText.Key text;
        State(String wire, SetupText.Key text) { this.wire=wire; this.text=text; }
        static State fromWire(String wire) {
            for(State s:values()) if(s.wire.equals(wire)) return s;
            return FAILED;
        }
    }
    final State state;
    final boolean installed;
    private final String lastPairState;
    SetupFlow(String wire, boolean installed) { this(wire, installed, null); }
    SetupFlow(String wire, boolean installed, String lastPairState) {
        this.state=State.fromWire(wire);
        this.installed=installed;
        this.lastPairState=lastPairState;
    }
    boolean canInstall() { return state!=State.RUNNING; }
    boolean canPair() { return installed && state!=State.RUNNING; }
    SetupText.Key lastPairMessage() {
        return lastPairState == null ? null : State.fromWire(lastPairState).text;
    }
    SetupText.Key pairMessage(boolean permitted) {
        if (state == State.RUNNING) return state.text;
        if (!permitted) return SetupText.Key.PERMISSION_ERROR;
        if (!installed) {
            if (state == State.UPDATE_REQUIRED || state == State.KEY_CHANGED) return state.text;
            return SetupText.Key.RUNTIME_ERROR;
        }
        SetupText.Key result = lastPairMessage();
        return result == null ? SetupText.Key.CHOOSE_TRANSPORT : result;
    }
    static SetupText.Key waitMessage(String action, boolean targeted, long elapsed) {
        if ("usb_pair".equals(action)) return SetupText.Key.WAIT_USB;
        if (SetupRecovery.isWifiPair(action)) {
            return SetupRecovery.wifiDiscoveryMayBeActive(action, targeted, elapsed)
                    ? SetupText.Key.WAIT_WIFI_DISCOVERY : SetupText.Key.WAIT_WIFI_RESULT;
        }
        return "install".equals(action) ? SetupText.Key.WAIT_INSTALL : SetupText.Key.RUNNING;
    }
    boolean completed() { return state==State.USB_PAIRED || state==State.WIFI_PAIRED || state==State.WIFI_REPAIRED; }
}

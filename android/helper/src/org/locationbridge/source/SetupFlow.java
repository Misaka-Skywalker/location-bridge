package org.locationbridge.source;

/** Pure setup presentation policy shared by the activity and its tests. */
final class SetupFlow {
    enum State {
        IDLE("idle", SetupText.Key.READY), RUNNING("running", SetupText.Key.RUNNING),
        INSTALLED("installed", SetupText.Key.INSTALLED), USB_PAIRED("usb_paired", SetupText.Key.USB_PAIRED),
        WIFI_PAIRED("wifi_paired", SetupText.Key.WIFI_PAIRED), FAILED("failed", SetupText.Key.FAILED),
        BUSY("busy", SetupText.Key.BUSY), PERMISSION("permission", SetupText.Key.PERMISSION_ERROR),
        PACKAGES("packages", SetupText.Key.PACKAGES_ERROR), RUNTIME("runtime", SetupText.Key.RUNTIME_ERROR),
        TARGET("target", SetupText.Key.TARGET_ERROR), USB("usb", SetupText.Key.USB_ERROR),
        TRUST("trust", SetupText.Key.TRUST_ERROR), PAIRING("pairing", SetupText.Key.PAIRING_ERROR),
        NETWORK("network", SetupText.Key.NETWORK_ERROR), ARCH("arch", SetupText.Key.ARCH_ERROR),
        EXPIRED("expired", SetupText.Key.EXPIRED), UPDATE_REQUIRED("update_required", SetupText.Key.UPDATE_REQUIRED),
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
    SetupFlow(String wire, boolean installed) { this.state=State.fromWire(wire); this.installed=installed; }
    boolean canInstall() { return state!=State.RUNNING; }
    boolean canPair() { return installed && state!=State.RUNNING; }
    SetupText.Key pairMessage(boolean attempted, boolean permitted) {
        if (state == State.RUNNING) return state.text;
        if (!permitted) return SetupText.Key.PERMISSION_ERROR;
        if (!installed) {
            if (state == State.UPDATE_REQUIRED || state == State.KEY_CHANGED) return state.text;
            return SetupText.Key.RUNTIME_ERROR;
        }
        return attempted ? state.text : SetupText.Key.CHOOSE_TRANSPORT;
    }
    boolean completed() { return state==State.USB_PAIRED || state==State.WIFI_PAIRED; }
}

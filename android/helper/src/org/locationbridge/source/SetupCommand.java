package org.locationbridge.source;

/** Fixed setup actions and Termux result codes. User input is passed only as a separate argument. */
final class SetupCommand {
    static boolean validAction(String action) {
        return "install".equals(action) || "usb_pair".equals(action) || "wifi_pair".equals(action);
    }
    static boolean validTarget(String udid) {
        return udid!=null && (udid.isEmpty() || udid.matches("[a-fA-F0-9]{8}-[a-fA-F0-9]{16}|[a-fA-F0-9]{40}"));
    }
    static String result(String action,int code) {
        if (!validAction(action)) return "failed";
        switch(code) {
            case 0: return "install".equals(action)?"installed":action+"ed";
            case 20: return "busy";
            case 21: return "packages";
            case 22: return "runtime";
            case 23: return "target";
            case 24: return "usb";
            case 25: return "trust";
            case 26: return "pairing";
            case 27: return "network";
            case 28: return "arch";
            case 29: return "already_paired";
            default: return "failed";
        }
    }
    static final String EXTRACT =
            "set -eu\numask 077\n" +
            "command -v tar >/dev/null || pkg install -y tar || exit 21\n" +
            "mkdir -p \"$HOME/location-bridge\"\n" +
            "stage=$(mktemp -d \"$HOME/location-bridge/.setup.XXXXXXXX\")\n" +
            "trap 'rm -rf -- \"$stage\"' EXIT\n" +
            "printf '%s' \"$1\" | base64 -d > \"$stage/bundle.tgz\"\n" +
            "tar -xzf \"$stage/bundle.tgz\" -C \"$stage\"\n" +
            "bash \"$stage/setup-environment.sh\" \"$2\" \"$3\"\n";
}

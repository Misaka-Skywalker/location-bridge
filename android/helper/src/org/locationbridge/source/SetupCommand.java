package org.locationbridge.source;

/** Fixed setup actions and Termux result codes. User input is passed only as a separate argument. */
final class SetupCommand {
    static final String WIFI_REPAIR = "wifi_repair";

    static boolean validAction(String action) {
        return "install".equals(action) || SetupRecovery.isPair(action);
    }
    static boolean validTarget(String action, String udid) {
        return udid!=null && (udid.isEmpty() ? !WIFI_REPAIR.equals(action)
                : udid.matches("[a-fA-F0-9]{8}-[a-fA-F0-9]{16}|[a-fA-F0-9]{40}"));
    }
    static String result(String action,int code) {
        if (!validAction(action)) return "failed";
        switch(code) {
            case 0: return "install".equals(action)?"installed":action+"ed";
            case 20: return "busy";
            case 21: return "packages";
            case 22: return "runtime";
            case 23: return WIFI_REPAIR.equals(action)?"wifi_repair_target":"target";
            case 24: return "usb";
            case 25: return "trust";
            case 26: return "pairing";
            case 27: return "network";
            case 28: return "arch";
            case 29: return "already_paired";
            case 30: return WIFI_REPAIR.equals(action)?"wifi_repair_missing":"failed";
            default: return "failed";
        }
    }
    static int pairReceiptExitCode(String output) {
        if (output == null || !output.matches("[0-9]{1,3}\\n?")) return -1;
        int code = Integer.parseInt(output.trim());
        return code <= 255 ? code : -1;
    }

    static final String EXTRACT =
            "set -eu\n" +
            "umask 077\n" +
            "root=\"$HOME/location-bridge\"\n" +
            "stage=\n" +
            "receipt=\n" +
            "finish() {\n" +
            "    local result=$?\n" +
            "    if [[ -n \"$receipt\" ]]; then\n" +
            "        (printf '%d\\n' \"$result\" > \"$receipt.tmp\" && mv -f -- \"$receipt.tmp\" \"$receipt\") || :\n" +
            "    fi\n" +
            "    if [[ -n \"$stage\" ]]; then rm -rf -- \"$stage\"; fi\n" +
            "    exit \"$result\"\n" +
            "}\n" +
            "trap finish EXIT\n" +
            "if [[ \"$2\" == usb_pair || \"$2\" == wifi_pair || \"$2\" == " + WIFI_REPAIR + " ]]; then\n" +
            "    [[ \"${4:-}\" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]] || exit 26\n" +
            "    receipts=\"$root/service/pair-results\"\n" +
            "    mkdir -p -- \"$receipts\"\n" +
            "    find \"$receipts\" -maxdepth 1 -type f -mtime +1 -delete 2>/dev/null || :\n" +
            "    receipt=\"$receipts/$4\"\n" +
            "fi\n" +
            "command -v tar >/dev/null || pkg install -y tar || exit 21\n" +
            "mkdir -p -- \"$root\"\n" +
            "stage=$(mktemp -d \"$root/.setup.XXXXXXXX\")\n" +
            "printf '%s' \"$1\" | base64 -d > \"$stage/bundle.tgz\"\n" +
            "tar -xzf \"$stage/bundle.tgz\" -C \"$stage\"\n" +
            "bash \"$stage/setup-environment.sh\" \"$2\" \"$3\"\n";
}

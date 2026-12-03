package org.locationbridge.source;

final class TargetPickerPolicy {
    static boolean supports(String mode, boolean usb, boolean wifi) {
        return mode.equals("USB") ? usb : mode.equals("WIFI") ? wifi : usb || wifi;
    }
    static boolean supportsMultiple(boolean usb, boolean wifi) { return wifi; }
    static String transport(String mode, boolean usb, boolean wifi, int count) {
        if (count > 1) return "WIFI";
        if (!mode.equals("AUTO")) return mode;
        if (!usb && wifi) return "WIFI";
        if (usb && !wifi) return "USB";
        return "AUTO";
    }
    static String commandName(boolean test,String transport) { return test?"TEST_"+transport:transport; }
    static boolean active(String state) {
        return "connecting".equals(state) || "connected".equals(state) || "stopping".equals(state);
    }
    static boolean stoppable(String state) { return active(state) || "clear_pending".equals(state); }
    static String deviceLabel(String name,String id,boolean usb,boolean wifi) {
        String shortId=shortId(id);
        String label=name==null || name.trim().isEmpty()?shortId:name+"  ·  "+shortId;
        if(usb || wifi) label+="  ·  "+(usb?"USB":"")+(usb && wifi?" / ":"")+(wifi?"Wi-Fi":"");
        return label;
    }
    static String shortId(String id) { return id.length() <= 8 ? id : id.substring(id.length()-8); }
}

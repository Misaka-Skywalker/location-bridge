package org.locationbridge.source;

public final class TargetPickerPolicyTest {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        check(TargetPickerPolicy.supports("USB", true, false));
        check(!TargetPickerPolicy.supports("USB", false, true));
        check(TargetPickerPolicy.supports("AUTO", true, false));
        check(!TargetPickerPolicy.supportsMultiple(true, false));
        check(TargetPickerPolicy.supportsMultiple(true, true));
        check(TargetPickerPolicy.transport("AUTO", true, false, 1).equals("USB"));
        check(TargetPickerPolicy.transport("AUTO", false, true, 1).equals("WIFI"));
        check(TargetPickerPolicy.transport("AUTO", true, true, 2).equals("WIFI"));
        check(TargetPickerPolicy.commandName(true, "AUTO").equals("TEST_AUTO"));
        check(TargetPickerPolicy.commandName(true, "USB").equals("TEST_USB"));
        check(TargetPickerPolicy.commandName(true, "WIFI").equals("TEST_WIFI"));
        check(TargetPickerPolicy.commandName(false, "WIFI").equals("WIFI"));
        check(TargetPickerPolicy.active("connecting"));
        check(TargetPickerPolicy.active("connected"));
        check(TargetPickerPolicy.active("stopping"));
        check(!TargetPickerPolicy.active("clear_pending"));
        check(!TargetPickerPolicy.stoppable("clear_pending"));
        check(!TargetPickerPolicy.stoppable("idle"));
        check(!TargetPickerPolicy.stoppable("error"));
        check(!TargetPickerPolicy.stoppable(null));
        check(TargetPickerPolicy.deviceLabel("", "1234567890", true, false).equals("34567890  ·  USB"));
        check(TargetPickerPolicy.deviceLabel("Phone", "1234567890", true, true).equals("Phone  ·  34567890  ·  USB / Wi-Fi"));
        check(TargetPickerPolicy.deviceLabel(null, "1234567890", false, false).equals("34567890"));
        check(TargetPickerPolicy.shortId("1234567890").equals("34567890"));
        for (String lang : new String[]{"zh","en","ja","ko","ru","es"})
            for (TargetPickerText.Key key : TargetPickerText.Key.values())
                check(!TargetPickerText.get(lang,key).isEmpty());
    }
}

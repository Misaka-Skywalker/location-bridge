package org.locationbridge.source;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class TargetCommandTest {
    private static String id(char c) {
        char[] chars = new char[40];
        Arrays.fill(chars, c);
        return new String(chars);
    }
    private static void rejects(TermuxCommand command, List<String> ids) {
        try {
            command.arguments(ids);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Invalid selection was accepted");
    }
    public static void main(String[] args) {
        String first = id('a'), second = id('b');
        String[] selection = TermuxCommand.WIFI.arguments(Arrays.asList(first, second));
        if (!Arrays.equals(selection, new String[]{"start", "--mode", "fusion", "--transport", "wifi",
                "--udid", first, "--udid", second})) throw new AssertionError("Selected IDs lost");
        if (!Arrays.equals(TermuxCommand.STOP.arguments(Collections.singletonList(second)),
                new String[]{"stop", "--udid", second})) throw new AssertionError("Stop target lost");
        if (!Arrays.equals(TermuxCommand.STOP.arguments(Collections.emptyList()),
                new String[]{"stop"})) throw new AssertionError("Stop all changed");
        rejects(TermuxCommand.USB, Arrays.asList(first, second));
        rejects(TermuxCommand.AUTO, Arrays.asList(first, first.toUpperCase(java.util.Locale.ROOT)));
        rejects(TermuxCommand.WIFI, Collections.singletonList("not-a-device"));
        rejects(TermuxCommand.STATUS, Collections.singletonList(first));
        rejects(TermuxCommand.TEST_AUTO, Collections.emptyList());
        rejects(TermuxCommand.TEST_USB, Arrays.asList(first, second));
        if (!Arrays.equals(TermuxCommand.TEST_WIFI.arguments(Collections.singletonList(second)),
                new String[]{"start","--mode","test","--route","nemo","--duration","60","--transport","wifi","--udid",second}))
            throw new AssertionError("Nemo test arguments changed");
        if (!new TermuxLaunchState("pending",10,"test_auto","nonce",null).busy(TermuxCommand.WIFI,11))
            throw new AssertionError("Pending link test must block duplicate starts");
        rejects(TermuxCommand.WIFI, Collections.nCopies(9, first));
        System.out.println("Target command tests passed");
    }
}

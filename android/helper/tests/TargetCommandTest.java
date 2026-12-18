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
        for (TermuxCommand command : TermuxCommand.values()) {
            boolean background = command == TermuxCommand.STOP || command.isTest();
            if (command.runsInBackground() != background)
                throw new AssertionError("Unexpected terminal requirement for " + command);
        }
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
        String run = "run-" + first.substring(0,32);
        TermuxLaunchSlots slots=new TermuxLaunchSlots();
        slots.issue(TermuxCommand.AUTO,10,"first");
        if (slots.busy(TermuxCommand.TEST_AUTO,11,run) || !slots.busy(TermuxCommand.TEST_AUTO,11,null))
            throw new AssertionError("Confirmed switch must work immediately on an active live connection");
        slots.issue(TermuxCommand.TEST_AUTO,12,"second");
        if (!slots.busy(TermuxCommand.TEST_AUTO,13,run)) throw new AssertionError("Duplicate test was accepted");
        List<String> switching = Arrays.asList(TermuxCommand.TEST_WIFI.arguments(Arrays.asList(first, second),run));
        if (!switching.subList(switching.size()-2,switching.size()).equals(Arrays.asList("--replace-run",run)))
            throw new AssertionError("Expected run missing on confirmed link test");
        if (Arrays.asList(TermuxCommand.TEST_AUTO.arguments(Collections.singletonList(first))).contains("--replace-run"))
            throw new AssertionError("Ordinary test must not stop a connection");
        if (!Arrays.equals(TermuxCommand.STOP.arguments(Collections.singletonList(first), run),
                new String[]{"stop","--udid",first,"--expected-run",run}))
            throw new AssertionError("Targeted stop lost session guard");
        if (!Arrays.equals(TermuxCommand.STOP.arguments(Collections.emptyList(), run),
                new String[]{"stop","--expected-run",run}))
            throw new AssertionError("Whole-session stop lost session guard");
        try { TermuxCommand.STOP.arguments(Collections.emptyList(),"run-x"); throw new AssertionError("Invalid stop guard"); }
        catch (IllegalArgumentException expected) { }
        for (TermuxCommand c : Arrays.asList(TermuxCommand.USB, TermuxCommand.STATUS, TermuxCommand.WIFI)) {
            try { c.arguments(Collections.singletonList(first),run); throw new AssertionError("Non-test replacement"); }
            catch (IllegalArgumentException expected) { }
        }
        try { TermuxCommand.TEST_WIFI.arguments(Collections.singletonList(first),"run-x"); throw new AssertionError("Invalid guard"); }
        catch (IllegalArgumentException expected) { }
        rejects(TermuxCommand.WIFI, Collections.nCopies(9, first));
        System.out.println("Target command tests passed");
    }
}

package org.locationbridge.source;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** The entire externally runnable command vocabulary. */
enum TermuxCommand {
    AUTO, USB, WIFI, TEST_AUTO, TEST_USB, TEST_WIFI, STOP, STATUS;
    static final String SCRIPT = "/data/data/com.termux/files/home/location-bridge/bridge-launch.sh";
    String operation() { return name().toLowerCase(java.util.Locale.ROOT); }
    boolean isTest() { return this == TEST_AUTO || this == TEST_USB || this == TEST_WIFI; }
    boolean runsInBackground() { return this == STOP || isTest(); }
    String transport() {
        switch (this) {
            case AUTO: case TEST_AUTO: return "auto";
            case USB: case TEST_USB: return "usb";
            case WIFI: case TEST_WIFI: return "wifi";
            default: return null;
        }
    }
    String[] arguments() {
        switch (this) {
            case AUTO: case USB: case WIFI:
                return new String[]{"start", "--mode", "fusion", "--transport", operation()};
            case TEST_AUTO: case TEST_USB: case TEST_WIFI:
                return new String[]{"start", "--mode", "test", "--route", "nemo", "--duration", "60",
                        "--transport", transport()};
            case STOP: return new String[]{"stop"};
            case STATUS: return new String[]{"status"};
            default: throw new AssertionError();
        }
    }
    boolean isStart() { return transport() != null; }
    static final int MAX_TARGETS = 8;
    static boolean validId(String value) {
        return value != null && value.matches("(?i)(?:[0-9a-f]{8}-[0-9a-f]{16}|[0-9a-f]{40})");
    }
    static boolean validRun(String run) {
        return run != null && run.matches("run-[0-9a-f]{32}");
    }
    String[] arguments(List<String> ids) {
        return arguments(ids, null);
    }
    String[] arguments(List<String> ids, String expectedRun) {
        if (expectedRun != null && ((!isTest() && this != STOP) || !validRun(expectedRun)))
            throw new IllegalArgumentException("Invalid session guard");
        if (ids.size() > MAX_TARGETS || ("usb".equals(transport()) && ids.size() > 1)
                || (isTest() && ids.isEmpty()) || (this == STATUS && !ids.isEmpty()))
            throw new IllegalArgumentException("Invalid target selection");
        List<String> result = new ArrayList<>(Arrays.asList(arguments()));
        HashSet<String> seen = new HashSet<>();
        for (String id : ids) {
            if (!validId(id) || !seen.add(id.toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("Invalid target selection");
            result.add("--udid");
            result.add(id);
        }
        if (expectedRun != null) {
            result.add(this == STOP ? "--expected-run" : "--replace-run");
            result.add(expectedRun);
        }
        return result.toArray(new String[0]);
    }
}

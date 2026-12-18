package org.locationbridge.source;

public final class SourcePreferencesTest {
    public static void main(String[] args) {
        SourcePreferences p = SourcePreferences.AUTO;
        check(p.preferred.isEmpty() && !p.rejected("gps"));
        p = p.withPreferred("gps").withRejected("network", true);
        check(p.prefers("gps") && p.rejected("network"));
        p = p.withPreferred("fused");
        check(!p.prefers("gps") && p.prefers("fused"));
        p = p.withRejected("fused", true);
        check(p.preferred.isEmpty() && p.rejected("fused"));
        p = p.withRejected("gps", true);
        try { p.withRejected("inertial", true); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { }
        check(!p.rejected("inertial"));
        check(SourcePreferences.AUTO.equals(SourcePreferences.parse("bad", 15)));
        check(p.equals(SourcePreferences.parse(p.preferred, p.rejectionMask())));
        System.out.println("SourcePreferencesTest passed");
    }
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
}

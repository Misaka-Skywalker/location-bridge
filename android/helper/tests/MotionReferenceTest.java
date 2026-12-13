package org.locationbridge.source;

public final class MotionReferenceTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        delayedGpsPreservesFallback();
        long utc = 1_800_000_000_000L;
        long original = 10_000_000_000L;
        MotionReference reference = new MotionReference();
        check(reference.update(31, 121, 0, utc, original, true, original, () -> 6.0),
                "fresh reference must calibrate");

        long laterFix = original + 1_000_000_000L;
        long now = laterFix + 1_500_000_001L;
        check(reference.update(31, 121, 0, utc, laterFix, false, now, () -> {
            throw new AssertionError("late fix must not run the geomagnetic model");
        }), "late GPS fix must not invalidate the INS");
        check(reference.valid() && reference.elapsedNanos() == original
                && reference.declination() == 6.0 && !reference.altitudeAssumed(),
                "late GPS fix must preserve the existing magnetic reference");

        check(reference.update(31, 121, 0, utc, laterFix, false, now - 1, () -> 7.0),
                "fix on freshness boundary must update the reference");
        check(reference.valid() && reference.elapsedNanos() == laterFix
                && reference.declination() == 7.0 && reference.altitudeAssumed(),
                "fresh fix must replace the previous calibration");
        check(!reference.update(31, 121, 0, utc, now + 1, true, now, () -> 8.0)
                && !reference.valid(), "future fix must still invalidate the reference");
        check(!reference.update(31, 121, 0, utc, now, true, now, () -> Double.NaN)
                && !reference.valid(), "invalid declination must still invalidate the reference");
        System.out.println("Motion reference tests passed");
    }

    private static void delayedGpsPreservesFallback() {
        long second = 1_000_000_000L;
        NativeLocationPolicy phone = new NativeLocationPolicy();
        DeadReckoning ins = new DeadReckoning();
        MotionReference reference = new MotionReference();
        Selector.Fix first = new Selector.Fix("gps", 0, 0, 5, second, false, 1000, 1);
        check(phone.offer(first, second) && ins.anchor(first, 0, .1, 0, 0, second), "initial GPS alignment");
        check(reference.update(0, 0, 0, 1000, second, false, second, () -> 1), "initial reference");
        for (long t = second + second / 20; t <= 14 * second; t += second / 20) {
            check(ins.acceleration(t, 0, 0, t), "continuous motion data must keep INS active");
            if (t == 5 * second) {
                Selector.Fix late = new Selector.Fix("gps", 0, 0, 5, 3 * second, false, 3000, 2);
                check(phone.offer(late, t) && phone.selected(t) == late, "two-second-old GPS can be selected");
                if (!reference.update(0, 0, 0, 3000, late.elapsed, false, t, () -> 2))
                    ins.invalidate("invalid_reference", t);
                check(!ins.anchor(late, 0, .1, 0, 0, t), "late GPS must not move the INS anchor");
            }
        }
        check(!phone.offer(new Selector.Fix("gps", 0, 0, 5, 4 * second - 1, false, 4000, 3), 14 * second),
                "GPS older than ten seconds must expire");
        check(phone.selected(14 * second) == null && ins.predict(14 * second) != null,
                "INS must take over when the last measured GPS fix expires");
    }
}

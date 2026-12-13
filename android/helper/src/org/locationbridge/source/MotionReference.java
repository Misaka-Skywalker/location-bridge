package org.locationbridge.source;

import java.util.function.DoubleSupplier;

/** Magnetic reference for transforming device-frame measurements into true east/north. */
final class MotionReference {
    private static final long MAX_UPDATE_AGE_NANOS = 1_500_000_000L;
    private boolean valid, altitudeAssumed;
    private long elapsedNanos;
    private double declination;

    // False means the caller must invalidate navigation as well as the magnetic reference.
    boolean update(double latitude, double longitude, double altitude, long utcMillis,
                   long elapsed, boolean altitudeKnown, long now, DoubleSupplier model) {
        if (!Double.isFinite(latitude) || Math.abs(latitude) > 90 || !Double.isFinite(longitude)
                || Math.abs(longitude) > 180 || !Double.isFinite(altitude) || utcMillis <= 0
                || elapsed <= 0 || elapsed > now) {
            valid = false;
            return false;
        }
        if (now - elapsed > MAX_UPDATE_AGE_NANOS) return true;
        double value = model.getAsDouble();
        if (!Double.isFinite(value)) {
            valid = false;
            return false;
        }
        if (valid && elapsed <= elapsedNanos) return true;
        declination = value;
        elapsedNanos = elapsed;
        valid = true;
        altitudeAssumed = !altitudeKnown;
        return true;
    }

    void clear() {
        valid = false;
        elapsedNanos = 0;
    }

    boolean valid() { return valid; }
    boolean altitudeAssumed() { return altitudeAssumed; }
    long elapsedNanos() { return elapsedNanos; }
    double declination() { return declination; }
}

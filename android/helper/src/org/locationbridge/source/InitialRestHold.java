package org.locationbridge.source;

import java.util.ArrayDeque;

/** One initial rest assumption armed only by the user's zero-speed reference. */
final class InitialRestHold {
    private static final long S = Selector.SECOND;
    private static final long CALIBRATION_TIME = 3 * S, CALIBRATION_GAP = S / 8;
    private static final long REPLAY_TIME = 1_500_000_000L;
    private static final long FAST_WINDOW = 250_000_000L, SLOW_WINDOW = 1_250_000_000L;
    private static final double CALIBRATION_SPIN = .04, MAX_REST_SPIN = .07;
    private static final double MIN_POSE_TRACE = 1 + 2 * Math.cos(Math.toRadians(.75));
    private static final double MIN_UNRESOLVED_ACCEL = .025, SLOW_FLOOR = .007;
    private static final int MAX_FRAMES = 400;

    private static final class Sample {
        final long time;
        final double east, north;

        Sample(long time, double east, double north) {
            this.time = time;
            this.east = east;
            this.north = north;
        }
    }

    static final class Calibration {
        final float[] pose;
        final double east, north, noise;

        private Calibration(float[] pose, double east, double north, double noise) {
            this.pose = pose.clone();
            this.east = east;
            this.north = north;
            this.noise = noise;
        }
    }

    /** Pre-press vendor acceleration in magnetic ENU. Needs relative pose, not north accuracy. */
    static final class CalibrationWindow {
        private final ArrayDeque<Sample> history = new ArrayDeque<>();
        private float[] pose;

        void sample(long time, double east, double north, double magnitude, double spin, float[] orientation) {
            if (time <= 0 || !Double.isFinite(east) || !Double.isFinite(north)
                    || !(magnitude >= 0 && magnitude <= .12) || !(spin >= 0 && spin <= CALIBRATION_SPIN)
                    || orientation == null || orientation.length != 9) {
                clear();
                return;
            }
            Sample last = history.peekLast();
            if (last != null && (time <= last.time || time - last.time > CALIBRATION_GAP
                    || !samePose(pose, orientation))) clear();
            if (pose == null) pose = orientation.clone();
            if (!samePose(pose, orientation)) {
                clear();
                return;
            }
            history.add(new Sample(time, east, north));
            while (history.size() > 1 && (history.size() > 768
                    || time - history.getFirst().time > CALIBRATION_TIME)) history.removeFirst();
        }

        Calibration fit(long now, double declination) {
            if (history.size() < 40 || !Double.isFinite(declination)) return null;
            long end = history.getLast().time, start = history.getFirst().time;
            if (now < end || now - end > CALIBRATION_GAP || end - start < CALIBRATION_TIME - CALIBRATION_GAP)
                return null;
            double east = 0, north = 0, squares = 0, firstEast = 0, firstNorth = 0;
            long middle = start + (end - start) / 2;
            int firstCount = 0;
            for (Sample sample : history) {
                east += sample.east;
                north += sample.north;
                squares += sample.east * sample.east + sample.north * sample.north;
                if (sample.time < middle) {
                    firstEast += sample.east;
                    firstNorth += sample.north;
                    firstCount++;
                }
            }
            int n = history.size(), secondCount = n - firstCount;
            double change = Math.hypot(firstEast / firstCount - (east - firstEast) / secondCount,
                    firstNorth / firstCount - (north - firstNorth) / secondCount);
            east /= n;
            north /= n;
            double noise = Math.sqrt(Math.max(0, squares / n - east * east - north * north));
            if (!(change <= .012 && noise <= .025 && Math.hypot(east, north) <= .08)) return null;
            double angle = Math.toRadians(declination), c = Math.cos(angle), s = Math.sin(angle);
            return new Calibration(pose, east * c + north * s, north * c - east * s, noise);
        }

        void clear() {
            history.clear();
            pose = null;
        }
    }

    /** Velocity and displacement accrued up to the timestamp of a held frame. */
    static final class Correction {
        final long time;
        final double eastVelocity, northVelocity, eastDisplacement, northDisplacement;

        private Correction(long time, double eastVelocity, double northVelocity, double eastDisplacement,
                           double northDisplacement) {
            this.time = time;
            this.eastVelocity = eastVelocity;
            this.northVelocity = northVelocity;
            this.eastDisplacement = eastDisplacement;
            this.northDisplacement = northDisplacement;
        }
    }

    private final ArrayDeque<Sample> pending = new ArrayDeque<>();
    private Calibration calibration;
    private long origin, released;
    private String releaseReason;
    private double residual;

    void begin(long time, Calibration fit) {
        clear();
        if (fit != null) {
            origin = time;
            calibration = fit;
        }
    }

    boolean holding() { return calibration != null && released == 0; }

    ArrayDeque<Correction> observe(long time, long previous, double east, double north, double magnitude, double spin,
                       float[] pose, boolean leveledRaw, boolean disturbed) {
        if (!holding()) return null;
        if (time - previous > CALIBRATION_GAP || !samePose(calibration.pose, pose)
                || !(spin >= 0 && spin <= MAX_REST_SPIN) || disturbed) {
            return release(previous, "sensor_or_pose_change");
        }
        if (leveledRaw || !Double.isFinite(magnitude) || magnitude < 0) return release(previous, "sensor_source");
        double relativeEast = east - calibration.east, relativeNorth = north - calibration.north;
        pending.addLast(new Sample(time, relativeEast, relativeNorth));
        long earliest = time - REPLAY_TIME;
        while (pending.size() > MAX_FRAMES || pending.getFirst().time < earliest) pending.removeFirst();
        boolean immediate = magnitude > .18 || Math.hypot(relativeEast, relativeNorth) >= .12;
        if (immediate || coherentMotion(time, FAST_WINDOW, .025) || coherentMotion(time, SLOW_WINDOW, SLOW_FLOOR))
            return release(previous, "motion");
        return null;
    }

    private boolean coherentMotion(long time, long window, double floor) {
        long start = time - window, last = Math.max(origin, start);
        double east = 0, north = 0, norm = 0, covered = 0;
        for (Sample sample : pending) {
            if (sample.time <= start) continue;
            double dt = (sample.time - last) / (double) S;
            east += sample.east * dt;
            north += sample.north * dt;
            norm += Math.hypot(sample.east, sample.north) * dt;
            covered += dt;
            last = sample.time;
        }
        double effectiveSamples = Math.max(1, window / 150_000_000.0);
        double threshold = Math.max(floor, 4 * calibration.noise / Math.sqrt(effectiveSamples));
        double impulse = Math.hypot(east, north);
        // Keep the mean vector for EPU. Opposite vibrations cancel, while a
        // weak persistent acceleration below the launch gate remains visible.
        if (window==SLOW_WINDOW && covered>0) residual=Math.min(threshold,impulse/covered);
        return covered >= .8 * window / S && impulse >= Math.max(threshold * covered, .60 * norm);
    }

    ArrayDeque<Correction> release(long time, String reason) {
        if (!holding()) return null;
        released = time;
        releaseReason = reason;
        ArrayDeque<Correction> replay = new ArrayDeque<>();
        double ve = 0, vn = 0, dx = 0, dy = 0;
        Sample previous = null;
        for (Sample sample : pending) {
            if (sample.time > time) break;
            if (previous == null && sample.time - origin <= CALIBRATION_GAP)
                previous = new Sample(origin, sample.east, sample.north);
            if (previous != null) {
                double dt = (sample.time - previous.time) / (double) S;
                double nextEast = ve + (previous.east + sample.east) * .5 * dt;
                double nextNorth = vn + (previous.north + sample.north) * .5 * dt;
                dx += (ve + nextEast) * .5 * dt;
                dy += (vn + nextNorth) * .5 * dt;
                ve = nextEast;
                vn = nextNorth;
            }
            previous = sample;
            replay.addLast(new Correction(sample.time,ve,vn,dx,dy));
        }
        pending.clear();
        return replay;
    }

    double restSecondsAt(long time) {
        if (calibration == null || time <= origin) return 0;
        return (Math.min(time, released == 0 ? time : released) - origin) / (double) S;
    }

    double unresolvedAcceleration(double growthScale) {
        return calibration == null ? 0 : growthScale * Math.max(MIN_UNRESOLVED_ACCEL, 4 * calibration.noise);
    }

    double residualAcceleration() { return residual; }
    double restNoise() { return Math.max(SLOW_FLOOR,calibration.noise); }

    String state() {
        if (holding()) return "initial_rest_assumed";
        return releaseReason == null ? "unavailable" : releaseReason;
    }

    void clear() {
        residual = 0;
        calibration = null;
        origin = released = 0;
        releaseReason = null;
        pending.clear();
    }

    private static boolean samePose(float[] reference, float[] orientation) {
        if (reference == null || orientation == null || orientation.length != 9) return false;
        double trace = 0;
        for (int i = 0; i < reference.length; i++) trace += (double) reference[i] * orientation[i];
        return trace >= MIN_POSE_TRACE;
    }
}

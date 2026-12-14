package org.locationbridge.source;

public final class InertialPositionAidTest {
    private static final long SECOND = Selector.SECOND;
    private static final long START = 100 * SECOND;
    private static final long UTC = 1_700_000_000_000L;
    private static final double SPEED = 10;
    private static final double EAST_DRIFT = 0.12;
    private static final double NORTH_DRIFT = 0.04;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static Selector.Fix fix(String source, long elapsed, double east, double accuracy, boolean mock) {
        double[] point = DeadReckoning.offset(0, 0, east, 0);
        return new Selector.Fix(source, point[0], point[1], accuracy, elapsed, mock,
                UTC + (elapsed - START) / 1_000_000L, elapsed);
    }

    private static void observe(DeadReckoning ins, Selector.Fix fix, long now) {
        ins.observeReference(fix, Double.NaN, Double.NaN, Double.NaN, Double.NaN, now);
    }

    private static final class Replay {
        final DeadReckoning ins = new DeadReckoning();
        long time = START;

        Replay() {
            check(ins.anchor(fix("gps", START, 0, 5, false), SPEED, .5, 90, 0, START), "initial GNSS");
        }

        void advance(int seconds) {
            advanceTo(START + seconds * SECOND);
        }

        void advanceTo(long elapsed) {
            while (time < elapsed) {
                time += SECOND / 10;
                check(ins.acceleration(time, EAST_DRIFT, NORTH_DRIFT, time), "continuous IMU");
            }
        }

        double trueEast() {
            return SPEED * (time - START) / SECOND;
        }

        DeadReckoning.Prediction prediction() {
            DeadReckoning.Prediction prediction = ins.predict(time);
            check(prediction != null, "INS prediction at " + time);
            return prediction;
        }
    }

    private static double error(DeadReckoning.Prediction prediction, Selector.Fix reference) {
        return Selector.distanceMeters(prediction.latitude, prediction.longitude, reference.latitude, reference.longitude);
    }

    private static void checkNoAid(DeadReckoning.Prediction prediction, String message) {
        check(prediction.positionAidElapsed == 0 && prediction.positionAidSource == null, message);
    }

    private static void correctsDrift(String source, double accuracy) {
        Replay aided = new Replay();
        Replay delayed = new Replay();
        Replay unaided = new Replay();
        for (int seconds = 11; seconds <= 16; seconds++) {
            aided.advance(seconds);
            Selector.Fix reference = fix(source, aided.time, aided.trueEast(), accuracy, false);
            observe(aided.ins, reference, aided.time);
            delayed.advanceTo(aided.time + SECOND / 5);
            observe(delayed.ins, reference, delayed.time);
            if (seconds == 11) {
                for (int repeat = 0; repeat < 5; repeat++) observe(aided.ins, reference, aided.time);
                checkNoAid(aided.prediction(), "duplicates of one " + source + " fix cannot correct INS");
            }
        }
        aided.advanceTo(delayed.time);
        unaided.advanceTo(delayed.time);
        Selector.Fix truth = fix(source, aided.time, aided.trueEast(), accuracy, false);
        DeadReckoning.Prediction corrected = aided.prediction();
        DeadReckoning.Prediction baseline = unaided.prediction();
        check(error(corrected, truth) + .5 < error(baseline, truth), source + " reduces horizontal drift");
        check(Math.abs(corrected.latitude) < Math.abs(baseline.latitude), source + " corrects the northward bias");
        check(source.equals(corrected.positionAidSource) && corrected.positionAidElapsed > START + 11 * SECOND
                && corrected.positionAidElapsed <= aided.time, "correction records the " + source + " observation");
        DeadReckoning.Prediction afterDelay = delayed.prediction();
        check(afterDelay.positionAidElapsed == corrected.positionAidElapsed
                && Selector.distanceMeters(afterDelay.latitude, afterDelay.longitude, corrected.latitude, corrected.longitude) < .05,
                "delayed " + source + " callbacks correct at the measurement time");
        check(corrected.speedMetersPerSecond == baseline.speedMetersPerSecond
                && corrected.bearingDegrees == baseline.bearingDegrees && corrected.velocityAidElapsed == 0,
                source + " position aid preserves inertial motion");
        check(corrected.anchorElapsed == START && aided.ins.lastAnchorNanos() == START
                && corrected.predictionAgeMillis == 16_200 && corrected.timestampMillis == baseline.timestampMillis,
                source + " position aid preserves the GNSS time");
        check(corrected.uncertaintyMeters == baseline.uncertaintyMeters,
                source + " position aid preserves accumulated model uncertainty");

        long oldTime = START + 16 * SECOND - SECOND / 10;
        observe(aided.ins, fix(source, oldTime, 15.9 * SPEED - 5, accuracy, false), aided.time);
        check(aided.prediction().longitude == corrected.longitude
                && aided.prediction().positionAidElapsed == corrected.positionAidElapsed,
                "an out-of-order " + source + " fix cannot rewrite position");

        aided.advance(17);
        DeadReckoning.Prediction beforeOutlier = aided.prediction();
        observe(aided.ins, fix(source, aided.time, aided.trueEast() + 110, accuracy, false), aided.time);
        DeadReckoning.Prediction afterOutlier = aided.prediction();
        check(afterOutlier.longitude == beforeOutlier.longitude && afterOutlier.latitude == beforeOutlier.latitude
                && afterOutlier.positionAidElapsed == beforeOutlier.positionAidElapsed,
                "a large " + source + " outlier cannot shift an already aided solution");

        if ("fused".equals(source)) {
            Selector.Fix gps = fix("gps", aided.time, aided.trueEast(), 4, false);
            check(aided.ins.anchor(gps, SPEED, .5, 90, 0, aided.time), "GNSS reacquires");
            DeadReckoning.Prediction realigned = aided.ins.estimate(aided.time);
            check(realigned.longitude == gps.longitude && realigned.latitude == gps.latitude
                    && realigned.anchorElapsed == gps.elapsed, "new GNSS replaces the aided position");
            checkNoAid(realigned, "new GNSS clears position aid metadata");
        }
    }

    private static void staleEvidenceExpires() {
        Replay replay = new Replay();
        for (int seconds : new int[]{11, 12, 17}) {
            replay.advance(seconds);
            observe(replay.ins, fix("fused", replay.time, replay.trueEast(), 3, false), replay.time);
            checkNoAid(replay.prediction(), "observations separated by a stream gap cannot corroborate aid");
        }
        for (int seconds = 18; seconds <= 22; seconds++) {
            replay.advance(seconds);
            observe(replay.ins, fix("fused", replay.time, replay.trueEast(), 3, false), replay.time);
        }
        check("fused".equals(replay.prediction().positionAidSource), "fresh evidence after a gap can still correct drift");
    }

    private static void waitsForSensorFrame() {
        Replay early = new Replay();
        Replay late = new Replay();
        Replay withdrawn = new Replay();
        Replay[] replays = {early, late, withdrawn};
        for (int seconds = 11; seconds <= 12; seconds++) {
            for (Replay replay : replays) {
                replay.advance(seconds);
                observe(replay.ins, fix("fused", replay.time, replay.trueEast(), 3, false), replay.time);
            }
        }
        for (Replay replay : replays) replay.advance(13);
        long measuredAt = early.time + SECOND / 20;
        long frameTime = early.time + SECOND / 10;
        Selector.Fix reference = fix("fused", measuredAt, SPEED * (measuredAt - START) / SECOND, 3, false);
        observe(early.ins, reference, measuredAt);
        observe(withdrawn.ins, reference, measuredAt);
        checkNoAid(early.ins.predict(measuredAt), "position aid waits for the IMU to reach the measurement time");
        withdrawn.ins.forgetReference("fused");
        for (Replay replay : replays) replay.advanceTo(frameTime);
        observe(late.ins, reference, frameTime);
        DeadReckoning.Prediction queued = early.prediction();
        DeadReckoning.Prediction interpolated = late.prediction();
        check(queued.positionAidElapsed == measuredAt && interpolated.positionAidElapsed == measuredAt,
                "both callback orders retain the interpolated measurement time");
        check(Selector.distanceMeters(queued.latitude, queued.longitude, interpolated.latitude, interpolated.longitude) < .05,
                "both callback orders give the same position correction");
        checkNoAid(withdrawn.prediction(), "withdrawing the provider clears its pending observation");
        withdrawn.advance(14);
        observe(withdrawn.ins, fix("fused", withdrawn.time, withdrawn.trueEast(), 3, false), withdrawn.time);
        checkNoAid(withdrawn.prediction(), "withdrawing the provider also clears its corroboration history");
    }

    private static void preservesSpeedDisagreement() {
        Replay replay = new Replay();
        Replay unaided = new Replay();
        for (int seconds : new int[]{10, 40, 70}) {
            replay.advance(seconds);
            observe(replay.ins, fix("network", replay.time, seconds / 30, 40, false), replay.time);
        }
        check("disagree".equals(replay.prediction().speedCheck), "network position history establishes a speed disagreement");
        for (int seconds = 71; seconds <= 76; seconds++) {
            replay.advance(seconds);
            unaided.advance(seconds);
            DeadReckoning.Prediction baseline = unaided.prediction();
            double[] nearby = DeadReckoning.offset(baseline.latitude, baseline.longitude, -12, 0);
            Selector.Fix reference = new Selector.Fix("fused", nearby[0], nearby[1], 3, replay.time, false,
                    baseline.timestampMillis, replay.time);
            observe(replay.ins, reference, replay.time);
        }
        DeadReckoning.Prediction corrected = replay.prediction();
        check("fused".equals(corrected.positionAidSource) && "disagree".equals(corrected.speedCheck)
                && corrected.velocityAidElapsed == 0, "position aid preserves an existing velocity disagreement");
    }

    private static void rejectsUntrustedReferences() {
        DeadReckoning uninitialized = new DeadReckoning();
        Replay replay = new Replay();
        Replay unaided = new Replay();
        for (int seconds = 11; seconds <= 16; seconds++) {
            replay.advance(seconds);
            long now = replay.time;
            double east = replay.trueEast();
            observe(uninitialized, fix("fused", now, east, 3, false), now);
            observe(uninitialized, fix("network", now, east, 8, false), now);
            check(uninitialized.estimate(now) == null && uninitialized.lastAnchorNanos() == 0,
                    "fused and network cannot initialize INS");

            observe(replay.ins, fix("fused", now, east, 3, true), now);
            observe(replay.ins, fix("fused", now - 3 * SECOND, east - 3 * SPEED, 3, false), now);
            observe(replay.ins, fix("fused", now + SECOND, east + SPEED, 3, false), now);
            observe(replay.ins, fix("network", now, east, 500, false), now);
            checkNoAid(replay.prediction(), "invalid, stale and coarse references cannot build position aid");
        }
        unaided.advance(16);
        check(replay.prediction().longitude == unaided.prediction().longitude,
                "untrusted observations leave propagated position intact");
    }

    public static void main(String[] args) {
        correctsDrift("fused", 3);
        correctsDrift("network", 8);
        staleEvidenceExpires();
        waitsForSensorFrame();
        preservesSpeedDisagreement();
        rejectsUntrustedReferences();
        System.out.println("InertialPositionAid tests passed");
    }
}

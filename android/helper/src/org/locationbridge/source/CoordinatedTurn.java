package org.locationbridge.source;

import java.util.ArrayDeque;

/**
 * Detect a sustained banked rotation when the phone's gravity estimate has
 * absorbed the lateral acceleration. A yawing handset alone is not evidence.
 * All inputs are in the local level frame, in radians/s and m/s².
 */
final class CoordinatedTurn {
    private static final long WINDOW = 3 * Selector.SECOND;
    private static final long MAX_GAP = 125_000_000L;
    private static final double MAX_YAW_NOISE = Math.toRadians(1.5);
    private static final double MIN_RATE = Math.toRadians(.4), MAX_RATE = Math.toRadians(3.5);

    private static final class Sample {
        final long time;
        final double yaw, east, north, acceleration;
        Sample(long time, double yaw, double east, double north, double acceleration) {
            this.time=time; this.yaw=yaw; this.east=east; this.north=north; this.acceleration=acceleration;
        }
    }

    static final class Evidence {
        final double rate, horizontal;
        Evidence(double rate, double horizontal) {
            this.rate=rate; this.horizontal=horizontal;
        }

        double rateAt(double speed,double previousRate) {
            double lateral = speed * Math.abs(rate);
            if (speed < 45 || lateral < .65 || lateral > 8) return 0;
            // A banked rotation has a component in the inferred horizontal plane.
            // Use a broad consistency band, not an absolute magnetic heading.
            double ratio = horizontal / Math.abs(rate);
            double expected = lateral / 9.80665;
            // During roll-out the roll component can temporarily dominate.
            // A new turn still needs a stable, tilted axis to begin.
            boolean continuing=previousRate*rate>0;
            if (ratio < Math.max(.08, .25*expected)
                    || ratio > (continuing?2.5:.55+1.5*expected)) return 0;
            // Estimate the signed magnitude of a tilted rotation axis. Limit
            // the correction so roll/pitch during entry cannot dominate it.
            double tilt=Math.min(.5,Math.min(ratio,expected));
            double corrected=rate*Math.hypot(1,tilt);
            return Math.abs(corrected)<=MAX_RATE && speed*Math.abs(corrected)<=8 ? corrected : 0;
        }
    }

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private Evidence confirmed;

    void reset() {
        samples.clear();
        confirmed=null;
    }

    Evidence observe(long time, double yaw, double east, double north, double acceleration, double spin) {
        Sample last = samples.peekLast();
        if (last!=null && (time<=last.time || time-last.time>MAX_GAP)) reset();
        if (!(acceleration>=0 && acceleration<=1.5) || spin>Math.toRadians(20)) {
            reset();
            return null;
        }
        // Gyro and acceleration callbacks are asynchronous. A gap cannot build evidence.
        if (!Double.isFinite(yaw) || !Double.isFinite(east) || !Double.isFinite(north)
                || !(spin>=0)) return confirmed;
        samples.addLast(new Sample(time,yaw,east,north,acceleration));
        while (samples.size()>768 || time-samples.getFirst().time>WINDOW) samples.removeFirst();
        confirmed=null;
        if (time-samples.getFirst().time<WINDOW-MAX_GAP) return null;

        double z=0, zz=0, e=0, n=0, a=0, first=0;
        long start=samples.getFirst().time, previous=start;
        for (Sample s : samples) {
            double dt=(s.time-previous)/(double)(time-start);
            double remaining=.5-(previous-start)/(double)(time-start);
            if (remaining>0) first+=s.yaw*Math.min(dt,remaining);
            previous=s.time;
            z+=s.yaw*dt; zz+=s.yaw*s.yaw*dt;
            e+=s.east*dt; n+=s.north*dt; a+=s.acceleration*dt;
        }
        // Both halves must turn the same way. A brief twist followed by rest
        // can otherwise have the same three-second mean as a sustained turn.
        double noiseLimit=Math.min(MAX_YAW_NOISE,Math.abs(z)+Math.toRadians(.15));
        if (Math.abs(z)<MIN_RATE || Math.abs(z)>MAX_RATE || Math.abs(2*first-z)>.65*Math.abs(z)
                || zz-z*z>noiseLimit*noiseLimit
                || a>.5) return null;
        confirmed=new Evidence(z,Math.hypot(e,n));
        return confirmed;
    }
}

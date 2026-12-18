package org.locationbridge.source;

import java.util.ArrayDeque;

/**
 * Detect sustained banked rotation when the phone's gravity estimate has
 * absorbed some or all of the lateral acceleration.
 * All inputs are in the local level frame, in radians/s and m/s².
 */
final class CoordinatedTurn {
    private static final long WINDOW = 3 * Selector.SECOND;
    private static final long RATE_WINDOW = 500_000_000L;
    private static final long MAX_GAP = 125_000_000L;
    private static final double MAX_YAW_NOISE = Math.toRadians(1.5);
    private static final double MIN_RATE = Math.toRadians(.18), MAX_RATE = Math.toRadians(3.5);
    private static final double GRAVITY = 9.80665;

    private static final class Sample {
        final long time;
        final double yaw, east, north;
        Sample(long time, double yaw, double east, double north) {
            this.time=time; this.yaw=yaw; this.east=east; this.north=north;
        }
    }

    static final class Evidence {
        final double rate, horizontal, stableRate, stableHorizontal;
        Evidence(double rate, double horizontal, double stableRate, double stableHorizontal) {
            this.rate=rate; this.horizontal=horizontal; this.stableRate=stableRate; this.stableHorizontal=stableHorizontal;
        }

        boolean sustained() { return stableRate*rate>0; }

        double rateAt(double speed,double observedLateral,double previousRate,boolean gpsSupport) {
            if (speed<45 || speed*Math.abs(rate)>8) return 0;
            double ratio=horizontal/Math.abs(rate);
            double expected=speed*Math.abs(rate)/GRAVITY;
            boolean continuing=previousRate*rate>0 && sustained() && ratio>=Math.max(.035,.35*expected);
            if (!gpsSupport && !continuing) {
                if (!sustained()) return 0;
                double stableRatio=stableHorizontal/Math.abs(stableRate);
                double stableExpected=speed*Math.abs(stableRate)/GRAVITY;
                // Lateral force tilts the apparent vertical by an amount that
                // scales with speed and turn rate, even in shallow banks.
                if (stableRatio<Math.max(.035,.35*stableExpected) || stableRatio>.55+1.5*stableExpected) return 0;
            }
            // Bound the tilt correction during changes in bank. The smoothed
            // current yaw follows roll-in and roll-out without the long-window lag.
            double tilt=Math.min(.5,Math.min(ratio,expected));
            double corrected=rate*Math.hypot(1,tilt);
            double lateral=speed*Math.abs(corrected);
            double agreeingAcceleration=Math.copySign(1,corrected)*observedLateral;
            if (Math.abs(corrected)>MAX_RATE || lateral>8 || agreeingAcceleration<-.25
                    || agreeingAcceleration>=.85*lateral) return 0;
            return corrected;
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
        if (!(acceleration>=0 && acceleration<=8) || spin>Math.toRadians(20)) {
            reset();
            return null;
        }
        // Gyro and acceleration callbacks are asynchronous. A gap cannot build evidence.
        if (!Double.isFinite(yaw) || !Double.isFinite(east) || !Double.isFinite(north)
                || !(spin>=0)) return confirmed;
        samples.addLast(new Sample(time,yaw,east,north));
        while (samples.size()>768 || time-samples.getFirst().time>WINDOW) samples.removeFirst();
        confirmed=null;
        long start=samples.getFirst().time, span=time-start;
        if (span<RATE_WINDOW) return null;

        double z=0, zz=0, e=0, n=0, first=0;
        double recent=0, recentSquare=0, recentEast=0, recentNorth=0;
        long previous=start;
        for (Sample s : samples) {
            double dt=(s.time-previous)/(double)span;
            first+=s.yaw*Math.max(0,Math.min(s.time,start+span/2)-previous)/span;
            double recentWeight=Math.max(0,s.time-Math.max(previous,time-RATE_WINDOW))/(double)RATE_WINDOW;
            previous=s.time;
            z+=s.yaw*dt; zz+=s.yaw*s.yaw*dt;
            e+=s.east*dt; n+=s.north*dt;
            recent+=s.yaw*recentWeight; recentSquare+=s.yaw*s.yaw*recentWeight;
            recentEast+=s.east*recentWeight; recentNorth+=s.north*recentWeight;
        }
        // Both halves must turn the same way. A brief twist followed by rest
        // can otherwise have the same three-second mean as a sustained turn.
        double noiseLimit=Math.min(MAX_YAW_NOISE,Math.abs(z)+Math.toRadians(.15));
        boolean stable=span>=WINDOW-MAX_GAP && Math.abs(z)>=MIN_RATE && Math.abs(z)<=MAX_RATE
                && Math.abs(2*first-z)<=.65*Math.abs(z) && zz-z*z<=noiseLimit*noiseLimit;
        double recentNoiseLimit=Math.min(MAX_YAW_NOISE,.6*Math.abs(recent)+Math.toRadians(.12));
        if (Math.abs(recent)<MIN_RATE || Math.abs(recent)>MAX_RATE
                || recent*yaw<=0 || recentSquare-recent*recent>recentNoiseLimit*recentNoiseLimit) return null;
        confirmed=new Evidence(recent,Math.hypot(recentEast,recentNorth),stable?z:0,Math.hypot(e,n));
        return confirmed;
    }
}

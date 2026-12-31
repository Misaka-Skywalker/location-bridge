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
    private static final long MAX_PAIR_BRIDGE = 225_000_000L;
    private static final long MIN_SLOW_CALLBACK = 75_000_000L;
    private static final long MAX_SETTLING = 30 * Selector.SECOND;
    private static final double STRONG_TURN = Math.toRadians(1.0);
    private static final double HANDLING_SPIN = 2; // rad/s
    private static final double MAX_YAW_NOISE = Math.toRadians(1.5);
    private static final double MIN_RATE = Math.toRadians(.18), MAX_RATE = Math.toRadians(3.5);
    private static final double GRAVITY = 9.80665;

    private static final class Sample {
        final long time,evidenceStart;
        final double yaw, east, north;
        Sample(long time, long evidenceStart, double yaw, double east, double north) {
            this.evidenceStart=evidenceStart; this.time=time; this.yaw=yaw; this.east=east; this.north=north;
        }
    }

    static final class Evidence {
        final double rate, horizontal, stableRate, stableHorizontal, east, north, stableEast, stableNorth;
        final boolean settling;
        Evidence(double rate, double east, double north, double stableRate, double stableEast, double stableNorth,
                 boolean settling) {
            this.settling=settling;
            this.rate=rate;
            this.east=east;
            this.north=north;
            this.horizontal=Math.hypot(east,north);
            this.stableRate=stableRate;
            this.stableEast=stableEast;
            this.stableNorth=stableNorth;
            this.stableHorizontal=Math.hypot(stableEast,stableNorth);
        }

        boolean sustained() { return stableRate*rate>0; }

        // On very shallow turns the projected horizontal rate is comparable
        // to gyro noise. A past conflict alone cannot veto those observations.
        boolean resolvedBank(double speed) {
            return speed*stableRate*stableRate/GRAVITY>=Math.toRadians(.08);
        }

        boolean opposesBankDirection(double ve,double vn,double speed) {
            if (!sustained() || horizontal<1e-6 || stableHorizontal<1e-6) return false;
            double recentSide=(east*vn-north*ve)/(speed*horizontal);
            double stableSide=(stableEast*vn-stableNorth*ve)/(speed*stableHorizontal);
            // With apparent vertical tilted by a coordinated bank, horizontal angular
            // velocity lies toward track right in either turn direction. Weak evidence
            // stays usable; require opposition in both windows.
            return recentSide<-.15 && stableSide<-.15;
        }

        double rateAt(double speed,double observedLateral,double previousRate,boolean gpsSupport) {
            if (speed<45 || speed*Math.abs(rate)>8) return 0;
            if (settling && !gpsSupport && Math.abs(stableRate)<STRONG_TURN) return 0;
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
    private long lastHandling,lastCallback;
    private int missingPairs;

    void reset() {
        lastHandling=lastCallback=0;
        clearWindow();
    }

    private void clearWindow() {
        samples.clear();
        missingPairs=0;
        confirmed=null;
    }

    private static boolean slowInterval(long nanos) {
        return nanos>=MIN_SLOW_CALLBACK && nanos<=MAX_GAP;
    }

    Evidence observe(long time, double yaw, double east, double north, double acceleration, double spin) {
        if (lastCallback!=0 && time<=lastCallback) reset();
        long previousCallback=lastCallback;
        lastCallback=time;
        if (Double.isFinite(spin) && spin>=HANDLING_SPIN) lastHandling=time;
        if (!(acceleration>=0 && acceleration<=8) || spin>Math.toRadians(20)) {
            clearWindow();
            return null;
        }
        Sample last=samples.peekLast();
        boolean valid=Double.isFinite(yaw) && Double.isFinite(east) && Double.isFinite(north)
                && Double.isFinite(spin) && spin>=0;
        long evidenceStart=last==null?time:last.time;
        if (last!=null && time-last.time>MAX_GAP) {
            // At 10 Hz a single unpaired callback can put fresh observations
            // 200 ms apart. Only bridge a strong turn with matching direction.
            if (valid && missingPairs==1 && slowInterval(previousCallback-last.time)
                    && slowInterval(time-previousCallback) && time-last.time<=MAX_PAIR_BRIDGE
                    && Math.min(Math.abs(yaw),Math.abs(last.yaw))>=STRONG_TURN && yaw*last.yaw>0) {
                evidenceStart=previousCallback;
            } else {
                clearWindow();
                evidenceStart=time;
            }
        }
        if (!valid) {
            missingPairs=Math.min(2,missingPairs+1);
            return confirmed;
        }
        missingPairs=0;
        samples.addLast(new Sample(time,evidenceStart,yaw,east,north));
        while (samples.size()>768 || time-samples.getFirst().time>WINDOW) samples.removeFirst();
        confirmed=null;
        long start=samples.getFirst().time, span=time-start;
        if (span<RATE_WINDOW) return null;

        double z=0, zz=0, e=0, n=0, first=0;
        double recent=0, recentSquare=0, recentEast=0, recentNorth=0;
        long previous=start;
        double support=0,firstSupport=0,recentSupport=0;
        boolean sparse=false;
        for (Sample s : samples) {
            long left=Math.max(previous,s.evidenceStart);
            sparse|=left>previous;
            double dt=(s.time-left)/(double)span;
            support+=dt;
            long firstDuration=Math.max(0,Math.min(s.time,start+span/2)-left);
            firstSupport+=firstDuration/(double)span;
            first+=s.yaw*firstDuration/span;
            double recentWeight=Math.max(0,s.time-Math.max(left,time-RATE_WINDOW))/(double)RATE_WINDOW;
            recentSupport+=recentWeight;
            previous=s.time;
            z+=s.yaw*dt; zz+=s.yaw*s.yaw*dt;
            e+=s.east*dt; n+=s.north*dt;
            recent+=s.yaw*recentWeight; recentSquare+=s.yaw*s.yaw*recentWeight;
            recentEast+=s.east*recentWeight; recentNorth+=s.north*recentWeight;
        }
        boolean fullWindow=span>=WINDOW-MAX_GAP;
        double halfDifference=Math.abs(2*first-z);
        if (sparse) {
            // Use observed weight only. A bridge contributes no gyro evidence
            // for the missing part, and both halves still need coverage.
            if (recentSupport<.55) return null;
            fullWindow=span>=WINDOW-MAX_PAIR_BRIDGE && support>=.65
                    && Math.min(firstSupport,support-firstSupport)>=.25;
            if (fullWindow) {
                halfDifference=.5*Math.abs(first/firstSupport-(z-first)/(support-firstSupport));
            }
            z/=support; zz/=support; e/=support; n/=support;
            recent/=recentSupport; recentSquare/=recentSupport;
            recentEast/=recentSupport; recentNorth/=recentSupport;
        }
        // A large handset rotation can leave a slow residual yaw. Wait for a
        // quiet window on all axes, with a timeout for continuous motion.
        if (lastHandling!=0 && (time-lastHandling>=MAX_SETTLING
                || fullWindow && Math.abs(z)<Math.toRadians(.15)
                && Math.hypot(e,n)<Math.toRadians(.3))) lastHandling=0;
        // Both halves must turn the same way. A brief twist followed by rest
        // can otherwise have the same three-second mean as a sustained turn.
        double noiseLimit=Math.min(MAX_YAW_NOISE,Math.abs(z)+Math.toRadians(.15));
        boolean stable=fullWindow && Math.abs(z)>=MIN_RATE && Math.abs(z)<=MAX_RATE
                && halfDifference<=.65*Math.abs(z) && zz-z*z<=noiseLimit*noiseLimit;
        double recentNoiseLimit=Math.min(MAX_YAW_NOISE,.6*Math.abs(recent)+Math.toRadians(.12));
        if (Math.abs(recent)<MIN_RATE || Math.abs(recent)>MAX_RATE
                || recent*yaw<=0 || recentSquare-recent*recent>recentNoiseLimit*recentNoiseLimit) return null;
        confirmed=new Evidence(recent,recentEast,recentNorth,stable?z:0,e,n,lastHandling!=0);
        return confirmed;
    }
}

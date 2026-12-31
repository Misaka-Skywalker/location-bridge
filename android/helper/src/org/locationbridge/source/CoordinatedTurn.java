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
        final float[] rotation;
        Sample(long time, long evidenceStart, double yaw, double east, double north, float[] rotation) {
            this.evidenceStart=evidenceStart; this.time=time; this.rotation=rotation; this.yaw=yaw; this.east=east; this.north=north;
        }
    }

    static final class Evidence {
        final double rate, horizontal, stableRate, stableHorizontal, east, north, stableEast, stableNorth;
        final boolean settling,headingAgrees;
        final long observedAt;
        private final double headingCorrection;
        private final boolean continuationOnly;
        Evidence(double rate,double east,double north,double stableRate,double stableEast,double stableNorth,boolean settling) {
            this(rate,east,north,stableRate,stableEast,stableNorth,settling,false,0);
        }
        Evidence(double rate, double east, double north, double stableRate, double stableEast, double stableNorth,
                 boolean settling,boolean headingAgrees,long observedAt) {
            this(rate,east,north,stableRate,stableEast,stableNorth,settling,headingAgrees,observedAt,0,false);
        }
        private Evidence(double rate,double east,double north,double stableRate,double stableEast,double stableNorth,
                         boolean settling,boolean headingAgrees,long observedAt,double headingCorrection,
                         boolean continuationOnly) {
            this.continuationOnly=continuationOnly;
            this.headingCorrection=headingCorrection;
            this.settling=settling; this.headingAgrees=headingAgrees; this.observedAt=observedAt;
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

        boolean bankMatches(double speed) {
            if (!sustained()) return false;
            double ratio=stableHorizontal/Math.abs(stableRate);
            double expected=speed*Math.abs(stableRate)/GRAVITY;
            return ratio>=Math.max(.035,.35*expected) && ratio<=.55+1.5*expected;
        }

        double rateAt(double speed,double observedLateral,double previousRate,boolean gpsSupport) {
            return rateAt(speed,observedLateral,previousRate,gpsSupport,false);
        }

        double rateAt(double speed,double observedLateral,double previousRate,boolean gpsSupport,
                      boolean continuingCorroboration) {
            if (continuationOnly && previousRate*rate<=0) return 0;
            boolean firm=headingAgrees && !settling && Math.abs(stableRate)>=STRONG_TURN
                    && (bankMatches(speed) || continuingCorroboration);
            if (speed<45 || speed*Math.abs(rate)>(firm?11:8)) return 0;
            if (settling && !gpsSupport && Math.abs(stableRate)<STRONG_TURN) return 0;
            double ratio=horizontal/Math.abs(rate);
            double expected=speed*Math.abs(rate)/GRAVITY;
            boolean continuing=previousRate*rate>0 && sustained() && ratio>=Math.max(.035,.35*expected);
            // A short bridge of an already corroborated turn relaxes only the
            // lower tilt bound. Excessive tilt still cannot supply evidence.
            if (!gpsSupport && !continuing && !bankMatches(speed)) {
                if (!continuingCorroboration || !sustained()
                        || stableHorizontal/Math.abs(stableRate)>.55+1.5*speed*Math.abs(stableRate)/GRAVITY)
                    return 0;
            }
            // Bound the tilt correction during changes in bank. The smoothed
            // current yaw follows roll-in and roll-out without the long-window lag.
            double tilt=Math.min(.5,Math.min(ratio,expected));
            double corrected=rate*Math.hypot(1,tilt);
            // Speed can be overestimated after prolonged loss. Limit the
            // implied lateral force only when both rate and heading agree.
            if (firm) corrected=Math.copySign(Math.min(Math.abs(corrected),8/speed),corrected);
            double lateral=speed*Math.abs(corrected);
            double agreeingAcceleration=Math.copySign(1,corrected)*observedLateral;
            if (Math.abs(corrected)>MAX_RATE || (!firm && lateral>8) || agreeingAcceleration<-.25
                    || agreeingAcceleration>=.85*lateral) return 0;
            // Never use heading to pass a gyro, bank or lateral-force check.
            if (firm && !gpsSupport && headingCorrection!=0) {
                double limit=Math.min(MAX_RATE,8/speed);
                corrected=Math.copySign(Math.min(limit,Math.abs(corrected+headingCorrection)),corrected);
                if (agreeingAcceleration>=.85*speed*Math.abs(corrected)) return 0;
            }
            return corrected;
        }
    }

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private Evidence confirmed;
    private long lastHandling,lastCallback,lastUntrusted;
    private int missingPairs;

    void reset() {
        lastHandling=lastCallback=lastUntrusted=0;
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

    Evidence observe(long time,double yaw,double east,double north,double acceleration,double spin) {
        return observe(time,yaw,east,north,acceleration,spin,null);
    }

    private static double dotRows(float[] first,int a,float[] last,int b) {
        return (double)first[a]*last[b]+(double)first[a+1]*last[b+1]+(double)first[a+2]*last[b+2];
    }

    private static boolean relativePoseAgrees(Sample first,Sample last,double yawRate) {
        if (first.rotation==null || last.rotation==null) return false;
        return relativePoseAgrees(first.rotation,last.rotation,yawRate*(last.time-first.time)/Selector.SECOND,.6);
    }

    private static double relativeYaw(float[] a,float[] b) {
        // Compare relative yaw only. The unknown facing direction cancels.
        // Require the apparent vertical to have stayed nearly the same.
        if (a==null || b==null || a.length!=9 || b.length!=9 || dotRows(a,6,b,6)<Math.cos(Math.toRadians(6))) return Double.NaN;
        return Math.atan2(dotRows(a,3,b,0)-dotRows(a,0,b,3),
                dotRows(a,0,b,0)+dotRows(a,3,b,3));
    }

    static boolean relativePoseAgrees(float[] a,float[] b,double expected,double tolerance) {
        double delta=relativeYaw(a,b);
        return delta*expected>0 && Math.abs(delta)>=Math.toRadians(1.5)
                && Math.abs(delta-expected)<=Math.max(Math.toRadians(1),tolerance*Math.abs(expected));
    }

    // Use relative rotation, never the absolute phone heading. Both halves must
    // agree with projected yaw: a magnetic step can mimic a turn across one window.
    static double blendedYaw(float[] start,float[] middle,float[] end,long span,long split,double gyro,boolean known) {
        if (split<=0 || split>=span) return gyro;
        double a=relativeYaw(start,middle), b=relativeYaw(middle,end);
        double limit=.20*Math.abs(gyro);
        if (!(Math.abs(a*Selector.SECOND/split-gyro)<=limit
                && Math.abs(b*Selector.SECOND/(span-split)-gyro)<=limit)) return gyro;
        // The rotation vector also uses the gyro. Bound its influence, especially
        // when Android reports no heading error estimate.
        return gyro+(known?.4:.2)*((a+b)*Selector.SECOND/span-gyro);
    }

    Evidence observe(long time,double yaw,double east,double north,double acceleration,double spin,float[] pose) {
        return observe(time,yaw,east,north,acceleration,spin,pose,false);
    }

    Evidence observe(long time,double yaw,double east,double north,double acceleration,double spin,float[] pose,
                     boolean trustHeading) {
        return observe(time,yaw,east,north,acceleration,spin,pose,trustHeading,false);
    }

    Evidence observe(long time,double yaw,double east,double north,double acceleration,double spin,float[] pose,
                     boolean trustHeading,boolean fixedMount) {
        if (lastCallback!=0 && time<=lastCallback) reset();
        if (!trustHeading) lastUntrusted=time;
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
        samples.addLast(new Sample(time,evidenceStart,yaw,east,north,pose==null || pose.length!=9 ? null : pose.clone()));
        while (samples.size()>768 || time-samples.getFirst().time>WINDOW) samples.removeFirst();
        confirmed=null;
        long start=samples.getFirst().time, span=time-start;
        if (span<RATE_WINDOW) return null;

        double z=0, zz=0, e=0, n=0, first=0;
        double recent=0, recentSquare=0, recentEast=0, recentNorth=0;
        long previous=start;
        double support=0,firstSupport=0,recentSupport=0;
        boolean sparse=false;
        Sample middle=samples.getFirst();
        for (Sample s : samples) {
            if (s.time<=start+span/2) middle=s;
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
        boolean heading=stable && relativePoseAgrees(samples.getFirst(),samples.getLast(),z);
        // The relative orientation and gyroscope share sensors. Require
        // direction agreement across both windows before smoothing noisy yaw.
        if (heading && lastHandling==0 && Math.abs(z)>=STRONG_TURN && recent*z>0
                && Math.abs(recent-z)<.65*Math.abs(z) && Math.abs(recent)<MAX_RATE
                && Math.abs(yaw)<Math.toRadians(6)) {
            double stableYaw=start>lastUntrusted ? blendedYaw(samples.getFirst().rotation,middle.rotation,pose,span,
                    middle.time-start,z,true) : z;
            double mixed=recent+.7*(z-recent);
            confirmed=new Evidence(mixed,recentEast,recentNorth,z,e,n,false,true,time,.7*(stableYaw-z),false);
            return confirmed;
        }
        double recentNoiseLimit=Math.min(MAX_YAW_NOISE,.6*Math.abs(recent)+Math.toRadians(.12));
        boolean noisy=recent*yaw<=0 || recentSquare-recent*recent>recentNoiseLimit*recentNoiseLimit;
        if (Math.abs(recent)>MAX_RATE) return null;
        boolean shallow=Math.abs(recent)<MIN_RATE;
        if (noisy || shallow) {
            // Vibration can reverse one sample or briefly hide a shallow turn.
            // A sub-threshold half second may only continue an existing turn.
            if (!fixedMount || !stable || lastHandling!=0 || recent*z<=0
                    || Math.abs(recent-z)>=.5*Math.abs(z) || Math.abs(yaw)>=Math.toRadians(6)) return null;
            confirmed=new Evidence(z,e,n,z,e,n,false,heading,time,0,shallow);
            return confirmed;
        }
        confirmed=new Evidence(recent,recentEast,recentNorth,stable?z:0,e,n,lastHandling!=0,
                heading,time);
        return confirmed;
    }
}

package org.locationbridge.source;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Iterator;

/** Optional acceleration from raw specific force and a short-lived, gyro-propagated vertical. */
final class GyroLeveledAcceleration {
    private static final double GRAVITY=9.80665;
    private static final long MAX_RAW_AGE=40_000_000L, ALIGNMENT_TIME=500_000_000L, SUPPORT_TIME=150_000_000L;
    private static final long MAX_LEVEL_AGE=20*Selector.SECOND, MAX_RELEASE_AGE=3*Selector.SECOND;
    private static final double MAX_SPIN=Math.toRadians(15);
    private static final double MAX_TILT_DELTA=2*Math.sin(Math.toRadians(9));

    static final class Observation {
        final double east,north,magnitude;
        Observation(double east,double north,double magnitude) {
            this.east=east;this.north=north;this.magnitude=magnitude;
        }
    }

    private static final class Sample {
        final long time;
        final float[] values;
        final double norm;
        Sample(long time,float[] values) {
            this.time=time;this.values=Arrays.copyOf(values,3);
            norm=norm(values[0],values[1],values[2]);
        }
    }

    private final ArrayDeque<Sample> samples=new ArrayDeque<>();
    private float[] gyroPose, supportedPose;
    private double supportedDeclination;
    private Observation supportedForce;
    private long lastReference;

    void alignedAt(long time) { lastReference=time; }
    private Sample alignmentSample;
    private long lastTime,quietSince,alignedAt,supportSince,lastSupported,sparseAt;
    private double supportEast,supportNorth;

    void addRaw(long time,float[] values,double maximumRange) {
        Sample last=samples.peekLast();
        if (time<=0 || last!=null && time<=last.time || values==null || values.length<3
                || !Double.isFinite(maximumRange) || !(Math.abs(values[0])<maximumRange
                && Math.abs(values[1])<maximumRange && Math.abs(values[2])<maximumRange)) {
            clear();
            return;
        }
        samples.addLast(new Sample(time,values));
        if (last!=null && time-last.time>50_000_000L) sparseAt=time;
        if (samples.size()>8) samples.removeFirst();
    }

    Observation estimate(long time,double fusedEast,double fusedNorth,double fusedMagnitude,double declination,
                         MotionOrientationHistory orientations) {
        Sample raw=at(time);
        if (raw==null) {
            // Discard unmatched force, but preserve level until the next real
            // sample can check the intervening gyro coverage.
            if (lastTime==0 || time-lastTime>150_000_000L) resetLevel();
            return null;
        }
        if (raw.time==lastTime) {
            // A faster linear stream may sample the same confirmed force twice.
            // Never count it as new evidence or refresh alignment or release timers.
            if (supportedForce!=null && time>lastTime && time-alignedAt<=MAX_LEVEL_AGE
                    && !(sparseAt>0 && raw.time-sparseAt<=Selector.SECOND
                        && lastReference>0 && time-lastReference>MAX_LEVEL_AGE)
                    && declination==supportedDeclination && orientations.angularSpeedAt(time)<=MAX_SPIN
                    && agrees(supportedForce.east,supportedForce.north,fusedEast,fusedNorth)) {
                float[] pose=orientations.at(time);
                if (pose!=null && norm(pose[6]-supportedPose[6],pose[7]-supportedPose[7],pose[8]-supportedPose[8])<=.013
                        && norm(pose[0]-supportedPose[0],pose[1]-supportedPose[1],pose[2]-supportedPose[2])<=.013)
                    return supportedForce;
            }
            supportedForce=null;
            return null;
        }
        supportedForce=null;
        float[] fusedPose=orientations.at(raw.time);
        double spin=orientations.angularSpeedAt(raw.time);
        if (fusedPose==null || !(spin<=MAX_SPIN)) { resetLevel();return null; }
        float[] propagated=gyroPose==null?null:orientations.propagateLevel(gyroPose,lastTime,raw.time);
        if (propagated==null || alignedAt>0 && raw.time-alignedAt>MAX_LEVEL_AGE) resetLevel();
        gyroPose=alignedAt==0?fusedPose:propagated;
        lastTime=raw.time;

        // Re-align only when raw, vendor linear acceleration and the propagated
        // level all agree on a quiet sample. A sustained force cannot refresh it.
        double[] fusedRaw=MotionTransform.horizontal(fusedPose,raw.values,declination);
        boolean quiet=fusedMagnitude<=.2 && Math.abs(raw.norm-GRAVITY)<=.5
                && Math.hypot(fusedRaw[0],fusedRaw[1])<=.25;
        double tilt=norm(gyroPose[6]-fusedPose[6],gyroPose[7]-fusedPose[7],gyroPose[8]-fusedPose[8]);
        if (quiet && tilt<=.013 && spin<=Math.toRadians(8)) {
            if (quietSince==0) quietSince=raw.time;
            if (raw.time-quietSince>=ALIGNMENT_TIME) {
                alignedAt=raw.time;alignmentSample=raw;gyroPose=fusedPose;
            }
        } else quietSince=0;

        boolean release=lastSupported>0 && raw.time-lastSupported<=MAX_RELEASE_AGE;
        boolean changedForce=alignedAt>0 && changedForceDirection(raw);
        if (alignedAt==0 || tilt<.012 || tilt>MAX_TILT_DELTA || !changedForce && !release) {
            supportSince=0;return null;
        }
        // Keep the fused heading. Rebuild the horizontal plane perpendicular
        // to the gyro-propagated vertical, then project the measured force.
        double ux=gyroPose[6],uy=gyroPose[7],uz=gyroPose[8];
        double ex=fusedPose[4]*uz-fusedPose[5]*uy;
        double ey=fusedPose[5]*ux-fusedPose[3]*uz;
        double ez=fusedPose[3]*uy-fusedPose[4]*ux;
        double eastNorm=norm(ex,ey,ez);
        ex/=eastNorm;ey/=eastNorm;ez/=eastNorm;
        double x=raw.values[0],y=raw.values[1],z=raw.values[2];
        double east=ex*x+ey*y+ez*z;
        double north=(uy*ez-uz*ey)*x+(uz*ex-ux*ez)*y+(ux*ey-uy*ex)*z;
        double up=ux*x+uy*y+uz*z-GRAVITY;
        double angle=Math.toRadians(declination), c=Math.cos(angle), s=Math.sin(angle);
        double trueEast=east*c+north*s,trueNorth=-east*s+north*c;
        double horizontal=Math.hypot(trueEast,trueNorth), fused=Math.hypot(fusedEast,fusedNorth);
        // When raw force has returned to rest, vendor tilt can still report
        // an opposite acceleration. A release never prolongs its own deadline.
        if (release && Math.abs(raw.norm-alignmentSample.norm)<=.25 && Math.abs(up)<=.3
                && horizontal<=.2 && fused>=horizontal+.1) {
            supportSince=0;
            return new Observation(trueEast,trueNorth,Math.hypot(horizontal,up));
        }
        // Sporadic samples can maintain vertical, but a small residual on its
        // own cannot distinguish drift from a real change in specific force.
        boolean sparse=sparseAt>0 && raw.time-sparseAt<=Selector.SECOND;
        if ((sparse && (horizontal<.45 || lastReference>0 && time-lastReference>MAX_LEVEL_AGE))
                || !changedForce || !(Math.abs(up)<=1.5 && horizontal<=5)
                || !agrees(trueEast,trueNorth,fusedEast,fusedNorth)) {
            supportSince=0;return null;
        }
        if (supportSince==0 || supportEast*trueEast+supportNorth*trueNorth<.5*horizontal*Math.hypot(supportEast,supportNorth))
            supportSince=raw.time;
        supportEast=trueEast;supportNorth=trueNorth;
        if (raw.time-supportSince<SUPPORT_TIME) return null;
        lastSupported=raw.time;
        supportedPose=fusedPose;
        supportedDeclination=declination;
        supportedForce=new Observation(trueEast,trueNorth,Math.hypot(horizontal,up));
        return supportedForce;
    }

    private static boolean agrees(double east,double north,double fusedEast,double fusedNorth) {
        double horizontal=Math.hypot(east,north), fused=Math.hypot(fusedEast,fusedNorth);
        return horizontal>=fused+.1 && (fused<=.35 || east*fusedEast+north*fusedNorth>=-.2*horizontal*fused);
    }

    private boolean changedForceDirection(Sample raw) {
        if (raw.norm<8 || raw.norm>12) return false;
        float[] previous=alignmentSample.values, next=raw.values;
        double scale=alignmentSample.norm/raw.norm;
        // An unchanged accelerometer direction cannot corroborate a change
        // inferred from accumulated gyroscope drift alone.
        return norm(previous[0]-next[0]*scale,previous[1]-next[1]*scale,previous[2]-next[2]*scale)>=.15;
    }

    double specificForceAt(long time) {
        Sample raw=at(time);
        return raw==null?Double.NaN:raw.norm;
    }

    private Sample at(long time) {
        for (Iterator<Sample> recent=samples.descendingIterator();recent.hasNext();) {
            Sample sample=recent.next();
            if (sample.time<=time) return time-sample.time<=MAX_RAW_AGE?sample:null;
        }
        return null;
    }

    private static double norm(double x,double y,double z) { return Math.hypot(Math.hypot(x,y),z); }

    private void resetLevel() {
        supportedForce=null; supportedPose=null;
        gyroPose=null;alignmentSample=null;lastTime=quietSince=alignedAt=supportSince=lastSupported=0;
    }

    void clear() { samples.clear();sparseAt=0;resetLevel(); }
}

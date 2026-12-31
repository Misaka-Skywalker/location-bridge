package org.locationbridge.source;

import java.util.ArrayDeque;

/** Short-lived horizontal residual for the same sensor backend and phone pose. */
final class InertialBias {
    private static final long SECOND=1_000_000_000L, WINDOW=5*SECOND, MAX_GPS_GAP=1_500_000_000L;
    private static final long MAX_SAMPLE_GAP=125_000_000L, MAX_BIAS_AGE=30*SECOND;
    private static final double MIN_ROTATION_TRACE=1+2*Math.cos(Math.toRadians(2));
    private static final int MAX_SAMPLES=1536;

    private static final class Sample {
        final long time;
        final double east,north;
        Sample(long time,double east,double north) {
            this.time=time; this.east=east; this.north=north;
        }
    }

    private final ArrayDeque<Sample> samples=new ArrayDeque<>();
    private Selector.Fix firstQuietFix, lastQuietFix;
    private float[] pose;
    private long lastSample, calibratedAt;
    private double eastBias,northBias;

    void observeSample(long time,double east,double north,double magnitude,double angularSpeed,float[] orientation) {
        sample(time,east,north,magnitude,angularSpeed,orientation,false);
    }
    void observeRawPose(long time,double angularSpeed,float[] orientation) {
        // Never fit a vendor residual to independent raw force. Retain its
        // existing calibration only while pose and timing remain valid.
        samples.clear();
        if (lastSample==0 || time<=lastSample || time-lastSample>MAX_SAMPLE_GAP || pose==null
                || orientation==null || orientation.length!=9 || !samePose(orientation)
                || !(angularSpeed>=0 && angularSpeed<=.08)) clear();
        else lastSample=time;
    }

    private void sample(long time,double east,double north,double magnitude,double angularSpeed,
                        float[] orientation,boolean beforePress) {
        if (time<=0 || time<=lastSample || !Double.isFinite(east) || !Double.isFinite(north)
                || orientation==null || orientation.length!=9 || !Double.isFinite(angularSpeed)
                || angularSpeed<0 || angularSpeed>.08 || !Double.isFinite(magnitude) || magnitude<0) {
            clear();
            return;
        }
        if (lastSample>0 && (time-lastSample>MAX_SAMPLE_GAP || !samePose(orientation))) clear();
        if (pose==null) pose=orientation.clone();
        lastSample=time;
        // Buffer samples only while a quiet GNSS window can still be completed.
        // Allow one reporting gap plus the maximum acceptable delivery delay.
        // Motion after calibration still uses a valid correction.
        if (magnitude>.12 || !beforePress && (lastQuietFix==null || time-lastQuietFix.elapsed>2*MAX_GPS_GAP)) {
            samples.clear();
            return;
        }
        samples.addLast(new Sample(time,east,north));
        while (samples.size()>MAX_SAMPLES || time-samples.peekFirst().time>WINDOW+MAX_GPS_GAP) samples.removeFirst();
    }

    private boolean samePose(float[] orientation) {
        // trace(R_initial^T R_now) = 1 + 2 cos(angle) for rotation matrices.
        double trace=0;
        for (int i=0;i<pose.length;i++) trace+=(double)pose[i]*orientation[i];
        return trace>=MIN_ROTATION_TRACE;
    }

    void observeAnchor(Selector.Fix fix,double speed,double speedAccuracy) {
        if (fix.accuracy>5 || speed>.2 || speed>2*speedAccuracy || speed+2*speedAccuracy>.75) {
            forgetStationarity();
            return;
        }
        if (firstQuietFix==null || fix.elapsed-lastQuietFix.elapsed>MAX_GPS_GAP
                || Selector.distanceMeters(firstQuietFix.latitude,firstQuietFix.longitude,fix.latitude,fix.longitude)
                        >firstQuietFix.accuracy+fix.accuracy) firstQuietFix=fix;
        lastQuietFix=fix;
        if (fix.elapsed-firstQuietFix.elapsed>=WINDOW) fit(fix.elapsed,WINDOW);
    }

    private void fit(long end,long window) {
        long start=end-window, middle=start+window/2, first=0,last=0;
        int count=0, firstHalfCount=0;
        double east=0,north=0,sumSquares=0,firstHalfEast=0,firstHalfNorth=0;
        for (Sample sample:samples) {
            if (sample.time<start) continue;
            if (sample.time>end) break;
            if (first==0) first=sample.time;
            last=sample.time;
            count++;
            east+=sample.east;
            north+=sample.north;
            sumSquares+=sample.east*sample.east+sample.north*sample.north;
            if (sample.time<=middle) {
                firstHalfCount++;
                firstHalfEast+=sample.east;
                firstHalfNorth+=sample.north;
            }
        }
        if (count<40 || first-start>MAX_SAMPLE_GAP || end-last>MAX_SAMPLE_GAP) return;
        double meanEast=east/count, meanNorth=north/count;
        double variance=Math.max(0,sumSquares/count-meanEast*meanEast-meanNorth*meanNorth);
        int secondHalfCount=count-firstHalfCount;
        double change=Math.hypot(firstHalfEast/firstHalfCount-(east-firstHalfEast)/secondHalfCount,
                firstHalfNorth/firstHalfCount-(north-firstHalfNorth)/secondHalfCount);
        double norm=Math.hypot(meanEast,meanNorth);
        // Reject vibration, a changing residual, and a mean too large to trust as bias.
        if (variance>.025*.025 || change>.012 || norm>.08) return;
        calibratedAt=end;
        boolean significant=norm>=Math.max(.012,4*Math.sqrt(variance/count));
        eastBias=significant?meanEast:0;
        northBias=significant?meanNorth:0;
    }

    double eastAt(long time) { return fresh(time)?eastBias:0; }
    double northAt(long time) { return fresh(time)?northBias:0; }
    private boolean fresh(long time) { return calibratedAt>0 && time>=calibratedAt && time-calibratedAt<=MAX_BIAS_AGE; }

    void forgetStationarity() {
        firstQuietFix=null;
        lastQuietFix=null;
        samples.clear();
    }

    void clear() {
        forgetStationarity();
        pose=null;
        lastSample=0;
        calibratedAt=0;
    }

    static final class Calibration {
        final double east,north;
        final float[] pose;
        private Calibration(double e,double n,float[] orientation) {
            east=e; north=n; pose=orientation.clone();
        }
    }

    // Use a dedicated buffer in magnetic coordinates, independent of the active navigation bias.
    void observeBeforeAlignment(long time,double east,double north,double magnitude,double spin,float[] orientation) {
        sample(time,east,north,magnitude,spin,orientation,true);
    }

    Calibration beforeAlignment(long now,double declination) {
        if (lastSample<=0 || now<lastSample || now-lastSample>MAX_SAMPLE_GAP || pose==null
                || !Double.isFinite(declination)) return null;
        calibratedAt=0;
        fit(lastSample,3*SECOND);
        if (calibratedAt!=lastSample) return null;
        double angle=Math.toRadians(declination), c=Math.cos(angle),s=Math.sin(angle);
        return new Calibration(eastBias*c+northBias*s,-eastBias*s+northBias*c,pose);
    }

    void seed(Calibration calibration,long now) {
        clear();
        eastBias=calibration.east;
        northBias=calibration.north;
        pose=calibration.pose.clone();
        lastSample=calibratedAt=now;
    }
}

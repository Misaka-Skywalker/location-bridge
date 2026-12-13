package org.locationbridge.source;

import java.util.Random;

public final class InertialBiasTest {
    private static final long SECOND=1_000_000_000L, START=100*SECOND, STEP=SECOND/20;
    private static final float[] LEVEL={1,0,0,0,1,0,0,0,1};
    private static final float[] TURN={0,-1,0,1,0,0,0,0,1};
    private static final long OUTAGE=START+6*SECOND;

    private enum Replay {
        CALIBRATED, UNSUPPORTED_BACKEND, START_MOVING, WEAK_FIXES, MOVING_FIXES, MISSING_GYRO,
        TURN_DURING_LEARNING, TURN_AFTER_LOSS, GPS_GAP, DELAYED_FIX, BIAS_SHIFT
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void anchor(DeadReckoning ins, long time, double speed, double fixAccuracy) {
        anchor(ins,time,speed,fixAccuracy,time);
    }

    private static void anchor(DeadReckoning ins, long time, double speed, double fixAccuracy,long now) {
        Selector.Fix gps=new Selector.Fix("gps",0,0,fixAccuracy,time,false,1_700_000_000_000L,time);
        check(ins.anchor(gps,speed,.1,90,1,now),"valid GPS anchor");
    }

    private static void sample(DeadReckoning ins,long time,double deviceX,float[] transform,float[] calibrationPose,
                               double gyro) {
        double[] horizontal=MotionTransform.horizontal(transform,new float[]{(float)deviceX,0,0},0);
        check(ins.acceleration(time,horizontal[0],horizontal[1],Math.abs(deviceX),gyro,calibrationPose,time),
                "valid acceleration");
    }

    private static double east(DeadReckoning.Prediction estimate) {
        return Math.toRadians(estimate.longitude)*6_378_137;
    }

    private static DeadReckoning.Prediction run(double bias,Replay replay) {
        DeadReckoning ins=new DeadReckoning();
        Random noise=new Random(420267);
        double anchorSpeed=replay==Replay.MOVING_FIXES?4:0;
        double fixAccuracy=replay==Replay.WEAK_FIXES?9:3;
        double gyro=replay==Replay.MISSING_GYRO?Double.NaN:0;
        anchor(ins,START,anchorSpeed,fixAccuracy);
        for (long time=START+STEP;time<=OUTAGE+10*SECOND;time+=STEP) {
            boolean loss=replay==Replay.GPS_GAP && time==START+3*SECOND;
            boolean delay=replay==Replay.DELAYED_FIX && time==OUTAGE;
            if (time<=OUTAGE && time%SECOND==0 && !loss && !delay) anchor(ins,time,anchorSpeed,fixAccuracy);
            double physical=replay==Replay.START_MOVING && time>OUTAGE && time<=OUTAGE+2*SECOND ? 2 : 0;
            double shift=replay==Replay.BIAS_SHIFT && time>OUTAGE+5*SECOND ? .02 : 0;
            boolean turned=replay==Replay.TURN_AFTER_LOSS && time>OUTAGE
                    || replay==Replay.TURN_DURING_LEARNING && time<START+3*SECOND;
            float[] transform=turned?TURN:LEVEL;
            float[] calibrationPose=replay==Replay.UNSUPPORTED_BACKEND?null:transform;
            sample(ins,time,bias+physical+shift+.004*noise.nextGaussian(),transform,calibrationPose,gyro);
            if (replay==Replay.DELAYED_FIX && time==OUTAGE+3*STEP) anchor(ins,OUTAGE,anchorSpeed,fixAccuracy,time);
        }
        DeadReckoning.Prediction result=ins.predict(OUTAGE+10*SECOND);
        check(result!=null && result.anchorElapsed==OUTAGE,"outage continues from latest GPS");
        return result;
    }

    private static void replay() {
        var raw=run(.025,Replay.UNSUPPORTED_BACKEND);
        var calibrated=run(.025,Replay.CALIBRATED);
        var delayed=run(.025,Replay.DELAYED_FIX);
        var noise=run(0,Replay.UNSUPPORTED_BACKEND);
        var noiseControl=run(0,Replay.CALIBRATED);
        var motion=run(.025,Replay.START_MOVING);
        var motionControl=run(0,Replay.START_MOVING);
        var change=run(.025,Replay.BIAS_SHIFT);
        check(east(raw)>1.1 && Math.abs(east(calibrated))<.1,"stable bias removal");
        check(Math.abs(east(delayed))<.1,"delayed GPS anchor accepts a timestamp-matched calibration");
        check(noiseControl.longitude==noise.longitude && noiseControl.speedMetersPerSecond==noise.speedMetersPerSecond,
                "noise-only acceleration needs no correction");
        check(Math.abs(east(motion)-east(motionControl))<.1
                && Math.abs(motion.speedMetersPerSecond-motionControl.speedMetersPerSecond)<.02,
                "acceleration after outage still contributes to position and velocity");
        check(east(change)>.20 && east(change)<.30,"a bias change during outage remains uncorrected");
        System.out.printf(java.util.Locale.ROOT,"10 s east errors: raw %.3f m, calibrated %.3f m, delayed %.3f m, noise %.3f m, moving residual %.3f m%n",
                east(raw),east(calibrated),east(delayed),east(noiseControl),east(motion)-east(motionControl));
    }

    private static void missingEvidence() {
        var raw=run(.025,Replay.UNSUPPORTED_BACKEND);
        var weakFix=run(.025,Replay.WEAK_FIXES);
        var moving=run(.025,Replay.MOVING_FIXES);
        var missingGyro=run(.025,Replay.MISSING_GYRO);
        var changedPose=run(.025,Replay.TURN_DURING_LEARNING);
        var brokenFixes=run(.025,Replay.GPS_GAP);
        var rotated=run(.025,Replay.TURN_AFTER_LOSS);
        check(weakFix.longitude==raw.longitude && missingGyro.longitude==raw.longitude
                && changedPose.longitude==raw.longitude && brokenFixes.longitude==raw.longitude,
                "weak fixes, a missing gyro, pose changes and GPS gaps cannot train bias");
        check(east(moving)>41,"moving GPS anchors cannot train bias");
        check(Math.abs(east(rotated))<.01 && rotated.latitude>0.000010,
                "a changed pose clears the fitted correction");
    }

    private static InertialBias fit(double acceleration,double speed,double speedError) {
        InertialBias bias=new InertialBias();
        for (long t=START;t<=OUTAGE;t+=STEP) {
            bias.observeSample(t,acceleration,0,Math.abs(acceleration),0,LEVEL);
            if (t%SECOND==0) {
                Selector.Fix fix=new Selector.Fix("gps",0,0,3,t,false,1000,t);
                bias.observeAnchor(fix,speed,speedError);
            }
        }
        return bias;
    }

    private static void calibrationLifetime() {
        InertialBias bias=fit(.025,0,.1);
        check(Math.abs(bias.eastAt(OUTAGE+30*SECOND)-.025)<1e-8,"recent stable calibration");
        check(bias.eastAt(OUTAGE+30*SECOND+1)==0,"outage cannot renew calibration");
        bias.observeSample(OUTAGE+4*STEP,.025,0,.025,0,LEVEL);
        check(bias.eastAt(OUTAGE+4*STEP)==0,"IMU gap clears calibration");
        check(fit(.025,.16,.02).eastAt(OUTAGE)==0,"well-resolved low speed is still motion");
        check(fit(.09,0,.1).eastAt(OUTAGE)==0,"large mean cannot be treated as bias");
    }

    public static void main(String[] args) {
        replay();
        missingEvidence();
        calibrationLifetime();
    }
}

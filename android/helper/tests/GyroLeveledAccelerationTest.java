package org.locationbridge.source;

import java.util.Locale;

public final class GyroLeveledAccelerationTest {
    private static final long START=100*Selector.SECOND, STEP=50_000_000L;
    private static final float G=9.80665f;
    private static final float[] QUIET={0,0,G};

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static float[] pitch(double radians) {
        float c=(float)Math.cos(radians),s=(float)Math.sin(radians);
        return new float[]{1,0,0,0,c,-s,0,s,c};
    }

    private static final class Sensors {
        final GyroLeveledAcceleration leveled=new GyroLeveledAcceleration();
        final MotionOrientationHistory orientations=new MotionOrientationHistory();
        long time=START;

        GyroLeveledAcceleration.Observation sample(float[] raw,float[] attitude,float spin,double baseline) {
            time+=STEP;
            if (Float.isFinite(spin)) orientations.addGyroscope(time,new float[]{spin,0,0},10);
            orientations.add(time,attitude);
            if (raw!=null) leveled.addRaw(time,raw,16);
            return leveled.estimate(time,0,baseline,Math.abs(baseline),0,orientations);
        }

        void align() {
            for (int i=0;i<20;i++) check(sample(QUIET,pitch(0),0,0)==null,"quiet alignment");
        }
    }

    private static void braking() {
        Sensors sensors=new Sensors();
        sensors.align();
        DeadReckoning corrected=new DeadReckoning(),baseline=new DeadReckoning();
        Selector.Fix fix=new Selector.Fix("gps",0,0,4,sensors.time,false,1_700_000_000_000L,1);
        check(corrected.anchor(fix,60,.1,0,1,sensors.time) && baseline.anchor(fix,60,.1,0,1,sensors.time),"same GNSS state");
        // A stationary handset sees a specific force of -2.5 m/s² along the
        // runway for 12 seconds. Vendor fusion reports only -0.1 m/s².
        for (int i=0;i<240;i++) {
            GyroLeveledAcceleration.Observation raw=sensors.sample(new float[]{0,-2.5f,G},
                    pitch(Math.atan2(-2.4,G)),0,-.1);
            check(corrected.acceleration(sensors.time,raw==null?0:raw.east,raw==null?-.1:raw.north,sensors.time),"raw INS frame");
            check(baseline.acceleration(sensors.time,0,-.1,sensors.time),"vendor INS frame");
        }
        double recovered=corrected.estimate(sensors.time).speedMetersPerSecond;
        double original=baseline.estimate(sensors.time).speedMetersPerSecond;
        check(Math.abs(recovered-30)<.6,"recover measured runway deceleration, speed "+recovered);
        check(Math.abs(original-58.8)<1e-6,"baseline reproduced");
        System.out.printf(Locale.ROOT,"Brake from 60 to 30 m/s, vendor-only %.2f m/s, gyro-leveled %.2f m/s%n",
                original,recovered);
    }

    private static void fallbacks() {
        Sensors missing=new Sensors();
        missing.align();
        float[] braking={0,-2.5f,G};
        float[] apparent=pitch(Math.atan2(-2.4,G));
        for (int i=0;i<12;i++) check(missing.sample(null,apparent,0,-.1)==null,"missing raw stream");
        for (int i=0;i<12;i++) check(missing.sample(braking,apparent,Float.NaN,-.1)==null,"missing gyro stream");

        Sensors rotation=new Sensors();
        rotation.align();
        for (int i=1;i<=16;i++) {
            double angle=i*.03;
            float[] rotated={0,G*(float)Math.sin(angle),G*(float)Math.cos(angle)};
            check(rotation.sample(rotated,pitch(angle),.6f,0)==null,"fast rotation of a stationary handset");
        }
        rotation.align();
        for (int i=1;i<=100;i++) {
            double angle=i*.005;
            float[] rotated={0,G*(float)Math.sin(angle),G*(float)Math.cos(angle)};
            check(rotation.sample(rotated,pitch(angle),.1f,0)==null,"slow rotation of a stationary handset");
        }

        Sensors drift=new Sensors();
        drift.align();
        for (int i=0;i<240;i++) check(drift.sample(QUIET,pitch(0),.01f,0)==null,"gyro drift alone");

        Sensors expiration=new Sensors();
        expiration.align();
        GyroLeveledAcceleration.Observation sample=null;
        for (int i=0;i<250;i++) sample=expiration.sample(braking,apparent,0,-.1);
        check(sample!=null,"independent level used during sustained braking");
        for (int i=0;i<250;i++) sample=expiration.sample(braking,apparent,0,-.1);
        check(sample==null,"gyro level expires during a long maneuver");
    }

    private static void rotatingWithDelayedRawSample() {
        Sensors sensors=new Sensors();
        sensors.align();
        long rawTime=sensors.time;
        double rate=Math.toRadians(8), declination=17;
        double apparentTilt=Math.atan2(1.7,G);
        float ct=(float)Math.cos(apparentTilt),st=(float)Math.sin(apparentTilt);
        GyroLeveledAcceleration.Observation sample=null;
        for (int i=1;i<=25;i++) {
            rawTime+=STEP;
            double heading=i*.05*rate, trueBearing=heading+Math.toRadians(declination);
            float c=(float)Math.cos(heading),s=(float)Math.sin(heading);
            sensors.orientations.addGyroscope(rawTime,new float[]{0,0,(float)-rate},10);
            sensors.orientations.add(rawTime,new float[]{c*ct,s,-c*st,-s*ct,c,s*st,st,0,ct});
            sensors.leveled.addRaw(rawTime,new float[]{1.8f,0,G},16);
            sample=sensors.leveled.estimate(rawTime+20_000_000L,.1*Math.cos(trueBearing),-.1*Math.sin(trueBearing),
                    .1,declination,sensors.orientations);
            if (sample!=null) check(Math.abs(sample.east-1.8*Math.cos(trueBearing))<.03
                    && Math.abs(sample.north+1.8*Math.sin(trueBearing))<.03,
                    "delayed raw force uses aligned gyro tilt and the true-east/north rotation");
        }
        check(sample!=null,"measured turn force survives sensor timestamp skew");
        sensors.leveled.addRaw(rawTime+100_000_000L,new float[]{1.8f,0,G},16);
        check(sensors.leveled.estimate(rawTime+80_000_000L,0,0,0,declination,sensors.orientations)==null,
                "future raw reading cannot stand in for a stale sample");
    }

    private static void releaseAfterBraking() {
        Sensors sensors=new Sensors();
        sensors.align();
        GyroLeveledAcceleration.Observation sample=null;
        for (int i=0;i<40;i++)
            sample=sensors.sample(new float[]{0,-2,G},pitch(Math.atan2(-1.9,G)),0,-.1);
        check(sample!=null,"braking confirmed before release");
        // Raw force has returned to its initial vertical, but the platform
        // keeps reporting the opposite acceleration while its tilt estimate settles.
        double drift=0;
        for (int i=0;i<40;i++) {
            double tail=1.5*Math.exp(-i*.05/.5);
            sample=sensors.sample(QUIET,pitch(-Math.asin(tail/G)),0,tail);
            drift+=.05*(sample==null?tail:sample.north);
        }
        check(Math.abs(drift)<.1,"do not integrate a false post-braking tail: "+drift);
        check(sensors.sample(QUIET,pitch(0),0,0)==null,"return to vendor when aligned");
        sensors=new Sensors();
        sensors.align();
        check(sensors.sample(QUIET,pitch(-.1),0,1)==null,"no tail suppression before corroborated braking");
    }

    private static void singleMiss() {
        Sensors sensors=new Sensors();
        sensors.align();
        float[] raw={0,1.5f,G}, tilt=pitch(Math.atan2(1.4,G));
        for (int i=0;i<20;i++) sensors.sample(raw,tilt,0,.1);
        check(sensors.sample(null,tilt,0,.1)==null,"no reuse of old force");
        check(sensors.sample(raw,tilt,0,.1)!=null,"gyro covers one missing raw frame");
        for (int i=0;i<4;i++) check(sensors.sample(null,tilt,0,.1)==null,"gap");
        check(sensors.sample(raw,tilt,0,.1)==null,"a longer gap still requires realignment");
    }
    private static int asynchronousRawAndGyro(double acceleration,long referenceAge) {
        MotionOrientationHistory orientation=new MotionOrientationHistory();
        GyroLeveledAcceleration level=new GyroLeveledAcceleration();
        level.alignedAt(START-referenceAge);
        int recovered=0,stale=0;
        for (int i=0;i<300;i++) {
            long time=START+i*10_000_000L;
            boolean moving=i>=120;
            if (i%6==0) {
                orientation.addGyroscope(time,new float[]{0,0,0},10);
                orientation.add(time,pitch(moving?Math.atan2(acceleration-.1,G):0));
                level.addRaw(time,moving?new float[]{0,(float)acceleration,G}:QUIET,16);
            }
            if (i%5==0) {
                GyroLeveledAcceleration.Observation sample=level.estimate(time,0,moving?.1:0,moving?.1:0,0,orientation);
                if (sample!=null) {
                    if (i%6>4) stale++;
                    if (sample.north>acceleration-.05) recovered++;
                }
            }
        }
        check(stale==0,"no stale force samples");
        return recovered;
    }

    private static void staggeredBraking() {
        Sensors s=new Sensors();
        s.align();
        DeadReckoning ins=new DeadReckoning();
        Selector.Fix fix=new Selector.Fix("gps",0,0,4,s.time,false,1_700_000_000_000L,1);
        check(ins.anchor(fix,60,.1,0,1,s.time),"braking anchor");
        float[] apparent=pitch(Math.atan2(-2.4,G));
        // Linear acceleration at 50 Hz, fresh raw force at 25 Hz.
        for (int i=0;i<600;i++) {
            s.time+=20_000_000L;
            s.orientations.addGyroscope(s.time,new float[3],10);
            s.orientations.add(s.time,apparent);
            if (i%2==0) s.leveled.addRaw(s.time,new float[]{0,-2.5f,G},16);
            GyroLeveledAcceleration.Observation a=s.leveled.estimate(s.time,0,-.1,.1,0,s.orientations);
            if (i<8) check(a==null,"repeated samples cannot shorten confirmation");
            check(ins.acceleration(s.time,0,a==null?-.1:a.north,s.time),"asynchronous frame");
        }
        double speed=ins.estimate(s.time).speedMetersPerSecond;
        check(Math.abs(speed-30)<.6,"staggered braking speed "+speed);
        check(s.leveled.estimate(s.time+1,0,1,1,0,s.orientations)==null,"opposing force cancels hold");
        check(s.leveled.estimate(s.time+2,0,-.1,.1,0,s.orientations)==null,"wait for a new raw sample");
        s.sample(new float[]{0,-2.5f,G},apparent,0,-.1);
        s.orientations.addGyroscope(s.time+10_000_000L,new float[]{1,0,0},10);
        check(s.leveled.estimate(s.time+10_000_000L,0,-.1,.1,0,s.orientations)==null,"rotation cancels hold");
        s.sample(new float[]{0,-2.5f,G},apparent,0,-.1);
        s.orientations.add(s.time+1,pitch(0));
        check(s.leveled.estimate(s.time+1,0,-.1,.1,0,s.orientations)==null,"tilt reset cancels hold");
    }

    public static void main(String[] args) {
        staggeredBraking();
        check(asynchronousRawAndGyro(1.5,0)>=15,"recover a sustained acceleration despite staggered callbacks");
        check(asynchronousRawAndGyro(.3,0)==0,"small low-rate tilt residual cannot establish a force correction");
        check(asynchronousRawAndGyro(1.5,30*Selector.SECOND)==0,
                "do not bridge sparse force after independent alignment ages out");
        singleMiss();
        releaseAfterBraking();
        braking();
        fallbacks();
        rotatingWithDelayedRawSample();
    }
}

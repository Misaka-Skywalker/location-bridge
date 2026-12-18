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

    public static void main(String[] args) {
        braking();
        fallbacks();
        rotatingWithDelayedRawSample();
    }
}

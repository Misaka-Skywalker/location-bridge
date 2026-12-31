package org.locationbridge.source;

/** Telemetry uses the data available at each sample, including during delayed replay. */
public final class InertialEpuTest {
    private static final long S=Selector.SECOND, T=100*S, STEP=S/20;

    private static void check(boolean condition,String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void anchor(DeadReckoning d,long t,long now,double speed,double course) {
        check(d.anchor(new Selector.Fix("gps",0,0,5,t,false,1_800_000_000_000L,t),
                speed,.2,course,.15,now),"valid anchor");
    }

    private static double quality(int degradedFrames,boolean late) {
        DeadReckoning d=new DeadReckoning();
        anchor(d,T,T,90,0);
        for (int i=1;i<=640;i++) {
            long t=T+i*STEP;
            d.setUncertaintyGrowthScale(i>40 && i<=40+degradedFrames?2:1);
            check(d.acceleration(t,0,0,t),"continuous acceleration");
            if (i==(late?60:40)) anchor(d,T+2*S,t,90,0);
        }
        return d.estimate(T+32*S).epuMeters;
    }

    private static double projected(double accel,double yaw) {
        DeadReckoning d=new DeadReckoning();
        for (int i=0;i<=320;i++) {
            long t=T+i*STEP;
            if (i>0) check(d.acceleration(t,0,0,t),"motion sample");
            if (i%20==0 && i<=120)
                anchor(d,t,t,100+accel*(i/20-6),(360+yaw*(i/20-6))%360);
        }
        return d.estimate(T+16*S).epuMeters;
    }

    private static void stationaryGps() {
        DeadReckoning quiet=new DeadReckoning(), departed=new DeadReckoning();
        anchor(quiet,T,T,0,0);
        anchor(departed,T,T,0,0);
        for (int i=1;i<=1200;i++) {
            long t=T+i*STEP;
            double a=i<=20?1:0;
            check(quiet.acceleration(t,0,0,0,0,t),"stationary IMU");
            check(departed.acceleration(t,0,a,a,0,t),"launch after a stop");
        }
        DeadReckoning.Prediction stopped=quiet.estimate(T+60*S),moving=departed.estimate(T+60*S);
        check(stopped.epuMeters<50 && stopped.epuMeters>=30,"stationary fix keeps initial speed uncertainty");
        check(moving.epuMeters>2*stopped.epuMeters && moving.speedMetersPerSecond>.9,
                "quiet motion at cruise never rearms the initial stationary model");
    }

    public static void main(String[] args) {
        stationaryGps();
        double clean=quality(0,false), brief=quality(1,false), poor=quality(600,false);
        check(clean<brief && brief<clean*1.01 && poor>clean*1.5,
                "a single degraded frame contributes only for its duration");
        check(Math.abs(brief-quality(1,true))<1e-9,"a late fix replays the original quality");
        double straight=projected(0,0);
        for (int sign:new int[]{-1,1}) {
            check(projected(1.5*sign,0)>2*straight,"account for acceleration and braking at loss");
            check(projected(0,sign)>2*straight,"account for both turns through north at loss");
        }
        check(projected(.01,.01)==straight,"sub-noise speed and track differences do not inflate EPU");
        System.out.println("Inertial EPU tests passed");
    }
}

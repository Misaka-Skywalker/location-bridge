package org.locationbridge.source;

import java.util.Locale;

public final class GroundInertialTurnTest {
    private static final long START=100*Selector.SECOND, STEP=50_000_000L;
    private static final double SPEED=8, RATE=Math.PI/20;

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static Selector.Fix fix(long time) {
        return new Selector.Fix("gps",0,0,5,time,false,1_700_000_000_000L,time);
    }

    private static void anchor(DeadReckoning ins,long time,long now,double speed,double bearing) {
        check(ins.anchor(fix(time),speed,.1,bearing,0,now),"GNSS anchor");
    }

    private static void frame(DeadReckoning ins,long time,double east,double north,double yaw,double tilt) {
        check(ins.acceleration(time,east,north,Math.hypot(east,north),Math.hypot(yaw,tilt),
                null,yaw,tilt,0,time),"continuous acceleration");
    }

    private static double turn(int sign,double fraction,boolean handsetFollows) {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,SPEED,0);
        for (int i=1;i<=200;i++) {
            double angle=sign*RATE*i*.05;
            double lateral=fraction*SPEED*sign*RATE;
            long time=START+i*STEP;
            frame(ins,time,lateral*Math.cos(angle),-lateral*Math.sin(angle),handsetFollows?sign*RATE:0,0);
            if (fraction==1) check(ins.estimate(time).turnRateDegreesPerSecond==0,
                    "ground turn does not replace a complete lateral measurement");
        }
        DeadReckoning.Prediction p=ins.predict(START+200*STEP);
        double error=Math.abs(Math.IEEEremainder(p.bearingDegrees-sign*90,360));
        check(error<5,"90-degree ground turn with lateral signal fraction "+fraction+", error "+error);
        check(Math.abs(p.speedMetersPerSecond-SPEED)<.4,"lateral correction retains ground speed");
        return error;
    }

    private static void uncorroboratedRotation() {
        for (int mode=0;mode<4;mode++) {
            DeadReckoning ins=new DeadReckoning();
            double speed=mode==0?0:SPEED;
            anchor(ins,START,START,speed,0);
            for (int i=1;i<=100;i++) {
                long t=START+i*STEP;
                // Rotating a phone at rest or during straight motion, lateral
                // acceleration in the opposite direction, and a brief hand twist.
                double east=mode==2?-.6:0;
                double yaw=mode==3 && i>4?0:RATE;
                frame(ins,t,east,0,yaw,0);
                check(ins.estimate(t).turnRateDegreesPerSecond==0,"uncorroborated yaw, mode "+mode);
            }
        }
    }

    private static void delayedAnchor() {
        DeadReckoning live=new DeadReckoning(), delayed=new DeadReckoning();
        anchor(live,START,START,SPEED,0);
        anchor(delayed,START,START,SPEED,0);
        long fixTime=START+STEP*5, end=START+STEP*28;
        for (long t=START+STEP;t<=end;t+=STEP) {
            double angle=(t-START)/1e9*RATE;
            double lateral=.65*SPEED*RATE;
            frame(live,t,lateral*Math.cos(angle),-lateral*Math.sin(angle),RATE,0);
            frame(delayed,t,lateral*Math.cos(angle),-lateral*Math.sin(angle),RATE,0);
            if (t==fixTime) anchor(live,fixTime,t,SPEED,2.25);
        }
        anchor(delayed,fixTime,end,SPEED,2.25);
        DeadReckoning.Prediction a=live.estimate(end), b=delayed.estimate(end);
        check(a.turnRateDegreesPerSecond>0,"turn confirms after the anchor");
        check(a.latitude==b.latitude && a.longitude==b.longitude && a.bearingDegrees==b.bearingDegrees
                && a.uncertaintyMeters==b.uncertaintyMeters,"replay retains each frame's turn evidence");
    }

    private static void changingSpeed(int sign,double initial,double along,double fraction) {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,initial,0);
        double east=0,north=0;
        for (int i=1;i<=200;i++) {
            double t=i*.05, course=sign*RATE*t, mid=sign*RATE*(t-.025);
            double lateral=fraction*(initial+along*t)*sign*RATE;
            frame(ins,START+i*STEP,along*Math.sin(course)+lateral*Math.cos(course),
                    along*Math.cos(course)-lateral*Math.sin(course),sign*RATE,0);
            east+=.05*(initial+along*(t-.025))*Math.sin(mid);
            north+=.05*(initial+along*(t-.025))*Math.cos(mid);
        }
        DeadReckoning.Prediction p=ins.estimate(START+200*STEP);
        double error=Math.hypot(east-p.longitude*111319.5,north-p.latitude*110574.3);
        check(error<3,"changing-speed turn endpoint error: "+error);
        check(Math.abs(Math.IEEEremainder(p.bearingDegrees-sign*90,360))<1.5,"maintain course through braking");
        check(Math.abs(p.speedMetersPerSecond-(initial+10*along))<.25,"preserve longitudinal acceleration");
    }

    public static void main(String[] args) {
        for (int sign:new int[]{-1,1}) for (double fraction:new double[]{.5,.65,1}) {
            changingSpeed(sign,20,-1.2,fraction);
            changingSpeed(sign,8,1.2,fraction);
        }
        double left=turn(-1,.65,true), right=turn(1,.65,true);
        turn(1,1,true);
        turn(-1,1,false);
        uncorroboratedRotation();
        delayedAnchor();
        System.out.printf(Locale.ROOT,"Ground turns with 65%% lateral signal, course error %.2f° left and %.2f° right%n",
                left,right);
    }
}

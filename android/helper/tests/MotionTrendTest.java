package org.locationbridge.source;

public final class MotionTrendTest {
    static final long T=200*Selector.SECOND,S=Selector.SECOND,DT=S/20;
    static void check(boolean valid,String reason) { if (!valid) throw new AssertionError(reason); }

    static DeadReckoning prepare(double rate,double acceleration) {
        DeadReckoning ins=new DeadReckoning();
        double east=0,north=0;
        for(int i=-4;i<=0;i++) {
            long t=T+i*S;
            double speed=acceleration==0?7:80+acceleration*i;
            double course=(360+rate*i)%360;
            if (i>-4) {
                double angle=Math.toRadians(rate*(i-.5));
                east+=(speed-.5*acceleration)*Math.sin(angle);
                north+=(speed-.5*acceleration)*Math.cos(angle);
            }
            Selector.Fix f=new Selector.Fix("gps",north/110574,east/111320,5,t,false,t/1000000,i+5);
            check(ins.anchor(f,speed,.2,course,.5,t),"alignment");
            if (i<0) for(int k=1;k<=20;k++) ins.acceleration(t+k*DT,0,0,t+k*DT);
        }
        ins.setFixedMount(false);
        return ins;
    }

    static DeadReckoning.Prediction outage(DeadReckoning ins,double degrees,double along) {
        for (int i=1;i<=160;i++) {
            long t=T+i*DT;
            double yaw=Math.toRadians(degrees);
            if (i%6==0) yaw=Double.NaN;
            ins.acceleration(t,0,along,Math.abs(along),Math.abs(yaw),null,yaw,0,0,t);
        }
        return ins.estimate(T+8*S);
    }
    private static void turn() {
        for (int direction:new int[]{-1,1}) {
            double rate=direction*4;
            DeadReckoning.Prediction p=outage(prepare(rate,0),rate,0);
            double angle=direction*Math.IEEEremainder(p.bearingDegrees,360);
            check(angle>20 && angle<26,"prior and gyro must agree through sparse callbacks, angle "+angle);
            check(p.turnRateDegreesPerSecond==0,"yaw-only support must expire");
            check(outage(prepare(-rate,0),rate,0).bearingDegrees==0,"opposite prior blocks phone twist");
            check(outage(prepare(0,0),rate,0).bearingDegrees==0,"straight GNSS blocks phone twist");
        }
    }
    private static void accelerate() {
        for (int sign:new int[]{-1,1}) {
            DeadReckoning.Prediction p=outage(prepare(0,sign),0,0);
            double correction=(p.speedMetersPerSecond-80)*sign;
            check(correction>1 && correction<=2.1,"bounded response to interrupted acceleration, delta "+correction);
            p=outage(prepare(0,sign),0,sign);
            check(Math.abs(p.speedMetersPerSecond-(80+sign*8))<.06,"do not count acceleration twice");
            p=outage(prepare(0,sign),0,-sign);
            check(Math.abs(p.speedMetersPerSecond-(80-sign*8))<.06,"braking overrides old acceleration");
        }
        check(Math.abs(outage(prepare(0,.05),0,0).speedMetersPerSecond-80)<.001,"weak trend rejected");
        DeadReckoning noisy=prepare(0,1);
        for (int i=1;i<=100;i++) {
            long t=T+i*DT;
            noisy.acceleration(t,0,i==1?-.7:0,t);
        }
        check(noisy.estimate(T+5*S).speedMetersPerSecond>81,
                "one noisy frame must not permanently cancel a verified speed trend");
    }
    private static void mounted() {
        DeadReckoning ground=prepare(0,0);
        ground.setFixedMount(true);
        check(outage(ground,4,0).bearingDegrees>18,"a mounted phone can detect a turn after losing GNSS on a straight");
        DeadReckoning airborne=prepare(0,1);
        airborne.setFixedMount(true);
        check(outage(airborne,0,0).speedMetersPerSecond>83,"carry a strong speed trend through intermittent data");
        for (boolean fixed:new boolean[]{false,true}) {
            DeadReckoning ins=new DeadReckoning();
            ins.setFixedMount(fixed);
            check(ins.alignOnReference(0,0,100,T,1800000000000L,null),"manual startup");
            for(int i=1;i<=240;i++) {
                long t=T+i*DT;
                double accel=i<=100?1.2:0, yaw=i>120?Math.toRadians(6):0;
                ins.acceleration(t,0,accel,accel,Math.abs(yaw),null,yaw,0,0,t);
            }
            DeadReckoning.Prediction p=ins.estimate(T+12*S);
            check(fixed ? p.bearingDegrees>25 && p.bearingDegrees<=36 : p.bearingDegrees==0,
                    "only mounted mode may use sustained yaw without a GNSS turn");
            check(Math.abs(p.speedMetersPerSecond-6)<.06,"rotation must not invent additional speed");
        }
    }
    public static void main(String[] args) {
        mounted();
        if(args.length==0 || args[0].equals("turn")) turn();
        if(args.length==0 || args[0].equals("accel")) accelerate();
        System.out.println("GNSS motion trend tests passed");
    }
}

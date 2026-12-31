package org.locationbridge.source;

/** Hold out GNSS after a measured takeoff roll or turn. All positions are synthetic. */
public final class GnssManeuverFitTest {
    private static final long S=Selector.SECOND, STEP=S/20, T=100*S;
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static float[] pose(double yaw) {
        float c=(float)Math.cos(yaw),s=(float)Math.sin(yaw);
        return new float[]{c,s,0,-s,c,0,0,0,1};
    }
    private static DeadReckoning.Prediction maneuver(double acceleration,double yawRate,double response,
                                                    boolean validPosition,boolean mounted,boolean livePose) {
        DeadReckoning d=new DeadReckoning();
        d.setFixedMount(mounted);
        double endSpeed=yawRate==0?38:5;
        double east=0,north=0,yaw=Math.toRadians(yawRate);
        for(int i=-120;i<=160;i++) {
            long t=T+i*STEP;
            double a=i*.05*yaw, mid=a-yaw*.025;
            double speed=endSpeed+i*.05*acceleration;
            if(i>-120) {
                east+=Math.sin(mid)*(speed-.025*acceleration)*.05;
                north+=Math.cos(mid)*(speed-.025*acceleration)*.05;
                double cross=yaw==0?0:Math.toRadians(i%2==0?6:-6);
                double along=acceleration*response;
                check(d.acceleration(t,along*Math.sin(a),along*Math.cos(a),Math.abs(along),
                        Math.hypot(cross,yaw),null,yaw,cross,0,false,pose(livePose?a:0),t),"continuous IMU");
            }
            if(i<=0 && i%20==0) {
                double[] p=DeadReckoning.offset(0,179.999,validPosition?east:0,validPosition?north:0);
                Selector.Fix gps=new Selector.Fix("gps",p[0],p[1],10,t,false,1_800_000_000_000L+i*50L,t);
                check(d.anchor(gps,speed,.7,Math.floorMod(360+(int)Math.round(Math.toDegrees(a)),360),1.5,t),
                        "real GNSS history");
            }
        }
        return d.estimate(T+8*S);
    }
    private static void accelerationEndsAtLoss() {
        DeadReckoning d=new DeadReckoning();
        double distance=0,previous=48;
        for(int i=-8;i<=0;i++) {
            long t=T+i*S;
            double v=48+Math.min(i+8,6)*1.8;
            if(i>-8) {
                distance+=.5*(v+previous);
                for(int j=1;j<=20;j++) d.acceleration(t-S+j*STEP,0,0,0,0,t-S+j*STEP);
            }
            double[] ll=DeadReckoning.offset(0,0,0,distance);
            check(d.anchor(new Selector.Fix("gps",ll[0],ll[1],8,t,false,1_800_000_000_000L+i*1000,i+10),
                    v,1.4,0,.4,t),"aligned approach");
            previous=v;
        }
        for(int j=1;j<=240;j++) d.acceleration(T+j*STEP,0,0,0,0,T+j*STEP);
        check(Math.abs(d.estimate(T+12*S).speedMetersPerSecond-previous)<1,
                "a settled speed at the end of a roll cancels the longer fit");
    }

    public static void main(String[] args) {
        accelerationEndsAtLoss();
        for(double a:new double[]{2,-1.5}) {
            double weak=maneuver(a,0,.03,true,true,true).speedMetersPerSecond;
            check(Math.abs(weak-(38+8*a))<4,"recover attenuated longitudinal motion, got "+weak);
            double full=maneuver(a,0,1,true,true,true).speedMetersPerSecond;
            check(Math.abs(full-(38+8*a))<.1,"do not double-count a measured acceleration");
            double frozen=maneuver(a,0,.03,false,true,true).speedMetersPerSecond;
            check(Math.abs(frozen-38)<Math.abs(weak-38)-1,"reported speed alone cannot train a longer correction");
        }
        for (int direction:new int[]{-1,1}) {
            double heading=maneuver(0,direction*6,0,true,true,true).bearingDegrees;
            check(Math.abs(Math.IEEEremainder(heading-direction*48,360))<5,"recover a noisy turn, got "+heading);
            check(Math.abs(Math.IEEEremainder(maneuver(0,direction*6,0,true,true,false).bearingDegrees,360))<1,
                    "a stationary compass cannot corroborate noisy yaw");
        }
        check(maneuver(2,0,.03,true,false,true).speedMetersPerSecond<45,"honour disabled mount assistance");
        System.out.println("GNSS trajectory and IMU calibration tests passed");
    }
}

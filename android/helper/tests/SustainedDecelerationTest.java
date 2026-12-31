package org.locationbridge.source;

/** Long, gradual deceleration can be below the threshold of a short GNSS trend. */
public final class SustainedDecelerationTest {
    private static final long S=Selector.SECOND,T=100*S,STEP=S/10;
    private static void check(boolean v,String text) { if(!v) throw new AssertionError(text); }

    private static DeadReckoning approach(double braking,boolean turn,boolean interrupted,boolean weak) {
        DeadReckoning d=new DeadReckoning();
        for(int i=-60;i<=0;i++) {
            long t=T+i*S;
            if(i>-60) for(int j=1;j<=10;j++) {
                long now=t-S+j*STEP;
                check(d.acceleration(now,0,0,now),"approach IMU");
            }
            if(interrupted && i>=-18 && i<-6) continue;
            double v=180-braking*i;
            double[] pos=DeadReckoning.offset(0,0,0,180*i-.5*braking*i*i);
            Selector.Fix gps=new Selector.Fix("gps",pos[0],pos[1],i%4==0?40:17,t,false,1_800_000_000_000L+i*1000,i+61);
            check(d.anchor(gps,v,weak?4:1.3,turn?(360+i*.6)%360:(360+i%3*.3)%360,.6,t),"reliable speed");
        }
        return d;
    }

    private static double propagate(DeadReckoning d,int seconds,double accel) {
        for(int i=1;i<=seconds*10;i++) {
            long now=T+i*STEP;
            check(d.acceleration(now,0,accel,now),"outage IMU");
        }
        return d.estimate(T+seconds*S).speedMetersPerSecond;
    }
    public static void main(String[] args) {
        double next=propagate(approach(.2,false,false,false),60,0);
        check(next<173 && next>165,"continue established deceleration when steady force vanishes, got "+next);
        double coast=propagate(approach(.2,false,false,false),600,0);
        check(coast>150 && coast<next && Math.abs(coast-propagate(approach(.2,false,false,false),300,0))<.001,
                "do not extrapolate to a guessed landing or stop");
        check(Math.abs(propagate(approach(.2,false,false,false),60,-.3)-162)<.2,"do not duplicate measured braking");
        check(Math.abs(propagate(approach(.2,false,false,false),20,.7)-194)<.2,"an actual acceleration overrides the trend");
        check(Math.abs(propagate(approach(0,false,false,false),90,0)-180)<.01,"cruise remains constant");
        check(Math.abs(propagate(approach(.2,true,false,false),90,0)-180)<.01,"turning history is ambiguous");
        check(Math.abs(propagate(approach(.2,false,true,false),90,0)-180)<.01,"a gap breaks history");
        check(Math.abs(propagate(approach(.2,false,false,true),90,0)-180)<.01,"noisy velocity is insufficient");
        DeadReckoning refused=approach(.2,false,false,false);
        refused.forgetReference("gps");
        check(Math.abs(propagate(refused,60,0)-180)<.01,"manual rejection withdraws GPS evidence");
        System.out.println("Sustained deceleration tests passed");
    }
}

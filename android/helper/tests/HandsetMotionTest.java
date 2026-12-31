package org.locationbridge.source;

/** A phone can be lifted and turned independently of its vehicle. */
public final class HandsetMotionTest {
    private static final long S=Selector.SECOND, T=100*S;

    private static void check(boolean ok,String text) { if (!ok) throw new AssertionError(text); }
    private static float[] rotation(double roll,double yaw) {
        double c=Math.cos(yaw),s=Math.sin(yaw);
        double a=Math.cos(roll),b=Math.sin(roll);
        return new float[]{(float)c,(float)(s*a),(float)(-s*b),(float)-s,(float)(c*a),(float)(-c*b),0,(float)b,(float)a};
    }
    private static void anchor(DeadReckoning d,long t,long now,double speed) {
        check(d.anchor(new Selector.Fix("gps",0,0,8,t,false,1_800_000_000_000L,t),speed,.2,0,.3,now),"anchor");
    }
    private static void frame(DeadReckoning d,long t,double east,double north,double roll,double yaw,
                              double gyroRoll,double gyroYaw) {
        check(d.acceleration(t,east,north,Math.hypot(east,north),Math.hypot(gyroRoll,gyroYaw),null,
                gyroYaw,gyroRoll,0,false,rotation(roll,yaw),t),"sensor continuity");
    }
    private static DeadReckoning.Prediction pickup(int hz,int sign,boolean delayed) {
        DeadReckoning d=new DeadReckoning();
        long step=S/hz;
        anchor(d,T,T,100);
        for(int i=1;i<=hz*5;i++) {
            long t=T+i*step;
            double sec=(t-T)/(double)S;
            boolean lifting=sec>1 && sec<=2;
            double roll=sign*Math.toRadians(60)*Math.max(0,Math.min(1,sec-1));
            double spin=lifting?sign*Math.toRadians(60):0;
            frame(d,t,lifting?1.5:0,lifting?2:sec>3?-2:0,roll,0,spin,0);
            if(t==T+S+(delayed?S/2:0)) anchor(d,T+S,t,100);
            if(sec==2.0) {
                DeadReckoning.Prediction p=d.estimate(t);
                check(p.accelerationCoasting && p.accelerationCoastedMillis>=800,"sustained handling detected");
                check(Math.abs(p.speedMetersPerSecond-100)<.35
                        && Math.abs(Math.IEEEremainder(p.bearingDegrees,360))<.2,"phone impulse rejected");
            }
        }
        DeadReckoning.Prediction p=d.predict(T+5*S);
        check(!p.accelerationCoasting && Math.abs(p.speedMetersPerSecond-96)<.5,
                "release and preserve braking after the phone is put down");
        return p;
    }

    private static void realMotion() {
        DeadReckoning d=new DeadReckoning();
        anchor(d,T,T,80);
        for(int i=1;i<=80;i++){
            double pitch=Math.toRadians(3)*Math.min(1,i/10.0);
            frame(d,T+i*S/20,0,-3,pitch,0,i<=10?Math.toRadians(6):0,0);
        }
        DeadReckoning.Prediction p=d.estimate(T+4*S);
        check(Math.abs(p.speedMetersPerSecond-68)<.02 && p.accelerationCoastedMillis==0,
                "real braking with a slight pitch change survives");
        d=new DeadReckoning();
        anchor(d,T,T,8);
        for(int i=1;i<=100;i++) {
            double yaw=Math.toRadians(10);
            frame(d,T+i*S/20,0,0,0,yaw*i/20,0,yaw);
        }
        check(d.estimate(T+5*S).accelerationCoastedMillis==0,"a steady taxi turn is not a pickup");
    }
    private static void unsettledGrip() {
        HandsetMotion monitor=new HandsetMotion();
        for(int i=0;i<=50;i++) {
            boolean lift=i<=10;
            long time=T+i*S/20;
            boolean handling=monitor.observe(time,rotation(lift?i*.06:.6+.04*Math.sin(i),0),
                    lift?1.2:.32,lift?1.8:.7);
            if(i>10) check(handling,"continued multi-axis motion must not reopen integration between peaks");
        }
        for(int i=51;i<=65;i++) {
            boolean handling=monitor.observe(T+i*S/20,rotation(.6,0),.02,2.5);
            if(i==65) check(!handling,"recovery depends on rotation settling, even while braking");
        }
        monitor.reset();
        check(!monitor.observe(T,rotation(0,0),.02,0),"reset removes prior movement");
    }

    public static void main(String[] args) {
        unsettledGrip();
        for(int sign:new int[]{-1,1})for(int hz:new int[]{10,20,50}) {
            DeadReckoning.Prediction a=pickup(hz,sign,false),b=pickup(hz,sign,true);
            check(a.latitude==b.latitude && a.longitude==b.longitude && a.epuMeters==b.epuMeters
                    && a.accelerationCoastedMillis==b.accelerationCoastedMillis,"delayed anchor reuses the original mask");
        }
        realMotion();
        System.out.println("Handset movement isolation tests passed");
    }
}

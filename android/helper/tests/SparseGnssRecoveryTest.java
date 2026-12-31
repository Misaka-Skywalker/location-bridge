package org.locationbridge.source;

/** A coherent, isolated GPS observation after a long outage should be judged
 * against the last independent GPS track as well as the drifting estimate. */
public final class SparseGnssRecoveryTest {
    private static final long S=Selector.SECOND,T=200*S;
    private static void check(boolean ok,String message) { if(!ok) throw new AssertionError(message); }

    private static Selector.Fix fix(String source,double east,double north,long t,double accuracy) {
        double[] p=DeadReckoning.offset(0,179.95,east,north);
        return new Selector.Fix(source,p[0],p[1],accuracy,t,false,1_800_000_000_000L+t/1000000,t);
    }
    private static boolean attempt(int seconds,double east,double north,double accuracy,double speed,
                                   double sigma,double course,double courseError,long lag,String source) {
        NativeLocationPolicy policy=new NativeLocationPolicy();
        Selector.Fix origin=fix("gps",0,0,T,18);
        check(policy.offer(origin,T,null,180,1,90,.8),"reliable velocity origin");
        long t=T+seconds*S;
        Selector.Fix next=fix(source,east,north,t,accuracy);
        Selector.Fix coast=fix("gps",seconds*180,0,t,5);
        DeadReckoning.Prediction p=new DeadReckoning.Prediction(coast.latitude,coast.longitude,10000,
                180,90,t+lag,T,coast.timestamp,seconds*1000,false,0,"no_alert",0,null,0);
        boolean accepted=policy.offer(next,t+lag,p,speed,sigma,course,courseError);
        if (accepted) {
            check(policy.selected(t+lag)==next,"the raw fix wins");
            check(policy.superseded(p),"do not let the contradicted anchor come back");
        }
        return accepted;
    }

    private static void weakPositionGoodSpeed() {
        NativeLocationPolicy policy=new NativeLocationPolicy();
        DeadReckoning d=new DeadReckoning();
        Selector.Fix origin=fix("gps",0,0,T,10);
        check(policy.offer(origin,T,null,85,1,90,.5) && d.anchor(origin,85,1,90,.5,T),"high-speed start");
        long t=T+200*S;
        for(long now=T+S/10;now<=t;now+=S/10) check(d.acceleration(now,0,0,now),"coasting");
        DeadReckoning.Prediction prior=d.estimate(t);
        Selector.Fix speed=fix("gps",12000,0,t,125);
        check(!policy.offer(speed,t,prior,20,1,90,2),"coarse position stays withheld");
        check("velocity_only".equals(policy.lastOfferReason("gps")),"recover the coherent speed separately");
        check(policy.selected(t)==null && !policy.superseded(prior),"weak position cannot reset or evict INS");
        d.observeSparseVelocity(speed,20,90,t);
        DeadReckoning.Prediction updated=d.estimate(t);
        check(updated.speedMetersPerSecond==20 && updated.anchorElapsed==T && updated.longitude==prior.longitude
                && updated.latitude==prior.latitude && d.lastGnssVelocityNanos()==t,"correct velocity only");
        d.observeSparseVelocity(speed,28,90,t);
        check(d.estimate(t).speedMetersPerSecond==20,"duplicate epoch cannot correct twice");
    }

    public static void main(String[] args) {
        weakPositionGoodSpeed();
        check(attempt(200,31000,0,20,130,1,90,.5,20_000_000,"gps"),"accurate GNSS on a decelerating track");
        check(attempt(120,14500,-8500,28,130,1,152,1,0,"gps"),"turning chord between two reliable velocities");
        check(!attempt(200,-31000,0,20,130,1,90,.5,0,"gps"),"reverse teleport");
        check(!attempt(200,78000,0,20,130,1,90,.5,0,"gps"),"unattainable segment speed");
        check(!attempt(200,31000,0,20,130,8,90,.5,0,"gps"),"uncertain speed");
        check(!attempt(200,31000,0,20,130,1,90,25,0,"gps"),"uncertain course");
        check(!attempt(200,31000,0,20,130,1,90,.5,800_000_000,"gps"),"delayed measurement");
        check(!attempt(200,31000,0,20,130,1,90,.5,0,"fused"),"secondary sources cannot overrule INS");
        check(!attempt(20,2450,0,12,110,1,90,1,0,"gps"),"short conflict still requires confirmation");
        check(!attempt(200,31000,0,20,0,.1,90,1,0,"gps"),"an isolated stop still requires confirmation");
        check(!attempt(200,31000,0,280,130,1,90,1,0,"gps"),"poor GPS still needs corroboration");
        System.out.println("Sparse GNSS recovery tests passed");
    }
}

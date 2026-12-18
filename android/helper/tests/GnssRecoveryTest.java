package org.locationbridge.source;

public final class GnssRecoveryTest {
    private static final long S=Selector.SECOND, T=123*S;

    private static void check(boolean value,String label) {
        if (!value) throw new AssertionError(label);
    }
    private static Selector.Fix fix(int sec,double meters,double accuracy) {
        double[] point=DeadReckoning.offset(36,179.996,meters,0);
        return new Selector.Fix("gps",point[0],point[1],accuracy,T+sec*S,false,1000L+sec*1000,sec+1);
    }
    private final DeadReckoning ins=new DeadReckoning();
    private int tick;
    private GnssRecoveryTest(double speed) {
        check(ins.anchor(fix(0,0,4),speed,.2,90,1,T),"initial alignment");
    }
    private void advance(int sec) {
        while (tick<sec*10) {
            long nanos=T+(++tick)*S/10;
            check(ins.acceleration(nanos,0,0,nanos),"live IMU");
        }
    }
    private boolean offer(int sec,double meters,double accuracy,double speed,double sigma,double course) {
        advance(sec);
        Selector.Fix f=fix(sec,meters,accuracy);
        boolean anchored=ins.anchor(f,speed,sigma,course,Double.isNaN(course)?Double.NaN:1.8,f.elapsed);
        if (!anchored) ins.observeReference(f,speed,sigma,course,1.8,f.elapsed);
        return anchored;
    }
    private static void cruise() {
        GnssRecoveryTest t=new GnssRecoveryTest(160);
        for (int s=80;s<=82;s++) {
            check(t.offer(s,240*s,200,240,2,90)==(s==82),"three coherent weak fixes required");
        }
        DeadReckoning.Prediction out=t.ins.estimate(T+82*S);
        check(out.anchorElapsed==T+82*S && Math.abs(out.speedMetersPerSecond-240)<.01
                && out.uncertaintyMeters>=200 && t.ins.lastDeviation().distanceMeters>6000,
                "large error recovered, measured uncertainty preserved");
        check(t.offer(83,240*83,9,240,.5,90),"new precise GPS always takes precedence");
    }
    private static void rollout() {
        GnssRecoveryTest t=new GnssRecoveryTest(79);
        // Three noisy positions, only a few metres apart, with consistent independent velocity.
        check(!t.offer(50,2750,89,18.9,1.9,117),"one point");
        check(!t.offer(51,2747,88,18.1,2,115.6),"two points");
        check(t.offer(52,2748,81,17.5,2.14,114),"end stale high-speed coasting");
        t.advance(64);
        DeadReckoning.Prediction out=t.ins.estimate(T+64*S);
        check(Math.abs(out.speedMetersPerSecond-17.5)<.01 && Math.abs(out.bearingDegrees-114)<.01,
                "restart with measured rollout velocity");
        GnssRecoveryTest stop=new GnssRecoveryTest(5);
        for (int i=0;i<4;i++)
            check(stop.offer(40+i,60+i%2,15,0,.75,Double.NaN)==(i==3),"persistent low-quality zero");
        stop.advance(50);
        check(stop.ins.estimate(T+50*S).speedMetersPerSecond==0,"stop without course");
        for (int s=51;s<=70;s++)
            check(!stop.offer(s,66,15,0,.75,Double.NaN),"noise around a stopped INS must not move it");
        GnssRecoveryTest weakStop=new GnssRecoveryTest(20);
        for (int i=0;i<4;i++)
            check(weakStop.offer(80+i,100+i%2,70,0,.75,Double.NaN)==(i==3),"stable coarse stop");
        weakStop.advance(90);
        check(weakStop.ins.estimate(T+90*S).speedMetersPerSecond==0,"no stale rollout speed after stop");
    }
    private static void delayed() {
        GnssRecoveryTest t=new GnssRecoveryTest(100);
        // The INS first reaches 600 m uncertainty at second 20, not at the
        // measurement epoch of the first callback delivered then.
        for (int s=19;s<=22;s++) {
            t.advance(s+1);
            check(t.ins.anchor(fix(s,240*s,200),240,2,90,1,T+(s+1)*S)==(s==22),
                    "use uncertainty at measurement time, not delivery time");
        }
    }
    private static void reject() {
        DeadReckoning cold=new DeadReckoning();
        for (int i=1;i<=6;i++)
            check(!cold.anchor(fix(i,160*i,200),160,1,90,1,T+i*S),"no weak cold start");
        GnssRecoveryTest t=new GnssRecoveryTest(160);
        for (int s=50;s<76;s++) {
            double position=s<55?160*s:s<60?20000:s<66?240*s+(s%2)*400:240*s;
            double course=s>65 && s%2==0?270:90;
            check(!t.offer(s,position,200,240,2,course),"reject inconsistent motion or copied fixes");
        }
        t.ins.forgetReference("gps");
        check(!t.offer(78,240*78,200,240,2,90) && !t.offer(79,240*79,200,240,2,90),"reset confirmation");
        t.ins.forgetReference("gps");
        check(!t.offer(80,240*80,200,240,2,90),"withdrawal invalidates the cluster");
        check(!t.offer(81,240*81,301,240,2,90) && !t.offer(82,240*82,200,240,2,90),"accuracy boundary");
        GnssRecoveryTest stable=new GnssRecoveryTest(55);
        for (int i=30;i<42;i++)
            check(!stable.offer(i,55*i+30,200,55,2,90),"do not move a consistent trajectory");
        GnssRecoveryTest reversing=new GnssRecoveryTest(20);
        for (int i=30;i<40;i++)
            check(!reversing.offer(i,2*i,200,2,.5,i%2==0?90:270),"reject alternating slow courses");
    }
    public static void main(String[] args) {
        cruise(); rollout(); delayed(); reject();
        System.out.println("Weak GNSS recovery tests passed");
    }
}

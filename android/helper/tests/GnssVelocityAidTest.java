package org.locationbridge.source;

/** Weak horizontal fixes can constrain velocity but cannot establish a new INS position. */
public final class GnssVelocityAidTest {
    private static final long S=Selector.SECOND, T=100*S;

    private static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static Selector.Fix point(int second,double accuracy,double east) {
        double[] p=DeadReckoning.offset(0,179.999,east,0);
        return new Selector.Fix("gps",p[0],p[1],accuracy,T+second*S,false,1000+second*1000,second+1);
    }

    private static void velocityOnly(boolean delayed) {
        DeadReckoning ins=new DeadReckoning();
        check(ins.anchor(point(0,5,0),180,.5,80,1,T),"initialize");
        for (int i=1;i<=120;i++) {
            long t=T+i*S/20;
            check(ins.acceleration(t,0,0,t),"continuous frames");
            if (i>=40 && i<=80 && i%20==0) {
                Selector.Fix weak=point(i/20,150,150*i/20);
                DeadReckoning.Prediction before=ins.observeEstimate(t);
                check(!ins.anchor(weak,150,2,90,1,t),"weak position rejected");
                if (!delayed) ins.observeReference(weak,150,2,90,1,t);
                DeadReckoning.Prediction after=ins.observeEstimate(t);
                check(after.latitude==before.latitude && after.longitude==before.longitude
                        && after.uncertaintyMeters==before.uncertaintyMeters && after.anchorElapsed==T,
                        "no position, age or uncertainty reset");
                if (i<80) check(Math.abs(after.speedMetersPerSecond-180)<.01,"wait for confirmation");
            }
            if (delayed && i>=44 && i<=84 && i%20==4)
                ins.observeReference(point(i/20,150,150*(i/20)),150,2,90,1,t);
        }
        DeadReckoning.Prediction out=ins.predict(T+6*S);
        check(Math.abs(out.speedMetersPerSecond-150)<.01 && Math.abs(out.bearingDegrees-90)<.01,
                "validated eastward velocity");
        check(ins.lastGnssVelocityNanos()==T+4*S && out.velocityAidElapsed==0 && out.anchorElapsed==T,
                "GNSS velocity update is distinct from fused velocity and alignment");
        check(ins.anchor(point(6,5,900),150,1,90,1,T+6*S) && ins.lastGnssVelocityNanos()==0,
                "fresh alignment clears the aid");
    }

    private static void overlappingUpdates() {
        DeadReckoning ins=new DeadReckoning();
        check(ins.anchor(point(0,5,0),180,.5,90,1,T),"initialize");
        for (int i=1;i<=90;i++) {
            long t=T+i*S/20;
            check(ins.acceleration(t,0,0,t),"continuous frames");
            if (i<50 || i%10!=0) continue;
            // At 2 Hz and 500 ms latency each next measurement falls exactly
            // on the frame at which the preceding velocity was applied.
            long stamp=t-S/2;
            double[] p=DeadReckoning.offset(0,179.999,150*(stamp-T)/1e9,0);
            Selector.Fix fix=new Selector.Fix("gps",p[0],p[1],120,stamp,false,1000+i,i);
            ins.observeReference(fix,150,1,90,1,t);
            if (i>=70) check(Math.abs(ins.predict(t).speedMetersPerSecond-150)<.01,
                    "successive delayed observations must not repeat a speed correction");
        }
    }

    public static void main(String[] args) {
        overlappingUpdates();
        velocityOnly(false);
        velocityOnly(true);
        GnssVelocityAid v=new GnssVelocityAid();
        for (int i=1;i<=8;i++) {
            check(v.observe(point(i,100,0),150,2,90,1)==null,"copied positions");
            check(v.observe(point(i,100,150*i),150,2,90,1)==null,"duplicate timestamp");
        }
        for (int i=9;i<=14;i++) {
            check(v.observe(point(i,100,150*i),150,2,90,i%3==0?10:1)==null,"bad bearing splits run");
        }
        check(v.observe(point(17,150,2550),150,2,90,1)==null,"gap resets evidence");
        check(v.observe(point(18,150,2700),150,2,90,1)==null,"two fixes insufficient");
        check(v.observe(point(19,150,2850),150,2,90,1)!=null,"confirmed velocity");
        check(v.observe(point(20,150,3000),150,2,270,1)==null,"reversed velocity rejected");
        System.out.println("GNSS velocity aid tests passed");
    }
}

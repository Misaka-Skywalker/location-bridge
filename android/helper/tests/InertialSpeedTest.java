package org.locationbridge.source;

public final class InertialSpeedTest {
    private static final long S = Selector.SECOND;
    private static final long START = 100*S;
    private final DeadReckoning ins = new DeadReckoning();
    private long time = START;

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }
    private Selector.Fix fix(String source, double east, double accuracy) {
        return fix(source,east,accuracy,time);
    }
    private Selector.Fix fix(String source, double east, double accuracy, long elapsed) {
        double[] point = DeadReckoning.offset(40,179.99,east,0);
        return new Selector.Fix(source,point[0],point[1],accuracy,elapsed,false,1000+(elapsed-START)/1_000_000L,elapsed);
    }
    private InertialSpeedTest() {
        check(ins.anchor(fix("gps",0,5),45,.3,90,2,time),"initial GNSS");
    }
    private void advance(int seconds) {
        long until = time+seconds*S;
        while (time<until) {
            time+=S/10;
            check(ins.acceleration(time,0,0,time),"continuous IMU");
        }
    }
    private void reference(String source, double east, double accuracy) {
        ins.observeReference(fix(source,east,accuracy),Double.NaN,Double.NaN,Double.NaN,Double.NaN,time);
    }
    private boolean disputed() { return "disagree".equals(ins.estimate(time).speedCheck); }
    private static void station() {
        InertialSpeedTest t = new InertialSpeedTest();
        t.advance(10);
        for (String source : new String[]{"network","fused"}) t.reference(source,0,142);
        t.advance(76);
        for (String source : new String[]{"network","fused"}) t.reference(source,37,78);
        check(!t.disputed(),"duplicate providers cannot confirm a single interval");
        check("check".equals(t.ins.estimate(t.time).speedCheck),"one precise large mismatch requests a speed check");
        t.advance(38); t.reference("fused",38,78);
        check(t.disputed(),"two contrary intervals flag the station overrun");
        check(t.ins.predict(t.time).speedMetersPerSecond==45,"coarse fixes do not fabricate zero speed");
        t.advance(200);
        check(t.disputed(),"loss of references cannot restore confidence");
        check(t.ins.anchor(t.fix("gps",38,4),0,.15,Double.NaN,Double.NaN,t.time),"stationary GNSS");
        check(!t.disputed() && t.ins.estimate(t.time).speedMetersPerSecond==0,"actual GNSS restores speed");
    }
    private static void falseAlarms() {
        InertialSpeedTest t = new InertialSpeedTest();
        t.advance(10); t.reference("network",450,25);
        t.advance(30); t.reference("network",8000,25);
        t.advance(30); t.reference("network",3150,25);
        check(!t.disputed(),"one intermediate outlier cannot manufacture a persistent discrepancy");
        for(int i=0;i<8;i++) {t.advance(30); t.reference("network",3150,25);}
        check(!t.disputed(),"re-timestamped identical coordinates cannot establish a stop");
        for(int i=0;i<8;i++) {
            t.advance(30);
            t.reference("network",(t.time-START)/(double)S*45,25);
            check(!t.disputed(),"matching displacement across the date line");
        }
    }
    private static void measuredVelocity() {
        InertialSpeedTest t = new InertialSpeedTest();
        for(int i=0;i<3;i++) {
            t.advance(30);
            t.ins.observeReference(t.fix("fused",i*300,7),10,.25,90,2,t.time);
        }
        DeadReckoning.Prediction p=t.ins.predict(t.time);
        check("no_alert".equals(p.speedCheck) && Math.abs(p.speedMetersPerSecond-10)<.01,"use corroborated fused velocity");
        check(p.velocityAidElapsed==t.time && p.anchorElapsed==START,"velocity update preserves the position anchor");
        double lon=p.longitude;
        t.advance(1);
        check(Math.abs(t.ins.predict(t.time).longitude-lon-10/(111320*Math.cos(Math.toRadians(40))))<1e-6,
                "future propagation uses the corrected speed");
    }
    private static InertialSpeedTest beforeVelocityAid() {
        InertialSpeedTest t=new InertialSpeedTest();
        t.advance(30);
        t.ins.observeReference(t.fix("fused",0,7),10,.25,90,2,t.time);
        t.advance(30);
        t.ins.observeReference(t.fix("fused",300,7),10,.25,90,2,t.time);
        t.advance(30);
        return t;
    }
    private static void asynchronousVelocity() {
        InertialSpeedTest early=beforeVelocityAid(), late=beforeVelocityAid();
        long measuredAt=early.time+25_000_000L;
        long frameAt=early.time+100_000_000L;
        Selector.Fix fix=early.fix("fused",600.25,7,measuredAt);
        early.ins.observeReference(fix,10,.25,90,2,measuredAt);
        DeadReckoning.Prediction before=early.ins.predict(measuredAt);
        check(before.speedMetersPerSecond==45 && before.velocityAidElapsed==0,
                "a fix cannot update a sensor prediction before the measurement time");
        check(early.ins.acceleration(frameAt,8,0,frameAt) && late.ins.acceleration(frameAt,8,0,frameAt),
                "the sensor frame crosses the measurement time");
        DeadReckoning.Prediction uncorrected=late.ins.predict(frameAt);
        late.ins.observeReference(fix,10,.25,90,2,frameAt);
        for (InertialSpeedTest t : new InertialSpeedTest[]{early,late}) {
            DeadReckoning.Prediction after=t.ins.predict(frameAt);
            // The modeled interval uses (0+8)/2 m/s², with 75ms after the fix.
            check(Math.abs(after.speedMetersPerSecond-10.3)<1e-8,
                    "velocity aid retains acceleration after the measurement");
            check(after.velocityAidElapsed==measuredAt && after.elapsed==frameAt,
                    "the prediction and the velocity aid retain their own timestamps");
            check(after.latitude==uncorrected.latitude && after.longitude==uncorrected.longitude
                            && after.anchorElapsed==START && after.uncertaintyMeters==uncorrected.uncertaintyMeters,
                    "callback order does not rewrite the propagated position or its GNSS datum");
        }
    }
    private static void stalePendingVelocity() {
        InertialSpeedTest t=beforeVelocityAid();
        long measuredAt=t.time+25_000_000L;
        long frameAt=t.time+100_000_000L;
        long now=measuredAt+200_000_000L;
        t.ins.observeReference(t.fix("fused",600.25,7,measuredAt),10,.25,90,2,measuredAt);
        check(t.ins.acceleration(frameAt,0,0,now),"late IMU delivery can still propagate");
        check(t.ins.predict(now).velocityAidElapsed==0 && t.ins.predict(now).speedMetersPerSecond==45,
                "a waiting velocity aid expires when the matching IMU frame arrives too late");
    }
    private static void withdrawnPendingVelocity() {
        InertialSpeedTest t=beforeVelocityAid();
        long measuredAt=t.time+25_000_000L;
        long frameAt=t.time+100_000_000L;
        t.ins.observeReference(t.fix("fused",600.25,7,measuredAt),10,.25,90,2,measuredAt);
        t.ins.forgetReference("fused");
        check(t.ins.acceleration(frameAt,0,0,frameAt),"withdrawal leaves IMU propagation available");
        check(t.ins.predict(frameAt).velocityAidElapsed==0 && t.ins.predict(frameAt).speedMetersPerSecond==45,
                "a waiting velocity aid is canceled when the provider is withdrawn");
    }
    private static void misleadingVelocity() {
        for (int mode=0;mode<4;mode++) {
            InertialSpeedTest t=new InertialSpeedTest();
            for (int i=0;i<3;i++) {
                t.advance(30);
                double east=mode==0 ? i : i*300;
                Selector.Fix f=t.fix("fused",east,7);
                double speed=mode==0 ? 0 : 10;
                long now=mode==3 ? t.time+200_000_000L : t.time;
                t.ins.observeReference(f,speed,mode==1 ? Double.NaN : .25,mode==2 ? 0 : 90,2,now);
            }
            check(t.disputed() && t.ins.estimate(t.time).velocityAidElapsed==0,
                    "jitter at reported zero, missing accuracy, wrong course and delayed velocity cannot reset INS");
        }
    }
    private static void curvedTrack() {
        InertialSpeedTest t=new InertialSpeedTest();
        double rate=Math.PI/60; // Complete a circle in two minutes.
        double radius=45/rate;
        for(int i=1;i<=1800;i++) {
            t.time+=S/10;
            double angle=i*.1*rate;
            check(t.ins.acceleration(t.time,-45*rate*Math.sin(angle),45*rate*Math.cos(angle),t.time),"turn IMU");
            if (i%300!=0) continue;
            double[] xy=DeadReckoning.offset(40,179.99,radius*Math.sin(angle),radius*(1-Math.cos(angle)));
            t.ins.observeReference(new Selector.Fix("fused",xy[0],xy[1],5,t.time,false,1000,i),
                    Double.NaN,Double.NaN,Double.NaN,Double.NaN,t.time);
            check("no_alert".equals(t.ins.estimate(t.time).speedCheck),"compare chords across turns");
        }
    }
    private static void weakBraking() {
        InertialSpeedTest t=new InertialSpeedTest();
        for(int i=0;i<3000;i++) {
            t.time+=S/10;
            check(t.ins.acceleration(t.time,-.01,0,t.time),"small acceleration accepted");
        }
        check(Math.abs(t.ins.estimate(t.time).speedMetersPerSecond-42)<1e-8,"sustained gentle braking changes speed by 3 m/s");
    }
    public static void main(String[] args) {
        station(); falseAlarms(); measuredVelocity(); asynchronousVelocity(); stalePendingVelocity();
        withdrawnPendingVelocity(); misleadingVelocity(); curvedTrack(); weakBraking();
        System.out.println("InertialSpeed tests passed");
    }
}

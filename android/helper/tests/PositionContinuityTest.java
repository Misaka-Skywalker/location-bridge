package org.locationbridge.source;

/** Admission, alignment and publication must agree even when poll times vary. */
public final class PositionContinuityTest {
    private static final long S=Selector.SECOND, T=200*S;
    private static final double NA=Double.NaN;
    private final DeadReckoning ins=new DeadReckoning();
    private final NativeLocationPolicy policy=new NativeLocationPolicy(ins::forgetReference);
    private final PositionPublication pub=new PositionPublication();
    private long now=T;

    private static void check(boolean valid,String message) {
        if (!valid) throw new AssertionError(message);
    }
    private static Selector.Fix gps(long time,double east,double accuracy) {
        return new Selector.Fix("gps",0,east/111320,accuracy,time,false,time/1000000,time);
    }
    private void advance(long end) {
        for (long t=now+S/20;t<=end;t+=S/20) ins.acceleration(t,0,0,t);
        now=end;
    }
    private boolean receive(double east,double accuracy) {
        Selector.Fix point=gps(now,east,accuracy);
        if (!policy.offer(point,now,ins.observeEstimate(now),0,.1,NA,NA)) {
            if ("inaccurate".equals(policy.lastOfferReason("gps"))) pub.clearGpsMotion();
            return false;
        }
        pub.observeGpsMotion(now,now,0,.1,NA,NA,accuracy);
        ins.anchor(point,0,.1,NA,NA,now);
        return true;
    }
    private PositionPublication.Output poll() {
        return pub.selectFrom(policy,ins.estimate(now),now);
    }
    private void stationary(boolean pollOften) {
        for (int i=0;i<=4;i++) {
            advance(T+i*S);
            check(receive(0,16),"normal stationary fixes calibrate");
            if (pollOften) poll();
        }
        check(poll().elapsed==T+4*S,"initial hold");
        advance(T+13*S);
        check(!receive(350,10),"unconfirmed rest jump must not enter the calibration path");
        check(ins.lastAnchorNanos()==T+4*S,"prior anchor survives");
        for (int i=0;i<8;i++) check(poll().elapsed==T+4*S,"polls cannot confirm a relocation");
        advance(T+13*S+S/2);
        check(!receive(0,1200) && poll().elapsed==T+4*S,"bad callback must not release the jump");
        advance(T+15*S);
        PositionPublication.Output out=poll();
        check(out!=null && out.prediction!=null && Math.abs(out.prediction.longitude)<1e-8,
                "only the old stationary solution may take over");
        advance(T+16*S);
        check(!receive(351,10),"a gap resets the new cluster");
        advance(T+17*S);
        check(!receive(350,10),"two samples cannot move the anchor");
        advance(T+18*S);
        check(receive(350,10) && ins.lastAnchorNanos()==now,"three fresh agreeing fixes may realign");
        check(Math.abs(poll().position.longitude*111320-350)<.01,"publish confirmed GNSS exactly once");
    }
    private static DeadReckoning.Prediction prediction(long time,long anchor,double east,double speed,double course) {
        return new DeadReckoning.Prediction(0,east/111320,3000,speed,course,time,anchor,
                time/1000000,(time-anchor)/1e6,false,0,"no_alert",0,null,0);
    }
    private static PositionPublication fastStart(Selector.Fix fix) {
        PositionPublication publication=new PositionPublication();
        publication.observeGpsMotion(T,T,200,1,90,1,fix.accuracy);
        publication.select(fix,null,T);
        return publication;
    }
    private static void weakHandover() {
        Selector.Fix weak=gps(T,0,100);
        long t=T+2*S;
        DeadReckoning.Prediction good=prediction(t,T-60*S,415,201,90);
        PositionPublication p=fastStart(weak);
        check(p.select(weak,good,t).prediction==good,"aligned high-speed INS avoids a 10 s freeze on a weak point");
        check(p.select(weak,null,t+S/4)==null,"do not replay the same point if INS drops out");
        for (DeadReckoning.Prediction bad:new DeadReckoning.Prediction[]{
                prediction(t,T-60*S,415,200,270), prediction(t,T-60*S,950,200,90),
                prediction(t,T-60*S,415,100,90),prediction(t-S,T-60*S,200,200,90)}) {
            check(fastStart(weak).select(weak,bad,t).measured==weak,"reject divergent or stale INS");
        }
        p=fastStart(weak);
        p.setSourcePreferences(SourcePreferences.AUTO.withPreferred("gps"));
        check(p.select(weak,good,t).measured==weak,"manual GNSS retains control");
    }
    private static void expiryIsNotEvidence() {
        Selector.Fix weak=gps(T,0,100);
        PositionPublication p=fastStart(weak);
        long time=T+11*S;
        check(p.select(null,prediction(time,T-60*S,-2200,200,270),time)==null && p.handoverRejected(),
                "GPS expiry cannot validate an older INS running in the opposite direction");
        check(p.select(null,prediction(time+2*S,T-60*S,-2600,200,270),time+2*S)==null,
                "another poll cannot erase a veto on this anchor");
        check(p.select(null,prediction(time+3*S,T+S,2800,200,90),time+3*S)!=null,
                "a new alignment is eligible");
    }
    private void lateStationaryFix() {
        for (int i=0;i<=4;i++) {
            advance(T+i*S);
            receive(0,12);
            poll();
        }
        advance(T+16*S);
        check(poll().prediction!=null,"stationary INS still fresh");
        check(!receive(350,10),"a supported stationary track remains protected after GPS expiry");
        advance(T+19*S);
        Selector.Fix late=gps(now-2*S,350,10);
        check(!policy.offer(late,now,ins.observeEstimate(now),0,.1,NA,NA),
                "delayed observation cannot release the unconfirmed cluster");
        check(receive(0,10) && poll().measured!=null,"a return to the old stop clears the pending jump");
    }
    private static void fallbackCannotForgetGnss() {
        NativeLocationPolicy p=new NativeLocationPolicy();
        p.offer(gps(T,0,10),T);
        Selector.Fix nearby=new Selector.Fix("network",0,0,15,T+11*S,false,1,2);
        check(p.offer(nearby,nearby.elapsed) && p.selected(nearby.elapsed)==nearby,"nearby standby");
        for (int i=22;i<=24;i++) {
            long t=T+i*S;
            Selector.Fix remote=new Selector.Fix("network",0,.55,15,t,false,1,i);
            check(!p.offer(remote,t),"an intermediate fallback cannot erase a GNSS travel bound");
        }
    }
    private static void shortImuGap() {
        NativeLocationPolicy policy=new NativeLocationPolicy();
        PositionPublication p=new PositionPublication();
        p.selectFrom(policy,prediction(T,T-60*S,0,200,90),T);
        for (int i=1;i<=3;i++) {
            long t=T+i*S;
            boolean ok=policy.offer(gps(t,200*i+2500,15),t,null,200,1,90,1);
            check(ok==(i==3),"brief IMU gap cannot let one distant GPS reset a recently published track");
            p.selectFrom(policy,null,t);
        }
        check(policy.superseded(prediction(T+4*S,T-60*S,800,200,90)),
                "the conflicting old anchor must stay suppressed after confirmation");
    }
    private static PositionPublication.Output moving(PositionPublication p,long t,double east,double v,double sigma) {
        Selector.Fix fix=gps(t,east,12);
        p.observeGpsMotion(t,t,v,sigma,90,1,fix.accuracy);
        PositionPublication.Output out=p.select(fix,null,t);
        check(out!=null && out.measured==fix && out.elapsed==t && out.position.accuracy==12,
                "aligned output keeps raw measurement time and accuracy");
        check(p.select(fix,null,t+S/10)==out,"no additional correction on duplicate polls");
        return out;
    }
    private static void fastRecovery() {
        PositionPublication p=new PositionPublication();
        p.select(null,prediction(T,T-100*S,0,200,90),T);
        double previous=Double.POSITIVE_INFINITY;
        for (int i=0;i<=3;i++) {
            long time=T+S/4+i*S;
            double east=1050+200*i;
            PositionPublication.Output out=moving(p,time,east,200,1);
            double remaining=east-out.position.longitude*111320;
            if (i==0) check(remaining>200 && remaining<=400.1 && "ins_recovery".equals(out.positionFilter),
                    "spread a moderate, coherent recovery without retaining a large bias");
            check(remaining>=-.01 && remaining<previous,"offset must converge monotonically");
            previous=remaining;
        }
        check(previous<.01,"return to raw GPS within three seconds");
        for (double east:new double[]{50,50+20000}) {
            p=new PositionPublication();
            p.select(null,prediction(T,T-100*S,0,200,90),T);
            PositionPublication.Output out=moving(p,T+S/4,east,200,1);
            check(out.position==out.measured,"do not manufacture a correction on agreement or across a large reset");
        }
        p=new PositionPublication();
        p.select(null,prediction(T,T-100*S,0,200,270),T);
        PositionPublication.Output reverse=moving(p,T+S/4,500,200,1);
        check(reverse.position==reverse.measured,"opposing tracks cannot be blended");
    }

    private static void corroboratedWeakVelocity() {
        PositionPublication p=new PositionPublication();
        Selector.Fix weak=null;
        for (int i=0;i<3;i++) {
            long t=T+i*S;
            weak=gps(t,200*i,190);
            p.observeGpsMotion(t,t,200,6,90,1.8,190);
            p.select(weak,null,t);
        }
        long t=T+4*S;
        DeadReckoning.Prediction good=prediction(t,T-20*S,805,201,90);
        check(p.select(weak,good,t).prediction==good,"corroborated fast track can bridge modest speed noise");
        p=new PositionPublication();
        p.observeGpsMotion(weak.elapsed,weak.elapsed,200,6,90,1.8,190);
        p.select(weak,null,weak.elapsed);
        check(p.select(weak,good,t).measured==weak,"one noisy velocity cannot authorize takeover");
    }
    private static void briefHandoverDoesNotEraseRawEvidence() {
        PositionPublication p=new PositionPublication();
        Selector.Fix first=gps(T,0,115);
        p.observeGpsMotion(T,T,200,2,90,1,115);
        p.select(first,null,T);
        long t=T+2*S;
        check(p.select(first,prediction(t,T-60*S,400,200,90),t).prediction!=null,"brief fallback");
        Selector.Fix middle=gps(t,400,120);
        p.observeGpsMotion(t,t,200,2,90,1,120);
        p.select(middle,null,t);
        Selector.Fix next=gps(t+S,600,120);
        p.observeGpsMotion(t+S,t+S,200,6,90,1,120);
        p.select(next,null,t+S);
        check(p.select(next,prediction(t+3*S,T-60*S,1010,200,90),t+3*S).prediction!=null,
                "an extra poll between three coherent measurements cannot force a 10 s freeze");
    }
    private static void endBlendOnRejection() {
        PositionPublication p=new PositionPublication();
        p.select(null,prediction(T,T-100*S,0,200,90),T);
        check(moving(p,T+S/4,1050,200,1).positionFilter!=null,"transition starts");
        p.setSourcePreferences(SourcePreferences.AUTO.withRejected("inertial",true));
        PositionPublication.Output out=moving(p,T+S+S/4,1250,200,1);
        check(out.position==out.measured,"rejecting INS ends its residual correction");
    }

    private static void dateLine() {
        PositionPublication p=new PositionPublication();
        p.select(null,prediction(T,T-100*S,179.999*111320,200,90),T);
        long t=T+S/4;
        PositionPublication.Output out=moving(p,t,-179.997*111320,200,1);
        check("ins_recovery".equals(out.positionFilter) && Math.abs(out.position.longitude)>179.99
                && Math.abs(out.position.longitude)<=180,"use the short arc at the date line");
        PositionPublication.Output gap=moving(p,t+5*S,-179.988*111320,200,1);
        check(gap.measured==gap.position,"a data gap ends the transition");
    }
    public static void main(String[] args) {
        new PositionContinuityTest().stationary(true);
        new PositionContinuityTest().stationary(false);
        weakHandover();
        shortImuGap();
        fastRecovery();
        corroboratedWeakVelocity();
        expiryIsNotEvidence();
        new PositionContinuityTest().lateStationaryFix();
        fallbackCannotForgetGnss();
        briefHandoverDoesNotEraseRawEvidence();
        endBlendOnRejection();
        dateLine();
        System.out.println("Position continuity tests passed");
    }
}

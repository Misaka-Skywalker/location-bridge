package org.locationbridge.source;

public final class EarlyInertialHandoverTest {
    private static final long S=Selector.SECOND, START=100*S;

    private static void check(boolean condition,String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static Selector.Fix fix(String source,long elapsed,double accuracy) {
        return new Selector.Fix(source,30,104,accuracy,elapsed,false,elapsed/1_000_000L,elapsed);
    }

    private static DeadReckoning.Prediction prediction(Selector.Fix gps,long elapsed,long anchor,double speed,
                                                     double uncertainty,double north,boolean coasting,long coastMillis) {
        double[] point=DeadReckoning.offset(gps.latitude,gps.longitude,70*(elapsed-gps.elapsed)/(double)S,north);
        return new DeadReckoning.Prediction(point[0],point[1],uncertainty,speed,90,elapsed,anchor,
                elapsed/1_000_000L,(elapsed-anchor)/1_000_000.0,coasting,coastMillis,"unavailable",0,null,0);
    }

    private static DeadReckoning.Prediction prediction(Selector.Fix gps,long elapsed) {
        return prediction(gps,elapsed,gps.elapsed,70,24,0,false,0);
    }

    private static PositionPublication started(Selector.Fix gps,double speed,double speedAccuracy) {
        PositionPublication publication=new PositionPublication();
        publication.observeGpsMotion(gps.elapsed,gps.elapsed,speed,speedAccuracy,90,1,gps.accuracy);
        check(publication.select(gps,null,gps.elapsed).measured==gps,"first fix is measured");
        return publication;
    }

    private static void continuity() {
        Selector.Fix gps=fix("gps",START,10);
        PositionPublication publication=started(gps,70,.5);
        PositionPublication.Output original=publication.lastOutput();
        long start=START+2*S;
        check(publication.select(gps,prediction(gps,start-1),start-1)==original,"keep GPS before two seconds");
        DeadReckoning.Prediction first=prediction(gps,start);
        PositionPublication.Output estimated=publication.select(gps,first,start);
        check(estimated.prediction==first && estimated.sequence>original.sequence && publication.earlyHandoverActive(),
                "coherent INS takes over at two seconds");
        check(publication.select(gps,first,start+S/10)==estimated,"poll does not mint a prediction sequence");
        check(publication.select(gps,null,start+S/2)==null && !publication.earlyHandoverActive(),
                "a temporary prediction loss cannot replay the same GPS");
        long resume=start+S;
        check(publication.select(gps,prediction(gps,resume),resume).sequence==estimated.sequence+1,
                "resumed INS advances the publication sequence once");
        Selector.Fix fused=fix("fused",resume+S/4,15);
        check(publication.select(fused,null,fused.elapsed).measured==fused && !publication.earlyHandoverActive(),
                "another selected provider can correct the prediction");
        check(publication.select(gps,null,resume+S/2)==null,"an intervening provider cannot revive old GPS");
        long next=resume+S;
        check(publication.select(gps,prediction(gps,next),next).prediction!=null,"INS continues after provider withdrawal");
        Selector.Fix fresh=fix("gps",next-S/4,12);
        check(publication.select(fresh,prediction(gps,next),next).measured==fresh && !publication.earlyHandoverActive(),
                "usable returning GPS corrects immediately even when it predates the last INS sample");
        check(publication.select(gps,null,next+S)==null,"the previous anchor cannot replay after a correction");
    }

    private static void gates() {
        Selector.Fix gps=fix("gps",START,10);
        long now=START+2*S;
        DeadReckoning.Prediction good=prediction(gps,now);
        for (DeadReckoning.Prediction rejected : new DeadReckoning.Prediction[]{
                null,
                prediction(gps,now-S/2-1),
                prediction(gps,now+1),
                prediction(gps,now,START-1,70,24,0,false,0),
                prediction(gps,now,START,70,61,0,false,0),
                prediction(gps,now,START,70,24,55,false,0),
                prediction(gps,now,START,90,24,0,false,0),
                prediction(gps,now,START,70,24,0,true,0),
                prediction(gps,now,START,70,24,0,false,1)}) {
            PositionPublication publication=started(gps,70,.5);
            check(publication.select(gps,rejected,now).measured==gps && !publication.earlyHandoverActive(),
                    "missing, stale, mismatched, divergent or coasting INS keeps GPS");
        }
        Selector.Fix weak=fix("gps",START,40), fused=fix("fused",START,10);
        check(started(weak,70,.5).select(weak,good,now).prediction==good,"aligned GPS up to 50 m can hand over");
        check(started(fused,70,.5).select(fused,good,now).prediction==good,"valid INS preempts fused");
        check(started(gps,44.9,.5).select(gps,good,now).measured==gps,"ground speed keeps the old expiry");
        check(started(gps,70,6).select(gps,good,now).measured==gps,"uncertain speed keeps the old expiry");
        PositionPublication publication=started(gps,70,.5);
        publication.observeGpsMotion(START+S,START+S,70,.5,90,1,10);
        check(publication.select(gps,good,now).measured==gps,"newer GPS motion invalidates the old anchor as a handover candidate");
        publication=new PositionPublication();
        publication.observeGpsMotion(START,START,70,.5,90,1,10);
        check(publication.select(gps,good,now).measured==gps,"a fix must have been published before being superseded");
        now=START+11*S;
        check(started(weak,70,.5).select(weak,prediction(weak,now),now).prediction!=null,
                "ordinary INS fallback works after GPS expiry");
        publication=started(gps,70,.5);
        publication.select(gps,good,START+2*S);
        check(publication.select(gps,prediction(gps,now),now).prediction!=null && !publication.earlyHandoverActive(),
                "ordinary fallback continues after the early interval ends");
    }

    public static void main(String[] args) {
        continuity();
        gates();
        System.out.println("EarlyInertialHandover tests passed");
    }
}

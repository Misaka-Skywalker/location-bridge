package org.locationbridge.source;

/** Synthetic ground replays. Times are relative to START and distances are local metres. */
public final class LowSpeedTrackTest {
    private static final long S=Selector.SECOND, START=100*S;
    private static final double EAST=111319.4908, NORTH=110574.2758, NONE=Double.NaN;

    private static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static Selector.Fix fix(String source,int second,double east,double north,double accuracy) {
        return new Selector.Fix(source,north/NORTH,east/EAST,accuracy,START+second*S,false,
                1_700_000_000_000L+second*1000L,second+1);
    }

    private static double error(Selector.Fix f,double east,double north) {
        return Math.hypot(f.longitude*EAST-east,f.latitude*NORTH-north);
    }

    private static Selector.Fix gps(PositionPublication pub,int second,double east,double north,
                                    double accuracy,double speed,double sigma,double course,double courseError) {
        Selector.Fix raw=fix("gps",second,east,north,accuracy);
        long t=raw.elapsed;
        pub.observeGpsMotion(t,t,speed,sigma,course,courseError,accuracy);
        PositionPublication.Output out=pub.select(raw,null,t);
        check(out!=null && out.measured==raw && out.elapsed==t && out.position.elapsed==t
                && out.position.timestamp==raw.timestamp && out.position.sequence==raw.sequence
                && out.position.accuracy==accuracy && out.position.source.equals(raw.source),"raw provenance");
        check(pub.select(raw,null,t+S/4)==out,"polling cannot move a point or confirm a relocation");
        return out.position;
    }

    private static PositionPublication atRest() {
        PositionPublication pub=new PositionPublication();
        for (int i=0;i<=4;i++) gps(pub,i,0,0,16,0,.6,NONE,NONE);
        return pub;
    }

    private static void stationary() {
        PositionPublication pub=atRest();
        double[][] box={{30,0},{30,30},{0,30},{0,0}};
        for (int i=0;i<box.length;i++) {
            Selector.Fix p=gps(pub,5+i,box[i][0],box[i][1],16,.21,.65,NONE,NONE);
            check(error(p,0,0)<2,"no box track at rest");
        }
        Selector.Fix spike=gps(pub,9,76.5,0,117,2.42,3.7,7.5,72);
        check(error(spike,0,0)<2 && "stationary".equals(pub.lastOutput().positionFilter),
                "a poorly resolved speed spike is not a departure");
        check(error(gps(pub,10,0,0,132,0,1.17,NONE,NONE),0,0)<2,"return from spike");
        check(error(gps(pub,16,-49,0,22,.91,1.12,29,68),0,0)<2,"isolated fix after a six-second gap");
        check(error(gps(pub,17,0,0,9,0,.55,NONE,NONE),0,0)<2,"recovery uses the pre-gap reference");
        for (int i=1;i<=10;i++) {
            Selector.Fix walking=gps(pub,17+i,.8*i,0,6,.8,.1,90,5);
            check(error(walking,.8*i,0)<1,"resume genuine slow movement");
        }
    }

    private static void sustainedCorrection() {
        PositionPublication pub=atRest();
        for (int i=0;i<=20;i++) {
            Selector.Fix p=gps(pub,5+i,30+(i%2)*.1,0,5,0,.6,NONE,NONE);
            if (i<2) check(error(p,0,0)<2,"one or two displaced fixes cannot confirm a new cluster");
            if (i==20) check(error(p,30,0)<3,"converge to a persistent accurate correction");
        }
    }

    private static void crawl() {
        PositionPublication pub=atRest();
        for (int i=1;i<=45;i++) {
            Selector.Fix p=gps(pub,4+i,.32*i,0,24,.32,.04,90,4);
            check(error(p,.32*i,0)<.25,"a resolved slow roll is not a stop");
        }
        pub=atRest();
        for (int i=0;i<20;i++) {
            Selector.Fix p=gps(pub,5+i,i*.8,(i%2==0?7:-7),6,.8,.1,90,4);
            check(error(p,.8*i,0)<2,"walking speed cannot justify alternating lateral jumps");
        }
    }

    private static void weakPositionTurn() {
        PositionPublication pub=new PositionPublication();
        double speed=11, rate=Math.toRadians(5), radius=speed/rate, length=0;
        Selector.Fix last=null;
        for (int i=0;i<=18;i++) {
            double angle=rate*i, east=radius*(1-Math.cos(angle)), north=radius*Math.sin(angle);
            double jitter=i==0?0:i%2==0?65:-65;
            Selector.Fix p=gps(pub,i,east+jitter*Math.cos(angle),north-jitter*Math.sin(angle),
                    120,speed,1.3,5*i,12);
            check(error(p,east,north)<6,"follow the quarter circle at the measurement time");
            if (last!=null) {
                double step=error(p,last.longitude*EAST,last.latitude*NORTH);
                check(Math.abs(step-speed)<2,"weak positions preserve measured speed");
                length+=step;
            }
            last=p;
        }
        check(Math.abs(length-18*speed)<8,"preserve total travel through the turn");
    }

    private static void evidenceBoundaries() {
        PositionPublication pub=atRest();
        gps(pub,5,40,0,20,NONE,NONE,NONE,NONE);
        check(pub.lastOutput().position==pub.lastOutput().measured,"no speed is not zero speed");
        pub=atRest();
        Selector.Fix uncertainCourse=gps(pub,5,80,0,120,4,1.5,0,70);
        check(uncertainCourse.latitude==0 && error(uncertainCourse,0,0)<6,
                "an uncertain course cannot drive the track north or allow an 80 m jump");
        pub=atRest();
        Selector.Fix fused=fix("fused",5,40,0,20);
        check(pub.select(fused,null,fused.elapsed).position==fused,"do not mix providers");
        check(error(gps(pub,6,0,0,16,0,.6,NONE,NONE),0,0)==0,"fresh GPS after handover");
        Selector.Fix late=fix("gps",7,40,0,20);
        long now=late.elapsed+2*S;
        pub.observeGpsMotion(late.elapsed,late.elapsed,0,.6,NONE,NONE,20);
        check(pub.select(late,null,now).position==late,"stale motion cannot modify a delayed fix");
        check(pub.select(late,null,late.elapsed+10*S+1)==null,"never coast past GPS expiry");
    }

    private static void advance(DeadReckoning ins,long start,long end) {
        for (long t=start+S/10;t<=end;t+=S/10) check(ins.acceleration(t,0,0,t),"IMU continuity");
    }

    private static void consistentHandover() {
        PositionPublication pub=atRest();
        DeadReckoning ins=new DeadReckoning();
        check(ins.anchor(fix("gps",0,0,0,5),0,.1,NONE,NONE,START),"aligned origin");
        long now=START+15*S;
        advance(ins,START,now);
        DeadReckoning.Prediction prediction=ins.predict(now);
        PositionPublication.Output out=pub.select(null,prediction,now);
        check(out!=null && out.prediction==prediction && !pub.handoverRejected(),
                "a matching estimate remains available after GPS expiry");
    }

    private static void conflictingHandover(double startEast,double speed) {
        PositionPublication pub=atRest();
        DeadReckoning ins=new DeadReckoning();
        check(ins.anchor(fix("gps",0,startEast,0,5),speed,.1,90,1,START),"old anchor");
        long t=START+15*S;
        advance(ins,START,t);
        check(pub.select(null,null,t-S/4)==null,"brief outage before an estimate arrives");
        for (int i=0;i<4;i++,t+=S) {
            DeadReckoning.Prediction prediction=ins.predict(t);
            check(prediction!=null && pub.select(null,prediction,t)==null && pub.handoverRejected(),
                    "new estimates from the same conflicting anchor must stay blocked");
            check(pub.select(null,prediction,t+S/4)==null,"repeat poll cannot bypass veto");
            advance(ins,t,t+S);
        }
        check(ins.anchor(fix("gps",19,0,0,5),0,.1,NONE,NONE,t),"new GNSS calibration");
        advance(ins,t,t+2*S);
        DeadReckoning.Prediction recovered=ins.predict(t+2*S);
        PositionPublication.Output out=pub.select(null,recovered,t+2*S);
        check(out!=null && out.prediction==recovered && !pub.handoverRejected(),"new anchor restores INS");
    }

    private static void recovery() {
        for (double accuracy:new double[]{6,120}) {
            PositionPublication pub=atRest();
            DeadReckoning ins=new DeadReckoning();
            check(ins.anchor(fix("gps",0,0,0,5),0,.1,NONE,NONE,START),"aligned");
            long t=START+15*S;
            advance(ins,START,t);
            check(pub.select(null,ins.predict(t),t).prediction!=null,"compatible INS stays eligible");
            Selector.Fix p=gps(pub,16,80,0,accuracy,0,.6,NONE,NONE);
            if (accuracy>50) check(error(p,0,0)<4 && "ins_recovery".equals(pub.lastOutput().positionFilter),
                    "bridge a weak adjacent fix inside its uncertainty");
            else check(error(p,80,0)<.01,"precise GPS must immediately replace INS");
        }
    }

    private static void opposingTracks() {
        PositionPublication pub=new PositionPublication();
        gps(pub,4,40,0,110,10,.5,270,2);
        DeadReckoning ins=new DeadReckoning();
        check(ins.anchor(fix("gps",0,0,0,5),10,.1,90,1,START),"eastbound INS");
        long t=START+15*S;
        advance(ins,START,t);
        check(pub.select(null,ins.predict(t),t)==null && pub.handoverRejected(),
                "matching speed and position do not excuse opposite courses");
    }

    public static void main(String[] args) {
        stationary();
        crawl();
        sustainedCorrection();
        weakPositionTurn();
        evidenceBoundaries();
        recovery();
        opposingTracks();
        consistentHandover();
        conflictingHandover(120,0);
        conflictingHandover(-80,20); // Position matches at second four, speed disagrees.
        System.out.println("Low speed track tests passed");
    }
}

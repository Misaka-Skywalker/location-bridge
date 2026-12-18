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
        for (int i=0;i<600;i++) {
            Selector.Fix p=gps(pub,5+i,10,i%2==0?4:-4,20,0,.6,NONE,NONE);
            check(error(p,0,0)<.01,"stationary drift does not accumulate throughout a stop");
        }
        pub=atRest();
        for (int i=0;i<=20;i++) {
            Selector.Fix p=gps(pub,5+i,30+(i%2)*.1,0,5,0,.6,NONE,NONE);
            if (i<2) check(error(p,0,0)<2,"one or two displaced fixes cannot confirm a new cluster");
            if (i==20) check(error(p,30,0)<3,"converge to a persistent accurate correction");
        }
    }

    private static void stationaryDriftNeedsACluster() {
        PositionPublication pub=atRest();
        for (int i=1;i<=20;i++) {
            int drift=5*Math.min(i,20-i);
            Selector.Fix p=gps(pub,4+i,drift,0,5,0,.6,NONE,NONE);
            check(error(p,0,0)<.01,"small adjacent steps do not confirm a fixed relocation");
        }
    }

    private static PositionPublication.Output stationaryOffer(PositionPublication pub,Selector.Fix raw) {
        pub.observeGpsMotion(raw.elapsed,raw.elapsed,0,.6,NONE,NONE,raw.accuracy);
        return pub.select(raw,null,raw.elapsed);
    }

    private static void isolatedStationaryRelocation() {
        PositionPublication pub=atRest();
        PositionPublication.Output stationary=pub.lastOutput();
        Selector.Fix spike=fix("gps",5,350,0,10);
        check(stationaryOffer(pub,spike)==stationary,"a stationary jump does not publish fresh coordinates");
        check(pub.select(spike,null,spike.elapsed+S/2)==stationary,"polls cannot confirm the jump");
        check(error(gps(pub,6,0,0,10,0,.6,NONE,NONE),0,0)<.01,"GPS resumes at the original stop");

        pub=atRest();
        stationary=pub.lastOutput();
        check(stationaryOffer(pub,spike)==stationary,"new cluster starts unconfirmed");
        Selector.Fix other=fix("gps",6,375,0,10);
        check(stationaryOffer(pub,other)==stationary,"a second cluster does not confirm the first one");
        check(stationaryOffer(pub,fix("gps",7,376,0,10))==stationary,"two nearby points cannot release the hold");
        Selector.Fix confirmed=fix("gps",8,374,0,10);
        check(stationaryOffer(pub,confirmed).position==confirmed,"a persistent new cluster can re-center a stop");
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
        pub=atRest();
        double previous=0;
        for (int i=1;i<=20;i++) {
            Selector.Fix p=gps(pub,4+i,.6*i+(i%2==0?-3:3),0,24,.6,.1,90,4);
            double east=p.longitude*EAST;
            check(east>previous && error(p,.6*i,0)<1,"a slow roll cannot be pulled backward by noise");
            previous=east;
        }
    }

    private static void weakMotionAroundStop() {
        PositionPublication pub=atRest();
        for (int i=0;i<12;i++) {
            double speed=i%2==0?2.1:3.5;
            Selector.Fix p=gps(pub,10+i,i%2==0?8:-9,0,10,speed,2,90,60);
            check(error(p,0,0)<.01,"uncertain speeds during a stop cannot restart travel");
        }
        check(error(gps(pub,22,.8,0,6,.8,.1,90,4),.8,0)<.25,"resume a resolved crawl immediately");
    }

    private static void noisyDirectedSpeedCanBeAStop() {
        PositionPublication pub=atRest();
        for (int i=5;i<=14;i++) {
            Selector.Fix p=gps(pub,i,i%2==0?8:-9,0,12,3,2,90,30);
            check(error(p,0,0)<.01,"a nominal course cannot corroborate speed near its reported error");
        }
        check(error(gps(pub,15,.8,0,6,.8,.1,90,4),.8,0)<.25,"resolved walking resumes on the first sample");

        pub=atRest();
        int second=5;
        for (;second<=23;second++) gps(pub,second,1.25*(second-4),0,20,1.25,.8,NONE,NONE);
        check(pub.lastOutput().position.longitude*EAST>0,"steady coordinate travel eventually releases uncertain low speed");
        for (;second<=60;second++) gps(pub,second,1.25*(second-4),0,20,1.25,.8,NONE,NONE);
        check(error(pub.lastOutput().position,70,0)<3,"weak but genuine movement does not stay frozen");
    }

    private static void intermittentSpeedDoesNotEraseStop() {
        PositionPublication pub=atRest();
        for (int i=5;i<=24;i++) {
            Selector.Fix p=gps(pub,i,i%2==0?45:-48,0,65,i%2==0?.8:NONE,i%2==0?5.5:NONE,NONE,NONE);
            check(error(p,0,0)<.01,"missing or unusable speeds do not erase a confirmed stop");
        }
        for (int i=25;i<=45;i++) gps(pub,i,1.3*(i-24),0,10,NONE,NONE,NONE,NONE);
        check(error(pub.lastOutput().position,1.3*21,0)<3,"consistent travel can release a hold without a speed field");

        pub=new PositionPublication();
        for (int i=0;i<4;i++) gps(pub,i,4*i,0,10,4,.5,90,8);
        Selector.Fix p=gps(pub,4,16,0,10,NONE,NONE,NONE,NONE);
        check(p==pub.lastOutput().measured,"speed loss while moving must not invent a stop");

        pub=atRest();
        for (int i=5;i<=15;i++) {
            p=gps(pub,i,6*(i-4),0,120,NONE,NONE,NONE,NONE);
            check(error(p,0,0)<.01,"several steps inside weak GPS uncertainty do not establish travel without speed");
        }
        for (int i=16;i<=40;i++) gps(pub,i,1.4*(i-15),0,10,NONE,NONE,NONE,NONE);
        check(error(pub.lastOutput().position,35,0)<3,"clear sustained travel resumes after weak observations");
    }

    private static void taxiGap() {
        PositionPublication pub=new PositionPublication();
        gps(pub,0,0,0,150,12,.8,90,8);
        gps(pub,1,12,0,150,12,.8,90,8);
        Selector.Fix p=gps(pub,4,45,160,220,12,1.6,90,16);
        check(error(p,48,0)<4,"bridge a three-second gap with measured travel");
        check(error(gps(pub,5,60,154,225,12,1.5,90,16),60,0)<9,
                "avoid a delayed lateral jump when the next weak fix arrives");

        pub=new PositionPublication();
        gps(pub,0,0,0,4,.81,.73,306,13);
        Selector.Fix uncertain=gps(pub,5,-8.2,6.7,14,1.09,1.57,317,81);
        double travel=error(uncertain,0,0);
        check(travel>4 && travel<6.5,"two low speeds bound gap travel even with no usable course");
        Selector.Fix afterLongGap=gps(pub,11,-10,9,14,1.09,1.57,317,81);
        check(afterLongGap==pub.lastOutput().measured,"a long gap can begin a new track");
    }

    private static PositionPublication.Output offer(PositionPublication pub,Selector.Fix raw) {
        pub.observeGpsMotion(raw.elapsed,raw.elapsed,8,.8,90,8,raw.accuracy);
        return pub.select(raw,null,raw.elapsed);
    }

    private static void confirmRelocation() {
        PositionPublication pub=new PositionPublication();
        gps(pub,0,0,0,60,8,.8,90,8);
        gps(pub,1,8,0,60,8,.8,90,8);
        PositionPublication.Output original=pub.lastOutput();
        Selector.Fix jumped=fix("gps",9,60,390,14);
        check(offer(pub,jumped)==original,"unconfirmed relocation keeps the same sample and sequence");
        check(pub.select(jumped,null,10*S+START+S/2)==original,"polls cannot confirm a jump");
        check(pub.select(jumped,null,11*S+START+1)==null,"old fix still expires on schedule");
        Selector.Fix unstable=fix("gps",12,-30,365,13);
        check(offer(pub,unstable)==null,"positions that are still moving between clusters cannot relocate");
        Selector.Fix second=fix("gps",13,-22,365,12);
        check(offer(pub,second)==null,"two fixes cannot relocate");
        Selector.Fix confirmed=fix("gps",14,-14,366,11);
        PositionPublication.Output out=offer(pub,confirmed);
        check(out!=null && out.position==confirmed && out.sequence==original.sequence+1,
                "publish the confirmed point at its own measurement time");
        check(error(gps(pub,15,-6,366,11,8,.8,90,8),-6,366)<.1,"resume genuine motion after relocation");

        pub=new PositionPublication();
        gps(pub,0,0,0,60,8,.8,90,8);
        gps(pub,1,8,0,60,8,.8,90,8);
        offer(pub,jumped);
        for (int i=10;i<=15;i++) {
            Selector.Fix candidate=fix("gps",i,60,390+40*(i%2),14);
            out=offer(pub,candidate);
            if (i==15) check(out!=null && out.position==candidate,"reacquisition cannot stay locked");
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

    private static void missingSpeedStillChecksHandover() {
        PositionPublication pub=atRest();
        gps(pub,5,20,0,20,NONE,NONE,NONE,NONE);
        DeadReckoning ins=new DeadReckoning();
        check(ins.anchor(fix("gps",0,120,0,5),0,.1,NONE,NONE,START),"old nearby stationary anchor");
        long now=START+16*S;
        advance(ins,START,now);
        DeadReckoning.Prediction prediction=ins.predict(now);
        check(pub.select(null,prediction,now)==null && pub.handoverRejected(),
                "missing speed cannot hide an INS position conflict at a confirmed stop");

        pub=new PositionPublication();
        for (int sec=1;sec<5;sec++) gps(pub,sec,4*sec,0,16,4,.2,90,1);
        gps(pub,5,20,0,16,NONE,NONE,NONE,NONE);
        ins=new DeadReckoning();
        check(ins.anchor(fix("gps",0,500,0,5),4,.1,90,1,START),"old moving anchor far from GPS");
        advance(ins,START,now);
        check(pub.select(null,ins.predict(now),now)==null && pub.handoverRejected(),
                "a missing speed cannot hide a large position conflict while moving");
    }

    private static PositionPublication bridge(DeadReckoning ins,double speed) {
        PositionPublication pub=new PositionPublication();
        gps(pub,4,4*speed,0,16,speed,.1,90,1);
        check(ins.anchor(fix("gps",0,0,0,5),speed,.1,90,1,START),"aligned");
        long t=START+15*S;
        advance(ins,START,t);
        PositionPublication.Output out=pub.select(null,ins.predict(t),t);
        check(out!=null && out.prediction!=null,"compatible INS stays eligible");
        return pub;
    }

    private static void recovery() {
        for (double accuracy:new double[]{6,120}) {
            PositionPublication pub=bridge(new DeadReckoning(),0);
            Selector.Fix p=gps(pub,16,80,0,accuracy,0,.6,NONE,NONE);
            if (accuracy>50) check(error(p,0,0)<4 && "ins_recovery".equals(pub.lastOutput().positionFilter),
                    "bridge a weak adjacent fix inside its uncertainty");
            else check(error(p,80,0)<.01,"precise GPS must immediately replace INS");
        }
    }

    private static void repeatedWeakRecovery(int count) {
        DeadReckoning ins=new DeadReckoning();
        PositionPublication pub=bridge(ins,0);
        double previous=0;
        for (int i=0;i<count;i++) {
            Selector.Fix p=gps(pub,16+i,300+i*.2,0,200,0,1.7,NONE,NONE);
            double east=p.longitude*EAST;
            if (i<2) check(Math.abs(east)<.5,"unconfirmed weak fixes must not pull a stopped track away");
            check(east>=previous-.5 && east-previous<.36,"weak GPS cannot create taxi speeds at rest");
            previous=east;
        }
        if (count>3) check(previous>2,"consistent weak positions must gradually displace an old INS solution");
        // After only three fixes the published position may still agree with the old INS.
        long now=START+(15+count+11)*S;
        advance(ins,START+15*S,now);
        DeadReckoning.Prediction old=ins.predict(now);
        check(old!=null && pub.select(null,old,now)==null && pub.handoverRejected(),
                "a second outage cannot restore the contradicted INS track");
    }

    private static void isolatedWeakRecovery() {
        PositionPublication pub=bridge(new DeadReckoning(),0);
        check(error(gps(pub,16,0,0,120,19,1,90,3),0,0)<1,"a speed spike cannot move a matching fix");
        check(error(gps(pub,17,0,0,120,0,.6,NONE,NONE),0,0)<1,"no residual speed on the next fix");

        pub=bridge(new DeadReckoning(),0);
        check(error(gps(pub,16,300,0,200,0,1.7,NONE,NONE),0,0)<6,"suppress isolated weak fix");
        for (int i=17;i<=21;i++)
            check(error(gps(pub,i,0,0,200,0,1.7,NONE,NONE),0,0)<6,"discard the abandoned offset");

        pub=bridge(new DeadReckoning(),0);
        gps(pub,16,300,0,200,0,1.7,NONE,NONE);
        check(error(gps(pub,17,120,0,50,0,.2,NONE,NONE),120,0)<.01,
                "a good fix ends the weak recovery immediately");

        pub=bridge(new DeadReckoning(),0);
        check(error(gps(pub,16,420,0,200,0,1.7,NONE,NONE),420,0)<.01,
                "do not join tracks separated by more than twice the reported accuracy");

        pub=bridge(new DeadReckoning(),16);
        Selector.Fix slow=gps(pub,16,-40,0,220,6,3.2,65,34);
        check(error(slow,240,0)<25,"a speed change during taxi does not justify a 280 m jump");
    }

    private static void improvingAccuracy() {
        PositionPublication pub=new PositionPublication();
        double[] accuracy={80,25,10,7,6};
        double previous=-90;
        for (int i=0;i<accuracy.length;i++) {
            double raw=i==0?-90:10*i;
            Selector.Fix p=gps(pub,i,raw,0,accuracy[i],10,.5,90,3);
            double east=p.longitude*EAST;
            check(east>=previous && east-previous<50,"spread the eastbound correction across measurements");
            previous=east;
        }
        check(Math.abs(previous-40)<10,"recover a 90 m initial error in four seconds");
    }

    private static void staleAlignment() {
        PositionPublication pub=new PositionPublication();
        DeadReckoning ins=new DeadReckoning();
        check(ins.anchor(fix("gps",0,0,0,5),0,.1,NONE,NONE,START),"old stationary anchor");
        gps(pub,50,0,0,160,0,1.7,NONE,NONE);
        long t=START+61*S;
        advance(ins,START,t);
        check(pub.select(null,ins.predict(t),t).prediction!=null,"uninterrupted earlier prediction");
        check(error(gps(pub,62,300,0,200,0,1.7,NONE,NONE),0,0)<1,"ignore isolated jump");
        check(error(gps(pub,63,-300,0,200,0,1.7,NONE,NONE),0,0)<1,"opposite offset resets evidence");
        check(error(gps(pub,64,-298,0,200,0,1.7,NONE,NONE),0,0)<1,"two fixes cannot relocate");
        check(error(gps(pub,65,-301,0,200,0,1.7,NONE,NONE),-301,0)<.01,
                "confirmed cluster replaces a stranded INS without a simulated taxi");
    }

    private static void movingRecovery() {
        PositionPublication pub=bridge(new DeadReckoning(),6);
        for (int i:new int[]{16,17,18,23}) {
            Selector.Fix p=gps(pub,i,6*i-240,0,180,6,1,90,3);
            check("ins_recovery".equals(pub.lastOutput().positionFilter),"keep the weak transition across a short gap");
            check(p.longitude*EAST>=90 && p.longitude*EAST<=6*i,"do not reverse to chase a trailing fix");
        }
        Selector.Fix fused=fix("fused",24,250,0,10);
        check(pub.select(fused,null,fused.elapsed).position==fused,"another provider ends recovery");
        check(error(gps(pub,25,260,0,180,6,1,90,3),260,0)<.01,"do not resume the discarded transition");

        pub=bridge(new DeadReckoning(),6);
        gps(pub,16,300,0,180,6,1,90,3);
        check(error(gps(pub,23,310,0,180,6,1,90,3),310,0)<.01,"a long gap starts a new moving track");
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
        stationaryDriftNeedsACluster();
        isolatedStationaryRelocation();
        crawl();
        weakMotionAroundStop();
        noisyDirectedSpeedCanBeAStop();
        intermittentSpeedDoesNotEraseStop();
        taxiGap();
        confirmRelocation();
        sustainedCorrection();
        weakPositionTurn();
        evidenceBoundaries();
        recovery();
        repeatedWeakRecovery(3);
        repeatedWeakRecovery(9);
        repeatedWeakRecovery(12);
        repeatedWeakRecovery(15); // Even after the recovery window expires.
        isolatedWeakRecovery();
        staleAlignment();
        movingRecovery();
        improvingAccuracy();
        opposingTracks();
        consistentHandover();
        conflictingHandover(120,0);
        conflictingHandover(-80,20); // Position matches at second four, speed disagrees.
        missingSpeedStillChecksHandover();
        System.out.println("Low speed track tests passed");
    }
}

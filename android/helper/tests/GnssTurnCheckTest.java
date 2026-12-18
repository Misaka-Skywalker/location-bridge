package org.locationbridge.source;

/** GPS track can contradict a tilted handset without disabling turns during an outage. */
public final class GnssTurnCheckTest {
    private static final long S=Selector.SECOND, START=100*S, STEP=S/20;
    private static final double SPEED=223, YAW=Math.toRadians(1), TILT=.362*YAW;

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void anchor(DeadReckoning ins,long time,long now,double bearing,double bearingAccuracy) {
        Selector.Fix fix=new Selector.Fix("gps",0,0,10,time,false,1_700_000_000_000L+time/1_000_000L,time);
        check(ins.anchor(fix,SPEED,.5,bearing,bearingAccuracy,now),"GPS anchor applied");
    }

    private static void frame(DeadReckoning ins,long time,double yaw) {
        check(ins.acceleration(time,0,0,.065,Math.hypot(yaw,TILT),null,yaw,TILT,0,time),"valid IMU frame");
    }

    private static void frames(DeadReckoning ins,long after,long through,double yaw) {
        for (long t=after+STEP;t<=through;t+=STEP) frame(ins,t,yaw);
    }

    private static void expect(DeadReckoning ins,long time,String state,int direction) {
        DeadReckoning.Prediction p=ins.observeEstimate(time);
        check(p!=null && Math.signum(p.turnRateDegreesPerSecond)==direction,"unexpected turn rate at "+state);
        check(ins.turnCheckState().equals(state),"expected "+state+", got "+ins.turnCheckState());
        check(ins.turnSuppressed()==state.equals("suppressed"),"suppression diagnostic matches integration");
    }

    private static void falseTurnAndExpiry() {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,0,.17);
        for (int sec=1;sec<=5;sec++) {
            long fix=START+sec*S;
            frames(ins,fix-S,fix,YAW);
            anchor(ins,fix,fix,0,.17);
        }
        long last=START+5*S;
        frames(ins,last,last+S,YAW);
        expect(ins,last+S,"suppressed",0);
        check(ins.turnCandidateDegreesPerSecond()>1,"tilted-axis candidate remains visible");
        DeadReckoning.Prediction straight=ins.observeEstimate(last+S);
        check(Math.abs(straight.longitude)<1e-12 && straight.bearingDegrees==0,"integrate the straight track");

        frames(ins,last+S,last+S+S/2,YAW);
        expect(ins,last+S+S/2,"suppressed",0);
        frame(ins,last+S+S/2+STEP,YAW);
        expect(ins,last+S+S/2+STEP,"stale",1);
        frames(ins,last+S+S/2+STEP,last+5*S,YAW);
        expect(ins,last+5*S,"stale",1);

        ins.invalidate("sensor_failure",last+5*S);
        check(ins.turnCheckState().equals("unavailable") && !ins.turnSuppressed()
                && ins.turnCandidateDegreesPerSecond()==0,"invalidation clears frame diagnostics");
        long reset=last+5*S+STEP;
        anchor(ins,reset,reset,0,.17);
        frames(ins,reset,reset+4*S,YAW);
        expect(ins,reset+4*S,"stale",1);
    }

    private static void turnsAcrossNorth() {
        for (int direction:new int[]{-1,1}) {
            DeadReckoning ins=new DeadReckoning();
            double initial=direction>0?358:2;
            anchor(ins,START,START,initial,.17);
            for (int sec=1;sec<=5;sec++) {
                long fix=START+sec*S;
                frames(ins,fix-S,fix,direction*YAW);
                anchor(ins,fix,fix,(initial+direction*sec+360)%360,.17);
            }
            frame(ins,START+5*S+STEP,direction*YAW);
            expect(ins,START+5*S+STEP,"consistent",direction);
        }

        GnssTurnCheck check=new GnssTurnCheck();
        double[] courses={10,11,12,13,12};
        for (int sec=0;sec<courses.length;sec++)
            check.observe(START+sec*S,START+sec*S,10,SPEED,.5,courses[sec],.17);
        check(check.evidenceAt(START+4*S).check(START+4*S,-YAW)==GnssTurnCheck.State.CONSISTENT,
                "the latest GPS interval allows a reversal despite the previous turn");
    }

    private static void interruptedEvidence() {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,0,.17);
        for (int sec=1;sec<=4;sec++) {
            long fix=START+sec*S;
            frames(ins,fix-S,fix,YAW);
            anchor(ins,fix,fix,0,.17);
        }
        long last=START+4*S;
        frames(ins,last,last+S,YAW);
        expect(ins,last+S,"suppressed",0);
        anchor(ins,last+S,last+S,0,1);
        frame(ins,last+S+STEP,YAW);
        expect(ins,last+S+STEP,"unavailable",1);
        frames(ins,last+S+STEP,last+2*S,YAW);
        anchor(ins,last+2*S,last+2*S,0,.17);
        frame(ins,last+2*S+STEP,YAW);
        expect(ins,last+2*S+STEP,"collecting",1);
        for (int sec=3;sec<=5;sec++) {
            long fix=last+sec*S;
            frames(ins,fix-S+(sec==3?STEP:0),fix,YAW);
            anchor(ins,fix,fix,0,.17);
        }
        frame(ins,last+5*S+STEP,YAW);
        expect(ins,last+5*S+STEP,"suppressed",0);
        ins.forgetReference("gps");
        frame(ins,last+5*S+2*STEP,YAW);
        expect(ins,last+5*S+2*STEP,"unavailable",1);

        GnssTurnCheck check=new GnssTurnCheck();
        check.observe(START,START,10,SPEED,.5,0,.17);
        for (int sec=2;sec<=4;sec++) check.observe(START+sec*S,START+sec*S,10,SPEED,.5,0,.17);
        check(check.evidenceAt(START+4*S).check(START+4*S,YAW)==GnssTurnCheck.State.COLLECTING,
                "a gap resets the course window even when the fix count and total span would suffice");
    }

    private static void rejectedAnchor() {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,0,.17);
        for (int sec=1;sec<=3;sec++) {
            long fix=START+sec*S;
            frames(ins,fix-S,fix,YAW);
            anchor(ins,fix,fix,0,.17);
        }
        long time=START+4*S;
        frames(ins,time-S,time,YAW);
        expect(ins,time,"suppressed",0);
        Selector.Fix rejected=new Selector.Fix("gps",0,0,10,time,false,0,1);
        check(!ins.anchor(rejected,SPEED,.5,0,.17,time),"accurate travel course cannot bypass anchor validation");
        frame(ins,time+STEP,YAW);
        expect(ins,time+STEP,"unavailable",1);
    }

    private static void delayedAnchor() {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,0,.17);
        for (int sec=1;sec<=2;sec++) {
            long fix=START+sec*S;
            frames(ins,fix-S,fix,YAW);
            anchor(ins,fix,fix,0,.17);
        }
        long fourth=START+3*S, arrival=fourth+S/2;
        frames(ins,fourth-S,arrival,YAW);
        expect(ins,arrival,"collecting",1);
        anchor(ins,fourth,arrival,0,.17);
        expect(ins,arrival,"collecting",1);
        check(ins.observeEstimate(arrival).bearingDegrees>.4,"replay retains the turn before GPS evidence arrived");
        frame(ins,arrival+STEP,YAW);
        expect(ins,arrival+STEP,"suppressed",0);
    }

    private static void queuedFrame() {
        GnssTurnCheck check=new GnssTurnCheck();
        for (int sec=0;sec<=4;sec++) check.observe(START+sec*S,START+sec*S,10,SPEED,.5,0,.17);
        long fix=START+5*S, arrival=fix+2*STEP;
        check.observe(fix,arrival,10,SPEED,.5,1,.17);
        long earlier=arrival-STEP;
        check(check.evidenceAt(earlier).check(earlier,YAW)==GnssTurnCheck.State.SUPPRESSED,
                "a queued IMU frame sees the preceding GPS evidence");
        check(check.evidenceAt(arrival).check(arrival,YAW)==GnssTurnCheck.State.CONSISTENT,
                "a frame sampled after the fix sees the new turn");
    }

    private static void nearVerticalTurn() {
        for (boolean trackTurns:new boolean[]{false,true}) {
            DeadReckoning ins=new DeadReckoning();
            anchor(ins,START,START,0,.17);
            long last=START+4*S;
            for (long t=START+STEP;t<=last+5*S;t+=STEP) {
                check(ins.acceleration(t,0,0,.065,YAW,null,YAW,0,0,t),"near-vertical rotation frame");
                if (t<=last && (t-START)%S==0) anchor(ins,t,t,trackTurns?(t-START)/(double)S:0,.17);
                if (t==last+2*S) {
                    DeadReckoning.Prediction p=ins.predict(t);
                    check(Math.abs(p.bearingDegrees-(trackTurns?6:0))<.05,
                            "recent GPS turn supports matching gyro through a short outage, track="+p.bearingDegrees);
                }
            }
            check(ins.predict(last+5*S).turnRateDegreesPerSecond==0,
                    "gyro yaw alone cannot continue a long-outdated GNSS turn");
        }
    }

    private static void shallowRotationDuringStraightFlight() {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,0,.12);
        double yaw=Math.toRadians(.27),tilt=Math.toRadians(.04);
        long last=START+5*S;
        for (long t=START+STEP;t<=last+S;t+=STEP) {
            check(ins.acceleration(t,0,0,.065,Math.hypot(yaw,tilt),null,yaw,tilt,0,t),"tilted handset frame");
            if (t<=last && (t-START)%S==0) anchor(ins,t,t,0,.12);
        }
        expect(ins,last+S,"suppressed",0);
        check(ins.turnCandidateDegreesPerSecond()>.2 && ins.estimate(last+S).bearingDegrees==0,
                "a shallow rotation cannot displace a confirmed straight ground track");
    }

    public static void main(String[] args) {
        falseTurnAndExpiry();
        turnsAcrossNorth();
        interruptedEvidence();
        rejectedAnchor();
        delayedAnchor();
        queuedFrame();
        nearVerticalTurn();
        shallowRotationDuringStraightFlight();
        System.out.println("GPS turn check tests passed");
    }
}

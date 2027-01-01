package org.locationbridge.source;

/** A sustained turn can leave almost no horizontal signal in Android linear acceleration. */
public final class CoordinatedTurnTest {
    private static final long START=100*Selector.SECOND, STEP=Selector.SECOND/20;
    private static final double SPEED=100, RATE=Math.toRadians(2), MISSING=Double.NaN;

    private static void check(boolean condition,String text) {
        if (!condition) throw new AssertionError(text);
    }

    private static void near(double actual,double expected,double tolerance,String text) {
        check(Math.abs(actual-expected)<=tolerance,text+" expected "+expected+", got "+actual);
    }

    private static void projection() {
        MotionOrientationHistory h=new MotionOrientationHistory();
        // The same magnetic ENU vector (1,2,-3) in face-up, upright and face-down mounts.
        float[][] mounts={{1,0,0,0,1,0,0,0,1},{1,0,0,0,0,-1,0,1,0},{-1,0,0,0,1,0,0,0,-1}};
        float[][] rates={{1,2,-3},{1,-3,-2},{-1,2,3}};
        for (int i=0;i<mounts.length;i++) {
            h.clear();
            h.add(START,mounts[i]);
            h.addGyroscope(START,rates[i],20);
            h.addGyroscope(START+STEP,new float[]{0,0,0},20);
            double[] q=h.turnRatesAt(START,h.at(START),90);
            near(q[0],3,1e-6,"clockwise about Up for mount "+i);
            near(q[1],2,1e-6,"horizontal rate corrected to true east");
            near(q[2],-1,1e-6,"horizontal rate corrected to true north");
            check(h.turnRatesAt(START-1,mounts[i],0)==null,"future gyro ignored");
            check(h.turnRatesAt(START+2*STEP+1,mounts[i],0)==null,"stale gyro ignored");
            h.clearGyroscope();
            check(h.turnRatesAt(START,mounts[i],0)==null,"cleared gyro ignored");
        }
    }

    private static void anchor(DeadReckoning ins,long t,long now,double speed) {
        Selector.Fix fix=new Selector.Fix("gps",0,0,4,t,false,1_700_000_000_000L+t/1_000_000L,t);
        check(ins.anchor(fix,speed,.2,0,.5,now),"northbound anchor");
    }

    private static void frame(DeadReckoning ins,long t,double yaw,double horizontal,double course,
                              double lateral,double along) {
        double c=Math.cos(course),s=Math.sin(course);
        // Heading accuracy is unknown. A usable rate must not depend on a bias calibration pose.
        check(ins.acceleration(t,lateral*c+along*s,along*c-lateral*s,Math.hypot(lateral,along),
                Math.hypot(yaw,horizontal),null,yaw,horizontal*c,-horizontal*s,t),"valid IMU frame");
    }

    private static DeadReckoning.Prediction arc(double rate,double lateral,int delay) {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,SPEED);
        // Accumulate evidence before the last GNSS fix. The next 30 s describe a 60° arc.
        long fixTime=START+5*Selector.SECOND;
        for (int i=1;i<=700;i++) {
            long t=START+i*STEP;
            double course=rate*(t-fixTime)/(double)Selector.SECOND;
            // A tilted axis has the true angular speed as its vector magnitude.
            double projected=rate/Math.hypot(1,.32);
            frame(ins,t,projected,Math.abs(projected)*.32,course,lateral,0);
            if (t==fixTime+delay*STEP) anchor(ins,fixTime,t,SPEED);
        }
        DeadReckoning.Prediction p=ins.predict(fixTime+30*Selector.SECOND);
        check(p!=null && p.anchorElapsed==fixTime && !p.accelerationCoasting,"continuous turn");
        near(Math.IEEEremainder(p.bearingDegrees,360),Math.toDegrees(rate)*30,.02,"signed course");
        near(p.speedMetersPerSecond,SPEED,.02,"lateral turn preserves speed");
        double radius=SPEED/rate;
        near(Math.toRadians(p.longitude)*6378137,radius*(1-Math.cos(30*rate)),.5,"arc east");
        near(Math.toRadians(p.latitude)*6335439.327,radius*Math.sin(30*rate),.5,"arc north");
        return p;
    }

    private static void turnsAndReplay() {
        for (double rate:new double[]{RATE,-RATE}) {
            DeadReckoning.Prediction p=arc(rate,0,0),late=arc(rate,0,20);
            // The horizontal rate vector also rotates through 6° during the averaging window.
            near(p.turnRateDegreesPerSecond,Math.toDegrees(rate),.001,"gyro supplies the missing turn");
            check(p.longitude==late.longitude && p.latitude==late.latitude && p.bearingDegrees==late.bearingDegrees
                    && p.uncertaintyMeters==late.uncertaintyMeters,"one-second delayed fix replays identical evidence");
            DeadReckoning.Prediction measured=arc(rate,SPEED*rate,0);
            near(measured.turnRateDegreesPerSecond,0,0,"do not count observed centripetal acceleration twice");
            check(p.uncertaintyMeters>measured.uncertaintyMeters,"inferred turn adds uncertainty");
            check(p.epuMeters>measured.epuMeters && p.epuMeters==late.epuMeters,"turn EPU survives delayed replay");
            arc(rate,Math.copySign(.25,rate),0); // Residual lateral signal also must not be added twice.
        }
    }

    private static void shallowBank() {
        double[][] cases={{72,.45,0},{210,.22,.8}};
        for (double[] scenario:cases) {
            DeadReckoning ins=new DeadReckoning();
            double speed=scenario[0],rate=Math.toRadians(scenario[1]),bank=Math.atan(speed*rate/9.80665);
            long lastFix=START+5*Selector.SECOND;
            anchor(ins,START,START,speed);
            for (long t=START+STEP;t<=lastFix+10*Selector.SECOND;t+=STEP) {
                double course=rate*(t-lastFix)/Selector.SECOND;
                double vibration=Math.toRadians(scenario[2])*Math.sin((t-START)/(.25*Selector.SECOND)*2*Math.PI);
                frame(ins,t,rate*Math.cos(bank)+vibration/25,rate*Math.sin(bank)+vibration,course,0,0);
                if (t==lastFix) anchor(ins,t,t,speed);
            }
            DeadReckoning.Prediction p=ins.predict(lastFix+10*Selector.SECOND);
            near(p.bearingDegrees,10*scenario[1],.1,"shallow bank follows the track after GNSS loss");
        }
    }

    private static void partialLateralAcceleration() {
        arc(RATE,1.7,0);
    }

    private static void changingBank() {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,SPEED);
        double initialRate=.3*RATE;
        double course=0,lastBank=Math.atan(SPEED*initialRate/9.80665);
        for (int i=1;i<=230;i++) {
            double seconds=i*.05;
            long time=START+i*STEP;
            double rollIn=Math.max(0,Math.min(1,(seconds-4.5)/2));
            double rollOut=Math.max(0,Math.min(1,(seconds-8.5)/2));
            double rate=(initialRate+rollIn*(RATE-initialRate))*(1-rollOut);
            double bank=Math.atan(SPEED*rate/9.80665),rollRate=(bank-lastBank)/.05;
            double c=Math.cos(course),s=Math.sin(course);
            double tilt=rate*Math.sin(bank);
            check(ins.acceleration(time,0,0,0,Math.hypot(rate,rollRate),null,rate*Math.cos(bank),
                    tilt*c+rollRate*s,-tilt*s+rollRate*c,time),"changing bank frame");
            if (i==110) near(ins.estimate(time).turnRateDegreesPerSecond,1.3,.25,"turn rate follows roll-in");
            if (i==185) near(ins.estimate(time).turnRateDegreesPerSecond,1.25,.3,"turn rate follows roll-out");
            if (i==216) near(ins.estimate(time).turnRateDegreesPerSecond,0,.02,"no trailing turn on straight track");
            lastBank=bank;
            course+=rate*.05;
        }
    }

    private static void delayedAcrossConfirmation() {
        DeadReckoning live=new DeadReckoning(),delayed=new DeadReckoning();
        anchor(live,START,START,SPEED);
        anchor(delayed,START,START,SPEED);
        long fix=START+5*Selector.SECOND/2,delivery=fix+Selector.SECOND;
        for (long t=START+STEP;t<=delivery;t+=STEP) {
            frame(live,t,RATE,.35*RATE,0,0,.2);
            frame(delayed,t,RATE,.35*RATE,0,0,.2);
            if (t==fix) anchor(live,fix,t,SPEED);
        }
        // Only the later frames of the replay interval have enough evidence.
        anchor(delayed,fix,delivery,SPEED);
        DeadReckoning.Prediction a=live.observeEstimate(delivery),b=delayed.observeEstimate(delivery);
        check(a.bearingDegrees>0 && a.bearingDegrees<2,"confirmation occurred inside the replay interval");
        near(a.speedMetersPerSecond,SPEED+.2,.001,"forward acceleration retained during turn");
        check(a.bearingDegrees==b.bearingDegrees && a.latitude==b.latitude && a.longitude==b.longitude
                && a.uncertaintyMeters==b.uncertaintyMeters,"no retroactive turn before confirmation");
    }

    private enum Motion { LOW_SPEED, LEVEL_YAW, SHORT_TWIST, ROLL }

    private static void handling() {
        for (Motion mode:Motion.values()) {
            DeadReckoning ins=new DeadReckoning();
            anchor(ins,START,START,mode==Motion.LOW_SPEED?15:SPEED);
            for (int i=1;i<=200;i++) {
                long t=START+i*STEP;
                double yaw=RATE,tilt=.35*RATE;
                if (mode==Motion.LEVEL_YAW) tilt=0;
                if (mode==Motion.SHORT_TWIST && (i<=80 || i>95)) yaw=tilt=0;
                if (mode==Motion.ROLL) yaw=0;
                frame(ins,t,yaw,tilt,0,0,0);
                DeadReckoning.Prediction p=ins.observeEstimate(t);
                near(p.turnRateDegreesPerSecond,0,0,"reject handling or low speed, case "+mode);
                near(p.bearingDegrees,0,0,"retain northbound track");
            }
        }
    }

    private static void dropoutAndReset() {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,SPEED);
        long t=START;
        for (int i=1;i<=120;i++) {
            t+=STEP;
            if (i%6==0) frame(ins,t,MISSING,MISSING,0,0,0);
            else frame(ins,t,RATE,.35*RATE,0,0,0);
        }
        check(ins.predict(t).bearingDegrees>3,"occasional missing gyro frames still allow confirmation");
        for (int i=0;i<5;i++) frame(ins,t+=STEP,MISSING,MISSING,0,0,0);
        near(ins.predict(t).turnRateDegreesPerSecond,0,0,"expired evidence cannot keep turning");
        frame(ins,t+=STEP,RATE,.35*RATE,0,0,0);
        near(ins.predict(t).turnRateDegreesPerSecond,0,0,"one sample cannot revive stale evidence");
        for (int i=0;i<100;i++) frame(ins,t+=STEP,RATE,.35*RATE,0,0,0);
        check(ins.predict(t).turnRateDegreesPerSecond>0,"new continuous samples restore evidence");
        ins.invalidate("stopped",t);
        check(ins.observeEstimate(t)==null,"invalidated estimate unavailable");
        t+=STEP;
        anchor(ins,t,t,SPEED);
        frame(ins,t+=STEP,RATE,.35*RATE,0,0,0);
        near(ins.observeEstimate(t).turnRateDegreesPerSecond,0,0,"new session cannot reuse old evidence");
    }

    private static void consistentTrackRate() {
        for(int sign:new int[]{-1,1}) {
            DeadReckoning ins=new DeadReckoning();
            long end=START+10*Selector.SECOND;
            double rate=Math.toRadians(.65*sign),tilt=100*Math.abs(rate)/9.80665;
            for (int i=0;i<=200;i++) {
                long t=START+i*STEP;
                if(i>0) frame(ins,t,rate/Math.hypot(1,tilt),Math.abs(rate)*tilt/Math.hypot(1,tilt),
                        rate*(i-100)*.05,0,0);
                if (i<=100 && i%20==0) {
                    Selector.Fix gps=new Selector.Fix("gps",0,0,5,t,false,1_800_000_000_000L,t);
                    check(ins.anchor(gps,100,.2,(360+sign*(i-100)*.04)%360,.1,t),"recent heading calibration");
                }
            }
            double course=sign*Math.IEEEremainder(ins.estimate(end).bearingDegrees,360);
            check(course>3.5 && course<=4,"blend a supported gyro scale difference, got "+course);
        }
    }

    private static void longOutageBankCheck() {
        for (int sign:new int[]{-1,1}) for (int side:new int[]{-1,1}) {
            DeadReckoning ins=new DeadReckoning();
            anchor(ins,START,START,SPEED);
            for (int i=1;i<=800;i++) {
                long now=START+i*STEP;
                if (i<=610) frame(ins,now,0,0,0,0,0);
                else frame(ins,now,sign*RATE,.35*RATE*side,0,0,0);
                if (i==700) check(sign*ins.estimate(now).turnRateDegreesPerSecond>0,
                        "brief disagreement is not a reason to lose the turn");
            }
            DeadReckoning.Prediction last=ins.estimate(START+40*Selector.SECOND);
            check(last!=null && last.elapsed==START+40*Selector.SECOND,"continuous output through conflict");
            if (side<0) check(last.turnRateDegreesPerSecond==0,"persistent opposition cannot keep rotating INS");
            else check(sign*last.turnRateDegreesPerSecond>0,"consistent turns continue during a long outage");
            long aligned=START+40*Selector.SECOND;
            anchor(ins,aligned,aligned,SPEED);
            frame(ins,aligned+STEP,sign*RATE,-.35*RATE,0,0,0);
            check(sign*ins.estimate(aligned+STEP).turnRateDegreesPerSecond>0,"a new anchor clears the veto");
        }
    }

    private static void bankEvidenceSurvivesBriefNoise() {
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,SPEED);
        for(int i=1;i<=770;i++) {
            long t=START+i*STEP;
            double side=i>=709 && i<717 ? 1 : -1;
            if(i<=610) frame(ins,t,0,0,0,0,0);
            else frame(ins,t,RATE,side*.35*RATE,0,0,0);
        }
        check(ins.estimate(START+770*STEP).turnRateDegreesPerSecond==0,
                "one short counterexample must not undo a prolonged bank conflict");
    }

    private static void handlingRecovery() {
        CoordinatedTurn turns=new CoordinatedTurn();
        for (int sign:new int[]{-1,1}) {
            turns.reset();
            double yaw=sign*Math.toRadians(.6), tilt=SPEED*yaw*yaw/9.80665;
            long t=START;
            turns.observe(t,2.5,0,0,0,2.5);
            CoordinatedTurn.Evidence e=null;
            for (int i=0;i<100;i++) e=turns.observe(t+=STEP,yaw,tilt,0,0,Math.hypot(yaw,tilt));
            check(e!=null && e.rateAt(SPEED,0,0,false)==0,"a handset twist must not seed a shallow turn");
            check(e.rateAt(SPEED,0,0,true)*sign>0,"fresh GPS still supports the maneuver");
            for (int i=0;i<70;i++) turns.observe(t+=STEP,0,0,0,0,0);
            for (int i=0;i<100;i++) e=turns.observe(t+=STEP,yaw,tilt,0,0,Math.hypot(yaw,tilt));
            check(e!=null && e.rateAt(SPEED,0,0,false)*sign>0,"settled mount permits another turn");
            turns.observe(t+=STEP,2.5,0,0,0,2.5);
            for (int i=0;i<620;i++) e=turns.observe(t+=STEP,yaw,tilt,0,0,Math.hypot(yaw,tilt));
            check(e!=null && e.rateAt(SPEED,0,0,false)*sign>0,"handling guard expires without quiet");
        }
    }

    private static void requireRecoveryFromBankConflict() {
        double slow=Math.toRadians(.3), clear=Math.toRadians(.65);
        check(!new CoordinatedTurn.Evidence(slow,0,0,slow,0,0,false).resolvedBank(200),
                "shallow turn cannot extend a conflict on gyro noise alone");
        check(new CoordinatedTurn.Evidence(clear,0,0,clear,0,0,false).resolvedBank(200),
                "coherent bank can sustain a veto");
        DeadReckoning ins=new DeadReckoning();
        anchor(ins,START,START,SPEED);
        for(int i=1;i<=900;i++) {
            long now=START+i*STEP;
            if (i<=620) frame(ins,now,0,0,0,0,0);
            else frame(ins,now,RATE,(i<=800?-.35:.35)*RATE,0,0,0);
            if (i==812) check(ins.estimate(now).turnRateDegreesPerSecond==0,
                    "one brief rebound cannot restart a vetoed turn");
        }
        check(ins.estimate(START+900*STEP).turnRateDegreesPerSecond>0,
                "sustained matching bank restores turn assistance");
    }

    private static void fixedMountRecovery() {
        for (int sign:new int[]{-1,1}) {
            double yaw=sign*Math.toRadians(.6),tilt=SPEED*yaw*yaw/9.80665;
            double[] angles=new double[2];
            for (int mode=0;mode<2;mode++) {
                DeadReckoning ins=new DeadReckoning();
                ins.setFixedMount(mode==1);
                anchor(ins,START,START,SPEED);
                for (int i=1;i<=240;i++) {
                    long t=START+i*STEP;
                    frame(ins,t,yaw,tilt,yaw*i/20,0,0);
                    DeadReckoning.Prediction p=ins.observeEstimate(t);
                    if (i<=55) near(p.turnRateDegreesPerSecond,0,0,"no correction before confirmation");
                    check(Math.abs(p.turnRateDegreesPerSecond)<.91,"bounded recovery");
                    if (i==240) angles[mode]=sign*Math.IEEEremainder(p.bearingDegrees,360);
                }
            }
            // Recover at least a quarter of the missing entry arc without overshoot.
            double expected=Math.toDegrees(Math.abs(yaw))*12;
            check(angles[1]-angles[0]>.25*(expected-angles[0]) && angles[1]<expected+.01,
                    "use the full bank window to recover turn entry");

            for (boolean fixed:new boolean[]{false,true}) {
                CoordinatedTurn filter=new CoordinatedTurn();
                CoordinatedTurn.Evidence e=null;
                for (int i=0;i<=60;i++) {
                    double sample=i==60?-yaw:yaw;
                    e=filter.observe(START+i*STEP,sample,tilt,0,0,Math.hypot(sample,tilt),null,false,fixed);
                }
                if (!fixed) check(e==null,"do not smooth a handheld reversal");
                else {
                    check(e!=null && e.rateAt(SPEED,0,0,false)*sign>0,"isolated vibration in confirmed bank");
                    near(e.rateAt(SPEED,-sign,0,false),0,0,"lateral conflict still vetoes recovery");
                    for (int i=61;i<=70;i++)
                        e=filter.observe(START+i*STEP,0,0,0,0,0,null,false,true);
                    check(e==null,"no trailing assistance after roll-out");
                }
            }
        }
    }

    private static void shallowContinuation() {
        for (int sign:new int[]{-1,1}) {
            for (boolean fixed:new boolean[]{false,true}) {
                CoordinatedTurn filter=new CoordinatedTurn();
                CoordinatedTurn.Evidence e=null;
                double yaw=sign*Math.toRadians(.24),tilt=SPEED*yaw*yaw/9.80665;
                for (int i=0;i<=60;i++) {
                    double sample=i<=50?yaw:.65*yaw;
                    e=filter.observe(START+i*STEP,sample,tilt,0,0,Math.hypot(sample,tilt),null,false,fixed);
                }
                if (!fixed) {
                    check(e==null,"handheld shallow turn retains the minimum rate");
                    continue;
                }
                check(e!=null && e.rateAt(SPEED,0,yaw,false)*sign>0,"continue confirmed shallow turn");
                near(e.rateAt(SPEED,0,0,false),0,0,"weak observation cannot start a turn");
                near(e.rateAt(SPEED,0,-yaw,false),0,0,"weak observation cannot reverse a turn");
                for (int i=61;i<=70;i++) {
                    double sample=yaw*.65*(70-i)/10;
                    e=filter.observe(START+i*STEP,sample,tilt,0,0,Math.hypot(sample,tilt),null,false,true);
                }
                check(e==null,"release a fading shallow turn");
            }
        }
    }

    public static void main(String[] args) {
        shallowContinuation();
        fixedMountRecovery();
        requireRecoveryFromBankConflict();
        handlingRecovery();
        bankEvidenceSurvivesBriefNoise();
        longOutageBankCheck();
        consistentTrackRate();
        projection();
        turnsAndReplay();
        shallowBank();
        partialLateralAcceleration();
        changingBank();
        delayedAcrossConfirmation();
        handling();
        dropoutAndReset();
        System.out.println("Coordinated turn tests passed");
    }
}

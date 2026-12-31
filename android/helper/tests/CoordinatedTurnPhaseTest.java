package org.locationbridge.source;

public final class CoordinatedTurnPhaseTest {
    private static final long START = 10_000_000_000L;
    private static final long STEP = 100_000_000L;
    private static final double SPEED = 145;

    private static CoordinatedTurn.Evidence vote(CoordinatedTurn filter, long time, double degrees) {
        double yaw=Math.toRadians(degrees);
        double cross=SPEED*yaw*yaw/9.80665;
        return filter.observe(time,yaw,cross,0,0,Math.hypot(yaw,cross));
    }

    private static CoordinatedTurn.Evidence missing(CoordinatedTurn filter, long time) {
        return filter.observe(time,Double.NaN,Double.NaN,Double.NaN,0,Double.NaN);
    }

    private static int assisted(double degrees, boolean twoMissing) {
        CoordinatedTurn filter=new CoordinatedTurn();
        int applied=0;
        for (int index=0;index<80;index++) {
            int remainder=index%3;
            CoordinatedTurn.Evidence evidence=remainder==1 || twoMissing && remainder==2
                    ? missing(filter,START+index*STEP) : vote(filter,START+index*STEP,degrees);
            if (evidence!=null && evidence.rateAt(SPEED,0,0,false)!=0) applied++;
        }
        return applied;
    }

    public static void main(String[] args) {
        if (assisted(1.3,false)<30 || assisted(-1.3,false)<30)
            throw new AssertionError("A steady turn with isolated missing pairings should build evidence");
        if (assisted(.6,false)!=0 || assisted(1.3,true)!=0)
            throw new AssertionError("Weak turns or successive missing observations cannot build evidence");
        CoordinatedTurn filter=new CoordinatedTurn();
        CoordinatedTurn.Evidence evidence=null;
        for (int index=0;index<=32;index++) evidence=vote(filter,START+index*STEP,1.3);
        if (evidence==null || !evidence.sustained()) throw new AssertionError("Control did not establish evidence");
        missing(filter, START+33*STEP);
        if (missing(filter, START+34*STEP)!=null)
            throw new AssertionError("Two missing pairings must clear the old candidate");
        if (vote(filter, START+35*STEP,-1.3)!=null)
            throw new AssertionError("An unsupported reverse turn started too early");
        System.out.println("Slow-callback coordinated turn coverage tests passed");
    }
}

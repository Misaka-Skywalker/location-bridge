package org.locationbridge.source;

/** A declared zero speed is a one-time initial condition, never a general stop detector. */
public final class InitialRestHoldTest {
    private static final long S=Selector.SECOND, T=100*S, DT=S/20;
    private static final float[] LEVEL={1,0,0,0,1,0,0,0,1};

    private static void check(boolean valid,String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static DeadReckoning start(boolean quiet) {
        InitialRestHold.CalibrationWindow window=new InitialRestHold.CalibrationWindow();
        for (int i=0;i<=65;i++) {
            double a=quiet?(i%2==0?.004:-.004):.25;
            window.sample(T-(65-i)*DT,a,0,Math.abs(a),0,LEVEL);
        }
        InitialRestHold.Calibration fit=window.fit(T,0);
        check((fit!=null)==quiet,"only a fresh quiet pre-alignment window can arm the hold");
        check(window.fit(T+S,0)==null,"do not reuse old evidence");
        DeadReckoning dr=new DeadReckoning();
        dr.setUncertaintyGrowthScale(2);
        check(dr.alignOnReference(0,0,100,T,1_800_000_000_000L,null,fit),"manual alignment");
        return dr;
    }

    private static void sample(DeadReckoning dr,long t,double acceleration) {
        // No absolute heading sigma. Gyroscope and relative pose remain available.
        check(dr.acceleration(t,acceleration,0,Math.abs(acceleration),0,null,0,0,0,false,LEVEL,t),
                "live frames must still be consumed");
    }

    public static void main(String[] args) {
        DeadReckoning dr=start(true);
        long t=T;
        for (int i=0;i<4800;i++) sample(dr,t+=DT,.00043+(i%2==0?.004:-.004));
        DeadReckoning.Prediction rest=dr.estimate(t);
        check(rest.elapsed==t && "initial_rest_assumed".equals(rest.initialRestState)
                && rest.speedMetersPerSecond==0 && rest.longitude==0,"do not turn low noise into travel");
        check(rest.uncertaintyMeters>100+5*240 && rest.uncertaintyMeters<10000,
                "account for unobserved movement without a full acceleration outage");
        check(rest.epuMeters>100 && rest.epuMeters<150,"quiet EPU includes the reference and measured noise");
        DeadReckoning hidden=start(true);
        for(int i=1;i<=4800;i++) sample(hidden,T+i*DT,.006);
        DeadReckoning.Prediction slow=hidden.estimate(t);
        check(slow.speedMetersPerSecond==0 && slow.epuMeters>175 && slow.epuMeters>rest.epuMeters,
                "a persistent sub-threshold acceleration grows EPU faster than vibration");
        sample(dr,t+=DT,1.2);
        check(dr.estimate(t).speedMetersPerSecond>.02,"departure on the first strong frame");
        for (int i=1;i<60;i++) sample(dr,t+=DT,1.2);
        for (int i=0;i<500;i++) sample(dr,t+=DT,0);
        check(Math.abs(dr.estimate(t).speedMetersPerSecond-3.6)<.03,"steady motion does not rearm the hold");
        check(dr.anchor(new Selector.Fix("gps",0,0,5,t,false,1_800_000_300_000L,1),8,.1,90,1,t)
                && !dr.estimate(t).referenceAlignment,"actual GNSS overrides REF");

        dr=start(true);
        t=T;
        for (int i=0;i<100;i++) sample(dr,t+=DT,0);
        for (int i=0;i<40;i++) sample(dr,t+=DT,.04);
        check(Math.abs(dr.estimate(t).speedMetersPerSecond-.079)<.002,
                "replay a gentle departure once, including the detection interval");
        dr=start(false);
        sample(dr,T+DT,.01);
        check(dr.estimate(T+DT).speedMetersPerSecond>0,"no hold on a moving prealignment");
        dr=start(true);
        dr.acceleration(T+DT,0,0,0,Double.NaN,null,0,0,0,false,null,T+DT);
        check("sensor_or_pose_change".equals(dr.initialRestState()),"missing gyro releases the hold");
        check(!dr.acceleration(T+S,0,0,T+S) && dr.estimate(T+S)==null,"gaps still invalidate");
        System.out.println("Initial reference rest and departure tests passed");
    }
}

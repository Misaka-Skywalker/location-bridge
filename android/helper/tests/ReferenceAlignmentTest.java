package org.locationbridge.source;

public final class ReferenceAlignmentTest {
    private static final long S=Selector.SECOND, T=100*S, DT=S/20, UTC=1800000000000L;
    private static final float[] POSE={1,0,0,0,1,0,0,0,1};
    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static Selector.Fix fix(String source,long t) {
        return new Selector.Fix(source,0,0,40,t,false,UTC,t);
    }
    private static void manual() {
        DeadReckoning dr=new DeadReckoning();
        check(!dr.alignOnReference(86,0,100,T,UTC,null),"unsupported latitude");
        check(!dr.alignOnReference(0,Double.NaN,100,T,UTC,null),"no location");
        check(dr.estimate(T)==null,"no implicit startup");
        check(dr.alignOnReference(0,0,100,T,UTC,null),"reference without GPS");
        check(dr.estimate(T).speedMetersPerSecond==0 && dr.estimate(T).referenceAlignment,
                "explicit zero-speed reference, not a GPS anchor");
        check(!dr.alignOnReference(0,0,100,T,UTC,null),"old action cannot replace newer state");
        PositionPublication pub=new PositionPublication();
        dr.acceleration(T+DT,1,0,T+DT);
        check(pub.select(null,dr.estimate(T+DT),T+DT)!=null,"manual reference can publish the first live IMU frame");
        for (int i=2;i<=40;i++) dr.acceleration(T+i*DT,1,0,T+i*DT);
        DeadReckoning.Prediction p=dr.predict(T+2*S);
        check(p!=null && p.referenceAlignment && Math.abs(p.speedMetersPerSecond-2)<.001
                && Math.abs(p.longitude*111320-2)<.01,"integrate the first acceleration, no rest clamp");
        check(dr.anchor(fix("gps",T+2*S),10,.1,90,1,T+2*S),"a real fix can align after REF");
        check(!dr.estimate(T+2*S).referenceAlignment && dr.estimate(T+2*S).speedMetersPerSecond==10,
                "GPS restores measured velocity");
        check(dr.alignOnReference(1,1,100,T+3*S,UTC,null),"realign");
        check(dr.lastDeviation()==null && dr.estimate(T+3*S).speedMetersPerSecond==0,"clear old correction");
        dr.acceleration(T+4*S,0,0,T+4*S);
        check(dr.estimate(T+4*S)==null,"sensor gap still invalidates");
    }
    private static void references() {
        NativeLocationPolicy p=new NativeLocationPolicy();
        Selector.Fix network=fix("network",T);
        check(p.offer(network,T),"network available");
        check(p.selected(T+30*S)==null && p.referenceCandidate(T+30*S)==network,
                "only an explicit alignment may use the recent standby");
        check(p.referenceCandidate(T+121*S)==null,"stale prefill excluded");
        p.setSourcePreferences(SourcePreferences.AUTO.withRejected("network",true),T+31*S);
        check(p.referenceCandidate(T+31*S)==null,"respect manual exclusion");
        check(AlignmentInput.parse(" 12.5 ","-179.25")!=null,"signed decimal degrees");
        for(String bad:new String[]{"","NaN","Infinity","0x1.0p2","91","12x","8e0"})
            check(AlignmentInput.parse(bad,"10")==null,"invalid latitude "+bad);
        check(AlignmentInput.parse("12","181")==null,"invalid longitude");
    }
    private static void biasAndStart() {
        InertialBias window=new InertialBias();
        for(int i=0;i<=70;i++)window.observeBeforeAlignment(T-(70-i)*DT,.035,0,.035,0,POSE);
        DeadReckoning dr=new DeadReckoning();
        InertialBias.Calibration calibration=window.beforeAlignment(T,0);
        check(calibration!=null && dr.alignOnReference(0,0,80,T,UTC,calibration),"fit stable pre-press offset");
        dr.acceleration(T-DT,3,0,3,0,POSE,T);
        dr.acceleration(T,3,0,3,0,POSE,T);
        for(int i=1;i<=400;i++) {
            long t=T+i*DT;
            double a=.035+(i>200 && i<=300?.8:i>300?-.8:0);
            dr.acceleration(t,a,0,Math.abs(a),0,POSE,t);
            if (i==200) check(dr.estimate(t).speedMetersPerSecond<.005,"queued pre-press samples must not erase bias");
            if (i==300) check(Math.abs(dr.estimate(t).speedMetersPerSecond-4)<.03,"takeoff");
        }
        check(dr.estimate(T+20*S).speedMetersPerSecond<.04,"stop without residual bias");
        DeadReckoning alternate=new DeadReckoning();
        alternate.alignOnReference(0,0,100,T,UTC,calibration);
        for (int i=1;i<=400;i++) {
            long t=T+i*DT;
            boolean raw=i>=80 && i<120;
            alternate.acceleration(t,raw?0:.035,0,raw?0:.035,0,POSE,0,0,0,raw,t);
        }
        check(alternate.estimate(T+20*S).speedMetersPerSecond<.005,
                "independent raw frames neither consume nor erase vendor bias");
        check(window.beforeAlignment(T+S,0)==null,"stale calibration rejected");
        window.observeBeforeAlignment(T+DT,1,0,1,0,POSE);
        check(window.beforeAlignment(T+DT,0)==null,"do not learn actual motion");
    }
    public static void main(String[] args) {
        manual();
        references();
        biasAndStart();
        System.out.println("Reference alignment and acceleration tests passed");
    }
}

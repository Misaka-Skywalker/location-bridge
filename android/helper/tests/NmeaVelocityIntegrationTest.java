package org.locationbridge.source;

public final class NmeaVelocityIntegrationTest {
    private static final long S=1_000_000_000L;
    private static final long STEP=50_000_000L;

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static DeadReckoning seeded(long anchor,long time) {
        return seeded(anchor,time,120,90);
    }

    private static DeadReckoning seeded(long anchor,long time,double speed,double bearing) {
        DeadReckoning dr=new DeadReckoning();
        check(dr.anchor(new Selector.Fix("gps",0,0,4,anchor,false,1000,1),speed,.2,bearing,.3,anchor),
                "GPS calibration must be active.");
        for (long t=anchor+STEP;t<=time;t+=STEP) dr.acceleration(t,0,0,0,0,t);
        return dr;
    }

    private static void turningBrake() {
        NmeaMotionConfirm.Velocity[] observations=NmeaMotionTest.turningBrakeAndMidnight();
        long first=observations[0].measuredNanos;
        DeadReckoning assisted=seeded(first-4*S,first,100,357);
        long current=first;
        for (NmeaMotionConfirm.Velocity observation:observations) {
            for (;current<observation.measuredNanos;current+=STEP)
                assisted.acceleration(current+STEP,0,0,0,0,current+STEP);
            DeadReckoning.Prediction before=assisted.observeEstimate(current);
            check(assisted.observeNmeaVelocity(observation,current),"Consume each new RMC/GGA epoch once.");
            DeadReckoning.Prediction after=assisted.observeEstimate(current);
            check(before.latitude==after.latitude && before.longitude==after.longitude,
                    "Every aiding update is velocity-only.");
        }
        DeadReckoning control=seeded(first-4*S,current,100,357);
        DeadReckoning.Prediction old=control.observeEstimate(current),now=assisted.observeEstimate(current);
        check(Math.abs(old.speedMetersPerSecond-100)<.01 && Math.abs(now.speedMetersPerSecond-79)<.01
                && Math.abs(now.bearingDegrees-9)<.01,"A safe compass-wrap turn and deceleration must be recovered.");
        System.out.println("Synthetic GPS outage: speed 100 to 79 m/s and true ground track 357 to 9 degrees.");
    }

    private static void rollout() {
        NmeaMotionConfirm.Velocity[] data=NmeaMotionTest.slowingThroughTaxi();
        long t=data[0].measuredNanos;
        DeadReckoning d=seeded(t-4*S,t,52,90);
        for(NmeaMotionConfirm.Velocity obs:data) {
            while(t<obs.measuredNanos) {
                t+=STEP;
                d.acceleration(t,0,0,0,0,t);
            }
            check(d.observeNmeaVelocity(obs,t),"confirmed braking must continue through 45 m/s");
            check(Math.abs(d.estimate(t).speedMetersPerSecond-obs.speedMetersPerSecond)<.01,
                    "follow measured ground speed throughout rollout");
        }
    }

    public static void main(String[] args) {
        rollout();
        NmeaMotionConfirm.Velocity sample=NmeaMotionTest.confirmedEastboundSpeed(80);
        check(sample!=null,"Missing synthetic velocity.");
        long time=sample.measuredNanos;
        DeadReckoning noOrigin=new DeadReckoning();
        check(!noOrigin.observeNmeaVelocity(sample,time) && noOrigin.observeEstimate(time)==null,
                "A velocity observation cannot initialize a position.");
        DeadReckoning far=new DeadReckoning();
        check(far.anchor(new Selector.Fix("gps",0,1,4,time-4*S,false,1000,1),120,.2,90,.3,time-4*S),"distant origin");
        for(long t=time-4*S+STEP;t<=time;t+=STEP) far.acceleration(t,0,0,0,0,t);
        check(!far.observeNmeaVelocity(sample,time),"a coherent but geographically unrelated stream cannot correct velocity");
        check(!seeded(time-4*S,time,120,270).observeNmeaVelocity(sample,time),
                "an impossible reversal over four seconds must fail the motion check");
        DeadReckoning dr=seeded(time-4*S,time);
        DeadReckoning.Prediction prior=dr.observeEstimate(time);
        check(!dr.observeNmeaVelocity(sample,time-1),"Reject a future sample.");
        check(!dr.observeNmeaVelocity(sample,time+501_000_000L),"Reject a stale sample.");
        check(dr.observeNmeaVelocity(sample,time),"Confirm a fresh velocity aid after a stale GPS calibration.");
        DeadReckoning.Prediction after=dr.observeEstimate(time);
        check(Math.abs(after.speedMetersPerSecond-108)<.01,"Limit correction to 12 m/s on first application.");
        check(prior.latitude==after.latitude && prior.longitude==after.longitude
                && prior.anchorElapsed==after.anchorElapsed && prior.uncertaintyMeters==after.uncertaintyMeters,
                "Latest position, anchor and position confidence must not change.");
        check(dr.lastGnssVelocityNanos()==0,"Keep NMEA separate from GPS location velocity.");
        check(!dr.observeNmeaVelocity(sample,time),"Deliver the epoch once.");
        dr.forgetReference("gps");
        check(!dr.observeNmeaVelocity(sample,time),"forgetting a provider does not reset the epoch high-water mark");
        for (long t=time+STEP;t<=time+4*STEP;t+=STEP) dr.acceleration(t,0,0,0,0,t);
        check(dr.observeNmeaVelocity(NmeaMotionTest.nextEastbound(80),time+4*STEP),
                "next epoch can be used after independent confirmation");
        check(Math.abs(dr.estimate(time+4*STEP).speedMetersPerSecond-105.6)<.01,
                "a provider reset cannot multiply the rate limit at five hertz");
        check(!seeded(time-4*S,time).observeNmeaVelocity(NmeaMotionTest.confirmedEastboundSpeed(30),time),
                "Do not apply high-speed aid below 45 m/s.");
        check(!seeded(time-S,time).observeNmeaVelocity(sample,time),"A current GPS calibration takes priority.");
        DeadReckoning manual=new DeadReckoning();
        check(manual.alignOnReference(0,0,100,time-2*S,1000,null,null),"Manual alignment control.");
        check(!manual.observeNmeaVelocity(sample,time),"Manual alignment does not use this aid.");
        turningBrake();
        System.out.println("Velocity-only INS graft, correction bound, freshness and precedence passed.");
    }
}

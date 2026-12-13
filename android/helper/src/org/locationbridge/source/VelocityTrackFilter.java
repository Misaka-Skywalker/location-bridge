package org.locationbridge.source;

import java.util.ArrayDeque;

/** Smooths position residuals after compensating for measured ground motion. */
final class VelocityTrackFilter {
    private static final long MAX_GAP=1_500_000_000L;
    private static final long MAX_TAIL=250_000_000L, CHECK_SPAN=6_000_000_000L;
    private static final double SECOND=1e9, TIME_CONSTANT=2.5;
    private static final double MAX_TAIL_ACCELERATION=3, MAX_VELOCITY_DRIFT=1.25;
    private final ArrayDeque<Velocity> history=new ArrayDeque<>();
    private final ArrayDeque<Residual> checks=new ArrayDeque<>();

    private static final class Velocity {
        final long time;
        final double east,north,error;
        Velocity(long time,double speed,double speedError,double course,double courseError) {
            this.time=time;
            double angle=Math.toRadians(course);
            east=speed*Math.sin(angle);
            north=speed*Math.cos(angle);
            error=Math.hypot(speedError,speed*Math.toRadians(courseError));
        }
    }

    void reset() { history.clear(); checks.clear(); }

    void observe(long time,long now,double speed,double speedError,double course,double courseError) {
        if (time<=0 || time>now || now-time>MAX_GAP || !(speedError>=0 && speedError<=2)
                || !(speed-2*speedError>=1 && speed<=450) || !(course>=0 && course<360)
                || !(courseError>=0 && courseError<=10)) {
            reset();
            return;
        }
        Velocity next=new Velocity(time,speed,speedError,course,courseError);
        Velocity previous=history.peekLast();
        if (previous!=null) {
            double dt=(time-previous.time)/SECOND;
            double change=Math.hypot(next.east-previous.east,next.north-previous.north);
            if (dt<=0 || time-previous.time>MAX_GAP || change>15*dt+2*(previous.error+next.error)) reset();
            else if (change>=MAX_TAIL_ACCELERATION*dt) checks.clear();
        }
        history.addLast(next);
        while (history.size()>64 || time-history.getFirst().time>3*MAX_GAP) history.removeFirst();
    }

    private static final class Residual {
        final Selector.Fix fix;
        final double east,north;
        Residual(Selector.Fix fix,double east,double north) {
            this.fix=fix; this.east=east; this.north=north;
        }
    }

    // Accumulate differences between raw displacement and GNSS velocity integration.
    // Using a filtered position here would let a biased course confirm itself.
    private void record(Selector.Fix raw,double east,double north) {
        Residual previous=checks.peekLast();
        double de=0,dn=0;
        if (previous!=null) {
            double[] predicted=DeadReckoning.offset(previous.fix.latitude,previous.fix.longitude,east,north);
            de=previous.east+111320*Math.IEEEremainder(predicted[1]-raw.longitude,360)*Math.cos(Math.toRadians(raw.latitude));
            dn=previous.north+111320*(predicted[0]-raw.latitude);
        }
        checks.addLast(new Residual(raw,de,dn));
        while (checks.size()>64 || raw.elapsed-checks.getFirst().fix.elapsed>CHECK_SPAN+MAX_GAP) checks.removeFirst();
    }

    // The slope of the residuals estimates persistent velocity error. Using the whole
    // window avoids treating one noisy endpoint as evidence of a course change.
    private boolean corroborated(Selector.Fix raw) {
        Selector.Fix first=checks.getFirst().fix;
        if (raw.elapsed-first.elapsed<CHECK_SPAN) return false;
        double sumT=0,sumTT=0,sumE=0,sumN=0,sumTE=0,sumTN=0;
        for (Residual r:checks) {
            double t=(r.fix.elapsed-first.elapsed)/SECOND;
            sumT+=t; sumTT+=t*t;
            sumE+=r.east; sumN+=r.north;
            sumTE+=t*r.east; sumTN+=t*r.north;
        }
        double meanT=sumT/checks.size();
        double drift=Math.hypot(sumTE-meanT*sumE,sumTN-meanT*sumN)/(sumTT-meanT*sumT);
        double span=(raw.elapsed-first.elapsed)/SECOND;
        return drift<=Math.min(MAX_VELOCITY_DRIFT,Math.hypot(first.accuracy,raw.accuracy)/span);
    }

    // Null means velocity doesn't cover the interval. The low-speed cross-track filter
    // can still use its own straight-course checks. A raw return explicitly accepts a fix.
    Selector.Fix apply(Selector.Fix last,Selector.Fix raw,long now) {
        if (last==null || !raw.source.equals(last.source)
                || !("gps".equals(raw.source) || "fused".equals(raw.source))
                || raw.elapsed<=last.elapsed || raw.elapsed-last.elapsed>MAX_GAP || now-raw.elapsed>MAX_GAP
                || !(raw.accuracy>0 && raw.accuracy<=30) || last.accuracy>Math.min(30,2*raw.accuracy+3)
                || Math.abs(raw.latitude)>=85 || Math.abs(last.latitude)>=85) {
            checks.clear();
            return raw;
        }
        Velocity latest=history.peekLast();
        if (history.size()<2 || history.getFirst().time>last.elapsed
                || raw.elapsed-latest.time>MAX_TAIL || now-latest.time>MAX_GAP
                || latest.time<=last.elapsed) {
            checks.clear();
            return null;
        }
        boolean tail=latest.time<raw.elapsed;
        // Preserve the existing low-speed cross-track fallback.
        if (tail && (!"fused".equals(raw.source) || Math.hypot(latest.east,latest.north)<=15)) {
            checks.clear();
            return null;
        }

        double east=0,north=0,travelError=0;
        Velocity a=null;
        for (Velocity b:history) {
            if (a!=null && b.time>last.elapsed) {
                // Integrate the linearly interpolated velocity only between the two fix timestamps.
                long start=Math.max(a.time,last.elapsed),end=Math.min(b.time,raw.elapsed);
                double fraction=((start-a.time)+(end-start)*.5)/(b.time-a.time);
                double dt=(end-start)/SECOND;
                east+=(a.east+(b.east-a.east)*fraction)*dt;
                north+=(a.north+(b.north-a.north)*fraction)*dt;
                travelError+=Math.max(a.error,b.error)*dt;
            }
            if (b.time>=raw.elapsed) break;
            a=b;
        }
        if (tail) {
            double dt=(raw.elapsed-latest.time)/SECOND;
            east+=latest.east*dt;
            north+=latest.north*dt;
            // Budget for unobserved acceleration using the 15 m/s² bound above.
            travelError+=(latest.error+7.5*dt)*dt;
        }
        if (travelError>=raw.accuracy) {
            checks.clear();
            return raw;
        }
        double[] predicted=DeadReckoning.offset(last.latitude,last.longitude,east,north);
        double dLat=predicted[0]-raw.latitude,dLon=Math.IEEEremainder(predicted[1]-raw.longitude,360);
        double residual=111320*Math.hypot(dLat,dLon*Math.cos(Math.toRadians(raw.latitude)));
        if (residual>Math.min(35,Math.max(22,2*(last.accuracy+raw.accuracy)))) {
            checks.clear();
            return raw;
        }
        if ("fused".equals(raw.source)) {
            if (!checks.isEmpty() && checks.getLast().fix.elapsed!=last.elapsed) checks.clear();
            record(raw,east,north);
            if (tail && !corroborated(raw)) return raw;
        }
        if (residual<.01) return raw;
        double dt=(raw.elapsed-last.elapsed)/SECOND;
        double relativeError=travelError/raw.accuracy;
        double weight=Math.exp(-dt/TIME_CONSTANT)/(1+relativeError*relativeError);
        weight=Math.min(weight,Math.min(8,1.5*raw.accuracy)/residual);
        return new Selector.Fix(raw.source,raw.latitude+weight*dLat,Math.IEEEremainder(raw.longitude+weight*dLon,360),
                raw.accuracy,raw.elapsed,raw.mock,raw.timestamp,raw.sequence);
    }
}

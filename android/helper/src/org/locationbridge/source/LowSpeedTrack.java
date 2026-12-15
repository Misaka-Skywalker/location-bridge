package org.locationbridge.source;

/** Bound low-speed GNSS innovations without treating a noisy coordinate as a velocity. */
final class LowSpeedTrack {
    private static final long SECOND=Selector.SECOND, FRESH=1_500_000_000L;
    private static final double QUIET=.35, MAX_SPEED=20, MAX_ACCURACY=300;

    private static final class Motion {
        final long time;
        final double speed, sigma, east, north;
        final boolean quiet;
        Motion(long time,double speed,double sigma,double course,double error) {
            this.time=time; this.speed=speed; this.sigma=sigma;
            // A well-resolved crawl should not be clamped to the rest drift limit.
            quiet=speed<=QUIET && (speed<=.1 || speed<=2*sigma);
            boolean directed=course>=0 && course<360 && error>=0 && error<=45 && speed>sigma;
            double angle=directed?Math.toRadians(course):Double.NaN;
            east=quiet?0:speed*Math.sin(angle);
            north=quiet?0:speed*Math.cos(angle);
        }
    }
    private Motion current, previous;
    private long quietSince;
    private int consistent;
    private boolean resting, heldSpike;

    void reset() {
        current=previous=null;
        quietSince=0;
        consistent=0;
        resting=heldSpike=false;
    }

    void observe(long time,long now,double speed,double sigma,double course,double error,double accuracy) {
        if (now-time>FRESH || !(accuracy>0 && accuracy<=MAX_ACCURACY)
                || !(speed>=0 && speed<=MAX_SPEED) || !(sigma>=0 && sigma<=5)) {
            reset();
            return;
        }
        current=new Motion(time,speed,sigma,course,error);
    }

    boolean resting() { return resting; }

    // A weak first fix following a short INS bridge may jump several hundred
    // metres and bounce back. Only join the tracks if both speeds are low,
    // the IMU sample is adjacent, and the displacement fits the GNSS error.
    private static Selector.Fix recover(DeadReckoning.Prediction p,Motion a,Motion b,Selector.Fix raw) {
        if (a==null || b.time<=a.time || b.time-a.time>40*SECOND || raw.accuracy<=50
                || p.elapsed>=b.time || b.time-p.elapsed>FRESH || p.speedMetersPerSecond>MAX_SPEED
                || Math.abs(b.speed-p.speedMetersPerSecond)>Math.max(4,2*b.sigma)) return null;
        double dt=(b.time-p.elapsed)/1e9;
        double distance=Selector.distanceMeters(p.latitude,p.longitude,raw.latitude,raw.longitude);
        if (distance>raw.accuracy || distance<=b.speed*dt+5) return null;
        double step=(b.speed+2*b.sigma)*dt+2;
        return correct(p.latitude,p.longitude,raw,dt,1.4,step);
    }

    boolean conflicts(Selector.Fix position,DeadReckoning.Prediction p) {
        if (previous==null || previous.time!=position.elapsed || p.anchorElapsed>=position.elapsed
                || p.elapsed<position.elapsed || p.elapsed-position.elapsed>12*SECOND) return false;
        double dt=(p.elapsed-position.elapsed)/1e9;
        double course=Math.toRadians(p.bearingDegrees);
        double[] back=DeadReckoning.offset(p.latitude,p.longitude,
                -dt*p.speedMetersPerSecond*Math.sin(course),-dt*p.speedMetersPerSecond*Math.cos(course));
        double mismatch=Selector.distanceMeters(position.latitude,position.longitude,back[0],back[1]);
        double velocityDifference=Math.hypot(previous.east-p.speedMetersPerSecond*Math.sin(course),
                previous.north-p.speedMetersPerSecond*Math.cos(course));
        return mismatch>40+dt*(2+.2*previous.speed)
                || velocityDifference>Math.max(6,1.2*previous.speed)
                || Math.abs(p.speedMetersPerSecond-previous.speed)>Math.max(6,2*previous.sigma);
    }

    // Return null to defer to the regular velocity/straight-track filters.
    Selector.Fix apply(PositionPublication.Output last,Selector.Fix raw,long now) {
        Motion a=previous, b=current;
        if (!"gps".equals(raw.source) || b==null || raw.elapsed!=b.time || now-b.time>FRESH
                || !(raw.accuracy>0 && raw.accuracy<=MAX_ACCURACY) || Math.abs(raw.latitude)>=85) {
            reset();
            return null;
        }
        previous=b;
        if (last!=null && last.prediction!=null) {
            consistent=0;
            resting=heldSpike=false;
            quietSince=b.quiet?b.time:0;
            return recover(last.prediction,a,b,raw);
        }
        boolean same=a!=null && last!=null && "gps".equals(last.source) && last.elapsed==a.time
                && b.time>a.time && b.time-a.time<=10*SECOND;
        boolean wasQuiet=same && quietSince>0 && a.time-quietSince>=2*SECOND;
        boolean gap=!same || b.time-a.time>FRESH;
        double distance=same?distance(last.position,raw):0;
        // A single poorly resolved speed spike at rest is not evidence of departure.
        boolean spike=wasQuiet && !heldSpike && b.speed>QUIET && b.speed<3 && b.speed<=b.sigma && distance>12;
        heldSpike=spike;
        resting=b.quiet || spike;
        if (!resting) quietSince=0;
        else if (quietSince==0 || (gap && !wasQuiet)) quietSince=b.time;
        boolean relocated=distance>Math.max(300,3*raw.accuracy);
        if (gap || relocated) {
            consistent=0;
            if (!wasQuiet || !resting || relocated) {
                quietSince=resting?b.time:0;
                return null;
            }
        }
        double dt=(b.time-a.time)/1e9;
        // Confirm a genuine correction using three raw fixes, independent of the output.
        if (!gap && distance(last.measured,raw)<=(b.speed+2)*dt+4) consistent=Math.min(2,consistent+1);
        else consistent=0;
        boolean catchUp=consistent>=2 && distance>Math.max(5,1.15*raw.accuracy);
        if (catchUp && raw.accuracy<=12 && distance>Math.max(50,4*raw.accuracy)) return raw;
        if (resting) {
            if (!a.quiet && !wasQuiet && distance<12) return null;
            boolean resolved=catchUp && (raw.accuracy<=12 || distance>2.5*raw.accuracy);
            double limit=resolved?2.5*dt:spike?.1:.2*dt;
            return correct(last.position.latitude,last.position.longitude,raw,dt,resolved?2.5:12,limit);
        }
        // Keep precise motion, including the first clean walking fix, on the existing path.
        boolean slow=b.speed<2 && !a.quiet;
        if (raw.accuracy<=12 && last.measured.accuracy<=12
                && distance<=(slow?b.speed*dt+2:Math.max(18,b.speed*dt+12))) return null;
        if (Double.isFinite(a.east) && Double.isFinite(b.east)) {
            double[] p=DeadReckoning.offset(last.position.latitude,last.position.longitude,
                    (a.east+b.east)*.5*dt,(a.north+b.north)*.5*dt);
            double tau=Math.max(1,Math.min(10,raw.accuracy/10));
            return correct(p[0],p[1],raw,dt,tau,(catchUp?6:.8+.2*b.speed)*dt);
        }
        // No reliable course. Bound travel, never invent a direction from device attitude.
        return correct(last.position.latitude,last.position.longitude,raw,dt,1.4,(b.speed+.8)*dt);
    }

    private static double distance(Selector.Fix a,Selector.Fix b) {
        return Selector.distanceMeters(a.latitude,a.longitude,b.latitude,b.longitude);
    }

    private static Selector.Fix correct(double lat,double lon,Selector.Fix raw,double dt,double tau,double limit) {
        double residual=Selector.distanceMeters(lat,lon,raw.latitude,raw.longitude);
        if (residual<.01) return raw;
        double gain=Math.min(-Math.expm1(-dt/tau),limit/residual);
        return new Selector.Fix(raw.source,lat+gain*(raw.latitude-lat),
                Math.IEEEremainder(lon+gain*Math.IEEEremainder(raw.longitude-lon,360),360),
                raw.accuracy,raw.elapsed,raw.mock,raw.timestamp,raw.sequence);
    }
}

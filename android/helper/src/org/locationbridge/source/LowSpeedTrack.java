package org.locationbridge.source;

/** Bound low-speed GNSS innovations without treating a noisy coordinate as a velocity. */
final class LowSpeedTrack {
    private static final long SECOND=Selector.SECOND, FRESH=1_500_000_000L;
    private static final long RECOVERY_WINDOW=10*SECOND, MAX_RECOVERY_GAP=5_500_000_000L;
    private static final long RECENT_GPS=40*SECOND;
    private static final long RELOCATION_WINDOW=6*SECOND;
    private static final double QUIET=.35, MAX_SPEED=20, MAX_ACCURACY=300;

    static final class Motion {
        final long time;
        final double speed, sigma, east, north, course, courseError;
        final boolean speedAvailable, quiet, preciseVelocity;
        Motion(long time,double speed,double sigma,double course,double error) {
            this.time=time; this.speed=speed; this.sigma=sigma;
            this.course=course; this.courseError=error;
            speedAvailable=speed>=0 && speed<=MAX_SPEED && sigma>=0 && sigma<=5;
            // A well-resolved crawl should not be clamped to the rest drift limit.
            quiet=speedAvailable && speed<=QUIET && (speed<=.1 || speed<=2*sigma);
            boolean directed=speedAvailable && course>=0 && course<360 && error>=0 && error<=45 && speed>sigma;
            preciseVelocity=directed && error<=10 && sigma<=2 && speed-2*sigma>=1;
            double angle=directed?Math.toRadians(course):Double.NaN;
            east=quiet?0:speed*Math.sin(angle);
            north=quiet?0:speed*Math.cos(angle);
        }
    }
    private Motion current, previous;
    private long quietSince;
    private int consistent, departureSteps;
    private boolean resting, recentering;
    private Recovery recovery;
    private final Relocation relocation=new Relocation();
    private final Cluster restCluster=new Cluster();
    private final SlowRoll roll=new SlowRoll();

    void reset() {
        current=null;
        startSegment();
    }

    static Motion motion(long time,long now,double speed,double sigma,double course,double error,double accuracy) {
        if (now-time>FRESH || !(accuracy>0 && accuracy<=MAX_ACCURACY) || speed>MAX_SPEED) return null;
        return new Motion(time,speed,sigma,course,error);
    }

    void observe(long time,long now,double speed,double sigma,double course,double error,double accuracy) {
        current=motion(time,now,speed,sigma,course,error,accuracy);
        if (current==null) startSegment();
    }

    boolean resting() { return resting; }
    boolean recovering() { return recovery!=null; }
    boolean rolling() { return current!=null && roll.time==current.time; }
    double rollSpeed() { return Math.hypot(roll.east,roll.north); }
    double rollTrack() { return (Math.toDegrees(Math.atan2(roll.east,roll.north))+360)%360; }

    /** At walking speed both raw position differences and the reported course
     * can wander considerably. Smooth the velocity vector, including through
     * north, and correct the position gradually without using device heading. */
    private static final class SlowRoll {
        long time,opposingSince;
        double east,north;

        Selector.Fix follow(Selector.Fix last,Selector.Fix raw,Motion b,double dt) {
            boolean continuing=time==last.elapsed;
            boolean bearing=b.course>=0 && b.course<360 && b.courseError>=0 && b.courseError<=90;
            if (!(b.speed>.2 && b.speed<=(continuing?3:2.5) && b.sigma<=3)
                    || raw.accuracy>30 || last.accuracy>30
                    || !continuing && (!bearing || b.sigma<=.3 && b.courseError<=15)) return null;
            double de=111320*Math.IEEEremainder(raw.longitude-last.longitude,360)*Math.cos(Math.toRadians(last.latitude));
            double dn=110900*(raw.latitude-last.latitude), distance=Math.hypot(de,dn);
            if (distance>Math.max(18,1.8*raw.accuracy)) return null;
            double course=Math.toRadians(b.course);
            double ve=b.speed*Math.sin(course), vn=b.speed*Math.cos(course);
            if (!continuing) {
                opposingSince=0;
                // Do not initialize a direction from a single position error
                // that points opposite the measured ground velocity.
                if (ve*de+vn*dn<=0)
                    return correct(last.latitude,last.longitude,raw,dt,1,0);
                double gain=Math.min(1/dt,b.speed/Math.max(.001,distance));
                east=de*gain;
                north=dn*gain;
            }
            boolean reverse=bearing && ve*east+vn*north<0;
            if (!reverse || ve*de+vn*dn<=0) opposingSince=0;
            else if (opposingSince==0) opposingSince=b.time;
            boolean confirmed=opposingSince>0 && b.time-opposingSince>=SECOND;
            if (!bearing || reverse && !confirmed) {
                // An isolated reversal is common when speed is below its error.
                double scale=b.speed/Math.max(.2,Math.hypot(east,north));
                ve=east*scale;
                vn=north*scale;
            }
            double re=de-ve*dt,rn=dn-vn*dt;
            double correction=Math.min(1.0/6,Math.min(.75,.05+.3*b.speed)/Math.max(.001,Math.hypot(re,rn)));
            double gain=-Math.expm1(-dt/(confirmed?1:2.5));
            east+=gain*(ve+correction*re-east);
            north+=gain*(vn+correction*rn-north);
            time=b.time;
            double[] point=DeadReckoning.offset(last.latitude,last.longitude,east*dt,north*dt);
            return new Selector.Fix(raw.source,point[0],point[1],raw.accuracy,raw.elapsed,raw.mock,raw.timestamp,raw.sequence);
        }
    }

    private static final class Cluster {
        Selector.Fix first;
        int count;
        void clear() { first=null; count=0; }
        boolean observe(Selector.Fix raw,boolean gap) {
            if (gap || first==null || distance(first,raw)>
                    Math.max(2,Math.min(5,.4*Math.min(first.accuracy,raw.accuracy)))) {
                first=raw;
                count=0;
            }
            return ++count>=3 && raw.elapsed-first.elapsed>=FRESH;
        }
    }

    static boolean canStillBeStopped(Motion motion) {
        return !motion.speedAvailable || motion.quiet || (motion.speed<4 && motion.speed<=2*motion.sigma);
    }

    /** One vote per measurement. Admission runs before alignment, even without a UI or socket poll. */
    static final class Relocation {
        private final Cluster cluster=new Cluster();
        private Selector.Fix pending, stationaryReference;
        private long start;
        private int count;

        void clear() {
            pending=stationaryReference=null;
            cluster.clear();
        }

        boolean pending() { return pending!=null; }

        boolean hold(Selector.Fix raw,Motion b,Selector.Fix prior,Motion a,
                     Selector.Fix position,boolean stopped) {
            if ("gps".equals(raw.source) && pending!=null && raw.elapsed<=pending.elapsed) return true;
            if (b==null || raw.elapsed!=b.time || !"gps".equals(raw.source)) {
                clear();
                return false;
            }
            if (pending==null && stopped && position!=null && largeRelocation(position,raw))
                stationaryReference=position;
            if (stationaryReference!=null) {
                if (!canStillBeStopped(b) || !largeRelocation(stationaryReference,raw)) {
                    clear();
                    return false;
                }
                boolean gap=pending==null || raw.elapsed-pending.elapsed>FRESH;
                pending=raw;
                return !cluster.observe(raw,gap);
            }
            if (!Double.isFinite(b.east) || !(raw.accuracy>0 && raw.accuracy<=30)) {
                clear();
                return false;
            }
            if (pending==null) {
                if (prior==null || a==null || prior.elapsed!=a.time || !Double.isFinite(a.east)
                        || prior.accuracy<=2*raw.accuracy || b.time-a.time<=FRESH || b.time-a.time>10*SECOND)
                    return false;
                double dt=(b.time-a.time)/1e9;
                double reachable=(Math.max(a.speed,b.speed)+2*Math.max(a.sigma,b.sigma)+4)*dt;
                if (distance(prior,raw)<=reachable+2*prior.accuracy+raw.accuracy) return false;
                start=raw.elapsed;
                count=1;
            } else {
                double dt=(raw.elapsed-pending.elapsed)/1e9;
                if (raw.elapsed-pending.elapsed<=FRESH && distance(pending,raw)<=(b.speed+2)*dt+4)
                    count++;
                else count=1;
            }
            pending=raw;
            return count<3 && raw.elapsed-start<RELOCATION_WINDOW;
        }

        private static boolean largeRelocation(Selector.Fix reference,Selector.Fix raw) {
            return distance(reference,raw)>Math.max(300,3*raw.accuracy);
        }
    }

    boolean awaitingRelocation(PositionPublication.Output last,Selector.Fix raw,long now) {
        boolean same=last!=null && "gps".equals(last.source) && previous!=null && last.elapsed==previous.time;
        boolean stopped=same && resting && quietSince>0 && previous.time-quietSince>=2*SECOND;
        if (relocation.hold(raw,now-raw.elapsed<=FRESH?current:null,same?last.measured:null,previous,
                same?last.position:null,stopped)) return true;
        if (relocation.pending()) startSegment();
        return false;
    }

    void startSegment() {
        roll.time=0;
        previous=null;
        recovery=null;
        relocation.clear();
        restCluster.clear();
        quietSince=0;
        resting=recentering=false;
        consistent=departureSteps=0;
    }

    // Compare fixes in a frame moving with measured GPS velocity. Neither
    // the old INS velocity nor a correction to our output can confirm a shift.
    private static final class Recovery {
        final long start;
        final double oldUncertainty;
        long clusterStart;
        double lat, lon, east, north;
        int count;
        boolean confirmed;

        Recovery(DeadReckoning.Prediction p,long time) {
            lat=p.latitude; lon=p.longitude; start=time;
            oldUncertainty=p.elapsed-p.anchorElapsed>RECENT_GPS?p.uncertaintyMeters:0;
        }

        void observe(Selector.Fix raw,double de,double dn) {
            double[] reference=DeadReckoning.offset(lat,lon,de,dn);
            lat=reference[0]; lon=reference[1];
            double e=111320*Math.IEEEremainder(raw.longitude-lon,360)*Math.cos(Math.toRadians(lat));
            double n=111320*(raw.latitude-lat);
            if (count==0 || Math.hypot(e-east,n-north)>Math.max(12,.25*Math.hypot(east,north))) {
                east=e; north=n; count=0; clusterStart=raw.elapsed;
            }
            count++;
            confirmed=count>=3 && raw.elapsed-clusterStart>=FRESH;
        }
    }

    // Only bridge adjacent, weak low-speed fixes. Strong measurements and
    // displacements outside the recovery envelope start a new segment.
    private Selector.Fix recover(double lat,double lon,Motion a,Motion b,Selector.Fix raw,double dt) {
        // If the positions already agree, a speed spike must not push them apart.
        if (raw.accuracy<=50 || Selector.distanceMeters(lat,lon,raw.latitude,raw.longitude)<=5) {
            recovery=null;
            return raw;
        }
        boolean directed=Double.isFinite(a.east) && Double.isFinite(b.east);
        double de=directed?(a.east+b.east)*.5*dt:0;
        double dn=directed?(a.north+b.north)*.5*dt:0;
        double[] p=DeadReckoning.offset(lat,lon,de,dn);
        double distance=Selector.distanceMeters(p[0],p[1],raw.latitude,raw.longitude);
        if (distance>2*raw.accuracy || distance<=5) {
            recovery=null;
            return raw;
        }
        recovery.observe(raw,de,dn);
        // A long-uncalibrated INS can be stranded at a previous stop. If
        // several fixes agree outside their radius, resume at the measurement
        // instead of manufacturing movement or deferring a jump to the next gap.
        if (quietSince>0 && quietSince<=recovery.clusterStart && recovery.confirmed
                && recovery.oldUncertainty>3*raw.accuracy && distance>raw.accuracy) {
            recovery=null;
            return raw;
        }
        // Until the offset persists, only allow travel and modest noise.
        // Once confirmed, remove the excess outside the GPS uncertainty
        // gradually, without dragging a stationary track to every fix.
        double rate=b.quiet ? .2 : Math.min(1,.5*b.speed);
        double limit=((directed?0:b.speed)+rate)*dt;
        if (recovery.confirmed && distance>raw.accuracy) {
            double maxRate=b.quiet?QUIET:Math.min(6,.8*b.speed);
            limit+=Math.min(distance-raw.accuracy,(maxRate-rate)*dt);
        }
        return correct(p[0],p[1],raw,dt,2,limit);
    }

    boolean conflicts(PositionPublication.Output gps,DeadReckoning.Prediction p) {
        Selector.Fix position=gps.position;
        if (previous==null || previous.time!=position.elapsed || p.anchorElapsed>=position.elapsed
                || p.elapsed<position.elapsed || p.elapsed-position.elapsed>12*SECOND) return false;
        double dt=(p.elapsed-position.elapsed)/1e9;
        double course=Math.toRadians(p.bearingDegrees);
        double[] back=DeadReckoning.offset(p.latitude,p.longitude,
                -dt*p.speedMetersPerSecond*Math.sin(course),-dt*p.speedMetersPerSecond*Math.cos(course));
        double mismatch=Selector.distanceMeters(position.latitude,position.longitude,back[0],back[1]);
        // Smoothing toward a confirmed new cluster must not allow the old
        // anchor to pass its own handover check when GPS disappears again.
        if ((recovery!=null && recovery.confirmed)
                || (consistent>=2 && distance(position,gps.measured)>gps.measured.accuracy))
            mismatch=Math.max(mismatch,Selector.distanceMeters(gps.measured.latitude,gps.measured.longitude,back[0],back[1]));
        double speed=resting?0:previous.speedAvailable?previous.speed:Math.max(MAX_SPEED,p.speedMetersPerSecond);
        double tolerance=40+dt*(2+.2*speed);
        if (!previous.speedAvailable && !resting) tolerance+=gps.measured.accuracy;
        if (mismatch>tolerance) return true;
        if (resting) return p.speedMetersPerSecond>6;
        if (!previous.speedAvailable) return false;
        double velocityDifference=Math.hypot(previous.east-p.speedMetersPerSecond*Math.sin(course),
                previous.north-p.speedMetersPerSecond*Math.cos(course));
        return velocityDifference>Math.max(6,1.2*speed)
                || Math.abs(p.speedMetersPerSecond-speed)>Math.max(6,2*previous.sigma);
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
            recovery=null;
            consistent=departureSteps=0;
            resting=recentering=false;
            restCluster.clear();
            quietSince=b.quiet?b.time:0;
            DeadReckoning.Prediction p=last.prediction;
            if (a==null || !b.speedAvailable || b.time<=a.time || b.time-a.time>RECENT_GPS || raw.accuracy<=50
                    || p.elapsed>=b.time || b.time-p.elapsed>FRESH || p.speedMetersPerSecond>MAX_SPEED
                    || Math.abs(p.latitude)>=85) return null;
            recovery=new Recovery(p,b.time);
            return recover(p.latitude,p.longitude,b,b,raw,(b.time-p.elapsed)/1e9);
        }
        boolean same=a!=null && last!=null && "gps".equals(last.source) && last.elapsed==a.time
                && b.time>a.time && b.time-a.time<=10*SECOND;
        long quietAge=same && quietSince>0?a.time-quietSince:0;
        boolean wasQuiet=quietAge>=2*SECOND || quietAge>=FRESH && resting && a.quiet && !b.speedAvailable;
        boolean gap=!same || b.time-a.time>FRESH;
        boolean directed=same && !(resting && wasQuiet && !a.quiet)
                && Double.isFinite(a.east) && Double.isFinite(b.east);
        double distance=same?distance(last.position,raw):0;
        if (recovery!=null) {
            if (same && b.speedAvailable && b.time-a.time<=MAX_RECOVERY_GAP && b.time-recovery.start<=RECOVERY_WINDOW) {
                if (!b.quiet) quietSince=0;
                else if (quietSince==0) quietSince=b.time;
                return recover(last.position.latitude,last.position.longitude,a,b,raw,(b.time-a.time)/1e9);
            }
            if (recovery.confirmed) consistent=2;
            recovery=null;
            if (gap && !b.quiet) return null;
        }
        // A noisy speed can also carry a nominal course. To leave a confirmed
        // stop, require a resolved speed or sustained progress in the coordinates.
        boolean uncertainAtRest=wasQuiet && !b.quiet && canStillBeStopped(b);
        if (!gap && uncertainAtRest) {
            double dt=(b.time-a.time)/1e9;
            double step=distance(last.measured,raw);
            double progress=distance-distance(last.position,last.measured);
            double maxSpeed=b.speedAvailable?b.speed+2*b.sigma+1:MAX_SPEED;
            if (progress>=Math.max(.4*dt,.6*step) && step<=maxSpeed*dt) departureSteps++;
            else departureSteps=0;
            double cap=b.speedAvailable?20:90;
            if (departureSteps>=3 && distance>Math.max(6,Math.min(cap,1.5*raw.accuracy))) uncertainAtRest=false;
        } else departureSteps=0;
        resting=b.quiet || uncertainAtRest;
        if (!resting) {
            quietSince=0;
            recentering=false;
            restCluster.clear();
            if (!b.speedAvailable) return null;
        } else if (quietSince==0 || (gap && !wasQuiet)) quietSince=b.time;
        boolean relocated=distance>Math.max(300,3*raw.accuracy);
        if (gap || relocated) {
            consistent=0;
            recentering=false;
            // A short gap can use both speeds to bound travel without a
            // course. A new provider or a large relocation starts a new track.
            boolean canBridge=same && !resting && a.speedAvailable && b.speedAvailable
                    && b.time-a.time<=MAX_RECOVERY_GAP;
            if (!(wasQuiet && resting) && (!canBridge || relocated)) {
                quietSince=resting?b.time:0;
                restCluster.clear();
                return null;
            }
        }
        double dt=(b.time-a.time)/1e9;
        double correctionDt=gap?Math.min(1,dt):dt;
        // Confirm a genuine correction using three raw fixes, independent of the output.
        if (!gap && distance(last.measured,raw)<=(b.speed+2)*dt+4) consistent=Math.min(2,consistent+1);
        else consistent=0;
        boolean catchUp=consistent>=2 && distance>Math.max(5,1.15*raw.accuracy);
        // Retain prompt realignment when no motion vector can guide a catch-up.
        if (!resting && !directed && catchUp && raw.accuracy<=12 && distance>50) return raw;
        if (resting) {
            if (!a.quiet && !wasQuiet && distance<12 && roll.time!=a.time) return null;
            boolean stable=restCluster.observe(raw,gap);
            boolean resolved=stable && departureSteps==0 && (distance>Math.max(5,1.15*raw.accuracy)
                    && (raw.accuracy<=12 || !b.speedAvailable || distance>2.5*raw.accuracy) || recentering);
            if (resolved && (relocated || raw.accuracy<=12 && distance>50)) return raw;
            recentering=resolved && distance>1;
            // Do not accumulate small position corrections for the duration
            // of a stop. Let independently corroborated fixes re-center it.
            double limit=resolved ? 2.5*dt : wasQuiet ? 0 : .2*dt;
            return correct(last.position.latitude,last.position.longitude,raw,dt,resolved?2.5:12,limit);
        }
        if (!gap) {
            Selector.Fix smoothed=roll.follow(last.position,raw,b,dt);
            if (smoothed!=null) return smoothed;
        }
        // Keep precise motion, including the first clean walking fix, on the existing path.
        boolean slow=b.speed<2;
        if (!gap && raw.accuracy<=12 && last.measured.accuracy<=12
                && (!directed || a.preciseVelocity && b.preciseVelocity)
                && distance<=(slow?b.speed*dt+2:Math.max(18,b.speed*dt+12))) return null;
        if (directed) {
            double[] p=DeadReckoning.offset(last.position.latitude,last.position.longitude,
                    (a.east+b.east)*.5*dt,(a.north+b.north)*.5*dt);
            // A sharp improvement in position quality can expose substantial
            // lag from an earlier weak fix. Correct the residual, not the travel.
            double residual=Selector.distanceMeters(p[0],p[1],raw.latitude,raw.longitude);
            if (raw.accuracy<=30 && residual>Math.max(12,2*raw.accuracy)
                    && ((last.measured.accuracy>12 && last.measured.accuracy>=2*raw.accuracy) || consistent>=1)) {
                double correction=slow?Math.min(2,.8+.6*b.speed):Math.max(6,Math.min(30,3*b.speed));
                return correct(p[0],p[1],raw,dt,.65,correction*dt);
            }
            double tau=Math.max(1,Math.min(10,raw.accuracy/10));
            double rate=Math.min(.8+.2*b.speed,.15+.35*Math.hypot(a.east+b.east,a.north+b.north)*.5);
            double catchUpRate=slow?Math.max(rate,b.speed):6;
            return correct(p[0],p[1],raw,correctionDt,tau,(catchUp?catchUpRate:rate)*correctionDt);
        }
        // No reliable course. Bound travel, never invent a direction from device attitude.
        double limit=gap?Math.max(a.speed,b.speed)*dt+.8*correctionDt:(b.speed+.8)*dt;
        return correct(last.position.latitude,last.position.longitude,raw,dt,1.4,limit);
    }

    private static double distance(Selector.Fix a,Selector.Fix b) {
        return Selector.distanceMeters(a.latitude,a.longitude,b.latitude,b.longitude);
    }

    private static Selector.Fix correct(double lat,double lon,Selector.Fix raw,double dt,double tau,double limit) {
        double residual=Selector.distanceMeters(lat,lon,raw.latitude,raw.longitude);
        if (residual==0 || residual<.01 && limit>0) return raw;
        double gain=Math.min(-Math.expm1(-dt/tau),limit/residual);
        return new Selector.Fix(raw.source,lat+gain*(raw.latitude-lat),
                Math.IEEEremainder(lon+gain*Math.IEEEremainder(raw.longitude-lon,360),360),
                raw.accuracy,raw.elapsed,raw.mock,raw.timestamp,raw.sequence);
    }
}

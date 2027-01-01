package org.locationbridge.source;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Validates measurements before they can affect either publication or INS calibration. */
final class NativeLocationPolicy {
    private static final long S=Selector.SECOND, GPS_MAX=10*S, FUSED_MAX=5*S, MOTION_FRESH=1_500_000_000L;
    private static final String[] ORDER={"gps","fused","network"};
    private final Map<String,Selector.Fix> candidates=new HashMap<>();
    private final Map<String,Long> seen=new HashMap<>(), cutoffs=new HashMap<>();
    private final Map<String,String> sourceReasons=new HashMap<>();
    private final Map<String,Recovery> recoveries=new HashMap<>();
    private SourcePreferences preferences=SourcePreferences.AUTO;
    private Selector.Fix anchor;
    private String current, previousSource;
    private long rejects, switches;
    private double agingRate=20;
    private String lastReason="waiting";
    private Track gpsTrack;
    private final LowSpeedTrack.Relocation relocation=new LowSpeedTrack.Relocation();
    private LowSpeedTrack.Motion gpsMotion;
    private Selector.Fix gpsPosition, relocated;
    private long quietSince;
    private long supersededInsAnchor;
    private DeadReckoning.Prediction lastPublishedIns;
    private final Consumer<String> discardAid;

    NativeLocationPolicy() { this(source -> {}); }
    NativeLocationPolicy(Consumer<String> discardAid) { this.discardAid=discardAid; }

    private static boolean supported(String source) {
        return "gps".equals(source) || "fused".equals(source) || "network".equals(source);
    }
    private static long maxAge(String source) { return "fused".equals(source)?FUSED_MAX:GPS_MAX; }
    synchronized void setAgingRate(double metersPerSecond) {
        agingRate=Double.isFinite(metersPerSecond)?Math.max(20,Math.min(460,metersPerSecond)):20;
    }

    synchronized void setSourcePreferences(SourcePreferences next,long now) {
        SourcePreferences prior=preferences;
        preferences=next;
        if (next.rejected("inertial")) lastPublishedIns=null;
        for (String source:ORDER) {
            if (prior.rejected(source)!=next.rejected(source)) {
                withdraw(source,now);
                sourceReasons.put(source,next.rejected(source)?"manual_rejection":"waiting");
            }
        }
        reconcile(now);
    }

    private static double distance(Selector.Fix a,Selector.Fix b) {
        return Selector.distanceMeters(a.latitude,a.longitude,b.latitude,b.longitude);
    }
    private static boolean plausible(Selector.Fix a,Selector.Fix b) {
        double dt=Math.abs(b.elapsed-a.elapsed)/(double)S;
        return distance(a,b)<=450*dt+3*(a.accuracy+b.accuracy)+100;
    }
    private boolean conflictsWithGnss(Selector.Fix fix) {
        // A standby can become the newest selected fix while GNSS is unavailable.
        // Retain the independent GNSS travel bound even after its velocity goes stale.
        return gpsTrack!=null && (!plausible(gpsTrack.fix,fix) || gpsTrack.conflicts(fix,agingRate));
    }

    /** Project only over a short interval. A late callback must be tested at its measurement time. */
    private static final class Track {
        final Selector.Fix fix;
        final double east,north,velocityError;
        Track(Selector.Fix fix,double speed,double sigma,double course,double error) {
            this.fix=fix;
            boolean precise=speed>=0 && speed<=450 && sigma>=0 && sigma<=5;
            boolean still=precise && speed+2*sigma<=1;
            boolean directed=precise && speed>=2*sigma && course>=0 && course<360 && error>=0 && error<=15;
            double v=still?0:directed?speed:Double.NaN;
            double angle=still?0:Math.toRadians(course);
            east=v*Math.sin(angle);
            north=v*Math.cos(angle);
            velocityError=still?1:sigma+speed*Math.toRadians(error);
        }
        // A short baseline can bound travel without estimating a noisy direction.
        double travelRate=Double.NaN;
        void compareWith(Track previous) {
            if (previous==null || previous.fix.accuracy>50 || fix.accuracy>50) return;
            double interval=(fix.elapsed-previous.fix.elapsed)/(double)S;
            if (interval>=.5 && interval<=5) {
                double margin=2*(fix.accuracy+previous.fix.accuracy);
                travelRate=(distance(previous.fix,fix)+margin)/interval+7.5*interval;
            }
        }
        boolean conflicts(Selector.Fix candidate,double agingRate) {
            double dt=(candidate.elapsed-fix.elapsed)/(double)S;
            if (Math.abs(dt)>10 || Math.abs(fix.latitude)>85) return false;
            double allowance=40+2*Math.min(60,fix.accuracy)+2*Math.min(60,candidate.accuracy)+7.5*dt*dt;
            if (!Double.isFinite(east)) {
                double rate=Double.isFinite(travelRate)?Math.max(agingRate,travelRate):
                        agingRate>20?agingRate:Double.POSITIVE_INFINITY;
                return Double.isFinite(rate) && distance(fix,candidate)>allowance+rate*Math.abs(dt);
            }
            double[] p=DeadReckoning.offset(fix.latitude,fix.longitude,east*dt,north*dt);
            return Selector.distanceMeters(p[0],p[1],candidate.latitude,candidate.longitude)
                    >allowance+2*velocityError*Math.abs(dt);
        }
    }

    private static boolean conflictsWithIns(Selector.Fix f,DeadReckoning.Prediction p) {
        double dt=(f.elapsed-p.elapsed)/(double)S;
        double angle=Math.toRadians(p.bearingDegrees);
        double[] at=DeadReckoning.offset(p.latitude,p.longitude,
                dt*p.speedMetersPerSecond*Math.sin(angle),dt*p.speedMetersPerSecond*Math.cos(angle));
        // Model uncertainty grows quadratically. Never let it authorize a distant cell-site fix.
        double limit=75+2*Math.min(100,f.accuracy)+Math.min(500,2*p.uncertaintyMeters)+7.5*dt*dt;
        return Selector.distanceMeters(at[0],at[1],f.latitude,f.longitude)>limit;
    }

    // After a long outage the old INS may itself be many kilometres off.
    // Check the travel and the velocity at BOTH ends against the last real GPS
    // measurement before allowing a sparse, accurate observation to supersede it.
    private boolean coherentReturn(Track next,long now,DeadReckoning.Prediction ins,
                                   double speed,double sigma,double course,double error) {
        Selector.Fix f=next.fix;
        if (gpsTrack==null || gpsTrack.fix.accuracy>50 || ins==null || ins.referenceAlignment
                || ins.anchorElapsed>gpsTrack.fix.elapsed || f.elapsed-ins.anchorElapsed<60*S
                || !(ins.epuMeters>=Math.max(250,4*f.accuracy)) || now-f.elapsed>500_000_000L
                || !(f.accuracy>0 && f.accuracy<=150) || !(gpsTrack.velocityError<=12)
                || !(speed>=5 && speed<=450 && sigma>=0 && sigma<=Math.min(3.5,.15*speed))
                || !(course>=0 && course<360 && error>=0 && error<=(speed<45?8:3))) return false;
        double dt=(f.elapsed-gpsTrack.fix.elapsed)/(double)S;
        double priorSpeed=Math.hypot(gpsTrack.east,gpsTrack.north);
        if (dt<45 || dt>600 || !(priorSpeed>=45) || Math.abs(speed-priorSpeed)>1.5*dt) return false;
        double priorCourse=Math.atan2(gpsTrack.east,gpsTrack.north);
        double turn=Math.IEEEremainder(Math.toRadians(course)-priorCourse,2*Math.PI);
        if (Math.abs(turn)>Math.toRadians(Math.min(150,2*dt))) return false;
        double longitude=Math.toRadians(Math.IEEEremainder(f.longitude-gpsTrack.fix.longitude,360));
        double lat=Math.toRadians(gpsTrack.fix.latitude), end=Math.toRadians(f.latitude);
        double bearing=Math.atan2(Math.sin(longitude)*Math.cos(end),
                Math.cos(lat)*Math.sin(end)-Math.sin(lat)*Math.cos(end)*Math.cos(longitude));
        double directionError=Math.IEEEremainder(bearing-priorCourse-.5*turn,2*Math.PI);
        if (Math.abs(directionError)>Math.toRadians(15)+.5*Math.abs(turn)) return false;
        double average=.5*(priorSpeed+speed);
        double chordFactor=Math.abs(turn)<1e-6?1:Math.sin(.5*turn)/(.5*turn);
        double chord=distance(gpsTrack.fix,f)/dt;
        // Poor position but well-resolved Doppler speed on a nearly straight
        // leg: allow a velocity observation only, never a position reset.
        if (f.accuracy>50) return dt>=90 && sigma<=2 && error<=5
                && Math.abs(turn)<=Math.toRadians(30) && Math.abs(directionError)<=Math.toRadians(15)
                && Math.abs(chord-average*chordFactor)<=.35*average;
        return Math.abs(chord-average*chordFactor)<=Math.max(8,.25*average);
    }

    private static final class Recovery {
        final long first;
        Track last;
        int count;
        Recovery(long start) { first=start; }
    }
    private boolean confirmed(Track observation) {
        Selector.Fix f=observation.fix;
        Recovery r=recoveries.get(f.source);
        if (r==null || f.elapsed-r.first>GPS_MAX || !plausible(r.last.fix,f)
                || r.last.conflicts(f,agingRate)) {
            r=new Recovery(f.elapsed);
            recoveries.put(f.source,r);
        }
        observation.compareWith(r.last);
        r.last=observation;
        return ++r.count>=3 && f.elapsed-r.first>=2*S;
    }
    private boolean fresh(Selector.Fix f,long now) {
        return f!=null && !preferences.rejected(f.source) && now>=f.elapsed && now-f.elapsed<=maxAge(f.source)
                && (anchor==null || f==anchor || plausible(anchor,f));
    }
    synchronized Selector.Fix standby(long now) {
        Selector.Fix fused=candidates.get("fused"), network=candidates.get("network");
        return fresh(fused,now)?fused:fresh(network,now)?network:null;
    }
    private Selector.Fix best(long now) {
        Selector.Fix preferred=candidates.get(preferences.preferred);
        if (fresh(preferred,now)) return preferred;
        Selector.Fix gps=candidates.get("gps");
        return fresh(gps,now)?gps:standby(now);
    }
    private Selector.Fix reconcile(long now) {
        Selector.Fix selected=best(now);
        current=selected==null?null:selected.source;
        if (selected==null) {
            recoveries.entrySet().removeIf(e -> now-e.getValue().last.fix.elapsed>maxAge(e.getKey()));
            if (anchor!=null && now-anchor.elapsed>GPS_MAX)
                lastReason=recoveries.isEmpty()?"stale":"reacquiring";
            return null;
        }
        if (previousSource!=null && !previousSource.equals(current)) switches++;
        previousSource=current;
        if (anchor==null || selected.elapsed>anchor.elapsed) anchor=selected;
        lastReason="eligible";
        return selected;
    }
    private boolean reject(String source,String reason) {
        rejects++; lastReason=reason;
        if (supported(source)) sourceReasons.put(source,reason);
        return false;
    }
    synchronized boolean superseded(DeadReckoning.Prediction p) {
        return p!=null && p.anchorElapsed==supersededInsAnchor;
    }
    synchronized void observeOutput(PositionPublication.Output output,DeadReckoning.Prediction estimate) {
        if (gpsTrack!=null && output!=null && output.measured==gpsTrack.fix) gpsPosition=output.position;
        if (output!=null && output.prediction!=null) lastPublishedIns=output.prediction;
        else if ((output!=null && "gps".equals(output.source)) ||
                (estimate!=null && ("disagree".equals(estimate.speedCheck) || superseded(estimate))))
            lastPublishedIns=null;
    }
    synchronized boolean relocated(Selector.Fix fix) { return fix!=null && fix==relocated; }

    private void rememberMotion(Selector.Fix fix,LowSpeedTrack.Motion motion) {
        relocated=relocation.pending()?fix:null;
        relocation.clear();
        if (motion==null || !LowSpeedTrack.canStillBeStopped(motion)) quietSince=0;
        else if (relocated!=null || gpsMotion==null || motion.time-gpsMotion.time>MOTION_FRESH
                || quietSince==0 || !motion.quiet && gpsMotion.time-quietSince<2*S)
            quietSince=motion.quiet?motion.time:0;
        gpsMotion=motion;
        gpsPosition=fix;
    }
    private boolean stationary(long time,DeadReckoning.Prediction reference) {
        if (gpsMotion==null || quietSince==0 || gpsMotion.time-quietSince<2*S) return false;
        if (time-gpsMotion.time<=GPS_MAX) return true;
        // After GPS expiry require independent support from the continuing estimate.
        return reference!=null && reference.speedMetersPerSecond<=1 && gpsPosition!=null
                && Selector.distanceMeters(reference.latitude,reference.longitude,
                        gpsPosition.latitude,gpsPosition.longitude)<=40;
    }
    private DeadReckoning.Prediction reference(DeadReckoning.Prediction p,long now) {
        if (preferences.rejected("inertial")) return null;
        // History screens incoming measurements during a brief gap. It never
        // extends the half-second deadline for actually publishing an estimate.
        if (p==null && lastPublishedIns!=null && now>=lastPublishedIns.elapsed
                && now-lastPublishedIns.elapsed<=GPS_MAX && !superseded(lastPublishedIns))
            return lastPublishedIns;
        return PositionPublication.usable(p,now) && !superseded(p)?p:null;
    }
    private void discard(String source) {
        candidates.remove(source);
        if (anchor!=null && source.equals(anchor.source)) anchor=null;
        recoveries.remove(source);
        discardAid.accept(source);
    }
    // An auxiliary callback may precede a delayed GNSS observation or a fresh IMU frame.
    synchronized void recheckStandby(DeadReckoning.Prediction estimate,long now) {
        DeadReckoning.Prediction reference=reference(estimate,now);
        for (String source:ORDER) {
            if ("gps".equals(source)) continue;
            Selector.Fix cached=candidates.get(source);
            if (cached!=null && now-cached.elapsed<=maxAge(source)
                    && (conflictsWithGnss(cached) || reference!=null && conflictsWithIns(cached,reference))) {
                discard(source);
                reject(source,"track_conflict");
            }
        }
    }
    synchronized boolean offer(Selector.Fix f,long now) {
        return offer(f,now,null,Double.NaN,Double.NaN,Double.NaN,Double.NaN);
    }
    synchronized boolean offer(Selector.Fix f,long now,DeadReckoning.Prediction estimate,
                               double speed,double speedAccuracy,double course,double courseAccuracy) {
        if (f==null || !supported(f.source)) return reject(null,"invalid");
        String source=f.source;
        if (preferences.rejected(source)) return reject(source,"manual_rejection");
        // Reject late callbacks before their quality verdict can reset newer motion data.
        if (f.elapsed>0 && (f.elapsed<=cutoffs.getOrDefault(source,0L) || f.elapsed<=seen.getOrDefault(source,0L)))
            return reject(source,"out_of_order");
        if (Double.isNaN(f.accuracy)) return reject(source,"no_accuracy");
        if (!Selector.valid(f,now) || f.timestamp<=0 || f.sequence<=0) return reject(source,"invalid");
        if (now-f.elapsed>maxAge(source)) return reject(source,"stale");
        if (f.accuracy>1000) return reject(source,"inaccurate");
        seen.put(source,f.elapsed);
        boolean gps="gps".equals(source);
        boolean trackConflict=gps ? gpsTrack!=null && gpsTrack.conflicts(f,agingRate) : conflictsWithGnss(f);
        DeadReckoning.Prediction reference=reference(estimate,now);
        boolean insConflict=reference!=null && conflictsWithIns(f,reference);
        boolean jump=anchor!=null && !plausible(anchor,f);
        if (!gps && (trackConflict || insConflict)) {
            // A repeated network coordinate (including its fused mirror) is not corroboration.
            discard(source);
            return reject(source,"track_conflict");
        }
        Track observation=new Track(f,speed,speedAccuracy,course,courseAccuracy);
        LowSpeedTrack.Motion motion=null;
        boolean hold=false;
        if (gps) {
            motion=LowSpeedTrack.motion(f.elapsed,now,speed,speedAccuracy,course,courseAccuracy,f.accuracy);
            if (motion==null && relocation.pending() && (now-f.elapsed>MOTION_FRESH
                    || f.accuracy<=0 || f.accuracy>300))
                return reject(source,"reacquiring");
            hold=relocation.hold(f,motion,gpsTrack==null?null:gpsTrack.fix,gpsMotion,gpsPosition,
                    stationary(f.elapsed,reference));
        }
        if (jump || trackConflict || insConflict) {
            boolean primaryRecovery=gps && anchor!=null && !"gps".equals(anchor.source);
            if (jump && !primaryRecovery && (f.elapsed<=anchor.elapsed || now-anchor.elapsed<=GPS_MAX))
                return reject(source,"jump");
            boolean sparse=gps && !jump && !trackConflict && insConflict
                    && coherentReturn(observation,now,reference,speed,speedAccuracy,course,courseAccuracy);
            boolean positionConfirmed=(sparse && f.accuracy<=50) || confirmed(observation);
            if (!positionConfirmed || hold) {
                if (sparse && !hold && f.accuracy>50) return reject(source,"velocity_only");
                return reject(source,trackConflict || insConflict?"track_conflict":"reacquiring");
            }
            // A consistent new GNSS track can correct a drifted INS, even before a weak fix
            // qualifies for alignment. Do not let the old anchor veto every subsequent fix.
            if (insConflict) supersededInsAnchor=reference.anchorElapsed;
            for (String name:ORDER) if (candidates.containsKey(name)) discard(name);
            recoveries.clear();
            anchor=null;
            gpsTrack=null;
        } else recoveries.remove(source);
        if (hold) return reject(source,"reacquiring");
        if (gps) {
            rememberMotion(f,motion);
            observation.compareWith(gpsTrack);
            gpsTrack=observation;
            recheckStandby(estimate,now);
        }
        candidates.put(source,f);
        sourceReasons.put(source,"eligible");
        reconcile(now);
        return true;
    }
    private void withdraw(String source,long now) {
        cutoffs.put(source,Math.max(now,cutoffs.getOrDefault(source,0L)));
        candidates.remove(source);
        recoveries.remove(source);
        if (anchor!=null && source.equals(anchor.source)) anchor=null;
        if ("gps".equals(source)) {
            gpsTrack=null;
            gpsMotion=null;
            gpsPosition=relocated=null;
            quietSince=0;
            relocation.clear();
        }
        if (source.equals(current)) current=null;
    }
    synchronized void remove(String source,long now) {
        if (!supported(source) || now<=0) return;
        withdraw(source,now);
        sourceReasons.put(source,"disabled");
        reconcile(now);
    }
    synchronized Selector.Fix selected(long now) { return reconcile(now); }
    synchronized Selector.Fix currentFix(long now) {
        Selector.Fix selected=candidates.get(current);
        return fresh(selected,now)?selected:null;
    }
    synchronized String reason(long now) {
        if (reconcile(now)!=null) return "eligible";
        return lastReason;
    }
    synchronized String sourceReason(String source,long now) {
        if (!supported(source)) return "invalid";
        if (preferences.rejected(source)) return "manual_rejection";
        Selector.Fix f=candidates.get(source);
        if (f!=null && now>=f.elapsed && now-f.elapsed>maxAge(source)) return "stale";
        return lastOfferReason(source);
    }
    // Read immediately after offer(). A stale retained fix can mask a new rejection in sourceReason().
    synchronized String lastOfferReason(String source) {
        return sourceReasons.getOrDefault(source,"waiting");
    }
    synchronized long rejectedCount() { return rejects; }
    synchronized long switchCount() { return switches; }
    synchronized void alignOnReference(long now) {
        for (String name:ORDER) {
            withdraw(name,now);
            sourceReasons.put(name,"waiting");
        }
        lastPublishedIns=null;
        supersededInsAnchor=0;
        lastReason="waiting";
    }

    // A recent fix can prefill a user-confirmed reference without extending its publication life.
    synchronized Selector.Fix referenceCandidate(long now) {
        Selector.Fix choice=best(now);
        if (choice!=null) return choice;
        for (String name:ORDER) {
            Selector.Fix f=candidates.get(name);
            if (f!=null && !preferences.rejected(name) && Selector.valid(f,now) && now-f.elapsed<=120*S
                    && (anchor==null || plausible(anchor,f)) && (choice==null || f.elapsed>choice.elapsed))
                choice=f;
        }
        return choice;
    }
}

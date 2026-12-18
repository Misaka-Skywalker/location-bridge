package org.locationbridge.source;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Validates measurements before they can affect either publication or INS calibration. */
final class NativeLocationPolicy {
    private static final long S=Selector.SECOND, GPS_MAX=10*S, FUSED_MAX=5*S;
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
        if (output!=null && output.prediction!=null) lastPublishedIns=output.prediction;
        else if ((output!=null && "gps".equals(output.source)) ||
                (estimate!=null && ("disagree".equals(estimate.speedCheck) || superseded(estimate))))
            lastPublishedIns=null;
    }
    private boolean insConflict(Selector.Fix f,DeadReckoning.Prediction p,long now) {
        if (preferences.rejected("inertial")) return false;
        if (PositionPublication.usable(p,now)) return !superseded(p) && conflictsWithIns(f,p);
        // Short IMU gaps must not erase the last known trajectory. This history only
        // screens auxiliary inputs. It cannot authorize continued inertial publication.
        return p==null && !"gps".equals(f.source) && lastPublishedIns!=null
                && now-lastPublishedIns.elapsed<=GPS_MAX && !superseded(lastPublishedIns)
                && conflictsWithIns(f,lastPublishedIns);
    }
    private void discard(String source) {
        candidates.remove(source);
        if (anchor!=null && source.equals(anchor.source)) anchor=null;
        recoveries.remove(source);
        discardAid.accept(source);
    }
    // An auxiliary callback may precede a delayed GNSS observation or a fresh IMU frame.
    synchronized void recheckStandby(DeadReckoning.Prediction estimate,long now) {
        for (String source:ORDER) {
            if ("gps".equals(source)) continue;
            Selector.Fix cached=candidates.get(source);
            if (cached!=null && now-cached.elapsed<=maxAge(source)
                    && ((gpsTrack!=null && gpsTrack.conflicts(cached,agingRate)) || insConflict(cached,estimate,now))) {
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
        if (!Selector.valid(f,now) || f.timestamp<=0 || f.sequence<=0) return reject(source,"invalid");
        if (now-f.elapsed>maxAge(source)) return reject(source,"stale");
        if (f.accuracy>1000) return reject(source,"inaccurate");
        if (f.elapsed<=cutoffs.getOrDefault(source,0L) || f.elapsed<=seen.getOrDefault(source,0L))
            return reject(source,"out_of_order");
        seen.put(source,f.elapsed);
        boolean gps="gps".equals(source);
        boolean trackConflict=gpsTrack!=null && gpsTrack.conflicts(f,agingRate);
        boolean insConflict=insConflict(f,estimate,now);
        if (!gps && (trackConflict || insConflict)) {
            // A repeated network coordinate (including its fused mirror) is not corroboration.
            discard(source);
            return reject(source,"track_conflict");
        }
        boolean jump=anchor!=null && !plausible(anchor,f);
        Track observation=new Track(f,speed,speedAccuracy,course,courseAccuracy);
        if (jump || trackConflict || insConflict) {
            boolean primaryRecovery=gps && anchor!=null && !"gps".equals(anchor.source);
            if (jump && !primaryRecovery && (f.elapsed<=anchor.elapsed || now-anchor.elapsed<=GPS_MAX))
                return reject(source,"jump");
            if (!confirmed(observation))
                return reject(source,trackConflict || insConflict?"track_conflict":"reacquiring");
            // A consistent new GNSS track can correct a drifted INS, even before a weak fix
            // qualifies for alignment. Do not let the old anchor veto every subsequent fix.
            if (insConflict) supersededInsAnchor=estimate.anchorElapsed;
            for (String name:ORDER) if (candidates.containsKey(name)) discard(name);
            recoveries.clear();
            anchor=null;
            gpsTrack=null;
        } else recoveries.remove(source);
        if (gps) {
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
        if ("gps".equals(source)) gpsTrack=null;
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
}

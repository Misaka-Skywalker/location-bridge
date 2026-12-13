package org.locationbridge.source;

import java.util.HashMap;
import java.util.Map;

/** Engineering policy, not an aviation navigation or integrity standard. */
final class NativeLocationPolicy {
    private static final long S=1_000_000_000L;
    private static final long GPS_MAX=10*S, FUSED_MAX=5*S;
    private static final double DELIVERY_JITTER=0.25;
    private final Map<String,Selector.Fix> candidates=new HashMap<>();
    private final Map<String,Long> seen=new HashMap<>(), cutoffs=new HashMap<>();
    private final Map<String,String> sourceReasons=new HashMap<>();
    private Selector.Fix anchor;
    private Selector.Fix previousGps;
    private long gpsDeliveryDelay, previousGpsDeliveryDelay, fusedDeliveryDelay;
    private String current, previousSource;
    private static final class Challenge { int count; long first; }
    private final Map<String,Challenge> challenges = new HashMap<>();
    private static final class Recovery {
        Selector.Fix last;
        long first;
        int count;
    }
    private final Map<String,Recovery> recoveries = new HashMap<>();
    private long rejects, switches;
    private double agingRate=20;
    private String lastReason="waiting";

    private static boolean supported(String source) { return "gps".equals(source)||"fused".equals(source)||"network".equals(source); }
    private static long maxAge(String source) { return "fused".equals(source)?FUSED_MAX:GPS_MAX; }
    private static boolean materiallyBetter(double candidate,double incumbent) {
        return candidate<=incumbent*.75 && incumbent-candidate>=5;
    }
    private double score(Selector.Fix f,long now) { return f.accuracy + agingRate*((now-f.elapsed)/(double)S); }
    synchronized void setAgingRate(double metersPerSecond) {
        agingRate=Double.isFinite(metersPerSecond)?Math.max(20,Math.min(460,metersPerSecond)):20;
    }
    private static int priority(String source) { return "gps".equals(source)?0:"fused".equals(source)?1:2; }
    private static double distance(Selector.Fix a,Selector.Fix b) {
        return Selector.distanceMeters(a.latitude,a.longitude,b.latitude,b.longitude);
    }
    private double gpsDelayAdjustment(Selector.Fix gps, Selector.Fix fused) {
        double extraDelay = (Math.min(gpsDeliveryDelay,previousGpsDeliveryDelay)-fusedDeliveryDelay)/(double)S;
        if (agingRate<60 || extraDelay<=DELIVERY_JITTER || gpsDeliveryDelay>1_500_000_000L
                || previousGps==null || gps.accuracy>25 || previousGps.accuracy>25
                || fused.accuracy>50 || Math.abs(gps.latitude)>89) return 0;

        double dt = (gps.elapsed-previousGps.elapsed)/(double)S;
        double horizon = (fused.elapsed-gps.elapsed)/(double)S;
        long receiptGap = (fused.elapsed+fusedDeliveryDelay)-(gps.elapsed+gpsDeliveryDelay);
        if (dt<0.25 || dt>1.5 || horizon < -dt || horizon>2 || Math.abs(receiptGap)>S) return 0;
        double measuredSpeed = distance(previousGps,gps)/dt;
        double speedError = (gps.accuracy+previousGps.accuracy)/dt;
        double speed = Math.min(agingRate-20,measuredSpeed-speedError);
        // The adaptive rate includes up to 10 m/s of GNSS speed uncertainty.
        if (speed<=0 || Math.abs(measuredSpeed-agingRate)>speedError+10) return 0;

        // Allow the normal reporting phase between callbacks even when GPS is delivered late.
        double phaseAdjustment = agingRate*(Math.max(0,horizon-extraDelay-1)-Math.max(0,horizon-1));
        // Check the fused fix at its own measurement time using the GPS track.
        double fraction = horizon/dt;
        double lat = gps.latitude + (gps.latitude-previousGps.latitude)*fraction;
        double lonStep = Math.IEEEremainder(gps.longitude-previousGps.longitude,360);
        double lon = Math.IEEEremainder(gps.longitude + lonStep*fraction,360);
        double residual = Selector.distanceMeters(lat,lon,fused.latitude,fused.longitude);
        double gpsError = Math.abs(1+fraction)*gps.accuracy + Math.abs(fraction)*previousGps.accuracy;
        // Error of linear projection under an 8 m/s² acceleration budget.
        double referenceError = gpsError + 4*Math.abs(horizon*(dt+horizon));
        if (referenceError>50) return 0;
        // With a contradictory fix, keep the one-cycle allowance for callbacks
        // arriving in reverse order, without awarding a delay advantage.
        if (residual > 1.5*Math.hypot(fused.accuracy,referenceError)) return phaseAdjustment;

        // Use the lower speed estimate and discount small delivery jitter.
        return phaseAdjustment+speed*(extraDelay-DELIVERY_JITTER);
    }
    private static boolean plausible(Selector.Fix a,Selector.Fix b) {
        if (b.elapsed <= a.elapsed) return false;
        double dt=(b.elapsed-a.elapsed)/(double)S;
        return distance(a,b)<=450.0*dt+3.0*(a.accuracy+b.accuracy)+100.0;
    }
    private static boolean plausibleEither(Selector.Fix a,Selector.Fix b) {
        double dt=Math.abs((double)b.elapsed-a.elapsed)/S;
        return distance(a,b)<=450.0*dt+3.0*(a.accuracy+b.accuracy)+100.0;
    }
    private boolean freshInput(Selector.Fix f,long now) {
        return f != null && Selector.valid(f,now) && f.accuracy<=1000 && now-f.elapsed<=maxAge(f.source);
    }
    private boolean fresh(Selector.Fix f,long now) {
        // An older provider can still be a fresh fallback. Keep checking it
        // against the newest anchor as the incumbent moves.
        return freshInput(f,now) && (anchor==null || f==anchor || plausibleEither(anchor,f));
    }
    private Selector.Fix best(long now) {
        boolean good=false;
        for(String s:new String[]{"gps","fused"}) {
            Selector.Fix f=candidates.get(s); if (fresh(f,now) && f.accuracy<=100) good=true;
        }
        Selector.Fix winner=null;
        for(String s:new String[]{"gps","fused","network"}) {
            Selector.Fix f=candidates.get(s);
            if (!fresh(f,now) || (good && "network".equals(s))) continue;
            if (winner==null || score(f,now)<score(winner,now) || (score(f,now)==score(winner,now) && priority(s)<priority(winner.source))) winner=f;
        }
        return winner;
    }
    private void activate(Selector.Fix f) {
        if (f==null) { current=null; return; }
        if (previousSource!=null && !previousSource.equals(f.source)) switches++;
        current=f.source; previousSource=f.source;
        if (anchor==null || f.elapsed>anchor.elapsed) anchor=f;
        lastReason="eligible";
        challenges.clear();
    }
    private Selector.Fix reconcile(long now) {
        Selector.Fix selected=current==null?null:candidates.get(current);
        if (!fresh(selected,now)) {
            current=null;
            Selector.Fix replacement=best(now);
            if (replacement!=null) { activate(replacement); return replacement; }
            recoveries.entrySet().removeIf(e -> now >= e.getValue().last.elapsed && now - e.getValue().last.elapsed > maxAge(e.getKey()));
            if (anchor!=null && now>=anchor.elapsed && now-anchor.elapsed>GPS_MAX)
                lastReason = recoveries.isEmpty() ? "stale" : "reacquiring";
            return null;
        }
        if (anchor==null || selected.elapsed>anchor.elapsed) anchor=selected;
        return selected;
    }
    private boolean reject(String source,String reason) {
        rejects++; lastReason=reason;
        if (supported(source)) sourceReasons.put(source,reason);
        return false;
    }
    synchronized boolean offer(Selector.Fix f,long now) {
        if (f==null || !supported(f.source)) return reject(null,"invalid");
        if (!Selector.valid(f,now) || f.timestamp <= 0 || f.sequence <= 0) return reject(f.source,"invalid");
        if (now-f.elapsed>maxAge(f.source)) return reject(f.source,"stale");
        if (f.accuracy>1000) return reject(f.source,"inaccurate");
        if (f.elapsed<=cutoffs.getOrDefault(f.source,0L) || f.elapsed<=seen.getOrDefault(f.source,0L)) return reject(f.source,"out_of_order");
        seen.put(f.source,f.elapsed);
        Selector.Fix selected=reconcile(now);
        boolean olderThanAnchor = anchor!=null && f.elapsed<=anchor.elapsed;
        if (anchor!=null && !plausibleEither(anchor,f)) {
            if (!olderThanAnchor && selected==null && now-anchor.elapsed>GPS_MAX) {
                Recovery recovery = recoveries.get(f.source);
                if (recovery == null || f.elapsed-recovery.first>GPS_MAX || !plausible(recovery.last,f)) {
                    recovery = new Recovery(); recovery.first=f.elapsed; recovery.count=1;
                    recoveries.put(f.source,recovery);
                } else recovery.count++;
                recovery.last=f;
                if (recovery.count<3 || f.elapsed-recovery.first<2*S) return reject(f.source,"reacquiring");
                // Drop pre-loss candidates, then re-anchor to this unchanged fix.
                candidates.clear(); current=null; anchor=null; previousGps=null;
                recoveries.clear();
            } else return reject(f.source,"jump");
        } else { recoveries.clear(); }
        Selector.Fix previous=candidates.put(f.source,f); sourceReasons.put(f.source,"eligible");
        if ("gps".equals(f.source)) {
            previousGps=previous;
            previousGpsDeliveryDelay=gpsDeliveryDelay;
            gpsDeliveryDelay=now-f.elapsed;
        } else if ("fused".equals(f.source)) {
            fusedDeliveryDelay=now-f.elapsed;
        }
        if (selected==null) { activate(best(now)); return true; }
        if (f.source.equals(current)) {
            if (anchor==null || f.elapsed>anchor.elapsed) anchor=f;
            lastReason="eligible"; return true;
        }
        // Network is a fallback, never a challenger while a precise GPS/fused fix exists.
        boolean precise=false;
        for(String source:new String[]{"gps","fused"}) {
            Selector.Fix x=candidates.get(source); if (freshInput(x,now) && x.accuracy<=100) precise=true;
        }
        // Allow one normal one-second reporting interval of phase difference.
        // Beyond that interval, age continues to matter, especially at speed.
        double delta=(f.elapsed-selected.elapsed)/(double)S;
        double incumbent=selected.accuracy+agingRate*Math.max(0,delta-1);
        double proposed=f.accuracy+agingRate*Math.max(0,-delta-1);
        if ("fused".equals(f.source) && "gps".equals(selected.source)) {
            incumbent+=gpsDelayAdjustment(selected,f);
        } else if ("gps".equals(f.source) && "fused".equals(selected.source)) {
            proposed+=gpsDelayAdjustment(f,selected);
        }
        boolean primaryOverFallback = "network".equals(selected.source)
                && ("gps".equals(f.source) || "fused".equals(f.source)) && f.accuracy <= 100;
        if (!("network".equals(f.source) && precise) && (primaryOverFallback || materiallyBetter(proposed,incumbent))) {
            Challenge challenge = challenges.get(f.source);
            if (challenge == null || f.elapsed-challenge.first>maxAge(f.source)) {
                challenge = new Challenge(); challenge.count=1; challenge.first=f.elapsed;
                // The incumbent missed an entire reporting cycle before the previous
                // challenge and still hasn't advanced. Count that observation as well.
                if (previous!=null && previous.elapsed-selected.elapsed>=S && fresh(previous,now)
                        && materiallyBetter(previous.accuracy,score(selected,previous.elapsed))) {
                    challenge.first=previous.elapsed; challenge.count++;
                }
                challenges.put(f.source,challenge);
            } else challenge.count++;
            if (challenge.count>=2 && f.elapsed-challenge.first>=S) activate(f);
        } else {
            challenges.remove(f.source);
        }
        return true;
    }
    synchronized void remove(String source,long now) {
        if (!supported(source) || now<=0) return;
        cutoffs.put(source,Math.max(now,cutoffs.getOrDefault(source,0L)));
        candidates.remove(source); sourceReasons.put(source,"disabled");
        if ("gps".equals(source)) previousGps=null;
        challenges.remove(source);
        recoveries.remove(source);
        if (source.equals(current)) current=null;
        if (current == null) reconcile(now);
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
        Selector.Fix f=candidates.get(source);
        if (f!=null && now>=f.elapsed && now-f.elapsed>maxAge(source)) return "stale";
        return sourceReasons.getOrDefault(source,"waiting");
    }
    synchronized long rejectedCount() { return rejects; }
    synchronized long switchCount() { return switches; }
}

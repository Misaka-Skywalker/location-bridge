package org.locationbridge.source;

import java.util.HashMap;
import java.util.Map;

/** Publishes measured or predicted positions with a separate output sequence. */
final class PositionPublication {
    private static final long SECOND = 1_000_000_000L;
    private static final long MOTION_FRESH = 1_500_000_000L;
    private static final long MEASURED_EXPIRY = 10*SECOND;
    private static final long EARLY_HANDOVER_AGE = 2*SECOND;
    private static final double EARLY_HANDOVER_MIN_SPEED = 45;
    private static final double EARLY_HANDOVER_MAX_ACCURACY = 50;
    private static final double REST_SMOOTHING_SECONDS = 5;
    private final GroundTrackFilter straightTrack = new GroundTrackFilter();
    private final VelocityTrackFilter velocityTrack = new VelocityTrackFilter();
    private final LowSpeedTrack lowSpeed = new LowSpeedTrack();
    private final HighSpeedTrack highSpeed = new HighSpeedTrack();
    private long conflictingAnchor;
    private long lastSpeedTime, stillSince;
    private double handoverSpeed, handoverSpeedError, handoverCourse, handoverCourseError;
    private long earlyAnchor;
    private Selector.Fix supersededWeakGps;
    private boolean restoringAfterRejection;
    private SourcePreferences preferences=SourcePreferences.AUTO;

    synchronized void setSourcePreferences(SourcePreferences next) {
        preferences=next;
        if (last!=null && next.rejected(last.source)) {
            restoringAfterRejection=true;
            last=null;
        }
        if (next.prefers("gps") || next.rejected("inertial") || next.rejected("gps")) {
            earlyAnchor=0;
            supersededWeakGps=null;
        }
        if (next.rejected("inertial")) {
            highSpeed.reset();
            if (lowSpeed.recovering()) lowSpeed.reset();
        }
        if (next.rejected("gps")) {
            clearGpsMotion();
        }
    }
    static final class Output {
        final Selector.Fix measured, position;
        final DeadReckoning.Prediction prediction;
        final String source;
        final long elapsed, sequence;
        final double filteredSpeed,filteredCourse;
        final String positionFilter;
        Output(Selector.Fix measured, Selector.Fix position, DeadReckoning.Prediction prediction,
               long sequence, String positionFilter) {
            this(measured,position,prediction,sequence,positionFilter,Double.NaN,Double.NaN);
        }
        private Output(Selector.Fix measured,Selector.Fix position,DeadReckoning.Prediction prediction,
                       long sequence,String positionFilter,double speed,double course) {
            this.filteredSpeed=speed;
            this.filteredCourse=course;
            this.measured=measured; this.position=position; this.prediction=prediction; this.sequence=sequence;
            this.source=measured!=null?measured.source:"inertial";
            this.elapsed=measured!=null?measured.elapsed:prediction.elapsed;
            this.positionFilter=positionFilter;
        }
    }
    private final Map<String,Output> highWater = new HashMap<>();
    private long sequence;
    private Output last;
    synchronized Output lastOutput() { return last; }
    synchronized boolean handoverRejected() { return conflictingAnchor!=0; }
    synchronized boolean blocks(DeadReckoning.Prediction p) {
        return p!=null && p.anchorElapsed==conflictingAnchor;
    }
    synchronized boolean earlyHandoverActive() {
        return earlyAnchor!=0 && last!=null && last.prediction!=null && last.prediction.anchorElapsed==earlyAnchor;
    }
    synchronized void clearGpsMotion() {
        stillSince=0; lastSpeedTime=0;
        lowSpeed.reset();
        highSpeed.reset();
        straightTrack.reset(); velocityTrack.reset();
    }
    synchronized void alignOnReference() {
        clearGpsMotion();
        conflictingAnchor=earlyAnchor=0;
        supersededWeakGps=null;
        restoringAfterRejection=false;
        last=null;
        highWater.clear();
    }
    synchronized void observeGpsMotion(long elapsed, long now, double speed, double speedAccuracy,
                                       double course, double courseAccuracy) {
        observeGpsMotion(elapsed,now,speed,speedAccuracy,course,courseAccuracy,50);
    }
    synchronized void observeGpsMotion(long elapsed, long now, double speed, double speedAccuracy,
                                       double course, double courseAccuracy, double accuracy) {
        if (elapsed <= lastSpeedTime || elapsed <= 0 || elapsed > now) return;
        lowSpeed.observe(elapsed,now,speed,speedAccuracy,course,courseAccuracy,accuracy);
        handoverSpeed=now-elapsed<=MOTION_FRESH ? speed : Double.NaN;
        handoverSpeedError=speedAccuracy;
        handoverCourse=course;
        handoverCourseError=courseAccuracy;
        if (!(accuracy<=50)) speed=Double.NaN;
        straightTrack.observeVelocity(elapsed,speed,speedAccuracy,course,courseAccuracy,now);
        velocityTrack.observe(elapsed,now,speed,speedAccuracy,course,courseAccuracy);
        boolean quiet = now-elapsed <= MOTION_FRESH && speed >= 0 && speed <= 0.2
                && speedAccuracy >= 0 && speed+2*speedAccuracy <= 0.75;
        if (!quiet) stillSince=0;
        else if (stillSince == 0 || elapsed-lastSpeedTime > MOTION_FRESH) stillSince=elapsed;
        lastSpeedTime=elapsed;
    }
    private Output measuredOutput(Selector.Fix fix, long now) {
        Selector.Fix aligned=highSpeed.apply(last,fix,now,fix.elapsed==lastSpeedTime?handoverSpeed:Double.NaN,
                handoverSpeedError,handoverCourse,handoverCourseError);
        if (aligned!=null) {
            lowSpeed.reset();
            return new Output(fix,aligned,null,++sequence,aligned==fix?null:"ins_recovery");
        }
        Selector.Fix bounded=lowSpeed.apply(last,fix,now);
        if (bounded!=null) {
            if (lowSpeed.rolling()) return new Output(fix,bounded,null,++sequence,"slow_roll",
                    lowSpeed.rollSpeed(),lowSpeed.rollTrack());
            String filter=lowSpeed.recovering()?"ins_recovery":lowSpeed.resting()?"stationary":"velocity_track";
            return new Output(fix,bounded,null,++sequence,bounded==fix?null:filter);
        }
        double lat=fix.latitude, lon=fix.longitude;
        // Use an independent velocity measurement to distinguish rest from slow travel.
        if (stillSince>0 && lastSpeedTime-stillSince>=2*SECOND && now-lastSpeedTime<=MOTION_FRESH
                && now-fix.elapsed<=MOTION_FRESH && last!=null && last.measured!=null
                && last.source.equals(fix.source) && !"network".equals(fix.source)
                && last.elapsed>=stillSince && fix.elapsed-last.elapsed<=MOTION_FRESH
                && fix.accuracy<=50 && last.measured.accuracy<=Math.min(50,2*fix.accuracy+5)
                && Math.abs(lat)<85) {
            double dLat=lat-last.position.latitude, dLon=Math.IEEEremainder(lon-last.position.longitude,360);
            double north=111320*dLat, east=111320*dLon*Math.cos(Math.toRadians(lat));
            // A displaced cluster or an abrupt correction should start a new track segment.
            if (Math.hypot(east,north)<=Math.min(40,Math.max(25,2*(fix.accuracy+last.measured.accuracy)))) {
                double gain=-Math.expm1(-(fix.elapsed-last.elapsed)/(SECOND*REST_SMOOTHING_SECONDS));
                lat=last.position.latitude+gain*dLat;
                lon=Math.IEEEremainder(last.position.longitude+gain*dLon,360);
                Selector.Fix position=new Selector.Fix(fix.source,lat,lon,fix.accuracy,fix.elapsed,fix.mock,
                        fix.timestamp,fix.sequence);
                return new Output(fix,position,null,++sequence,"stationary");
            }
        }
        Selector.Fix previous=last==null?null:last.position;
        Selector.Fix position=velocityTrack.apply(previous,fix,now);
        if (position!=null) return new Output(fix,position,null,++sequence,position==fix?null:"velocity_track");
        position=straightTrack.apply(previous,fix,now);
        return new Output(fix,position,null,++sequence,position==fix?null:"cross_track");
    }
    private boolean canHandOverEarly(Selector.Fix gps,DeadReckoning.Prediction prediction,long now) {
        if (gps==null || prediction==null || !"gps".equals(gps.source) || last==null || last.measured!=gps
                || gps.elapsed!=lastSpeedTime || gps.elapsed<prediction.anchorElapsed
                || now-gps.elapsed<EARLY_HANDOVER_AGE || !(gps.accuracy>0 && gps.accuracy<=300)
                || !(handoverSpeed>=EARLY_HANDOVER_MIN_SPEED && handoverSpeed<=450)
                || !(handoverCourse>=0 && handoverCourse<360)
                || !(prediction.speedMetersPerSecond>=EARLY_HANDOVER_MIN_SPEED && prediction.speedMetersPerSecond<=450)
                || !(Math.abs(prediction.latitude)<=85 && Math.abs(prediction.longitude)<=180)
                || Math.abs(prediction.speedMetersPerSecond-handoverSpeed)>Math.max(8, .1*handoverSpeed)
                || prediction.accelerationCoasting) return false;
        Output prior=highWater.get("inertial");
        if (prior!=null && prediction.elapsed<=prior.elapsed) return false;

        double distance=handoverSpeed*((prediction.elapsed-gps.elapsed)/(double)SECOND);
        double course=Math.toRadians(handoverCourse);
        double[] projected=DeadReckoning.offset(gps.latitude,gps.longitude,distance*Math.sin(course),distance*Math.cos(course));
        double residual=Selector.distanceMeters(projected[0],projected[1],prediction.latitude,prediction.longitude);
        if (gps.accuracy>EARLY_HANDOVER_MAX_ACCURACY) {
            // Weak GNSS may still provide a precise velocity. Check an older INS
            // solution directly against that short projected track, never its growing EPU.
            return now-gps.elapsed<=3*SECOND && handoverCourseError>=0 && handoverCourseError<=5
                    && (handoverSpeedError>=0 && handoverSpeedError<=5 || highSpeed.corroborates(gps))
                    && Math.abs(Math.IEEEremainder(prediction.bearingDegrees-handoverCourse,360))<=8
                    && residual<=Math.min(250,Math.min(2*gps.accuracy,.75*distance));
        }
        return handoverSpeedError>=0 && handoverSpeedError<=5
                && gps.elapsed==prediction.anchorElapsed && prediction.accelerationCoastedMillis==0
                && prediction.uncertaintyMeters>0 && prediction.uncertaintyMeters<=Math.min(60,.35*distance)
                && residual<=Math.min(60,Math.max(15,.15*distance));
    }
    static boolean usable(DeadReckoning.Prediction p,long now) {
        return p!=null && p.anchorElapsed>0 && p.elapsed>p.anchorElapsed && p.elapsed<=now
                && now-p.elapsed<=500_000_000L && !"disagree".equals(p.speedCheck)
                && Math.abs(p.latitude)<=85 && Math.abs(p.longitude)<=180
                && p.speedMetersPerSecond>=0 && p.speedMetersPerSecond<=450
                && p.bearingDegrees>=0 && p.bearingDegrees<360
                && Double.isFinite(p.uncertaintyMeters) && p.uncertaintyMeters>=0;
    }

    private boolean preferPrediction(Selector.Fix fix,DeadReckoning.Prediction p) {
        if (fix==null) return true;
        if (preferences.prefers(fix.source)) return false;
        if (preferences.prefers("inertial") || !"gps".equals(fix.source)) return true;
        // A coarse fix alone should not displace a more precise, recently aligned solution.
        return fix==supersededWeakGps || fix.accuracy>50 && p.uncertaintyMeters<fix.accuracy && !p.accelerationCoasting;
    }

    synchronized Output select(Selector.Fix measured,DeadReckoning.Prediction prediction,long now) {
        return select(measured,prediction,now,null,null);
    }
    synchronized Output selectFrom(NativeLocationPolicy policy,DeadReckoning.Prediction estimate,long now) {
        policy.recheckStandby(blocks(estimate)?null:estimate,now);
        Output output=select(policy.selected(now),policy.superseded(estimate)?null:estimate,now,policy.standby(now),policy);
        policy.observeOutput(output,estimate);
        return output;
    }
    private Output select(Selector.Fix measured,DeadReckoning.Prediction prediction,long now,
                               Selector.Fix standby,NativeLocationPolicy policy) {
        boolean restore=restoringAfterRejection;
        restoringAfterRejection=false;
        if (measured!=null && (preferences.rejected(measured.source) || !Selector.valid(measured,now)
                || now-measured.elapsed>("fused".equals(measured.source)?5*SECOND:MEASURED_EXPIRY))) measured=null;
        if (preferences.rejected("inertial") || !usable(prediction,now)
                || (!prediction.referenceAlignment && !preferences.prefers("inertial")
                    && prediction.elapsed-prediction.anchorElapsed<=MOTION_FRESH))
            prediction=null;
        if (earlyAnchor!=0 && (now-earlyAnchor>MEASURED_EXPIRY
                || measured!=null && "gps".equals(measured.source) && measured.elapsed>earlyAnchor)) earlyAnchor=0;
        if (!preferences.prefers("gps") && canHandOverEarly(measured,prediction,now)) earlyAnchor=measured.elapsed;
        // Keep the superseded GPS point withdrawn during short prediction gaps and provider switches.
        if (earlyAnchor!=0 && measured!=null && "gps".equals(measured.source) && measured.elapsed<=earlyAnchor)
            measured=standby;

        if (prediction!=null && preferPrediction(measured,prediction)) {
            // An auxiliary fix cannot clear a previous veto on a divergent INS anchor.
            Output gps=highWater.get("gps");
            if (gps!=null && (last==null || last==gps) && (lowSpeed.conflicts(gps,prediction)
                    || highSpeed.conflicts(gps.measured,prediction)))
                conflictingAnchor=prediction.anchorElapsed;
            if (conflictingAnchor==prediction.anchorElapsed) prediction=null;
            else {
                conflictingAnchor=0;
                if (measured!=null && "gps".equals(measured.source) && measured.accuracy>50)
                    supersededWeakGps=measured;
                measured=null;
            }
        }
        if (measured!=null) {
            prediction=null;
            if ("gps".equals(measured.source) && (last==null || measured!=last.measured)) conflictingAnchor=0;
        }
        if (measured==null || last!=null && !measured.source.equals(last.source)) {
            straightTrack.reset(); velocityTrack.reset();
        }
        if (measured==null && prediction==null) { last=null; return null; }
        String source=measured!=null?measured.source:"inertial";
        long elapsed=measured!=null?measured.elapsed:prediction.elapsed;
        if (last!=null && elapsed==last.elapsed && source.equals(last.source)) return last;
        Output prior=highWater.get(source);
        if (prior!=null && elapsed<=prior.elapsed) {
            // A still-selected candidate can return after another provider takes over.
            // Object identity ensures a different or withdrawn fix cannot replay it.
            if (measured==null || (last==null ? !restore : source.equals(last.source))
                    || prior.measured!=measured || elapsed!=prior.elapsed) return null;
            last=new Output(prior.measured,prior.position,null,++sequence,prior.positionFilter,
                    prior.filteredSpeed,prior.filteredCourse);
            return last;
        }
        // The policy already checked these samples at reception, before calibration.
        if (policy!=null && policy.relocated(measured)) lowSpeed.startSegment();
        if (policy==null && measured!=null && lowSpeed.awaitingRelocation(last,measured,now)) {
            if (last!=null && now-last.elapsed>MEASURED_EXPIRY) last=null;
            return last;
        }
        last=measured!=null ? measuredOutput(measured,now) :
                new Output(null,null,prediction,++sequence,null);
        highWater.put(source,last);
        return last;
    }
}

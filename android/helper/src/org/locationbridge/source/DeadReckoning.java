package org.locationbridge.source;

import java.util.ArrayDeque;

/** GNSS-initialized horizontal propagation; uncertainty is a model, not measured error. */
final class DeadReckoning {
    private static final long S=1_000_000_000L, GNSS_FRESH=1_500_000_000L;
    private static final long MAX_GAP=250_000_000L, MAX_SENSOR_AGE=500_000_000L;
    private static final long VELOCITY_AID_WINDOW=100_000_000L;
    // Cover the delayed GNSS replay window on devices delivering up to 200 Hz.
    private static final long HISTORY_WINDOW = 2*S;
    private static final int MAX_HISTORY_FRAMES = 512;
    private static final double MAX_SPEED=450, MAX_ACCEL=15;
    private static final long MAX_ACCEL_PAIR_GAP=125_000_000L, DISTURBANCE_HOLD=150_000_000L;
    private static final long BANK_OPPOSITION_MIN_AGE=30*S, BANK_OPPOSITION_HOLD=3*S;
    private static final double FAST_ROTATION=2, ACCEL_NORM_JERK=20, MIN_ACCEL_NORM_CHANGE=.5;
    private static final double WGS84_A=6378137.0, WGS84_E2=6.6943799901413165e-3;

    static final class Prediction {
        final boolean referenceAlignment;
        final String initialRestState;
        // Keep the selection budget independent of the displayed error estimate.
        final double latitude,longitude,uncertaintyMeters,epuMeters,speedMetersPerSecond,bearingDegrees;
        final long elapsed,anchorElapsed,timestampMillis;
        final double predictionAgeMillis;
        final boolean accelerationCoasting;
        final long accelerationCoastedMillis;
        final String speedCheck;
        final long velocityAidElapsed,positionAidElapsed;
        final String positionAidSource;
        final double turnRateDegreesPerSecond;
        Prediction(double latitude,double longitude,double uncertaintyMeters,double speedMetersPerSecond,
                   double bearingDegrees,long elapsed,long anchorElapsed,long timestampMillis,double predictionAgeMillis,
                   boolean accelerationCoasting,long accelerationCoastedMillis,String speedCheck,long velocityAidElapsed,
                   InertialPositionAid.Shift aid,double turnRate) {
            this(latitude,longitude,uncertaintyMeters,speedMetersPerSecond,bearingDegrees,elapsed,
                    anchorElapsed,timestampMillis,predictionAgeMillis,accelerationCoasting,accelerationCoastedMillis,
                    speedCheck,velocityAidElapsed,aid,turnRate,false,"unavailable",uncertaintyMeters);
        }
        private Prediction(double latitude,double longitude,double uncertaintyMeters,double speedMetersPerSecond,
                   double bearingDegrees,long elapsed,long anchorElapsed,long timestampMillis,double predictionAgeMillis,
                   boolean accelerationCoasting,long accelerationCoastedMillis,String speedCheck,long velocityAidElapsed,
                   InertialPositionAid.Shift aid,double turnRate,boolean referenceAlignment,String initialRestState,
                   double epuMeters) {
            this.epuMeters=epuMeters;
            this.referenceAlignment=referenceAlignment;
            this.initialRestState=initialRestState;
            this.latitude=latitude; this.longitude=longitude; this.uncertaintyMeters=uncertaintyMeters;
            this.speedMetersPerSecond=speedMetersPerSecond; this.bearingDegrees=bearingDegrees;
            this.elapsed=elapsed; this.anchorElapsed=anchorElapsed; this.timestampMillis=timestampMillis;
            this.predictionAgeMillis=predictionAgeMillis;
            this.accelerationCoasting=accelerationCoasting; this.accelerationCoastedMillis=accelerationCoastedMillis;
            this.speedCheck=speedCheck; this.velocityAidElapsed=velocityAidElapsed;
            positionAidElapsed=aid==null?0:aid.time;
            positionAidSource=aid==null?null:aid.source;
            turnRateDegreesPerSecond=Math.toDegrees(turnRate);
        }
    }
    static final class Deviation {
        final double eastMeters,northMeters,distanceMeters,referenceAccuracyMeters,predictionAgeMillis;
        final long elapsed;
        Deviation(double east,double north,double distance,double accuracy,double age,long elapsed) {
            eastMeters=east;northMeters=north;distanceMeters=distance;referenceAccuracyMeters=accuracy;
            predictionAgeMillis=age;this.elapsed=elapsed;
        }
    }
    private static final class Frame {
        final long time;
        final double east,north,magnitude,growthScale,taxiYaw;
        final boolean coasting,quiet;
        final CoordinatedTurn.Evidence turn;
        final GroundTurn.Evidence groundTurn;
        final GnssTurnCheck.Evidence gpsTurn;
        Frame(long time,double east,double north,double magnitude,boolean coasting,CoordinatedTurn.Evidence turn,
              GroundTurn.Evidence groundTurn,GnssTurnCheck.Evidence gpsTurn,double growthScale,boolean quiet,double taxiYaw) {
            this.taxiYaw=taxiYaw;
            this.quiet=quiet;
            this.growthScale=growthScale;
            this.time=time; this.east=east; this.north=north; this.magnitude=magnitude; this.coasting=coasting;
            this.turn=turn; this.groundTurn=groundTurn; this.gpsTurn=gpsTurn;
        }
    }
    private static final class Position {
        final long time; final double lat,lon,eastVelocity,northVelocity,uncertainty;
        Position(long time,double lat,double lon,double eastVelocity,double northVelocity,double uncertainty) {
            this.time=time;this.lat=lat;this.lon=lon;this.eastVelocity=eastVelocity;this.northVelocity=northVelocity;
            this.uncertainty=uncertainty;
        }
    }
    private static final class VelocityAid {
        final long time; final double east,north;
        final boolean gps;
        VelocityAid(long time,double east,double north,boolean gps) {
            this.time=time;this.east=east;this.north=north;this.gps=gps;
        }
    }
    private final ArrayDeque<Frame> history=new ArrayDeque<>();
    private final ArrayDeque<Position> positions=new ArrayDeque<>();
    private final InertialSpeedCheck speedCheck=new InertialSpeedCheck();
    private final GnssVelocityAid gnssVelocity=new GnssVelocityAid();
    private final GnssRecovery recovery=new GnssRecovery();
    private String anchorKind="none";
    private final InertialPositionAid positionAid=new InertialPositionAid();
    private final ArrayDeque<Selector.Fix> pendingPositions=new ArrayDeque<>();
    private final InertialBias bias=new InertialBias();
    private final InertialEpu epu=new InertialEpu();
    private final InitialRestHold initialRest=new InitialRestHold();
    private final ApproachMotion approach=new ApproachMotion();
    private final HandsetMotion handset=new HandsetMotion();
    private final CoordinatedTurn turns=new CoordinatedTurn();
    private final GroundTurn groundTurns=new GroundTurn();
    private final GnssMotionTrend trend=new GnssMotionTrend();
    private final GnssManeuverFit maneuver=new GnssManeuverFit();
    private final SustainedDeceleration braking=new SustainedDeceleration();
    private final GnssTurnCheck gpsTurns=new GnssTurnCheck();
    private double turnRate,turnCandidateRate,turnVelocityUncertainty,turnPositionUncertainty;
    private long bankOppositionNanos,lastBankVeto,lastCorroboratedTurn;
    private double corroboratedYaw;
    private double vetoedRate;
    private GnssTurnCheck.State gpsTurnState=GnssTurnCheck.State.UNAVAILABLE;
    private long velocityAidElapsed,gnssVelocityElapsed,nmeaVelocityElapsed,velocityAppliedAt;
    private VelocityAid pendingAid;
    private long lastFrame, historyCutoff, lastDisturbance, coastedNanos;
    private Selector.Fix origin;
    private long lastAcceptedAnchor, lastSensor;
    private double latitude,longitude,velocityEast,velocityNorth,anchorSpeed,anchorSpeedAccuracy,anchorBearingAccuracy;
    private double currentGrowthScale=1, anchorGrowthScale=1;
    private double coastingPositionUncertainty;
    private Deviation deviation;
    private String status="waiting_anchor";
    private boolean active, coasting;
    private boolean fixedMount=true;
    synchronized void setFixedMount(boolean enabled) { fixedMount=enabled; if(!enabled) approach.reset(false,0,0); }

    synchronized void setUncertaintyGrowthScale(double scale) {
        currentGrowthScale=Double.isFinite(scale)?Math.max(1,scale):2;
        // Better sensor quality must not erase uncertainty accumulated since the anchor.
        anchorGrowthScale=Math.max(anchorGrowthScale,currentGrowthScale);
    }
    synchronized boolean anchor(Selector.Fix gps,double speed,double speedAccuracy,double bearing,double bearingAccuracy,long now) {
        return anchor(gps,speed,speedAccuracy,bearing,bearingAccuracy,now,Double.NaN);
    }
    synchronized boolean anchor(Selector.Fix gps,double speed,double speedAccuracy,double bearing,double bearingAccuracy,long now,double height) {
        boolean stationary=Double.isFinite(speed) && speed>=0 && Double.isFinite(speedAccuracy)
                && speedAccuracy>=0 && speed+2*speedAccuracy<=1;
        if (gps==null || !"gps".equals(gps.source) || !Selector.valid(gps,now) || gps.elapsed<=lastAcceptedAnchor) return false;
        boolean stopCandidate=!stationary && speed<=.25 && speedAccuracy<=1;
        boolean needsConfirmation=gps.accuracy>50 || stopCandidate;
        if (gps.timestamp<=0 || gps.sequence<=0 || now-gps.elapsed>GNSS_FRESH || gps.accuracy>300 || Math.abs(gps.latitude)>85
                || !Double.isFinite(speed) || speed<0 || speed>MAX_SPEED
                || !Double.isFinite(speedAccuracy) || speedAccuracy<0 || speedAccuracy>5
                || !stationary && !stopCandidate && (speed<1 || !Double.isFinite(bearing) || bearing<0 || bearing>=360
                || !Double.isFinite(bearingAccuracy) || bearingAccuracy<0 || bearingAccuracy>15)) {
            recovery.reset();
            bias.forgetStationarity();
            gpsTurns.discard(gps.elapsed,now);
            return false;
        }
        if (!canReplayAnchor(gps.elapsed,now)) {
            recovery.reset();
            gpsTurns.discard(gps.elapsed,now);
            return false;
        }
        Position prior=active?at(gps.elapsed):null;
        Deviation next=correction(gps,prior);
        if (needsConfirmation) {
            bias.forgetStationarity();
            gpsTurns.discard(gps.elapsed,now);
            stationary=stationary || stopCandidate;
            // A delayed weak fix must leave enough headroom for the buffered IMU interval.
            double replaySeconds=Math.max(0,lastFrame-gps.elapsed)/(double)S;
            if (prior==null || speed+MAX_ACCEL*replaySeconds>MAX_SPEED
                    || Math.abs(gps.latitude)+MAX_SPEED*replaySeconds/110000>85) {
                recovery.reset();
                return false;
            }
            if (!recovery.confirm(gps,speed,speedAccuracy,bearing,bearingAccuracy,stationary,
                    Math.hypot(prior.eastVelocity,prior.northVelocity),prior.uncertainty,next)) return false;
        }
        anchorKind=gps.accuracy>50?"coarse_recovery":stopCandidate?"confirmed_stop":"standard";
        if (needsConfirmation) trend.reset();
        else trend.observe(gps,now,speed,speedAccuracy,bearing,bearingAccuracy);
        braking.observe(gps,now,speed,speedAccuracy,bearing,bearingAccuracy,height);
        approach.reset(fixedMount && braking.approach(),gps.elapsed,speed);
        maneuver.anchor(gps,now,speed,speedAccuracy,bearing,bearingAccuracy);
        initialize(gps,stationary,speed,speedAccuracy,bearing,bearingAccuracy);
        Frame previous=null;
        for (Frame frame:history) {
            if (frame.time>gps.elapsed && !integrate(frame,previous)) return false;
            previous=frame;
        }
        gpsTurns.observe(gps.elapsed,now,gps.accuracy,speed,speedAccuracy,bearing,bearingAccuracy);
        if (!needsConfirmation) bias.observeAnchor(gps,speed,speedAccuracy);
        if(next!=null) deviation=next;
        return true;
    }
    /** The user explicitly declares this position and zero ground speed at the time of the press. */
    synchronized boolean alignOnReference(double latitude,double longitude,double accuracy,long now,long utc,
                                           InertialBias.Calibration calibration) {
        return alignOnReference(latitude,longitude,accuracy,now,utc,calibration,null);
    }

    synchronized boolean alignOnReference(double latitude,double longitude,double accuracy,long now,long utc,
                                           InertialBias.Calibration calibration,InitialRestHold.Calibration rest) {
        if (!(Math.abs(latitude)<=85 && Math.abs(longitude)<=180 && accuracy>0 && accuracy<=1000)
                || utc<=0 || now<=0 || now<=lastAcceptedAnchor || now<lastFrame) return false;
        Selector.Fix fix=new Selector.Fix("reference",latitude,longitude,Math.max(100,accuracy),now,false,utc,now);
        invalidate("waiting_anchor",now);
        deviation=null;
        anchorKind="align_on_ref";
        initialize(fix,true,0,5,0,0);
        if (calibration!=null) bias.seed(calibration,now);
        initialRest.begin(now,rest);
        return true;
    }

    private void initialize(Selector.Fix fix,boolean stationary,double speed,double speedAccuracy,
                            double bearing,double bearingAccuracy) {
        initialRest.clear();
        origin=fix; lastAcceptedAnchor=fix.elapsed; lastSensor=fix.elapsed;
        latitude=fix.latitude;longitude=fix.longitude;
        double radians=stationary?0:Math.toRadians(bearing);
        velocityEast=stationary?0:speed*Math.sin(radians);velocityNorth=stationary?0:speed*Math.cos(radians);
        anchorSpeed=stationary?0:speed;anchorSpeedAccuracy=speedAccuracy+(stationary?speed:0);
        anchorBearingAccuracy=stationary?0:bearingAccuracy;anchorGrowthScale=currentGrowthScale;
        double lateralError=anchorSpeed*Math.sin(Math.toRadians(anchorBearingAccuracy));
        epu.reset(fix.accuracy,Math.hypot(Math.max(.5,anchorSpeedAccuracy),lateralError),trend.maneuverAtAnchor(),
                stationary && "gps".equals(fix.source) && speed+2*speedAccuracy<=1);
        coasting=false;coastedNanos=0;coastingPositionUncertainty=0;
        clearTurnFrame();
        turnVelocityUncertainty=turnPositionUncertainty=0;
        resetAids();
        active=true;status="gnss_fresh";
        positions.clear();positions.addLast(new Position(lastSensor,latitude,longitude,velocityEast,velocityNorth,uncertainty()));
    }

    private boolean canReplayAnchor(long elapsed,long now) {
        if (elapsed<=historyCutoff) return false;
        long cursor=elapsed;
        for (Frame frame:history) {
            if (frame.time<=elapsed) continue;
            if (frame.time-cursor>MAX_GAP) return false;
            cursor=frame.time;
        }
        return now-cursor<=MAX_GAP;
    }
    private void clearTurnFrame() {
        turnRate=turnCandidateRate=0;
        bankOppositionNanos=lastBankVeto=lastCorroboratedTurn=0;
        corroboratedYaw=0;
        vetoedRate=0;
        gpsTurnState=GnssTurnCheck.State.UNAVAILABLE;
    }
    private void resetAids() {
        recovery.reset();
        speedCheck.reset();velocityAidElapsed=0;pendingAid=null;
        gnssVelocity.reset();gnssVelocityElapsed=nmeaVelocityElapsed=velocityAppliedAt=0;
        positionAid.reset();
        pendingPositions.clear();
    }
    synchronized void forgetReference(String source) {
        positionAid.forget(source);
        pendingPositions.removeIf(f -> f.source.equals(source));
        speedCheck.forget(source);
        if (pendingAid!=null && (pendingAid.gps?"gps":"fused").equals(source)) pendingAid=null;
        if ("gps".equals(source)) {
            trend.reset();
            braking.reset(); maneuver.clear(); approach.reset(false,0,0);
            recovery.reset();
            bias.forgetStationarity();
            gnssVelocity.reset();
            nmeaVelocityElapsed=0;
            gpsTurns.reset();
        }
    }
    synchronized void observeReference(Selector.Fix fix,double speed,double speedAccuracy,double bearing,
                                       double bearingAccuracy,long now) {
        if (!active || !Selector.valid(fix,now) || fix.elapsed-origin.elapsed<=GNSS_FRESH
                || now-lastSensor>MAX_SENSOR_AGE || now-fix.elapsed>HISTORY_WINDOW) return;
        Position position=at(fix.elapsed);
        if (position==null) return;
        // Compare displacements on the continuous IMU trajectory, without any position shifts.
        boolean gps="gps".equals(fix.source);
        double[] velocity=gps ? gnssVelocity.observe(fix,speed,speedAccuracy,bearing,bearingAccuracy)
                : speedCheck.observe(fix,position.lat,position.lon,speed,speedAccuracy,bearing,bearingAccuracy);
        if (now-fix.elapsed<=GNSS_FRESH && ("fused".equals(fix.source) || "network".equals(fix.source))) {
            if (fix.elapsed>lastSensor) {
                // Wait for the IMU frame that covers this fix. Keep only the newest per source.
                boolean newer=true;
                for (Selector.Fix pending:pendingPositions)
                    if (pending.source.equals(fix.source) && pending.elapsed>=fix.elapsed) newer=false;
                if (newer) {
                    pendingPositions.removeIf(f -> f.source.equals(fix.source));
                    pendingPositions.addLast(fix);
                }
            } else positionAid.observe(fix,position.lat,position.lon,uncertainty());
        }
        if (velocity!=null) offerVelocity(fix,now,position,velocity[0],velocity[1],gps);
    }

    // Only for the velocity_only verdict of NativeLocationPolicy. The raw
    // position is excluded both from publication and from position aiding.
    synchronized void observeSparseVelocity(Selector.Fix fix,double speed,double course,long now) {
        if (!active || !Selector.valid(fix,now) || !"gps".equals(fix.source) || !"gps".equals(origin.source)
                || !(fix.accuracy>50 && fix.accuracy<=150 && speed>=5 && speed<=MAX_SPEED && course>=0 && course<360)
                || fix.elapsed-origin.elapsed<60*S || now-lastSensor>MAX_SENSOR_AGE) return;
        double radians=Math.toRadians(course);
        offerVelocity(fix,now,at(fix.elapsed),speed*Math.sin(radians),speed*Math.cos(radians),true);
    }

    private void offerVelocity(Selector.Fix fix,long now,Position position,double east,double north,boolean gps) {
        long window=gps?MAX_SENSOR_AGE:VELOCITY_AID_WINDOW;
        if (position==null || now-fix.elapsed>window || Math.abs(fix.elapsed-lastSensor)>window
                || fix.elapsed<velocityAppliedAt
                || fix.elapsed<=Math.max(nmeaVelocityElapsed,Math.max(gnssVelocityElapsed,velocityAidElapsed))
                || pendingAid!=null && fix.elapsed<=pendingAid.time) return;
        VelocityAid aid=new VelocityAid(fix.elapsed,east,north,gps);
        if (aid.time>lastSensor) pendingAid=aid;
        else applyVelocityAid(aid,position);
    }
    private void applyVelocityAid(VelocityAid aid,Position measurement) {
        if (measurement==null) return;
        // Carry forward the IMU velocity change since the fix. Leave the propagated position and its EPU intact.
        double east=aid.east+(velocityEast-measurement.eastVelocity);
        double north=aid.north+(velocityNorth-measurement.northVelocity);
        if (!commitVelocity(east,north)) return;
        if (aid.gps) gnssVelocityElapsed=aid.time;
        else velocityAidElapsed=aid.time;
    }

    synchronized boolean observeNmeaVelocity(NmeaMotionConfirm.Velocity sample,long now) {
        if (!active || origin==null || !"gps".equals(origin.source) || sample==null
                || !sample.fresh(now) || now<lastSensor || now-lastSensor>MAX_SENSOR_AGE
                || pendingAid!=null || gnssVelocityElapsed>0 && now-gnssVelocityElapsed<=GNSS_FRESH) return false;
        long time=sample.measuredNanos;
        if (time>lastSensor || time-origin.elapsed<=GNSS_FRESH || time<=velocityAppliedAt
                || time<=Math.max(nmeaVelocityElapsed,Math.max(gnssVelocityElapsed,velocityAidElapsed)))
            return false;
        Position position=at(time);
        if (position==null) return false;
        // Start only at speed, but do not abandon a confirmed brake as it
        // slows through the entry threshold. A break requires requalification.
        boolean continuing=nmeaVelocityElapsed>0 && time-nmeaVelocityElapsed<=GNSS_FRESH;
        if (!continuing && (Math.hypot(position.eastVelocity,position.northVelocity)<45
                || sample.speedMetersPerSecond<45)) return false;
        double de=sample.eastMetersPerSecond-position.eastVelocity;
        double dn=sample.northMetersPerSecond-position.northVelocity;
        double innovation=Math.hypot(de,dn);
        // Agreement within the NMEA stream is insufficient. Check the same
        // epoch against our own track before using its velocity components.
        double age=(time-origin.elapsed)/(double)S;
        if (innovation>15+12*age || Selector.distanceMeters(origin.latitude,origin.longitude,
                sample.latitude,sample.longitude)>MAX_SPEED*age+2*origin.accuracy+100
                || Selector.distanceMeters(position.lat,position.lon,sample.latitude,sample.longitude)
                >400+Math.min(4000,position.uncertainty)) return false;
        // Correct velocity at the measurement epoch, then carry forward the
        // already integrated IMU delta. Bound the correction, never move position.
        // A provider conflict can withdraw NMEA support, but it must not
        // grant another full second of velocity correction at the next epoch.
        double dt=velocityAppliedAt==0?1:Math.min(1,(time-velocityAppliedAt)/(double)S);
        double fraction=innovation>0?Math.min(1,12*dt/innovation):1;
        if (!commitVelocity(velocityEast+fraction*de,velocityNorth+fraction*dn)) return false;
        nmeaVelocityElapsed=time;
        return true;
    }

    private boolean commitVelocity(double east,double north) {
        if (!(Math.hypot(east,north)<=MAX_SPEED)) return false;
        trend.stop();
        braking.stop(); maneuver.stop(); approach.reset(false,0,0);
        initialRest.release(lastSensor,"velocity_aided");
        velocityEast=east;velocityNorth=north;
        // Another delayed observation can land exactly on this frame. Its
        // forward delta must start at the corrected velocity, never the old one.
        velocityAppliedAt=lastSensor;
        positions.removeLast();
        positions.addLast(new Position(lastSensor,latitude,longitude,east,north,uncertainty()));
        speedCheck.reset();
        return true;
    }
    synchronized boolean acceleration(long elapsed,double accelerationEast,double accelerationNorth,long now) {
        return acceleration(elapsed,accelerationEast,accelerationNorth,Double.NaN,Double.NaN,now);
    }
    synchronized boolean acceleration(long elapsed,double accelerationEast,double accelerationNorth,
                                      double accelerationMagnitude,double angularSpeed,long now) {
        return acceleration(elapsed,accelerationEast,accelerationNorth,accelerationMagnitude,angularSpeed,null,now);
    }
    synchronized boolean acceleration(long elapsed,double accelerationEast,double accelerationNorth,
                                      double accelerationMagnitude,double angularSpeed,float[] calibrationPose,long now) {
        return acceleration(elapsed,accelerationEast,accelerationNorth,accelerationMagnitude,angularSpeed,
                calibrationPose,Double.NaN,Double.NaN,Double.NaN,now);
    }
    synchronized boolean acceleration(long elapsed,double accelerationEast,double accelerationNorth,
                                      double accelerationMagnitude,double angularSpeed,float[] calibrationPose,
                                      double clockwiseRate,double rateEast,double rateNorth,long now) {
        return acceleration(elapsed,accelerationEast,accelerationNorth,accelerationMagnitude,angularSpeed,
                calibrationPose,clockwiseRate,rateEast,rateNorth,false,now);
    }
    synchronized boolean acceleration(long elapsed,double accelerationEast,double accelerationNorth,
                                      double accelerationMagnitude,double angularSpeed,float[] calibrationPose,
                                      double clockwiseRate,double rateEast,double rateNorth,boolean leveledRaw,long now) {
        return acceleration(elapsed,accelerationEast,accelerationNorth,accelerationMagnitude,angularSpeed,
                calibrationPose,clockwiseRate,rateEast,rateNorth,leveledRaw,calibrationPose,now);
    }

    synchronized boolean acceleration(long elapsed,double accelerationEast,double accelerationNorth,
                                      double accelerationMagnitude,double angularSpeed,float[] calibrationPose,
                                      double clockwiseRate,double rateEast,double rateNorth,boolean leveledRaw,
                                      float[] restPose,long now) {
        return acceleration(elapsed,accelerationEast,accelerationNorth,accelerationMagnitude,angularSpeed,calibrationPose,
                clockwiseRate,rateEast,rateNorth,leveledRaw,restPose,Double.NaN,now);
    }
    synchronized boolean acceleration(long elapsed,double accelerationEast,double accelerationNorth,
                                      double accelerationMagnitude,double angularSpeed,float[] calibrationPose,
                                      double clockwiseRate,double rateEast,double rateNorth,boolean leveledRaw,
                                      float[] restPose,double force,long now) {
        if (active && "reference".equals(origin.source) && elapsed<=origin.elapsed) return false;
        if (elapsed<=0 || now<elapsed || now-elapsed>MAX_SENSOR_AGE || (lastFrame!=0 && elapsed<=lastFrame)) {
            invalidate("sensor_timing");return false;
        }
        if (!Double.isFinite(accelerationEast) || !Double.isFinite(accelerationNorth)
                || Math.hypot(accelerationEast,accelerationNorth)>MAX_ACCEL) {
            invalidate("invalid_acceleration");return false;
        }
        long continuityStart = active ? Math.max(lastFrame, origin.elapsed) : lastFrame;
        if (continuityStart > 0 && elapsed - continuityStart > MAX_GAP) invalidate("sensor_timing");
        Frame previous=history.peekLast();
        // An acceleration norm change is independent of phone orientation. Only use it to
        // discard data when a recent gyro reading also shows fast rotation.
        if (previous!=null && elapsed-previous.time<=MAX_ACCEL_PAIR_GAP
                && Double.isFinite(angularSpeed) && angularSpeed>=FAST_ROTATION
                && Double.isFinite(accelerationMagnitude) && Double.isFinite(previous.magnitude)) {
            double dt=(elapsed-previous.time)/(double)S;
            if (Math.abs(accelerationMagnitude-previous.magnitude)>=Math.max(MIN_ACCEL_NORM_CHANGE,ACCEL_NORM_JERK*dt))
                lastDisturbance=elapsed;
        }
        boolean handling=handset.observe(elapsed,restPose,angularSpeed,accelerationMagnitude);
        if (handling) bias.clear();
        else if (leveledRaw) bias.observeRawPose(elapsed,angularSpeed,calibrationPose);
        else bias.observeSample(elapsed,accelerationEast,accelerationNorth,accelerationMagnitude,angularSpeed,calibrationPose);
        // A delayed GNSS anchor replays the motion and course evidence available at sampling time.
        CoordinatedTurn.Evidence turn=turns.observe(elapsed,clockwiseRate,rateEast,rateNorth,
                handling?Double.NaN:accelerationMagnitude,angularSpeed,restPose,fixedMount && calibrationPose!=null,fixedMount);
        double east=leveledRaw?accelerationEast:accelerationEast-bias.eastAt(elapsed);
        double north=leveledRaw?accelerationNorth:accelerationNorth-bias.northAt(elapsed);
        boolean disturbance=handling || lastDisturbance>0 && elapsed-lastDisturbance<DISTURBANCE_HOLD;
        if (active && fixedMount && elapsed-origin.elapsed>60*S)
            approach.observe(elapsed,force,clockwiseRate,rateEast,rateNorth,restPose,disturbance,calibrationPose!=null);
        GroundTurn.Evidence groundTurn=null;
        if (disturbance) groundTurns.reset();
        else groundTurn=groundTurns.observe(elapsed,east,north,clockwiseRate,rateEast,rateNorth,
                accelerationMagnitude,angularSpeed);
        boolean quiet=!disturbance && !leveledRaw && angularSpeed>=0 && angularSpeed<=.07
                && accelerationMagnitude>=0 && accelerationMagnitude<=.12 && Math.hypot(east,north)<=.05;
        if (disturbance) maneuver.clear();
        double taxiYaw=disturbance?0:maneuver.sample(elapsed,east,north,clockwiseRate,angularSpeed,restPose);
        Frame frame=new Frame(elapsed,east,north,accelerationMagnitude,disturbance,turn,groundTurn,
                gpsTurns.evidenceAt(elapsed),currentGrowthScale,quiet,taxiYaw);
        lastFrame=elapsed;history.addLast(frame);
        while (history.size() > MAX_HISTORY_FRAMES || elapsed-history.peekFirst().time > HISTORY_WINDOW) {
            Frame removed = history.removeFirst();
            historyCutoff = Math.max(historyCutoff, removed.time);
        }
        if(!active || origin==null) return false;
        if(elapsed<=origin.elapsed) return true;
        if(now<origin.elapsed || elapsed-lastSensor>MAX_GAP) {invalidate("sensor_timing");return false;}
        ArrayDeque<InitialRestHold.Correction> launch=initialRest.observe(elapsed,lastSensor,
                accelerationEast,accelerationNorth,accelerationMagnitude,angularSpeed,restPose,leveledRaw,disturbance);
        if (launch!=null && !launch.isEmpty()) restoreLaunch(launch);
        if (initialRest.holding()) {
            epu.advance((elapsed-lastSensor)/(double)S,frame.growthScale,initialRest,true);
            lastSensor=elapsed;
            rememberPosition(elapsed);
        } else if (!integrate(frame,previous)) return false;
        if (pendingAid!=null && pendingAid.time<=elapsed) {
            VelocityAid aid=pendingAid;
            pendingAid=null;
            if (now-aid.time<=(aid.gps?MAX_SENSOR_AGE:VELOCITY_AID_WINDOW)) applyVelocityAid(aid,at(aid.time));
        }
        if (!pendingPositions.isEmpty()) pendingPositions.removeIf(fix -> {
            if (fix.elapsed>elapsed) return false;
            Position atFix=at(fix.elapsed);
            if (atFix!=null && now-fix.elapsed<=GNSS_FRESH)
                positionAid.observe(fix,atFix.lat,atFix.lon,uncertainty());
            return true;
        });
        return true;
    }
    private static double wrap(double lon) {return ((lon+180)%360+360)%360-180;}
    static double[] offset(double lat,double lon,double east,double north) {
        double rad=Math.toRadians(lat),sin=Math.sin(rad),denom=1-WGS84_E2*sin*sin;
        double m=WGS84_A*(1-WGS84_E2)/Math.pow(denom,1.5);
        double mid=Math.toRadians(lat+Math.toDegrees(north/m)/2);
        sin=Math.sin(mid);denom=1-WGS84_E2*sin*sin;
        m=WGS84_A*(1-WGS84_E2)/Math.pow(denom,1.5);
        double n=WGS84_A/Math.sqrt(denom);
        return new double[]{lat+Math.toDegrees(north/m),wrap(lon+Math.toDegrees(east/(n*Math.cos(mid))))};
    }
    // The first bank-confirmation window can omit part of the arc. Compare the
    // projected gyro rate with the turn already present in the velocity history,
    // including lateral acceleration and previous corrections. Never start a turn here.
    private double recoverTurnLag(double rate,double stableRate,double speed) {
        Position first=positions.peekFirst();
        if (first==null || first.time<velocityAppliedAt || first.time<lastBankVeto
                || Math.hypot(first.eastVelocity,first.northVelocity)<45) return rate;
        double span=(lastSensor-first.time)/(double)S;
        if (span<1.5 || Math.abs(rate-stableRate)>.4*Math.abs(stableRate)) return rate;
        double swept=Math.atan2(first.northVelocity*velocityEast-first.eastVelocity*velocityNorth,
                first.eastVelocity*velocityEast+first.northVelocity*velocityNorth);
        double missing=stableRate-swept/span;
        if (missing*rate<=0 || swept*rate<0) return rate;
        double limit=Math.min(Math.toRadians(3.5),8/speed);
        double extra=Math.min(.5*Math.abs(rate),Math.abs(missing));
        return Math.copySign(Math.min(limit,Math.abs(rate)+extra),rate);
    }

    private boolean integrate(Frame frame,Frame previous) {
        long elapsed=frame.time;
        long interval=elapsed-lastSensor;
        double dt=interval/(double)S;
        double ae=0,an=0;
        if (!frame.coasting) {
            ae=frame.east; an=frame.north;
            if (previous!=null && !previous.coasting && elapsed-previous.time<=MAX_ACCEL_PAIR_GAP) {
                // Average the endpoints of the elapsed interval to damp high-frequency
                // vibration without holding samples or delaying a sustained change.
                double weight=0.5*interval/(elapsed-previous.time);
                ae+=(previous.east-ae)*weight;
                an+=(previous.north-an)*weight;
            }
        }
        double speed=Math.hypot(velocityEast,velocityNorth);
        if (frame.coasting) trend.stop();
        if (speed>0) {
            double along=(velocityEast*ae+velocityNorth*an)/speed;
            double extra=trend.missingAcceleration(elapsed,along,speed,fixedMount);
            if (fixedMount && !frame.coasting) {
                extra+=maneuver.missing(elapsed,dt,speed,anchorSpeed,along+extra);
                extra+=braking.missingAcceleration((elapsed-origin.elapsed)/(double)S,dt,
                        along+extra,speed,anchorSpeed);
            }
            ae+=extra*velocityEast/speed;
            an+=extra*velocityNorth/speed;
            turnVelocityUncertainty+=Math.abs(extra)*dt;
        }
        double ve=velocityEast+ae*dt,vn=velocityNorth+an*dt;
        double groundRate=frame.groundTurn==null?0:frame.groundTurn.rateAt(velocityEast,velocityNorth,origin.elapsed,trend,
                fixedMount && (trend.hasMotionHistory() || "reference".equals(origin.source)));
        if (fixedMount && frame.taxiYaw!=0 && speed>=2.5 && speed<=20 && groundRate==0) {
            double lateral=(velocityNorth*ae-velocityEast*an)/speed;
            groundRate=maneuver.taxiRate(elapsed,frame.taxiYaw,speed,lateral,trend.hasMotionHistory());
        }
        double airborneRate=0;
        boolean opposingBank=false,corroborated=false;
        if (frame.turn!=null && !frame.coasting && speed>=45) {
            double observedLateral=(velocityNorth*ae-velocityEast*an)/speed;
            boolean gpsSupport=frame.gpsTurn!=null && frame.gpsTurn.supports(elapsed,frame.turn.rate,
                    frame.turn.sustained());
            opposingBank=!gpsSupport && frame.turn.opposesBankDirection(velocityEast,velocityNorth,speed);
            // Integrate evidence by elapsed time. A short wobble consumes
            // evidence instead of restarting the entire confirmation window.
            if (opposingBank) bankOppositionNanos=Math.min(4*S,bankOppositionNanos+interval);
            if (opposingBank && elapsed-origin.elapsed>=BANK_OPPOSITION_MIN_AGE
                    && bankOppositionNanos>=BANK_OPPOSITION_HOLD) {
                lastBankVeto=elapsed;
                vetoedRate=frame.turn.rate;
            }
            // A short rebound after a confirmed conflict is not a new turn.
            // Accept fresh GPS support or a sustained reversal immediately.
            if (gpsSupport || frame.turn.sustained() && frame.turn.rate*vetoedRate<0) lastBankVeto=0;
            boolean veto=lastBankVeto>0 && elapsed-lastBankVeto<=S && frame.turn.rate*vetoedRate>0
                    && (elapsed==lastBankVeto || frame.turn.resolvedBank(speed));
            corroborated=frame.turn.sustained() && (gpsSupport || frame.turn.bankMatches(speed));
            boolean shortBridge=lastCorroboratedTurn>0 && elapsed-lastCorroboratedTurn<=4*S
                    && frame.turn.sustained() && !frame.turn.settling && frame.turn.headingAgrees
                    && frame.turn.rate*corroboratedYaw>0
                    && Math.abs(frame.turn.rate-corroboratedYaw)<=Math.max(Math.toRadians(.25),.4*Math.abs(corroboratedYaw));
            if (!veto) airborneRate=frame.turn.rateAt(speed,observedLateral,turnRate,gpsSupport,shortBridge);
            if (airborneRate!=0 && frame.gpsTurn!=null && frame.turn.sustained())
                airborneRate=frame.gpsTurn.alignedRate(elapsed,airborneRate,speed);
            if (fixedMount && airborneRate!=0 && !opposingBank && !gpsSupport && !frame.turn.settling
                    && frame.turn.observedAt==elapsed && frame.turn.bankMatches(speed))
                airborneRate=recoverTurnLag(airborneRate,frame.turn.stableRate,speed);
        }
        if (frame.coasting || frame.turn!=null && frame.turn.settling) lastCorroboratedTurn=0;
        if (!opposingBank) bankOppositionNanos=Math.max(0,bankOppositionNanos-interval);
        if (fixedMount && !frame.coasting && !opposingBank && speed>=45) {
            double rate=approach.rate(elapsed,speed,(velocityNorth*ae-velocityEast*an)/speed);
            if (rate!=0) airborneRate=rate;
        }
        turnCandidateRate=groundRate!=0?groundRate:airborneRate;
        gpsTurnState=frame.gpsTurn==null?GnssTurnCheck.State.UNAVAILABLE:frame.gpsTurn.check(elapsed,turnCandidateRate);
        turnRate=gpsTurnState==GnssTurnCheck.State.SUPPRESSED?0:turnCandidateRate;
        if (airborneRate!=0 && turnRate!=0 && corroborated && !frame.turn.settling) {
            lastCorroboratedTurn=frame.turn.observedAt;
            corroboratedYaw=frame.turn.stableRate;
        }
        turnPositionUncertainty+=turnVelocityUncertainty*dt;
        if (turnRate!=0) {
            // Replace only the missing lateral component. Adding it to the IMU
            // integral would count the observed part of the turn twice.
            double angle=turnRate*dt;
            double midCos=Math.cos(angle/2),midSin=Math.sin(angle/2);
            double midEast=velocityEast*midCos+velocityNorth*midSin;
            double midNorth=velocityNorth*midCos-velocityEast*midSin;
            double along=(midEast*ae+midNorth*an)/speed;
            double scale=1+along*dt/speed;
            double c=Math.cos(angle),s=Math.sin(angle);
            double eastBeforeAid=ve,northBeforeAid=vn;
            ve=(velocityEast*c+velocityNorth*s)*scale;
            vn=(velocityNorth*c-velocityEast*s)*scale;
            // Device rotation can differ from ground-track rotation. Budget the added correction.
            double dv=Math.hypot(ve-eastBeforeAid,vn-northBeforeAid);
            turnVelocityUncertainty+=dv;
            turnPositionUncertainty+=.5*dv*dt;
        }
        if (fixedMount && !frame.coasting) {
            // Count turns already captured by lateral acceleration as well as gyro aid.
            if (speed>=45 && elapsed-origin.elapsed>60*S) {
                double angle=turnRate!=0?turnRate*dt:Math.atan2(velocityNorth*ve-velocityEast*vn,
                        velocityEast*ve+velocityNorth*vn);
                approach.applied(angle,dt);
            }
            double v=Math.hypot(ve,vn), correction=approach.correction(elapsed,v,dt,speed>0?(velocityEast*ae+velocityNorth*an)/speed:0);
            if(correction>0) {
                ve*=1-correction/v;
                vn*=1-correction/v;
                turnVelocityUncertainty+=correction;
            }
        }
        if(!Double.isFinite(ve) || !Double.isFinite(vn) || Math.hypot(ve,vn)>MAX_SPEED) {invalidate("speed_limit");return false;}
        double[] p=offset(latitude,longitude,(velocityEast+ve)*dt/2,(velocityNorth+vn)*dt/2);
        if(!Double.isFinite(p[0]) || !Double.isFinite(p[1]) || Math.abs(p[0])>85) {invalidate("latitude_limit");return false;}
        latitude=p[0];longitude=p[1];velocityEast=ve;velocityNorth=vn;lastSensor=elapsed;
        // An unobserved acceleration can leave a velocity error that persists until GNSS.
        coastingPositionUncertainty+=MAX_ACCEL*(coastedNanos/(double)S)*dt;
        if (frame.coasting) {
            coastingPositionUncertainty+=0.5*MAX_ACCEL*dt*dt;
            coastedNanos+=interval;
        }
        coasting=frame.coasting;
        epu.advance(dt,frame.growthScale,initialRest,frame.quiet && Math.hypot(ve,vn)<=.5);
        rememberPosition(elapsed);
        return true;
    }
    private void restoreLaunch(ArrayDeque<InitialRestHold.Correction> launch) {
        // Delayed external velocity can refer to a frame that was still held
        // at the reference when first published. Correct its internal history.
        long launchTime=launch.getFirst().time;
        ArrayDeque<Position> held=new ArrayDeque<>();
        while (!positions.isEmpty() && positions.getLast().time>=launchTime)
            held.addFirst(positions.removeLast());
        double baseLatitude=latitude,baseLongitude=longitude;
        for (InitialRestHold.Correction point:launch) {
            double[] corrected=offset(baseLatitude,baseLongitude,point.eastDisplacement,point.northDisplacement);
            latitude=corrected[0];longitude=corrected[1];
            velocityEast=point.eastVelocity;velocityNorth=point.northVelocity;
            while (!held.isEmpty() && held.getFirst().time<point.time) positions.addLast(held.removeFirst());
            if (!held.isEmpty() && held.getFirst().time==point.time) {
                Position original=held.removeFirst();
                positions.addLast(new Position(point.time,latitude,longitude,velocityEast,velocityNorth,original.uncertainty));
            }
        }
        positions.addAll(held);
    }
    private void rememberPosition(long elapsed) {
        positions.addLast(new Position(elapsed,latitude,longitude,velocityEast,velocityNorth,uncertainty()));
        // Compare bank and swept course over the same window. Delayed fixes
        // and sensor replay retain their own shorter admission deadlines.
        while (positions.size()>MAX_HISTORY_FRAMES || elapsed-positions.peekFirst().time>CoordinatedTurn.WINDOW)
            positions.removeFirst();
    }
    private double uncertainty() {
        double t=(lastSensor-origin.elapsed)/(double)S;
        double quiet=initialRest.restSecondsAt(lastSensor), moving=t-quiet;
        double unresolved=initialRest.unresolvedAcceleration(anchorGrowthScale);
        double quietError=unresolved*quiet*(.5*quiet+moving);
        return origin.accuracy+(Math.max(anchorSpeedAccuracy,0.5)+anchorSpeed*Math.sin(Math.toRadians(anchorBearingAccuracy)))*t
                +quietError+1.5*anchorGrowthScale*moving*moving+coastingPositionUncertainty+turnPositionUncertainty;
    }
    synchronized String observeReason(long now) {
        if(!active || origin==null) return status;
        if(now<origin.elapsed || now<lastSensor) return "clock_error";
        if ("reference".equals(origin.source))
            return now-lastSensor>MAX_SENSOR_AGE?"sensor_stale":"eligible";
        if(lastSensor==origin.elapsed || now-lastSensor>MAX_SENSOR_AGE) {
            if(now-origin.elapsed<=GNSS_FRESH) return "gnss_fresh";
            return "sensor_stale";
        }
        if(!Double.isFinite(uncertainty())) return "numeric_error";
        return lastSensor-origin.elapsed<=GNSS_FRESH?"gnss_fresh":"eligible";
    }
    private String evaluate(long now) {
        String reason=observeReason(now);
        if(active && !"gnss_fresh".equals(reason) && !"eligible".equals(reason)) invalidate(reason);
        return reason;
    }
    synchronized Prediction estimate(long now) {
        evaluate(now);
        if(active && origin!=null && origin.timestamp>Long.MAX_VALUE-(lastSensor-origin.elapsed)/1_000_000L) {
            invalidate("timestamp_overflow");return null;
        }
        return currentEstimate(now);
    }
    synchronized Prediction observeEstimate(long now) {
        String reason=observeReason(now);
        if(!"gnss_fresh".equals(reason) && !"eligible".equals(reason)) return null;
        return currentEstimate(now);
    }
    private Prediction currentEstimate(long now) {
        if(!active || origin==null || now-lastSensor>MAX_SENSOR_AGE) return null;
        long millis=(lastSensor-origin.elapsed)/1_000_000L;
        if(origin.timestamp>Long.MAX_VALUE-millis) return null;
        double[] output=positionAid.corrected(lastSensor,latitude,longitude);
        return new Prediction(output[0],output[1],uncertainty(),Math.hypot(velocityEast,velocityNorth),
                (Math.toDegrees(Math.atan2(velocityEast,velocityNorth))+360)%360,lastSensor,origin.elapsed,
                origin.timestamp+millis,(lastSensor-origin.elapsed)/1_000_000.0,coasting,coastedNanos/1_000_000L,
                speedCheck.state(now),velocityAidElapsed,positionAid.latest(),turnRate,"reference".equals(origin.source),
                initialRest.state(),epu.meters(turnPositionUncertainty,coastingPositionUncertainty/MAX_ACCEL));
    }
    synchronized Prediction predict(long now) {
        Prediction p=estimate(now);
        return p!=null && p.predictionAgeMillis>1500?p:null;
    }
    private Position at(long time) {
        Position previous=null;
        for(Position p:positions) {
            if(p.time==time) return p;
            if(p.time>time) {
                if(previous==null || p.time-previous.time>MAX_GAP) return null;
                double ratio=(time-previous.time)/(double)(p.time-previous.time);
                return new Position(time,previous.lat+(p.lat-previous.lat)*ratio,wrap(previous.lon+wrap(p.lon-previous.lon)*ratio),
                        previous.eastVelocity+(p.eastVelocity-previous.eastVelocity)*ratio,
                        previous.northVelocity+(p.northVelocity-previous.northVelocity)*ratio,
                        previous.uncertainty+(p.uncertainty-previous.uncertainty)*ratio);
            }
            previous=p;
        }
        if(previous!=null && time>previous.time && time-previous.time<=MAX_GAP) {
            double dt=(time-previous.time)/(double)S;
            double[] p=offset(previous.lat,previous.lon,velocityEast*dt,velocityNorth*dt);
            return new Position(time,p[0],p[1],velocityEast,velocityNorth,previous.uncertainty);
        }
        return null;
    }
    private Deviation correction(Selector.Fix gps,Position p) {
        if(p==null || origin==null || gps.elapsed<=origin.elapsed) return null;
        double[] adjusted=positionAid.corrected(gps.elapsed,p.lat,p.lon);
        double a=Math.toRadians(gps.latitude),b=Math.toRadians(adjusted[0]),dl=Math.toRadians(wrap(adjusted[1]-gps.longitude));
        double h=Math.pow(Math.sin((b-a)/2),2)+Math.cos(a)*Math.cos(b)*Math.pow(Math.sin(dl/2),2);
        double distance=2*6_371_000*Math.asin(Math.sqrt(Math.max(0,Math.min(1,h))));
        double bearing=Math.atan2(Math.sin(dl)*Math.cos(b),Math.cos(a)*Math.sin(b)-Math.sin(a)*Math.cos(b)*Math.cos(dl));
        return new Deviation(distance*Math.sin(bearing),distance*Math.cos(bearing),distance,gps.accuracy,
                (gps.elapsed-origin.elapsed)/1_000_000.0,gps.elapsed);
    }
    synchronized Deviation lastDeviation() {return deviation;}
    synchronized long lastAnchorNanos() {return lastAcceptedAnchor;}
    synchronized boolean referenceAligned() { return active && "reference".equals(origin.source); }
    synchronized String lastAnchorKind() {return anchorKind;}
    synchronized String initialRestState() { return initialRest.state(); }
    synchronized long lastGnssVelocityNanos() {return gnssVelocityElapsed;}
    synchronized long lastNmeaVelocityNanos() {return nmeaVelocityElapsed;}
    synchronized boolean handlingPhone() {return active && handset.activeAt(lastSensor);}
    synchronized String turnCheckState() {return gpsTurnState.label;}
    synchronized boolean turnSuppressed() {return gpsTurnState==GnssTurnCheck.State.SUPPRESSED;}
    synchronized double turnCandidateDegreesPerSecond() {return Math.toDegrees(turnCandidateRate);}
    synchronized void invalidate(String reason) {
        active=false;lastDisturbance=0;historyCutoff=Math.max(historyCutoff,lastFrame);history.clear();positions.clear();
        resetAids();
        bias.clear();
        handset.reset();
        approach.reset(false,0,0);
        initialRest.clear();
        turns.reset();
        groundTurns.reset();
        trend.reset();
        braking.reset(); maneuver.clear();
        gpsTurns.reset();
        clearTurnFrame();
        status=reason==null || reason.isEmpty()?"invalidated":reason;
    }
    synchronized void invalidate(String reason,long elapsedNanos) {
        invalidate(reason);if(elapsedNanos>0) historyCutoff=Math.max(historyCutoff,elapsedNanos);
    }
    synchronized String reason(long now) {return evaluate(now);}
}

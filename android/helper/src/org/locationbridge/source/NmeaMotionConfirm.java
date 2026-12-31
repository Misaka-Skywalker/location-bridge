package org.locationbridge.source;

/** Confirm several measured, fresh RMC/GGA pairs before emitting a velocity-only sample. */
final class NmeaMotionConfirm {
    private static final long MILLIS_NANOS=1_000_000L, SECOND=1_000_000_000L;
    static final long MAX_AGE_NANOS=500_000_000L;
    private static final long MAX_CALLBACK_DELAY_NANOS=250_000_000L;
    private static final long MAX_CLOCK_DIFFERENCE_MS=250, MAX_FUTURE_MS=45;
    private static final long PAIR_TIME_MS=75, PAIR_RECEIPT_NANOS=250_000_000L;
    private static final long MAX_CLOCK_STEP_MS=150, MIN_EPOCH_INTERVAL_MS=200, MAX_EPOCH_INTERVAL_MS=1500;
    private static final double EARTH_RADIUS=6_371_000;

    static final class Velocity {
        final long measuredNanos;
        final double latitude,longitude;
        final double eastMetersPerSecond,northMetersPerSecond,speedMetersPerSecond,trueCourseDegrees;

        private Velocity(long measuredNanos,NmeaMotionSentence rmc) {
            this.measuredNanos=measuredNanos;
            latitude=rmc.latitude;
            longitude=rmc.longitude;
            speedMetersPerSecond=rmc.speed;
            trueCourseDegrees=rmc.trueCourse;
            eastMetersPerSecond=speedMetersPerSecond*Math.sin(Math.toRadians(trueCourseDegrees));
            northMetersPerSecond=speedMetersPerSecond*Math.cos(Math.toRadians(trueCourseDegrees));
        }

        boolean fresh(long nowNanos) {
            return measuredNanos>0 && nowNanos>=measuredNanos && nowNanos-measuredNanos<=MAX_AGE_NANOS;
        }
    }

    private static final class Received {
        final NmeaMotionSentence sentence;
        final long receiptNanos,measuredNanos;
        Received(NmeaMotionSentence sentence,long receiptNanos,long measuredNanos) {
            this.sentence=sentence;
            this.receiptNanos=receiptNanos;
            this.measuredNanos=measuredNanos;
        }
    }

    private Received rmc,gga;
    private NmeaMotionSentence lastRmc,lastGga;
    private Velocity previousVelocity;
    private NmeaMotionSentence previousFix;
    private long lastRmcUtc,lastGgaUtc,lastPairedUtc,sequenceStartUtc,lastReceipt,lastUtcAtReceipt,lastEmittedNanos;
    private int consistentEpochs;
    private long revision,rejectedThrough;

    /** Clear pending samples and confirmation. Epoch watermarks survive permission/provider restarts. */
    void reset() {
        rmc=gga=null;
        lastRmc=lastGga=null;
        lastReceipt=lastUtcAtReceipt=0;
        clearSequence();
    }

    long confirmationRevision() { return revision; }

    void discardThrough(long now) {
        rejectedThrough=Math.max(rejectedThrough,now);
        reset();
    }

    private void clearSequence() {
        revision++;
        previousFix=null;
        previousVelocity=null;
        sequenceStartUtc=0;
        consistentEpochs=0;
    }

    /**
     * receiptNanos and nowNanos use elapsed realtime. utcAtReceiptMillis comes
     * from the caller's separately trusted UTC-to-elapsed mapping.
     */
    Velocity offer(String message,long chipsetUtcMillis,long receiptNanos,long nowNanos,long utcAtReceiptMillis) {
        if (NmeaMotionSentence.kindOf(message)==null) return null;
        if (receiptNanos<=rejectedThrough) return null;
        if (receiptNanos<=0 || nowNanos<receiptNanos || nowNanos-receiptNanos>MAX_CALLBACK_DELAY_NANOS
                || !NmeaMotionSentence.validEpoch(utcAtReceiptMillis)) {
            reset();
            return null;
        }
        if (lastReceipt>0 && receiptNanos<lastReceipt) return null;
        if (lastReceipt>0 && Math.abs((utcAtReceiptMillis-lastUtcAtReceipt)
                -(receiptNanos-lastReceipt)/MILLIS_NANOS)>MAX_CLOCK_STEP_MS) {
            reset();
            return null;
        }
        lastReceipt=receiptNanos;
        lastUtcAtReceipt=utcAtReceiptMillis;

        NmeaMotionSentence sentence=NmeaMotionSentence.parse(message,chipsetUtcMillis);
        if (sentence==null) {
            reset();
            return null;
        }
        boolean isRmc=sentence.kind==NmeaMotionSentence.Kind.RMC;
        long lastUtc=isRmc?lastRmcUtc:lastGgaUtc;
        if (sentence.utcMillis<lastUtc) return null;
        long ageMillis=utcAtReceiptMillis-sentence.utcMillis;
        if (Math.abs(chipsetUtcMillis-sentence.utcMillis)>MAX_CLOCK_DIFFERENCE_MS
                || ageMillis < -MAX_FUTURE_MS || ageMillis>MAX_AGE_NANOS/MILLIS_NANOS) {
            reset();
            return null;
        }
        long measuredNanos=receiptNanos-Math.max(0,ageMillis)*MILLIS_NANOS;
        if (measuredNanos<=rejectedThrough || nowNanos-measuredNanos>MAX_AGE_NANOS) {
            reset();
            return null;
        }
        if (sentence.utcMillis==lastUtc) {
            if (!sameSentence(sentence,isRmc?lastRmc:lastGga)) reset();
            return null;
        }

        Received incoming=new Received(sentence,receiptNanos,measuredNanos);
        if (isRmc) {
            rmc=incoming;
            lastRmcUtc=sentence.utcMillis;
            lastRmc=sentence;
        } else {
            gga=incoming;
            lastGgaUtc=sentence.utcMillis;
            lastGga=sentence;
        }
        return pair(nowNanos);
    }

    private Velocity pair(long nowNanos) {
        if (rmc==null || gga==null) return null;
        NmeaMotionSentence speed=rmc.sentence,position=gga.sentence;
        if (Math.abs(speed.utcMillis-position.utcMillis)>PAIR_TIME_MS
                || Math.abs(rmc.receiptNanos-gga.receiptNanos)>PAIR_RECEIPT_NANOS) {
            if (speed.utcMillis<=position.utcMillis) rmc=null; else gga=null;
            clearSequence();
            return null;
        }
        long measuredNanos=rmc.measuredNanos;
        rmc=gga=null;
        if (speed.utcMillis<=lastPairedUtc) return null;
        lastPairedUtc=speed.utcMillis;
        Velocity sample=new Velocity(measuredNanos,speed);
        if (!sample.fresh(nowNanos) || sample.measuredNanos<=lastEmittedNanos
                || distance(speed,position)>20) {
            clearSequence();
            return null;
        }

        if (previousFix!=null && !consistent(speed,sample)) clearSequence();
        if (previousFix==null) sequenceStartUtc=speed.utcMillis;
        previousFix=speed;
        previousVelocity=sample;
        consistentEpochs=Math.min(3,consistentEpochs+1);
        if (consistentEpochs<3 || speed.utcMillis-sequenceStartUtc<SECOND/MILLIS_NANOS) return null;
        lastEmittedNanos=sample.measuredNanos;
        return sample;
    }

    private boolean consistent(NmeaMotionSentence speed,Velocity sample) {
        long stepMillis=speed.utcMillis-previousFix.utcMillis;
        if (stepMillis<MIN_EPOCH_INTERVAL_MS || stepMillis>MAX_EPOCH_INTERVAL_MS
                || sample.measuredNanos<=previousVelocity.measuredNanos
                || speed.latitude==previousFix.latitude && speed.longitude==previousFix.longitude)
            return false;
        double seconds=stepMillis/1000.0;
        double east=sample.eastMetersPerSecond,north=sample.northMetersPerSecond;
        double oldEast=previousVelocity.eastMetersPerSecond,oldNorth=previousVelocity.northMetersPerSecond;
        if (Math.hypot(east-oldEast,north-oldNorth)>8*seconds+3) return false;
        double meanSpeed=(sample.speedMetersPerSecond+previousVelocity.speedMetersPerSecond)*.5;
        double deltaNorth=Math.toRadians(speed.latitude-previousFix.latitude)*EARTH_RADIUS;
        double deltaEast=localEast(previousFix,speed);
        double residual=Math.hypot(deltaEast-(east+oldEast)*seconds*.5,deltaNorth-(north+oldNorth)*seconds*.5);
        return residual<=Math.max(8,Math.min(34,.27*meanSpeed*seconds+4));
    }

    private static boolean sameSentence(NmeaMotionSentence a,NmeaMotionSentence b) {
        if (b==null || a.latitude!=b.latitude || a.longitude!=b.longitude) return false;
        return a.kind==NmeaMotionSentence.Kind.GGA || a.speed==b.speed && a.trueCourse==b.trueCourse;
    }

    private static double distance(NmeaMotionSentence a,NmeaMotionSentence b) {
        return Math.hypot(localEast(a,b),Math.toRadians(b.latitude-a.latitude)*EARTH_RADIUS);
    }

    private static double localEast(NmeaMotionSentence a,NmeaMotionSentence b) {
        double deltaLongitude=Math.toRadians(Math.IEEEremainder(b.longitude-a.longitude,360));
        return deltaLongitude*EARTH_RADIUS*Math.cos(Math.toRadians((a.latitude+b.latitude)*.5));
    }
}

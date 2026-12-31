package org.locationbridge.source;

import java.util.ArrayDeque;

/** Short-lived ground-track evidence from successive confirmed GPS calibrations. */
final class GnssTurnCheck {
    private static final long MAX_AGE=1_500_000_000L, MIN_SPAN=3*Selector.SECOND, MAX_SPAN=4_200_000_000L;
    private static final long MAX_TURN_SUPPORT_AGE=4*Selector.SECOND;
    private static final int MAX_SAMPLES=128;

    enum State {
        UNAVAILABLE("unavailable"), COLLECTING("collecting"), STALE("stale"), READY("ready"),
        CONSISTENT("consistent"), SUPPRESSED("suppressed");

        final String label;
        State(String label) {this.label=label;}
    }

    private static final class Fix {
        final long time;
        final double course,accuracy;

        Fix(long time,double course,double accuracy) {
            this.time=time; this.course=course; this.accuracy=accuracy;
        }
    }

    static final class Evidence {
        final long newest,available;
        final double duration,change,margin,recentChange,recentMargin;

        Evidence(long newest,long available,double duration,double change,double margin,
                 double recentChange,double recentMargin) {
            this.newest=newest; this.available=available;
            this.duration=duration; this.change=change; this.margin=margin;
            this.recentChange=recentChange; this.recentMargin=recentMargin;
        }

        State check(long frameTime,double rateRadians) {
            if (frameTime<available) return State.UNAVAILABLE;
            if (frameTime-newest>MAX_AGE) return State.STALE;
            if (duration==0) return State.COLLECTING;
            if (rateRadians==0) return State.READY;

            // Let a turn start or reverse when the latest course interval already agrees.
            if (Math.copySign(1,rateRadians)*recentChange>recentMargin) return State.CONSISTENT;
            double predicted=Math.toDegrees(rateRadians)*duration;
            // A reliably straight GPS track can contradict a shallow turn,
            // whose entire predicted change might otherwise fit the rate tolerance.
            if (Math.abs(change)<=margin/2 && Math.abs(recentChange)<=recentMargin
                    && Math.abs(predicted)>margin/2+.25) return State.SUPPRESSED;
            return Math.abs(predicted-change)>margin+Math.max(1.5,.6*Math.abs(predicted))
                    ? State.SUPPRESSED : State.CONSISTENT;
        }

        boolean supports(long frameTime,double rateRadians,boolean sustained) {
            if (frameTime<available || frameTime-newest>(sustained?MAX_TURN_SUPPORT_AGE:MAX_AGE) || duration==0)
                return false;
            double direction=Math.signum(rateRadians);
            double predicted=Math.toDegrees(rateRadians)*duration;
            return direction*recentChange>recentMargin && direction*change>margin
                    && Math.abs(predicted-change)<=margin+.5*Math.abs(predicted);
        }

        double alignedRate(long time,double rate,double speed) {
            // A recent sequence of precise GNSS tracks may refine an existing
            // stable turn. It cannot initiate one or sustain a turn after roll-out.
            long age=time-newest;
            if (time<available || age<0 || age>=8*Selector.SECOND || duration==0
                    || Math.abs(change)<=2*margin || recentChange*rate<=0
                    || Math.abs(recentChange)<=recentMargin) return rate;
            double prior=Math.toRadians(change/duration);
            if (prior*rate<=0 || Math.abs(prior-rate)>Math.min(Math.toRadians(.35),.3*Math.abs(rate))) return rate;
            double aligned=rate+.7*(1-age/(8.0*Selector.SECOND))*(prior-rate);
            return Math.abs(aligned)<=Math.toRadians(3.5) && speed*Math.abs(aligned)<=8?aligned:rate;
        }
    }

    private final ArrayDeque<Fix> fixes=new ArrayDeque<>();
    private long latest,changedAt;
    private Evidence evidence,previousEvidence;

    void reset() {
        latest=changedAt=0;
        fixes.clear();
        evidence=previousEvidence=null;
    }

    void discard(long time,long now) {
        if (time<=latest) return;
        latest=time;
        fixes.clear();
        publish(null,now);
    }

    void observe(long time,long now,double positionAccuracy,double speed,double speedAccuracy,
                 double course,double courseAccuracy) {
        if (time<=latest || time>now) return;
        if (now-time>MAX_AGE || !(positionAccuracy>=0 && positionAccuracy<=25)
                || !Double.isFinite(speed) || speed<45 || !(speedAccuracy>=0 && speedAccuracy<=2)
                || !(course>=0 && course<360) || !(courseAccuracy>=0 && courseAccuracy<=.75)) {
            discard(time,now);
            return;
        }

        if (time-latest>MAX_AGE) fixes.clear();
        latest=time;
        Fix previous=fixes.peekLast();
        fixes.addLast(new Fix(time,course,courseAccuracy));
        while (fixes.size()>MAX_SAMPLES || time-fixes.getFirst().time>MAX_SPAN) fixes.removeFirst();
        Fix first=fixes.getFirst();
        if (fixes.size()<4 || time-first.time<MIN_SPAN) {
            publish(new Evidence(time,now,0,0,0,0,0),now);
            return;
        }
        publish(new Evidence(time,now,(time-first.time)/(double)Selector.SECOND,
                courseChange(course,first.course),2*(courseAccuracy+first.accuracy),
                courseChange(course,previous.course),courseAccuracy+previous.accuracy),now);
    }

    private void publish(Evidence next,long now) {
        previousEvidence=evidence;
        evidence=next;
        changedAt=now;
    }

    Evidence evidenceAt(long frameTime) {
        // A queued sensor event may have been sampled before the newest GPS callback.
        return frameTime<changedAt?previousEvidence:evidence;
    }

    private static double courseChange(double end,double start) {return Math.IEEEremainder(end-start,360);}
}

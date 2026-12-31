package org.locationbridge.source;

import java.util.ArrayDeque;
import java.util.Iterator;

/** Short, pre-outage motion evidence. Never infer a start, turn or stop from a single fix. */
final class GnssMotionTrend {
    private static final long S=Selector.SECOND, MAX_GAP=1_500_000_000L;
    private static final class Point {
        final long time;
        final double speed,sigma,course,error;
        Point(long time,double speed,double sigma,double course,double error) {
            this.time=time; this.speed=speed; this.sigma=sigma; this.course=course; this.error=error;
        }
    }
    private final ArrayDeque<Point> recent=new ArrayDeque<>();
    private double acceleration,turn;
    private long anchor,measuredSince;
    void reset() { recent.clear(); stop(); }
    void stop() { acceleration=turn=0; measuredSince=0; }
    void observe(Selector.Fix fix,long now,double speed,double sigma,double course,double error) {
        stop();
        anchor=fix.elapsed;
        if (now-anchor>250_000_000L || !(fix.accuracy>0 && fix.accuracy<=20 && speed>=2.5 && speed<=450
                && sigma>=0 && sigma<=1.5 && course>=0 && course<360 && error>=0 && error<=5)) {
            reset();
            return;
        }
        if (!recent.isEmpty() && anchor-recent.getLast().time>MAX_GAP) recent.clear();
        Point latest=new Point(anchor,speed,sigma,course,error);
        recent.addLast(latest);
        while (recent.size()>32 || anchor-recent.getFirst().time>8*S) recent.removeFirst();
        if (recent.size()<3) return;
        Iterator<Point> it=recent.descendingIterator();
        Point newer=it.next();
        int left=0,right=0,steps=0;
        double fastest=speed,largestRise=0,largestDrop=0;
        Point recentStart=latest;
        while (it.hasNext()) {
            Point older=it.next();
            steps++;
            double dt=(newer.time-older.time)/(double)S;
            if (dt<=0) break;
            fastest=Math.max(fastest,older.speed);
            double delta=Math.IEEEremainder(newer.course-older.course,360);
            double margin=Math.max(.75,.5*Math.hypot(older.error,newer.error));
            if (delta>=margin) right++;
            if (delta<=-margin) left++;
            largestRise=Math.max(largestRise,newer.speed-older.speed);
            largestDrop=Math.max(largestDrop,older.speed-newer.speed);
            double span=(anchor-older.time)/(double)S;
            if (span<=2.5) recentStart=older;
            double yaw=Math.IEEEremainder(course-older.course,360);
            double dv=speed-older.speed;
            if (span>=2.9 && fastest<=15 && turn==0 && Math.abs(yaw)>=Math.max(4,2*Math.hypot(error,older.error))
                    && (yaw>0 ? right>=2 && left==0 : left>=2 && right==0))
                turn=Math.toRadians(yaw/span);
            if (span>=2.9 && span<=4.5 && steps>=3 && Math.abs(yaw)<=8
                    && Math.abs(dv)>=Math.max(1.8,1.5*Math.hypot(sigma,older.sigma))
                    && (dv>0?largestDrop:largestRise)<=.4
                    && Math.max(largestRise,largestDrop)<=.65*Math.abs(dv))
                acceleration=Math.copySign(Math.min(2,Math.abs(dv/span)),dv);
            newer=older;
        }
        // The last two seconds may already be level while an older speed
        // increase or decrease is still present in the four-second window.
        double tail=(anchor-recentStart.time)/(double)S;
        if (tail>=1.25 && (speed-recentStart.speed)*Math.signum(acceleration)<.25*tail*Math.abs(acceleration))
            acceleration=0;
    }

    boolean supportsTurn(double rate,long time) {
        return time>=anchor && time-anchor<8*S && rate*turn>0
                && Math.abs(rate-turn)<=Math.max(Math.toRadians(2.5),.6*Math.abs(rate));
    }

    boolean hasMotionHistory() {
        return recent.size()>=3 && anchor-recent.getFirst().time>=2*S;
    }

    /** Resolved change in the GNSS velocity vector, for EPU only. */
    double maneuverAtAnchor() {
        if (recent.size()<4) return 0;
        Point a=recent.getFirst(), b=recent.getLast();
        double seconds=(b.time-a.time)/(double)S;
        if (seconds<2.9) return 0;
        double turn=Math.toRadians(Math.IEEEremainder(b.course-a.course,360));
        double lateral=2*Math.sqrt(a.speed*b.speed)*Math.sin(.5*turn);
        double change=Math.hypot(b.speed-a.speed,lateral);
        double speedNoise=Math.hypot(a.sigma,b.sigma);
        double courseNoise=Math.hypot(a.speed*Math.toRadians(a.error),b.speed*Math.toRadians(b.error));
        double noise=Math.hypot(speedNoise,courseNoise);
        if (change<=1.5*noise) return 0;
        return Math.min(4,Math.sqrt(change*change-noise*noise)/seconds);
    }

    // Supply only a missing longitudinal component. Opposing or sufficient
    // measurements end the assistance. A fixed mount permits a longer fade.
    double missingAcceleration(long time,double along,double speed,boolean mounted) {
        if (acceleration==0 || time<=anchor) return 0;
        double dt=(time-anchor)/(double)S;
        double hold=mounted?2:0;
        if (dt>=hold+4 || speed<3) {
            acceleration=0;
            return 0;
        }
        // Respect each opposing observation immediately, but tolerate a
        // single vibration in an otherwise smooth sequence.
        if (along*Math.signum(acceleration)<-.15 || Math.abs(along)>=.65*Math.abs(acceleration)) {
            if (measuredSince==0) measuredSince=time;
            if (time-measuredSince>=150_000_000L) acceleration=0;
            return 0;
        }
        measuredSince=0;
        double wanted=acceleration*(1-Math.max(0,dt-hold)/4);
        return Math.signum(wanted)*Math.max(0,Math.abs(wanted)-Math.max(0,along*Math.signum(wanted)));
    }
}

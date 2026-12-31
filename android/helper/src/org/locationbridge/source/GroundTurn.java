package org.locationbridge.source;

import java.util.ArrayDeque;

/** Short, level turns supported by horizontal acceleration and gyroscope measurements. */
final class GroundTurn {
    private static final long WINDOW=600_000_000L, MAX_GAP=125_000_000L;
    private static final double MIN_RATE=Math.toRadians(2), MAX_RATE=Math.toRadians(16);

    private static final class Sample {
        final long time;
        final double east,north,rate;
        Sample(long time,double east,double north,double rate) {
            this.time=time;this.east=east;this.north=north;this.rate=rate;
        }
    }

    static final class Evidence {
        final long start,time;
        final double rate,firstEast,firstNorth,lastEast,lastNorth;
        Evidence(long start,long time,double rate,double firstEast,double firstNorth,double lastEast,double lastNorth) {
            this.start=start;this.time=time;
            this.rate=rate;this.firstEast=firstEast;this.firstNorth=firstNorth;
            this.lastEast=lastEast;this.lastNorth=lastNorth;
        }

        double rateAt(double eastVelocity,double northVelocity,long anchor,GnssMotionTrend trend,boolean mounted) {
            double speed=Math.hypot(eastVelocity,northVelocity);
            if (speed<2.5 || speed>=45) return 0;
            double expected=speed*rate;
            if (Math.abs(expected)<.15 || Math.abs(expected)>4.5) return 0;
            double first=(northVelocity*firstEast-eastVelocity*firstNorth)/speed;
            double last=(northVelocity*lastEast-eastVelocity*lastNorth)/speed;
            // At taxi speed a recent independently turning GNSS track can
            // corroborate sustained yaw when platform fusion removes the force.
            if (speed<=(mounted?20:15) && time-start>=(mounted?1_000_000_000L:1_250_000_000L)
                    && Math.abs(rate)<=Math.toRadians(mounted?12:10)
                    && Math.max(Math.abs(first),Math.abs(last))<=.12
                    && (mounted || trend.supportsTurn(rate,time)))
                return rate;
            double support=Math.min(first/expected,last/expected);
            double measured=(first+last)/(2*expected);
            if (Math.min(Math.abs(first),Math.abs(last))<.1 || support<.45 || measured>=.9) return 0;
            double along=((firstEast+lastEast)*eastVelocity+(firstNorth+lastNorth)*northVelocity)/(2*speed);
            if (Math.abs(along)<.35) return rate*Math.min(1,1.7*measured);
            // Allow for the part of entry already integrated before yaw was confirmed.
            // A GPS alignment during entry shortens or eliminates this correction.
            double missed=Math.max(0,Math.min(.5,(start+500_000_000L-anchor)/1e9));
            double gain=time-start<Selector.SECOND ? Math.min(.45,1-measured)*missed/.5 : 0;
            return Math.copySign(Math.min(Math.min(MAX_RATE,4.5/speed),Math.abs(rate)*(1+gain)),rate);
        }
    }

    private final ArrayDeque<Sample> samples=new ArrayDeque<>();
    private long turnStart;

    void reset() { samples.clear(); }

    Evidence observe(long time,double east,double north,double yaw,double rateEast,double rateNorth,
                     double magnitude,double spin) {
        Sample last=samples.peekLast();
        if (last!=null && (time<=last.time || time-last.time>MAX_GAP)) reset();
        // An isolated unpaired IMU callback neither votes nor applies an aid.
        if (!Double.isFinite(yaw) || !Double.isFinite(rateEast) || !Double.isFinite(rateNorth)) return null;
        if (!(Math.abs(yaw)>=MIN_RATE && Math.abs(yaw)<=MAX_RATE)
                || !(spin>=0 && spin<=Math.toRadians(20))
                || !(Math.hypot(rateEast,rateNorth)<=.6*Math.abs(yaw)+Math.toRadians(1))
                || !(magnitude>=0 && magnitude<=5)) {
            reset();
            return null;
        }
        last=samples.peekLast();
        if (last!=null && last.rate*yaw<0) reset();
        if (samples.isEmpty()) turnStart=time;
        samples.addLast(new Sample(time,east,north,yaw));
        while (samples.size()>256 || time-samples.getFirst().time>WINDOW) samples.removeFirst();
        long start=samples.getFirst().time, span=time-start;
        if (span<WINDOW-MAX_GAP) return null;

        long previous=start;
        double firstEast=0,firstNorth=0,lastEast=0,lastNorth=0,firstRate=0,lastRate=0;
        for (Sample sample:samples) {
            double firstWeight=Math.max(0,Math.min(sample.time,start+span/2)-previous)/(double)span;
            double lastWeight=(sample.time-previous)/(double)span-firstWeight;
            // Compare both halves in the current heading frame. Otherwise braking
            // or acceleration projects into the apparent lateral signal.
            double angle=yaw*(time-sample.time)/1e9, c=Math.cos(angle),s=Math.sin(angle);
            double e=c*sample.east+s*sample.north,n=c*sample.north-s*sample.east;
            firstEast+=e*firstWeight;firstNorth+=n*firstWeight;
            lastEast+=e*lastWeight;lastNorth+=n*lastWeight;
            firstRate+=sample.rate*firstWeight;lastRate+=sample.rate*lastWeight;
            previous=sample.time;
        }
        double rate=firstRate+lastRate;
        if (Math.abs(firstRate-lastRate)>.25*Math.abs(rate)
                || Math.abs(yaw-rate)>.5*Math.abs(rate)) return null;
        return new Evidence(turnStart,time,rate,2*firstEast,2*firstNorth,2*lastEast,2*lastNorth);
    }
}

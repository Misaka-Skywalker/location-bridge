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
        final double rate,firstEast,firstNorth,lastEast,lastNorth;
        Evidence(double rate,double firstEast,double firstNorth,double lastEast,double lastNorth) {
            this.rate=rate;this.firstEast=firstEast;this.firstNorth=firstNorth;
            this.lastEast=lastEast;this.lastNorth=lastNorth;
        }

        double rateAt(double eastVelocity,double northVelocity) {
            double speed=Math.hypot(eastVelocity,northVelocity);
            if (speed<2.5 || speed>=45) return 0;
            double expected=speed*rate;
            if (Math.abs(expected)<.15 || Math.abs(expected)>4.5) return 0;
            double first=(northVelocity*firstEast-eastVelocity*firstNorth)/speed;
            double last=(northVelocity*lastEast-eastVelocity*lastNorth)/speed;
            // Both halves need sustained acceleration toward the turn. A yaw
            // from turning the handset at rest or while going straight adds no aid.
            double support=Math.min(first/expected,last/expected);
            double measured=(first+last)/(2*expected);
            if (Math.min(Math.abs(first),Math.abs(last))<.1 || support<.45 || measured>=.9) return 0;
            return rate*Math.min(1,1.7*measured);
        }
    }

    private final ArrayDeque<Sample> samples=new ArrayDeque<>();

    void reset() { samples.clear(); }

    Evidence observe(long time,double east,double north,double yaw,double rateEast,double rateNorth,
                     double magnitude,double spin) {
        Sample last=samples.peekLast();
        if (last!=null && (time<=last.time || time-last.time>MAX_GAP)) reset();
        if (!(Math.abs(yaw)>=MIN_RATE && Math.abs(yaw)<=MAX_RATE)
                || !(spin>=0 && spin<=Math.toRadians(20))
                || !(Math.hypot(rateEast,rateNorth)<=.6*Math.abs(yaw)+Math.toRadians(1))
                || !(magnitude>=0 && magnitude<=5)) {
            reset();
            return null;
        }
        last=samples.peekLast();
        if (last!=null && last.rate*yaw<0) reset();
        samples.addLast(new Sample(time,east,north,yaw));
        while (samples.size()>256 || time-samples.getFirst().time>WINDOW) samples.removeFirst();
        long start=samples.getFirst().time, span=time-start;
        if (span<WINDOW-MAX_GAP) return null;

        long previous=start;
        double firstEast=0,firstNorth=0,lastEast=0,lastNorth=0,firstRate=0,lastRate=0;
        for (Sample sample:samples) {
            double firstWeight=Math.max(0,Math.min(sample.time,start+span/2)-previous)/(double)span;
            double lastWeight=(sample.time-previous)/(double)span-firstWeight;
            firstEast+=sample.east*firstWeight;firstNorth+=sample.north*firstWeight;
            lastEast+=sample.east*lastWeight;lastNorth+=sample.north*lastWeight;
            firstRate+=sample.rate*firstWeight;lastRate+=sample.rate*lastWeight;
            previous=sample.time;
        }
        double rate=firstRate+lastRate;
        if (Math.abs(firstRate-lastRate)>.25*Math.abs(rate)
                || Math.abs(yaw-rate)>.5*Math.abs(rate)) return null;
        return new Evidence(rate,2*firstEast,2*firstNorth,2*lastEast,2*lastNorth);
    }
}

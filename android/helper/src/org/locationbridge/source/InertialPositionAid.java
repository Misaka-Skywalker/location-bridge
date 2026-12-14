package org.locationbridge.source;

import java.util.ArrayDeque;

/** Position-only corrections relative to the uninterrupted GNSS/IMU trajectory. */
final class InertialPositionAid {
    private static final long SECOND=Selector.SECOND, MAX_INTERVAL=4*SECOND;
    private static final long MIN_INTERVAL=SECOND/2;

    static final class Shift {
        final long time;
        final String source;
        final double east,north;

        Shift(Selector.Fix fix,double east,double north) {
            time=fix.elapsed;
            source=fix.source;
            this.east=east;
            this.north=north;
        }
    }

    private static final class Track {
        Selector.Fix last;
        long first,confirmed;
        int count;
        double east,north;

        boolean observe(Selector.Fix fix,double de,double dn) {
            if (last!=null && (fix.elapsed-last.elapsed<MIN_INTERVAL ||
                    fix.latitude==last.latitude && fix.longitude==last.longitude)) return false;
            // Compare offsets at matching instants. The vehicle may have travelled
            // hundreds of metres between callbacks, even with a stable offset.
            double dt=last==null?0:(fix.elapsed-last.elapsed)/(double)SECOND;
            if (last==null || fix.elapsed-last.elapsed>MAX_INTERVAL
                    || Math.hypot(de-east,dn-north)>Math.min(25,Math.hypot(last.accuracy,fix.accuracy))+4*dt) {
                first=fix.elapsed;
                count=1;
                east=de;
                north=dn;
            } else {
                count=Math.min(3,count+1);
                east+=(de-east)/count;
                north+=(dn-north)/count;
            }
            last=fix;
            if (count<3 || fix.elapsed-first<SECOND) return false;
            confirmed=fix.elapsed;
            return true;
        }
    }

    private Track fused=new Track(), network=new Track();
    private final ArrayDeque<Shift> shifts=new ArrayDeque<>();

    void reset() {
        fused=new Track();
        network=new Track();
        shifts.clear();
    }

    void forget(String source) {
        if ("fused".equals(source)) fused=new Track();
        if ("network".equals(source)) network=new Track();
    }

    Shift latest() { return shifts.peekLast(); }

    // A late GNSS fix must be compared to the estimate at its own time, before
    // any subsequent horizontal adjustments.
    double[] corrected(long time,double latitude,double longitude) {
        Shift applied=null;
        for (Shift shift:shifts) {
            if (shift.time>time) break;
            applied=shift;
        }
        return applied==null?new double[]{latitude,longitude}:
                DeadReckoning.offset(latitude,longitude,applied.east,applied.north);
    }

    void observe(Selector.Fix fix,double latitude,double longitude,double uncertainty) {
        boolean primary="fused".equals(fix.source);
        if (!primary && !"network".equals(fix.source)) return;
        Track track=primary?fused:network;
        Shift last=latest();
        if (last!=null && fix.elapsed<=last.time || track.last!=null && fix.elapsed<=track.last.elapsed) return;
        if (fix.timestamp<=0 || fix.sequence<=0 || fix.accuracy<=0 || fix.accuracy>(primary?25:50)
                || fix.accuracy>=uncertainty || Math.abs(fix.latitude)>=85) {
            forget(fix.source);
            return;
        }
        double de=111320*Math.IEEEremainder(fix.longitude-longitude,360)*Math.cos(Math.toRadians(latitude));
        double dn=111320*(fix.latitude-latitude);
        double oldEast=last==null?0:last.east, oldNorth=last==null?0:last.north;
        if (Math.hypot(de-oldEast,dn-oldNorth)>Math.min(500,2*(uncertainty+fix.accuracy))) {
            forget(fix.source);
            return;
        }
        if (!track.observe(fix,de,dn)) return;
        if (!primary && fused.confirmed>0 && fix.elapsed-fused.confirmed<=MAX_INTERVAL) return;
        if (last!=null && fix.elapsed-last.time<MIN_INTERVAL) return;

        double dx=track.east-oldEast,dy=track.north-oldNorth;
        double residual=Math.hypot(dx,dy);
        // Avoid chasing measurement noise. Network positions carry less weight.
        if (residual<=fix.accuracy) return;
        double gain=Math.min(primary?.5:.25, 8/residual);
        double east=oldEast+gain*dx,north=oldNorth+gain*dy;
        double[] result=DeadReckoning.offset(latitude,longitude,east,north);
        if (Math.abs(result[0])>85) return;
        shifts.addLast(new Shift(fix,east,north));
        // Five entries cover the two-second interpolation history at 2 Hz.
        while (shifts.size()>5) shifts.removeFirst();
    }
}

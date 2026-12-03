package org.locationbridge.source;

/** Compares displacements over identical time intervals, independent of the INS position offset. */
final class InertialSpeedCheck {
    private static final long MIN_INTERVAL = 20*Selector.SECOND, MAX_INTERVAL = 120*Selector.SECOND;
    private static final class Observation {
        final Selector.Fix fix;
        final double insLat, insLon, eastVelocity, northVelocity;
        Observation(Selector.Fix fix, double lat, double lon, double speed, double speedAccuracy,
                    double bearing, double bearingAccuracy) {
            this.fix=fix; insLat=lat; insLon=lon;
            boolean precise = "fused".equals(fix.source) && fix.accuracy>0 && fix.accuracy<=25
                    && speed>=1 && speed<=450 && speedAccuracy>=0 && speedAccuracy<=1
                    && speed>2*speedAccuracy && bearing>=0 && bearing<360 && bearingAccuracy>=0 && bearingAccuracy<=10;
            if (precise) {
                eastVelocity=speed*Math.sin(Math.toRadians(bearing));
                northVelocity=speed*Math.cos(Math.toRadians(bearing));
            } else {
                eastVelocity=Double.NaN; northVelocity=Double.NaN;
            }
        }
    }
    private static final class Track {
        Observation older, previous;
        Selector.Fix lastSeen;
        long checkUntil;
    }
    private Track fused=new Track(), network=new Track();
    private boolean disputed;

    void reset() { fused=new Track(); network=new Track(); disputed=false; }
    void forget(String source) {
        if ("fused".equals(source)) fused=new Track();
        if ("network".equals(source)) network=new Track();
    }
    String state(long time) {
        if (disputed) return "disagree";
        return time<Math.max(network.checkUntil,fused.checkUntil) ? "check" : "no_alert";
    }

    /** Returns a corroborated measured velocity in east/north axes when one is available. */
    double[] observe(Selector.Fix fix, double insLat, double insLon, double speed, double speedAccuracy,
                     double bearing, double bearingAccuracy) {
        Track track;
        if ("fused".equals(fix.source)) track=fused;
        else if ("network".equals(fix.source)) track=network;
        else return null;
        if (fix.accuracy<=0 || fix.accuracy>600 || Math.abs(fix.latitude)>85) return null;
        Selector.Fix last=track.lastSeen;
        if (last!=null && fix.elapsed<=last.elapsed) return null;
        track.lastSeen=fix;
        if (last!=null && fix.latitude==last.latitude && fix.longitude==last.longitude) return null;
        Observation prev=track.previous;
        if (prev!=null && fix.elapsed-prev.fix.elapsed<MIN_INTERVAL) return null;
        if (prev!=null && fix.latitude==prev.fix.latitude && fix.longitude==prev.fix.longitude) return null;
        Observation next=new Observation(fix,insLat,insLon,speed,speedAccuracy,bearing,bearingAccuracy);
        track.previous=next;
        if (prev==null || fix.elapsed-prev.fix.elapsed>MAX_INTERVAL) {
            track.older=null; track.checkUntil=0;
            return null;
        }
        Observation older=track.older;
        track.older=prev;
        int sign=discrepancy(prev,next);
        track.checkUntil=sign!=0 && Math.max(prev.fix.accuracy,fix.accuracy)<=150
                && fix.elapsed-prev.fix.elapsed>=30*Selector.SECOND ? fix.elapsed+MAX_INTERVAL : 0;
        // Check the outer endpoints too: one displaced middle fix can corrupt both adjacent intervals.
        if (sign!=0 && older!=null && discrepancy(older,prev)==sign && discrepancy(older,next)==sign)
            disputed=true;
        if (disputed && measuredVelocityAgrees(prev,next))
            return new double[]{next.eastVelocity,next.northVelocity};
        return null;
    }
    private static int discrepancy(Observation a, Observation b) {
        double observed=Selector.distanceMeters(a.fix.latitude,a.fix.longitude,b.fix.latitude,b.fix.longitude);
        double predicted=Selector.distanceMeters(a.insLat,a.insLon,b.insLat,b.insLon);
        double seconds=(b.fix.elapsed-a.fix.elapsed)/(double)Selector.SECOND;
        double margin=Math.max(2*(a.fix.accuracy+b.fix.accuracy),5*seconds);
        margin=Math.max(margin,0.25*Math.max(observed,predicted));
        double delta=predicted-observed;
        return Math.abs(delta)>margin ? (delta>0 ? 1 : -1) : 0;
    }
    private static boolean measuredVelocityAgrees(Observation a, Observation b) {
        if (!Double.isFinite(a.eastVelocity) || !Double.isFinite(b.eastVelocity)) return false;
        double seconds=(b.fix.elapsed-a.fix.elapsed)/(double)Selector.SECOND;
        double east=Math.IEEEremainder(b.fix.longitude-a.fix.longitude,360)*111320
                *Math.cos(Math.toRadians((a.fix.latitude+b.fix.latitude)/2));
        double north=(b.fix.latitude-a.fix.latitude)*111320;
        if (Math.hypot(east,north)<=2*(a.fix.accuracy+b.fix.accuracy)) return false;
        double tolerance=2+2*(a.fix.accuracy+b.fix.accuracy)/seconds;
        return Math.hypot(a.eastVelocity-east/seconds,a.northVelocity-north/seconds)<=tolerance
                && Math.hypot(b.eastVelocity-east/seconds,b.northVelocity-north/seconds)<=tolerance;
    }
}

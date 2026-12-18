package org.locationbridge.source;

/** Confirmation for an existing, degraded INS solution. Never used for initial alignment. */
final class GnssRecovery {
    private Selector.Fix first, last;
    private double east, north;
    private boolean stopped;
    private int count;

    void reset() {
        first=last=null;
        count=0;
    }

    boolean confirm(Selector.Fix fix,double speed,double sigma,double course,double courseError,
                    boolean atRest,double priorSpeed,double uncertainty,DeadReckoning.Deviation difference) {
        if (last!=null && fix.elapsed<=last.elapsed) return false;
        if (difference==null || !(uncertainty>=3*fix.accuracy) || difference.predictionAgeMillis<5000
                || !(fix.accuracy>0 && fix.accuracy<=300)
                || (atRest ? sigma>1 || speed>.25
                           : speed<Math.max(2,2*sigma) || courseError>(speed<45?12:2))) {
            reset();
            return false;
        }
        double e=atRest?0:speed*Math.sin(Math.toRadians(course));
        double n=atRest?0:speed*Math.cos(Math.toRadians(course));
        if (last!=null) {
            double dt=(fix.elapsed-last.elapsed)/(double)Selector.SECOND;
            if (stopped!=atRest || dt>1.6 || east*e+north*n<0 || Math.hypot(e-east,n-north)>3+8*dt
                    || !consistent(fix,e,n,dt,atRest)) reset();
        }
        if (first==null) first=fix;
        last=fix;
        east=e;
        north=n;
        stopped=atRest;
        count++;
        // A zero with mediocre speed accuracy needs a longer, spatially stable run.
        if (atRest) return count>=4 && fix.elapsed-first.elapsed>=2_500_000_000L
                && (difference.distanceMeters>1.5*fix.accuracy || fix.accuracy<=50 && priorSpeed>2);
        return count>=3 && fix.elapsed-first.elapsed>=1_500_000_000L
                && difference.distanceMeters>1.5*fix.accuracy;
    }

    private boolean consistent(Selector.Fix fix,double e,double n,double dt,boolean atRest) {
        if (atRest) return Selector.distanceMeters(first.latitude,first.longitude,fix.latitude,fix.longitude)
                <=Math.min(12,Math.max(5,first.accuracy+fix.accuracy));
        if (last.latitude==fix.latitude && last.longitude==fix.longitude) return false;
        double[] p=DeadReckoning.offset(last.latitude,last.longitude,(east+e)*dt/2,(north+n)*dt/2);
        // Individual displacement is noisy at taxi speed. Cap the tolerance even for very poor fixes.
        double tolerance=Math.min(40,.4*Math.min(last.accuracy,fix.accuracy)+5);
        return Selector.distanceMeters(p[0],p[1],fix.latitude,fix.longitude)<=tolerance;
    }
}

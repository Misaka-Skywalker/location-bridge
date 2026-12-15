package org.locationbridge.source;

/**
 * Validate GNSS velocity independently when horizontal accuracy prevents re-anchoring.
 * Three successive fixes must agree in velocity and in measured displacement.
 */
final class GnssVelocityAid {
    private Selector.Fix previous;
    private double east, north;
    private long since;
    private int count;

    void reset() { previous=null; count=0; }

    double[] observe(Selector.Fix fix,double speed,double sigma,double course,double courseError) {
        if (previous!=null && fix.elapsed<=previous.elapsed) return null;
        if (!(fix.accuracy>50 && fix.accuracy<=300) || Math.abs(fix.latitude)>85
                || !(speed>=45 && speed<=450 && sigma>=0 && sigma<=5)
                || !(course>=0 && course<360 && courseError>=0 && courseError<=2)) {
            reset();
            return null;
        }
        double e=speed*Math.sin(Math.toRadians(course)), n=speed*Math.cos(Math.toRadians(course));
        if (previous!=null) {
            double dt=(fix.elapsed-previous.elapsed)/1e9;
            double[] p=DeadReckoning.offset(previous.latitude,previous.longitude,(east+e)*.5*dt,(north+n)*.5*dt);
            double residual=Selector.distanceMeters(p[0],p[1],fix.latitude,fix.longitude);
            if (dt>1.5 || Math.hypot(east-e,north-n)>8*dt+3
                    || residual>Math.min(.4*speed*dt,30*dt+5)) reset();
        }
        if (previous==null) since=fix.elapsed;
        previous=fix;
        east=e; north=n;
        count=Math.min(3,count+1);
        return count>=3 && fix.elapsed-since>=Selector.SECOND ? new double[]{e,n} : null;
    }
}

package org.locationbridge.source;

/** Checks fast GNSS motion and limits the transient offset when returning from INS. */
final class HighSpeedTrack {
    private static final long SECOND=Selector.SECOND, WINDOW=3*SECOND;
    private Selector.Fix previous;
    private double east, north;
    private int consistent;
    private long start;
    private double offsetEast, offsetNorth;

    void reset() {
        previous=null;
        consistent=0;
        start=0;
    }

    boolean corroborates(Selector.Fix fix) {
        return previous==fix && consistent>=3;
    }

    boolean conflicts(Selector.Fix gps,DeadReckoning.Prediction p) {
        if (previous!=gps || p.anchorElapsed>=gps.elapsed || p.elapsed<gps.elapsed
                || p.elapsed-gps.elapsed>12*SECOND) return false;
        double dt=(p.elapsed-gps.elapsed)/(double)SECOND;
        double angle=Math.toRadians(p.bearingDegrees);
        double ve=p.speedMetersPerSecond*Math.sin(angle), vn=p.speedMetersPerSecond*Math.cos(angle);
        if (Math.hypot(ve-east,vn-north)>20+15*dt) return true;
        double[] projected=DeadReckoning.offset(gps.latitude,gps.longitude,east*dt,north*dt);
        return Selector.distanceMeters(projected[0],projected[1],p.latitude,p.longitude)
                >100+2*gps.accuracy+7.5*dt*dt;
    }

    // Check the travel between raw positions, never between our filtered outputs.
    private boolean matches(Selector.Fix fix,double ve,double vn) {
        if (previous==null) return false;
        double dt=(fix.elapsed-previous.elapsed)/(double)SECOND;
        if (dt<.25 || dt>2.1 || Math.hypot(ve-east,vn-north)>3+8*dt) return false;
        double[] expected=DeadReckoning.offset(previous.latitude,previous.longitude,
                .5*(east+ve)*dt,.5*(north+vn)*dt);
        return Selector.distanceMeters(expected[0],expected[1],fix.latitude,fix.longitude)
                <=Math.min(60,10+20*dt);
    }

    Selector.Fix apply(PositionPublication.Output last,Selector.Fix fix,long now,
                       double speed,double sigma,double course,double courseError) {
        if (!"gps".equals(fix.source) || now-fix.elapsed>1_500_000_000L
                || !(fix.accuracy>0 && fix.accuracy<=300 && Math.abs(fix.latitude)<85)
                || !(speed>=45 && speed<=450 && sigma>=0 && sigma<=Math.min(8,.05*speed))
                || !(course>=0 && course<360 && courseError>=0 && courseError<=5)) {
            reset();
            return null;
        }
        double ve=speed*Math.sin(Math.toRadians(course)), vn=speed*Math.cos(Math.toRadians(course));
        boolean aligned=matches(fix,ve,vn);
        // A poll between two fixes can briefly select INS. That ends a blend
        // but does not change the displacement of the raw GNSS measurements.
        if (!aligned || last==null || last.measured!=previous) start=0;
        consistent=aligned ? Math.min(3,consistent+1) : 1;
        previous=fix;
        east=ve;
        north=vn;
        DeadReckoning.Prediction p=last==null?null:last.prediction;
        if (p!=null && !p.accelerationCoasting && p.predictionAgeMillis>=5000
                && p.speedMetersPerSecond>=45 && sigma<=5 && Math.abs(p.latitude)<85
                && fix.elapsed-p.elapsed>=-250_000_000L && fix.elapsed-p.elapsed<=1_500_000_000L) {
            double angle=Math.toRadians(p.bearingDegrees);
            double pe=p.speedMetersPerSecond*Math.sin(angle), pn=p.speedMetersPerSecond*Math.cos(angle);
            if (Math.hypot(ve-pe,vn-pn)<=Math.max(8,.12*speed)) {
                // Compare at the GNSS sample time. Only the residual is blended.
                double dt=(fix.elapsed-p.elapsed)/(double)SECOND;
                double[] at=DeadReckoning.offset(p.latitude,p.longitude,.5*(pe+ve)*dt,.5*(pn+vn)*dt);
                double residual=Selector.distanceMeters(at[0],at[1],fix.latitude,fix.longitude);
                if (residual>25 && residual<=Math.min(1200,6*speed)) {
                    start=fix.elapsed;
                    double de=Math.IEEEremainder(at[1]-fix.longitude,360)*Math.cos(Math.toRadians(fix.latitude));
                    double dn=at[0]-fix.latitude;
                    double length=Math.min(residual*2/3,Math.min(400,2*speed));
                    double factor=length/Math.hypot(de,dn);
                    offsetEast=de*factor;
                    offsetNorth=dn*factor;
                }
            }
        }
        if (start==0) return null;
        double remaining=1-(fix.elapsed-start)/(double)WINDOW;
        if (remaining<=0) { start=0; return fix; }
        double[] point=DeadReckoning.offset(fix.latitude,fix.longitude,remaining*offsetEast,remaining*offsetNorth);
        return new Selector.Fix(fix.source,point[0],point[1],
                fix.accuracy,fix.elapsed,fix.mock,fix.timestamp,fix.sequence);
    }
}

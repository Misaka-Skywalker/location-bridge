package org.locationbridge.source;

import java.util.ArrayDeque;

/** Estimate gradual braking already in progress before a high-speed GNSS outage. */
final class SustainedDeceleration {
    private static final long S=Selector.SECOND;
    private static final class Point {
        final long time;
        final double speed,course,weight,height;
        Point(long time,double speed,double sigma,double course,double height) {
            this.height=height;
            this.time=time;
            this.speed=speed;
            this.course=course;
            weight=1/Math.max(1,sigma*sigma);
        }
    }

    private final ArrayDeque<Point> track=new ArrayDeque<>();
    private double rate,span,opposing,applied;
    private boolean descending;
    boolean approach() { return rate>0 && descending; }

    void reset() {
        track.clear();
        stop();
    }

    void stop() { descending=false;rate=opposing=applied=0; }

    void observe(Selector.Fix fix,long now,double speed,double sigma,double course,double courseError,double height) {
        stop();
        if (now-fix.elapsed>500_000_000L || !(fix.accuracy>0 && fix.accuracy<=50)
                || !(speed>=60 && sigma>=0 && sigma<=3.5 && course>=0 && course<360
                && courseError>=0 && courseError<=3)) {
            reset();
            return;
        }
        Point last=track.peekLast();
        if (last!=null && (fix.elapsed<=last.time || fix.elapsed-last.time>6_500_000_000L)) track.clear();
        track.addLast(new Point(fix.elapsed,speed,sigma,course,height));
        while (track.size()>160 || fix.elapsed-track.getFirst().time>60*S) track.removeFirst();
        span=(fix.elapsed-track.getFirst().time)/(double)S;
        if (span<40 || track.size()<.7*span) return;

        // Fit speed, not displacement. A single noisy final fix must not set the
        // slope. Each third of the history must show a sustained loss of speed.
        long previous=0; int gaps=0,recent=0;
        double w=0,x=0,y=0,xx=0,xy=0,yy=0;
        double[] weight=new double[3],speedSum=new double[3];
        double[] altitudes=new double[3];
        for (Point point:track) {
            if (previous!=0 && point.time-previous>2*S) {
                if (++gaps>1) return;
                recent=0;
            }
            previous=point.time;
            recent++;
            if (Math.abs(Math.IEEEremainder(point.course-course,360))>5) return;
            double t=(point.time-fix.elapsed)/(double)S;
            double dv=point.speed-speed;
            int bin=Math.min(2,(int)(-3*t/span));
            altitudes[bin]+=point.weight*point.height;
            weight[bin]+=point.weight;
            speedSum[bin]+=point.weight*dv;
            w+=point.weight;
            x+=point.weight*t; y+=point.weight*dv;
            xx+=point.weight*t*t; xy+=point.weight*t*dv; yy+=point.weight*dv*dv;
        }
        if (recent<4) return;
        for (int i=0;i<3;i++) {
            if (weight[i]<2) return;
            speedSum[i]/=weight[i];
            altitudes[i]/=weight[i];
        }
        descending=Double.isFinite(altitudes[0]) && Double.isFinite(altitudes[1]) && Double.isFinite(altitudes[2])
                && altitudes[2]-altitudes[1]>span*.5 && altitudes[1]-altitudes[0]>span*.5
                && speed>=100;
        double slope=(xy-x*y/w)/(xx-x*x/w);
        double change=-slope*span;
        if (!(change>=5 && slope>=-.8) || speedSum[1]-speedSum[0]<.15*change
                || speedSum[2]-speedSum[1]<.15*change || speedSum[1]<.25*change) return;
        double residual=(yy-y*y/w-slope*(xy-x*y/w))/w;
        if (residual<=Math.min(4,.04*change*change)) rate=-slope;
    }

    double missingAcceleration(double age,double dt,double along,double speed,double initialSpeed) {
        if (rate==0 || age<=1.5) return 0;
        double t=age-1.5;
        opposing=Math.max(0,opposing+(along-.1)*dt);
        if (t>=(descending?10:4)*span || speed<45 || opposing>.5 || speed>initialSpeed+1) {
            stop();
            return 0;
        }
        if (along>.1) return 0;
        // Fade in to avoid an abrupt step at handover. The two exponentials
        // model the onset and decay of a previously observed deceleration.
        double tau=1.5*span;
        double onset=1/(1/tau+1.0/8);
        double limit=Math.min(.15*initialSpeed,rate*span);
        double targetLoss=Math.min(limit,rate*(onset*Math.expm1(-t/onset)-tau*Math.expm1(-t/tau)));
        if (descending && t>span) {
            // Descent alone does not mean the last braking rate will persist.
            // Start a slower envelope after one observation window. Both models
            // describe the same speed loss, so never add their contributions.
            double extendedRate=Math.min(.15,.75*rate);
            limit=Math.min(.3*initialSpeed,4*rate*span);
            targetLoss=Math.min(limit,Math.max(targetLoss,extendedRate*(t-span)));
        }
        double missing=(speed-initialSpeed+targetLoss)/dt+along;
        double extra=Math.max(0,Math.min(rate,missing));
        extra=Math.min(extra,Math.max(0,limit-applied)/dt);
        applied+=extra*dt;
        return -extra;
    }
}

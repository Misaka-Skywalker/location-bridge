package org.locationbridge.source;

import java.util.ArrayDeque;

/** Short, local calibration from raw GPS travel, its velocity vector and the
 * IMU integral over the same interval. Never trains on a predicted position. */
final class GnssManeuverFit {
    private static final long S=Selector.SECOND;
    private static final class Motion {
        final long time;
        final double east,north,yaw,covered;
        final float[] pose;
        Motion(long time,double east,double north,double yaw,double covered,float[] pose) {
            this.time=time; this.east=east; this.north=north; this.yaw=yaw; this.covered=covered;
            this.pose=pose==null || pose.length!=9?null:pose.clone();
        }
    }
    private static final class Point {
        final Selector.Fix gps;
        final Motion imu;
        final double speed,course,sigma;
        Point(Selector.Fix gps,Motion imu,double speed,double course,double sigma) {
            this.gps=gps; this.imu=imu; this.speed=speed; this.course=course; this.sigma=sigma;
        }
    }

    private final ArrayDeque<Motion> samples=new ArrayDeque<>();
    private final ArrayDeque<Point> track=new ArrayDeque<>();
    private double acceleration,hold,opposition,turnRate;
    private long anchor;

    void clear() {
        samples.clear();
        track.clear();
        stop();
    }

    void stop() { acceleration=opposition=turnRate=0; }

    /** Integrate unassisted measurements exactly once. A delayed alignment
     * looks up the last integral available at its own measurement time. */
    double sample(long time,double east,double north,double yaw,double spin,float[] pose) {
        Motion last=samples.peekLast();
        if (last!=null && (time<=last.time || time-last.time>150_000_000L)) {
            clear();
            last=null;
        }
        boolean valid=Double.isFinite(yaw) && spin>=0 && spin<=Math.toRadians(20);
        double dt=last==null?0:(time-last.time)/(double)S;
        Motion end=new Motion(time,last==null?0:last.east+east*dt,last==null?0:last.north+north*dt,
                last==null?0:last.yaw+(valid?yaw*dt:0),last==null?0:last.covered+(valid?dt:0),pose);
        samples.addLast(end);
        while(samples.size()>384 || time-samples.getFirst().time>1_500_000_000L) samples.removeFirst();
        if(end.pose==null || time-samples.getFirst().time<850_000_000L) return 0;
        Motion first=samples.getFirst();
        for (Motion m:samples) {
            if (time-m.time<S) break;
            first=m;
        }
        double duration=(time-first.time)/(double)S;
        double coverage=end.covered-first.covered;
        if (coverage<.7*duration || first.pose==null) return 0;
        double rate=(end.yaw-first.yaw)/coverage;
        if (Math.abs(rate)<Math.toRadians(2) || Math.abs(rate)>Math.toRadians(12)) return 0;
        // Use relative heading to reject a burst of gyro noise. No assumption
        // about where the top of the phone points is needed.
        if (!CoordinatedTurn.relativePoseAgrees(first.pose,end.pose,rate*duration,.35)) return 0;
        return rate;
    }

    void anchor(Selector.Fix fix,long now,double speed,double sigma,double course,double error) {
        stop();
        anchor=fix.elapsed;
        if (now-anchor>300_000_000L || !(fix.accuracy>0 && fix.accuracy<=30)
                || !(speed>=2.5 && speed<=450 && sigma>=0 && sigma<=2)
                || !(course>=0 && course<360 && error>=0 && error<=(speed<20?10:3))) {
            track.clear();
            return;
        }
        Motion imu=null;
        for (Motion m:samples) {
            if (m.time>anchor) break;
            imu=m;
        }
        if (imu==null || anchor-imu.time>125_000_000L) {track.clear();return;}
        if (!track.isEmpty() && anchor-track.getLast().gps.elapsed>1_500_000_000L) track.clear();
        Point end=new Point(fix,imu,speed,Math.toRadians(course),sigma);
        track.addLast(end);
        long window=speed<12?6_100_000_000L:8_100_000_000L;
        while(track.size()>64 || anchor-track.getFirst().gps.elapsed>window) track.removeFirst();
        if (track.size()<4) return;
        Point first=track.getFirst(),previous=first,late=first;
        double span=(anchor-first.gps.elapsed)/(double)S;
        if (span<2.9) return;
        double east=0,north=0,path=0,xx=0,x=0,y=0,xy=0,spread=0;
        double sign=Math.signum(speed-first.speed),backtrack=0;
        for (Point p:track) {
            if(anchor-p.gps.elapsed<=2_500_000_000L && late==first) late=p;
            double dt=(p.gps.elapsed-previous.gps.elapsed)/(double)S;
            east+=.5*dt*(previous.speed*Math.sin(previous.course)+p.speed*Math.sin(p.course));
            north+=.5*dt*(previous.speed*Math.cos(previous.course)+p.speed*Math.cos(p.course));
            path+=.5*dt*(previous.speed+p.speed);
            backtrack+=Math.max(0,sign*(previous.speed-p.speed));
            spread=Math.max(spread,Math.abs(Math.IEEEremainder(p.course-end.course,2*Math.PI)));
            double t=(p.gps.elapsed-anchor)/(double)S;
            x+=t; y+=p.speed; xy+=t*p.speed; xx+=t*t;
            previous=p;
        }
        double[] target=DeadReckoning.offset(first.gps.latitude,first.gps.longitude,east,north);
        double residual=Selector.distanceMeters(target[0],target[1],fix.latitude,fix.longitude);
        if (residual>Math.max(6,Math.min(25,.2*path)) || Math.hypot(east,north)<.65*path) return;

        double delta=Math.IEEEremainder(end.course-first.course,2*Math.PI);
        double covered=end.imu.covered-first.imu.covered;
        if (speed<=20 && Math.abs(delta)>=Math.toRadians(6) && covered>.7*span) {
            double measured=(end.imu.yaw-first.imu.yaw)/covered;
            double reference=delta/span;
            if (reference*measured>0 && Math.abs(measured-reference)<.5*Math.abs(reference))
                turnRate=reference;
        }
        double change=Math.abs(speed-first.speed);
        if (spread>Math.toRadians(8) || change<Math.max(2.2,1.8*Math.hypot(sigma,first.sigma))
                || backtrack>.18*change) return;
        double n=track.size(), slope=(xy-x*y/n)/(xx-x*x/n);
        if (sign*slope<.25 || Math.abs(slope)>3.5 || Math.abs((y-slope*x)/n-speed)>Math.max(.7,sigma)) return;
        double sensed=((imu.east-first.imu.east)*Math.sin(end.course)
                +(imu.north-first.imu.north)*Math.cos(end.course))/span;
        // A good measured response needs no extension. Correct only a clear
        // deficit, and stop if the IMU subsequently measures the change.
        if (Math.abs(sensed)>.6*Math.abs(slope)) return;
        // A long fit can still point uphill at rotation even if the latest
        // reliable fixes have reached a plateau.
        if (anchor<=late.gps.elapsed) return;
        double recent=(speed-late.speed)*S/(anchor-late.gps.elapsed);
        if (recent*sign<0.5*Math.abs(slope)) return;
        acceleration=slope;
        hold=Math.min(7,span);
        if (Math.abs(recent)<0.75*Math.abs(slope)) {
            acceleration=recent;
            hold=Math.min(hold,3);
        }
    }

    double taxiRate(long now,double sensed,double speed,double lateral,boolean priorMotion) {
        if (sensed==0 || speed<2.5 || speed>20 || now<=anchor || (!priorMotion && track.size()<3)) return 0;
        double expected=speed*sensed;
        if (Math.abs(expected)<.15 || Math.abs(expected)>4.5 || lateral/expected>=.85
                || Math.signum(expected)*lateral<-.25) return 0;
        if (turnRate*sensed>0 && now-anchor<5*S && Math.abs(turnRate-sensed)<.35*Math.abs(sensed))
            return sensed+.4*(1-(now-anchor)/(5.0*S))*(turnRate-sensed);
        return sensed;
    }

    double missing(long now,double dt,double speed,double initial,double along) {
        if (acceleration==0 || now<=anchor) return 0;
        double age=(now-anchor)/(double)S;
        double sign=Math.signum(acceleration);
        opposition=Math.max(0,opposition-(along*sign+.15)*dt);
        if (age>=hold+4 || speed<2 || opposition>.6) { acceleration=0; return 0; }
        if (along*sign<-.35) return 0;
        double fade=Math.max(0,age-hold);
        double loss=Math.abs(acceleration)*(age-fade*fade/8);
        double gap=loss-sign*(speed-initial+along*dt);
        return sign*Math.min(Math.max(0,gap/dt),Math.abs(acceleration)*(1-fade/4));
    }
}

package org.locationbridge.source;

import java.util.ArrayDeque;

/**
 * Motion constraints for a sustained descent and deceleration previously
 * observed by GNSS. A bank gives a speed scale, not an absolute fix: wind
 * and vertical acceleration both affect the estimate.
 */
final class ApproachMotion {
    private static final long S=Selector.SECOND, WINDOW=4*S;
    private static final double G=9.80665, MAX_RATE=Math.toRadians(3.5);
    private static final double MIN_BANK_RATE=Math.toRadians(1.35);

    private static final class Sample {
        final long time;
        final double force,yaw,east,north,integral;
        final float[] pose;
        Sample(long time,double force,double yaw,double east,double north,float[] pose,double integral) {
            this.time=time; this.force=force; this.yaw=yaw; this.east=east; this.north=north;
            this.pose=pose.clone(); this.integral=integral;
        }
    }

    private final ArrayDeque<Sample> samples=new ArrayDeque<>();
    private boolean armed,rotating;
    private long anchor,lastTime,lastBank,candidateSince,bankStart,flatSince,lastFlat,flatConfirmed;
    private double integral,reference,candidate,bankRate,direction;
    private double previousMean,meanSpeed,weight,followRate,flatTarget,flatDirection,opposition;
    private double pendingAngle,entryIntegral,entryRate;
    private long entryTime,lastUnknownHeading;
    private String mode="none";

    void reset(boolean approach,long start,double speed) {
        armed=approach;
        pendingAngle=0;
        rotating=false;
        lastUnknownHeading=0;
        anchor=start; reference=speed;
        integral=previousMean=meanSpeed=weight=followRate=opposition=0;
        bankStart=lastTime=lastBank=candidateSince=lastFlat=flatSince=flatConfirmed=0;
        flatTarget=flatDirection=bankRate=direction=candidate=0;
        mode="none";
        samples.clear();
    }

    String mode() {return mode;}
    void applied(double angle,double dt) {
        if (!armed) return;
        integral+=angle;
        // Only the amount above the measured rate pays down the entry angle.
        if (pendingAngle>0 && lastBank==lastTime && direction*angle>0) {
            double extra=Math.max(0,Math.abs(angle)-Math.abs(direction)*dt);
            pendingAngle=Math.max(0,pendingAngle-extra);
        }
    }

    void observe(long t,double force,double yaw,double east,double north,float[] pose,boolean disturbed) {
        observe(t,force,yaw,east,north,pose,disturbed,false);
    }

    void observe(long t,double force,double yaw,double east,double north,float[] pose,boolean disturbed,boolean known) {
        if (!armed) return;
        bankRate=0;
        mode="none";
        boolean gyro=Double.isFinite(yaw) && Double.isFinite(east) && Double.isFinite(north);
        rotating=disturbed || gyro && Math.hypot(Math.hypot(east,north),yaw)>Math.toRadians(20);
        // Do not join acceleration impulses across rapid handset rotation.
        if (rotating) opposition=0;
        boolean invalid=rotating || pose==null || pose.length!=9;
        if (invalid || t<=lastTime || t-lastTime>200_000_000L) {
            pendingAngle=0;
            samples.clear();
            candidateSince=flatSince=0;
        }
        if (!known) lastUnknownHeading=t;
        lastTime=t;
        if (invalid) return;

        samples.addLast(new Sample(t,force,yaw,east,north,pose,integral));
        while (samples.size()>900 || t-samples.getFirst().time>WINDOW) samples.removeFirst();
        Sample first=samples.getFirst();
        long span=t-first.time;
        if (span<WINDOW-150_000_000L) return;

        // Weight by time, with separate coverage for force and gyro callbacks.
        double z=0,z2=0,x=0,y=0,g=0,g2=0,wg=0,w=0,early=0,earlyW=0,recent=0,rw=0;
        long last=first.time;
        Sample middle=first;
        for (Sample s:samples) {
            if (s.time-first.time<=span/2) middle=s;
            double dt=(s.time-last)/(double)span;
            last=s.time;
            if (s.force>0 && Double.isFinite(s.force)) {
                g+=dt*s.force; g2+=dt*s.force*s.force; wg+=dt;
            }
            if (!Double.isFinite(s.yaw)||!Double.isFinite(s.east)||!Double.isFinite(s.north)) continue;
            if (t-s.time<900_000_000L) {recent+=s.yaw*dt; rw+=dt;}
            w+=dt; z+=dt*s.yaw; z2+=dt*s.yaw*s.yaw;
            x+=dt*s.east; y+=dt*s.north;
            if (s.time-first.time<=span/2) {early+=dt*s.yaw; earlyW+=dt;}
        }
        if (wg<.5 || w<.65 || earlyW<.25 || w-earlyW<.25) {
            candidateSince=flatSince=0;
            return;
        }
        double shortYaw=rw>.13?recent/rw:0;
        double rate=z/w,mean=g/wg,abs=Math.abs(rate);
        double disagreement=Math.abs(early/earlyW-(z-early)/(w-earlyW));
        double horizontal=Math.hypot(x,y)/w;
        double yawVariance=z2/w-rate*rate,forceVariance=g2/wg-mean*mean;
        double angle=rate*span/S;

        // Permit a roll-out only while fresh gyro observations still agree.
        if (lastBank>0 && t-lastBank<8*S && shortYaw*direction>0
                && Math.abs(shortYaw)>.2*Math.abs(direction) && Math.abs(shortYaw)<1.4*Math.abs(direction)
                && Math.abs(shortYaw)<MAX_RATE && gyro && yaw*direction>0) bankRate=shortYaw;
        if (followRate>0 && t-lastBank>10*S && t-lastBank<120*S && abs>=Math.toRadians(.45)
                && abs<MIN_BANK_RATE && direction*rate>0 && disagreement<.6*abs
                && yawVariance<Math.pow(Math.toRadians(1.1),2)
                && CoordinatedTurn.relativePoseAgrees(first.pose,pose,angle,.60)) bankRate=rate;

        if (followRate>0 && t-lastBank>30*S && t-lastBank<600*S && meanSpeed<=115
                && abs>=Math.toRadians(4.5) && abs<=Math.toRadians(12) && Math.abs(mean-G)<.13
                && forceVariance<.55*.55 && forceVariance>.1*.1 && yawVariance<rate*rate
                && disagreement<.45*abs && horizontal<.22*abs && horizontal>.025*abs
                && CoordinatedTurn.relativePoseAgrees(first.pose,pose,angle,.3)) {
            observeFlatTurn(t,rate,mean);
        }

        if (!(abs>=MIN_BANK_RATE && abs<=MAX_RATE && mean>=G+.3 && mean<=G+2
                && forceVariance<.45*.45 && yawVariance<Math.pow(Math.toRadians(1.5),2)
                && disagreement<.45*abs && CoordinatedTurn.relativePoseAgrees(first.pose,pose,angle,.65))) {
            candidateSince=0;
            return;
        }

        // In a steady coordinated bank the magnitude of specific force F
        // satisfies F² = g² + (v*omega)², and projected yaw = omega*g/F.
        double lateral=Math.sqrt(mean*mean-G*G);
        double omega=rate*mean/G;
        double inferred=lateral/Math.abs(omega);
        double ratio=horizontal/(abs*lateral/G);
        if (!(ratio>.25 && ratio<1.8 && inferred>=45 && inferred<=210)) {candidateSince=0;return;}
        if (candidateSince==0 || omega*entryRate<0 || Math.abs(inferred-candidate)>.18*candidate) {
            candidateSince=t; candidate=inferred;
            // The window slides while waiting for confirmation. Retain its original start.
            entryTime=first.time; entryIntegral=first.integral; entryRate=omega;
            return;
        }
        candidate+=.12*(inferred-candidate);
        if (t-candidateSince<700_000_000L) return;
        double fused=CoordinatedTurn.blendedYaw(first.pose,middle.pose,pose,span,
                middle.time-first.time,rate,first.time>lastUnknownHeading);
        confirmBank(t,fused*mean/G);
    }

    private void confirmBank(long t,double omega) {
        if (lastBank==0 || t-lastBank>20*S) {
            previousMean=weight>0 && t-lastBank<300*S?meanSpeed:0;
            meanSpeed=weight=followRate=flatTarget=0;
            bankStart=t;
        }
        weight++;
        meanSpeed+=(candidate-meanSpeed)/weight;
        // Only a second distinct turn, consistent with slowing from the last
        // GNSS velocity, can extend deceleration past the immediate correction.
        if (previousMean>0 && t-bankStart>=2*S && meanSpeed<1.06*previousMean && meanSpeed<.8*reference)
            followRate=Math.min(.25,(reference-meanSpeed)/((t-anchor)/(double)S));
        // Keep the initial shortfall while this bank remains confirmed. A rolling
        // window alone forgets the entry before a rate-limited correction finishes.
        if (lastBank==0 || t-lastBank>WINDOW || direction*omega<0) {
            double applied=Math.signum(omega)*(integral-entryIntegral);
            pendingAngle=Math.max(0,Math.abs(omega)*(t-entryTime)/S-Math.max(0,applied));
        }
        direction=omega;
        double extra=Math.min(Math.toRadians(1.5),pendingAngle/2);
        lastBank=t;
        bankRate=omega+Math.copySign(extra,omega);
    }

    private void observeFlatTurn(long t,double rate,double mean) {
        if (flatSince==0 || t-lastFlat>250_000_000L || rate*flatDirection<0) flatSince=t;
        flatDirection=rate; lastFlat=t;
        if (t-flatSince<700_000_000L) return;
        // A fast, nearly level turn cannot sustain the lateral force implied
        // by the old high speed. Include a margin for vertical load noise.
        double bound=Math.sqrt(Math.pow(Math.max(mean,G)+.12,2)-G*G)/Math.abs(rate);
        if (bound<.5*meanSpeed) {
            flatTarget=bound;
            flatConfirmed=t;
        }
    }

    double rate(long t,double speed,double lateral) {
        if (!armed || t!=lastTime || bankRate==0 || speed<45 || bankRate*lateral<-.25*Math.abs(bankRate)
                || Math.abs(lateral)>=.85*speed*Math.abs(bankRate)) return 0;
        return Math.copySign(Math.min(8/speed,Math.min(MAX_RATE,Math.abs(bankRate))),bankRate);
    }

    double correction(long t,double speed,double dt,double along) {
        if (!armed || rotating || t<lastBank) return 0;
        // A sustained acceleration can invalidate the descent before the first bank.
        opposition=Math.max(0,opposition+(along-.25)*dt);
        if (opposition>1.5) {reset(false,0,0);return 0;}
        if (lastBank==0 || along>.5) return 0;
        boolean flat=flatTarget>0 && t-flatConfirmed<=30*S;
        if (!flat && t-lastBank>(followRate>0?300:30)*S) return 0;
        double reduction=Math.min(.25*meanSpeed,followRate*((t-lastBank)/(double)S));
        double target=flat?flatTarget:meanSpeed-reduction;
        double delta=Math.min((flat?2.5:4)*dt,Math.max(0,speed-target));
        if (delta>0) mode=flat?"flat_turn":t-lastBank<=30*S?"bank":"bank_trend";
        return delta;
    }
}

package org.locationbridge.source;

/** Low-speed motion with noisy course, as on a tug. Course is independent of the phone heading. */
public final class SlowRollTest {
    private static final long S=Selector.SECOND, T=120*S;
    private static void check(boolean ok,String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static PositionPublication.Output sample(PositionPublication pub,int second,double x,double y,
                                                    double speed,double sigma,double course,double error) {
        long t=T+second*S;
        double[] ll=DeadReckoning.offset(0,0,x,y);
        Selector.Fix gps=new Selector.Fix("gps",ll[0],ll[1],10.5,t,false,1_800_000_000_000L+1000L*second,second+1);
        pub.observeGpsMotion(t,t,speed,sigma,course,error,gps.accuracy);
        PositionPublication.Output out=pub.select(gps,null,t);
        check(out!=null && out.measured==gps && out.elapsed==t && out.position.elapsed==t,
                "a filtered coordinate must keep the original measurement");
        check(pub.select(gps,null,t+S/5)==out,"a poll cannot integrate the same GPS twice");
        return out;
    }

    private static double x(Selector.Fix f) { return f.longitude*111319.4908; }
    private static double y(Selector.Fix f) { return f.latitude*110574.2758; }

    private static void reverseRoll(int direction) {
        PositionPublication pub=new PositionPublication();
        Selector.Fix previous=null;
        double maxSide=0,maxChange=0,oldHeading=Double.NaN;
        for (int i=0;i<=42;i++) {
            double noise=i==0?0:i%2==0?.42:-.42;
            double speed=i==0?0:1;
            double track=(direction>0?0:180)+noise*27;
            Selector.Fix fix=sample(pub,i,noise,direction*i,speed,.85,(360+track)%360,55).position;
            if(i>7) {
                double dx=x(fix)-x(previous),dy=y(fix)-y(previous);
                double angle=Math.toDegrees(Math.atan2(dx,dy));
                if(Double.isFinite(oldHeading)) maxChange=Math.max(maxChange,Math.abs(Math.IEEEremainder(angle-oldHeading,360)));
                maxSide=Math.max(maxSide,Math.abs(dx));
                oldHeading=angle;
                check(dy*direction>.4 && dy*direction<1.6,"no false reversal or pause");
            }
            previous=fix;
        }
        check(maxChange<17 && maxSide<.22,"sideways chatter, change="+maxChange+" lateral step="+maxSide);
        check(Math.abs(y(previous)-42*direction)<2.5,"do not remove real travel");
        for(int i=43;i<=60;i++) {
            Selector.Fix stopped=sample(pub,i,(i%2==0?2:-2),42*direction,0,.4,Double.NaN,Double.NaN).position;
            check(Selector.distanceMeters(previous.latitude,previous.longitude,stopped.latitude,stopped.longitude)<.4,
                    "no snap to the raw coordinate when stopping");
            previous=stopped;
        }
    }

    private static void corner() {
        PositionPublication pub=new PositionPublication();
        for (int i=0;i<25;i++) sample(pub,i,0,i,1,.7,0,44);
        for (int i=1;i<=15;i++) sample(pub,24+i,i,24,1,.7,90,40);
        Selector.Fix f=pub.lastOutput().position;
        check(Math.abs(y(f)-24)<3 && Math.abs(x(f)-15)<3,"a real change of direction must survive");
        sample(pub,60,40,24,5,.25,90,5);
        check(Math.abs(x(pub.lastOutput().position)-40)<.1,"a gap releases the previous roll");
    }

    private static void reversal() {
        PositionPublication pub=new PositionPublication();
        for (int i=0;i<=10;i++) sample(pub,i,0,i,1,.6,0,35);
        Selector.Fix previous=pub.lastOutput().position;
        for (int i=1;i<=16;i++) {
            Selector.Fix f=sample(pub,10+i,0,10-i,1,.6,180,35).position;
            check(Math.hypot(x(f)-x(previous),y(f)-y(previous))<2.2,"a reversal must not snap to raw GPS");
            previous=f;
        }
        check(Math.abs(y(previous)+6)<2.5,"a real reversal must not leave the old velocity latched");
    }

    private static void noisyFirstStep() {
        PositionPublication pub=new PositionPublication();
        sample(pub,0,0,0,1,.6,0,35);
        Selector.Fix wrong=sample(pub,1,0,-1,1,.6,0,35).position;
        Selector.Fix aligned=sample(pub,2,0,2,1,.6,0,35).position;
        check(y(wrong)>=-.05 && y(aligned)>.3,
                "a single reverse coordinate must not seed a backward velocity");
    }

    public static void main(String[] args) {
        noisyFirstStep();
        reversal();
        reverseRoll(-1);
        reverseRoll(1);
        corner();
        System.out.println("Pushback and low-speed motion tests passed");
    }
}

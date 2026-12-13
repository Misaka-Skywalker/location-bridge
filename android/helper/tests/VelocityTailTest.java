package org.locationbridge.source;

import java.util.Random;

/** Fused positions are newer than the last available GNSS velocity. */
public final class VelocityTailTest {
    private static final long START=20_000_000_000L, STEP=500_000_000L;
    private static final double EAST=111319.4908, NORTH=110574.2758;

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static PositionPublication.Output sample(PositionPublication p,int i,long lag,
            double speed,double course,double jitter,long pollDelay) {
        long t=START+i*STEP, at=t+lag;
        p.observeGpsMotion(t,t,speed,.25,course,1);
        double east=25*(at-START)/1e9;
        Selector.Fix fix=new Selector.Fix("fused",jitter/NORTH,east/EAST,6,at,false,1000+i,i+1);
        PositionPublication.Output out=p.select(fix,null,at+pollDelay);
        check(out.measured==fix && out.elapsed==at && out.position.accuracy==6
                && out.position.timestamp==fix.timestamp && out.position.sequence==fix.sequence,"raw provenance");
        check(p.select(fix,null,at+pollDelay+1)==out,"polling is idempotent");
        return out;
    }

    private static void noisyStraight(double bias) {
        PositionPublication p=new PositionPublication();
        Random random=new Random(57041);
        double raw=0,filtered=0;
        int used=0;
        for (int i=0;i<160;i++) {
            double jitter=3*random.nextGaussian();
            PositionPublication.Output out=sample(p,i,STEP/2,25+.25*random.nextGaussian(),
                    90+bias+random.nextGaussian(),jitter,0);
            if (out.position!=out.measured) used++;
            double de=out.position.longitude*EAST-out.measured.longitude*EAST;
            double dn=out.position.latitude*NORTH;
            raw+=jitter*jitter;
            filtered+=de*de+dn*dn;
        }
        if (bias==0) check(used>80 && filtered<.65*raw,"reduce asynchronous straight-track noise");
        else check(filtered<=raw*1.01 && used<5,"do not follow a persistently biased course");
    }

    private static PositionPublication warmed() {
        PositionPublication p=new PositionPublication();
        for (int i=0;i<24;i++) {
            PositionPublication.Output out=sample(p,i,STEP/2,25,90,i%2==0?2:-2,0);
            if (i<5) check(out.position==out.measured,"wait for independent displacement evidence");
            if (i==23) check("velocity_track".equals(out.positionFilter),"confirmed track");
        }
        return p;
    }

    private static void raw(PositionPublication.Output out,String why) {
        check(out.position==out.measured,why);
    }

    private static void crossingAndReset() {
        PositionPublication p=new PositionPublication();
        for (int i=0;i<40;i++) {
            long t=START+i*STEP, at=t+STEP/2;
            double lon=Math.IEEEremainder(180+12.5*(i-20)/EAST,360);
            Selector.Fix fix=new Selector.Fix("fused",(i%2==0?2:-2)/NORTH,lon,6,at,false,1000,i+1);
            p.observeGpsMotion(t,t,25,.25,90,1);
            PositionPublication.Output out=p.select(fix,null,at);
            if (i>16) {
                check("velocity_track".equals(out.positionFilter),"crossing the date line keeps evidence");
                check(Math.abs(out.position.longitude)>179.99,"longitude wraps at the date line");
            }
        }
        long t=START+40*STEP;
        Selector.Fix gps=new Selector.Fix("gps",0,-179.998,6,t,false,1000,50);
        raw(p.select(gps,null,t),"new source");
        raw(sample(p,41,STEP/2,25,90,2,0),"returning source");
        raw(sample(p,42,STEP/2,25,90,-2,0),"rebuild after source change");
    }

    public static void main(String[] args) {
        noisyStraight(0);
        noisyStraight(8);
        crossingAndReset();
        raw(sample(warmed(),24,STEP/2+1,25,90,2,0),"tail exceeds 250 ms");
        raw(sample(warmed(),24,STEP/2,25,90,2,1_300_000_000L),"stale motion at poll");
        raw(sample(warmed(),24,STEP/2,21,90,2,0),"braking");
        raw(sample(warmed(),24,STEP/2,25,99,2,0),"turn");
        raw(sample(warmed(),24,STEP/2,25,270,2,0),"reversal");
        PositionPublication p=warmed();
        raw(sample(p,24,STEP/2,25,90,80,0),"correction");
        raw(sample(p,25,STEP/2,25,90,82,0),"rebuild after correction");
        p.clearGpsMotion();
        raw(sample(p,26,STEP/2,25,90,84,0),"withdrawn GNSS");
        raw(sample(p,27,STEP/2,25,90,86,0),"rebuild after withdrawal");
    }
}

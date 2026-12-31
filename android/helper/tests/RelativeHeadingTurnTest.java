package org.locationbridge.source;

/** A relative compass direction may corroborate an existing turn without knowing the phone mount. */
public final class RelativeHeadingTurnTest {
    private static final long S=Selector.SECOND,T=100*S;
    private static float[] pose(double angle) {
        float c=(float)Math.cos(angle),s=(float)Math.sin(angle);
        return new float[]{c,s,0,-s,c,0,0,0,1};
    }
    private static double simulate(int sign,double initial,int poseSign,boolean bank,boolean handle) {
        DeadReckoning dr=new DeadReckoning();
        Selector.Fix gps=new Selector.Fix("gps",0,0,5,T,false,1_800_000_000_000L,T);
        if(!dr.anchor(gps,105,.3,0,.3,T)) throw new AssertionError("GPS");
        double rate=sign*Math.toRadians(.8), result=0;
        for (int i=1;i<=360;i++) {
            long t=T+i*S/20;
            double angle=rate*i/20;
            double tilt=bank && i<=100?105*rate*rate/9.80665:0;
            float[] rotation=poseSign==0?null:pose(Math.toRadians(initial)+poseSign*angle);
            double spin=handle && i==118?3:Math.hypot(rate,tilt);
            if(!dr.acceleration(t,0,0,0,spin,null,rate,tilt*Math.cos(angle),-tilt*Math.sin(angle),
                    false,rotation,t)) throw new AssertionError("unexpected sensor rejection");
            if(i==205) result=dr.estimate(t).turnRateDegreesPerSecond;
        }
        if(dr.estimate(T+18*S).turnRateDegreesPerSecond!=0) throw new AssertionError("support renewed itself");
        return result;
    }
    private static void fastBank() {
        double yaw=Math.toRadians(2.5), speed=182;
        double tilt=yaw*.45;
        CoordinatedTurn.Evidence coherent=new CoordinatedTurn.Evidence(yaw,tilt,0,yaw,tilt,0,false,true,T);
        double rate=coherent.rateAt(speed,0,0,false);
        if(rate<Math.toRadians(2) || rate*speed>8.000001)
            throw new AssertionError("cap a corroborated turn instead of losing the entire arc");
        CoordinatedTurn.Evidence ambiguous=new CoordinatedTurn.Evidence(yaw,tilt,0,yaw,tilt,0,false,false,T);
        if(ambiguous.rateAt(speed,0,0,false)!=0) throw new AssertionError("unaided excessive turn rejected");
        if(coherent.rateAt(speed,-1,0,false)!=0) throw new AssertionError("reject an opposite lateral force");
    }

    private static double bankRate(int sign,boolean trusted,boolean dropout,boolean gps) {
        CoordinatedTurn turn=new CoordinatedTurn();
        double gyro=sign*Math.toRadians(2);
        CoordinatedTurn.Evidence e=null;
        for (int i=0;i<=60;i++) {
            float[] rotation=pose(Math.toRadians(358)+gyro*1.15*i/20);
            e=turn.observe(T+i*S/20,gyro,.012,0,0,.04,rotation,trusted && !(dropout && i==20));
        }
        if (e==null || e.rateAt(100,-sign,0,gps)!=0) throw new AssertionError("lateral conflict");
        return sign*Math.toDegrees(e.rateAt(100,0,0,gps));
    }

    private static void compass(int sign) {
        double base=bankRate(sign,false,false,false);
        if (base<2 || Math.abs(bankRate(sign,true,false,false)-base-.084)>1e-5)
            throw new AssertionError("fixed mount should blend a coherent heading change");
        if (bankRate(sign,true,true,false)!=base || bankRate(sign,true,false,true)!=base)
            throw new AssertionError("do not override GPS or trust a partial window");
        double gyro=sign*Math.toRadians(2);
        float[] start=pose(0), end=pose(gyro*4.4);
        // A fused-heading reset can look like half a revolution with unchanged tilt.
        float[] jump=pose(gyro*4-sign*Math.toRadians(179));
        if (CoordinatedTurn.relativePoseAgrees(start,jump,gyro*4,.6)
                || CoordinatedTurn.blendedYaw(start,pose(gyro*2.2),jump,4*S,2*S,gyro,true)!=gyro)
            throw new AssertionError("a magnetic heading reset must not steer the track");
        double unknown=CoordinatedTurn.blendedYaw(start,pose(gyro*2.2),end,4*S,2*S,gyro,false);
        if (Math.abs(unknown/gyro-1.02)>1e-6) throw new AssertionError("limited gain without accuracy");
        for (float[] middle:new float[][]{null,start,pose(-gyro*2),end}) {
            if (CoordinatedTurn.blendedYaw(start,middle,end,4*S,2*S,gyro,true)!=gyro)
                throw new AssertionError("a step or a reversal must not look like a steady turn");
        }
    }

    public static void main(String[] args) {
        fastBank();
        for(int sign:new int[]{-1,1}) {
            compass(sign);
            if(sign*simulate(sign,358,1,true,false)<.7 || sign*simulate(sign,115,1,true,false)<.7)
                throw new AssertionError("gyro and relative heading should bridge a brief loss of bank evidence");
            if(simulate(sign,358,-1,true,false)!=0 || simulate(sign,115,0,true,false)!=0)
                throw new AssertionError("opposing or absent heading must not extend the turn");
            if(simulate(sign,40,1,false,false)!=0 || simulate(sign,180,1,true,true)!=0)
                throw new AssertionError("compass alone or handset movement cannot start a turn");
        }
        System.out.println("Relative heading and turn evidence tests passed");
    }
}

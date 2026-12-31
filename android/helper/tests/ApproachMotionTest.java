package org.locationbridge.source;

/** The synthetic track changes speed even when Android linear acceleration is zero. */
public final class ApproachMotionTest {
    private static final long S=Selector.SECOND,T=100*S;
    private static final double G=9.80665;
    private static void check(boolean ok,String why) { if (!ok) throw new AssertionError(why); }
    static DeadReckoning seed(boolean descend,boolean slow) {
        DeadReckoning dr=new DeadReckoning();
        for (int i=-60;i<=0;i++) {
            long t=T+i*S;
            if(i>-60) for(int k=1;k<=10;k++) dr.acceleration(t-S+k*S/10,0,0,t-S+k*S/10);
            double[] ll=DeadReckoning.offset(0,0,0,180*i-(slow?.1:0)*i*i);
            Selector.Fix gps=new Selector.Fix("gps",ll[0],ll[1],12,t,false,1_800_000_000_000L+i*1000,i+61);
            check(dr.anchor(gps,180-(slow?.2:0)*i,.5,0,.3,t,3500-(descend?4*i:0)),"GPS descent");
        }
        return dr;
    }
    static DeadReckoning.Prediction arc(boolean descend,boolean slow,int sign,boolean mounted,boolean load,boolean heading) {
        return arc(descend,slow,sign,mounted,load,heading,0);
    }
    static DeadReckoning.Prediction arc(boolean descend,boolean slow,int sign,boolean mounted,boolean load,boolean heading,
                                       int accelerationFrames) {
        DeadReckoning dr=seed(descend,slow);
        dr.setFixedMount(mounted);
        double angle=0;
        for (int i=1;i<=1800;i++) {
            long t=T+i*S/10;
            boolean bank=i>1000 && i<=1200;
            double rate=bank?sign*Math.toRadians(2.4):0;
            double tilt=Math.atan(95*rate/G);
            double yaw=rate*Math.cos(tilt), horizontal=rate*Math.sin(tilt);
            angle+=yaw*.1;
            float c=(float)Math.cos(angle),s=(float)Math.sin(angle);
            float[] pose={c,s,0,-s,c,0,0,0,1};
            double along=i>400 && i<=400+accelerationFrames?1:0;
            check(dr.acceleration(t,0,along,along,Math.abs(rate),null,yaw,horizontal*c,-horizontal*s,
                    false,heading?pose:null,load?G/Math.cos(tilt):Double.NaN,t),"valid IMU");
        }
        return dr.estimate(T+180*S);
    }
    private static double coast(int seconds) {
        DeadReckoning dr=seed(true,true);
        for (int i=1;i<=seconds*10;i++) {
            long t=T+i*S/10;
            check(dr.acceleration(t,0,0,t),"coast sample");
        }
        return dr.estimate(T+seconds*S).speedMetersPerSecond;
    }

    private static void turn(ApproachMotion motion,long end,int frames,boolean level) {
        double omega=Math.toRadians(level?7:2.4);
        double tilt=level?0:Math.atan(95*omega/G);
        double yaw=omega*Math.cos(tilt);
        for (int i=0;i<=frames;i++) {
            float c=(float)Math.cos(yaw*i/10),s=(float)Math.sin(yaw*i/10);
            float[] pose={c,s,0,-s,c,0,0,0,1};
            double force=level?G+(i%2==0?.16:-.16):G/Math.cos(tilt);
            motion.observe(end-(frames-i)*S/10,force,yaw,level?.01:omega*Math.sin(tilt),0,pose,false);
        }
    }

    private static void flatTurnExpiry() {
        ApproachMotion motion=new ApproachMotion();
        motion.reset(true,T,180);
        turn(motion,T+100*S,100,false);
        turn(motion,T+160*S,100,false);
        long end=T+210*S;
        turn(motion,end,60,true);
        check(motion.correction(end,50,.1,0)>0,"confirmed level turn constrains speed");
        long later=end+31*S;
        turn(motion,later,40,true);
        check(motion.correction(later,50,.1,0)==0,"unconfirmed turn cannot renew expired speed bound");
    }

    private static void interruptedAcceleration() {
        ApproachMotion motion=new ApproachMotion();
        motion.reset(true,T,180);
        turn(motion,T+100*S,100,false);
        float[] pose={1,0,0,0,1,0,0,0,1};
        for (int i=1;i<=25;i++) {
            long t=T+100*S+i*S/10;
            double spin=i==13?Math.toRadians(30):0;
            motion.observe(t,G,spin,0,0,pose,false);
            double delta=motion.correction(t,130,.1,i==13?0:1);
            check(delta==0,"no speed correction during acceleration or fast rotation");
        }
        check(motion.correction(T+103*S,130,.1,0)>0,"rotation separates two short acceleration impulses");
    }

    // Isolate the approach aid from the general turn detector. In one case
    // the entry was missed; in the other, the velocity already followed it.
    private static void entryAngle(int sign,boolean observed,int hz) {
        ApproachMotion motion=new ApproachMotion();
        motion.reset(true,T,180);
        double omega=sign*Math.toRadians(2.4),tilt=Math.atan(95*omega/G);
        double yaw=omega*Math.cos(tilt),dt=1.0/hz,total=0;
        for (int i=0;i<=20*hz;i++) {
            long t=T+100*S+i*S/hz;
            float c=(float)Math.cos(yaw*i*dt),s=(float)Math.sin(yaw*i*dt);
            float[] pose={c,s,0,-s,c,0,0,0,1};
            motion.observe(t,G/Math.cos(tilt),yaw,omega*Math.sin(tilt),0,pose,false);
            double rate=motion.rate(t,95,0);
            check(Math.abs(rate)<=Math.toRadians(3.5),"bank rate cap");
            if (i==0) continue;
            if (observed && rate==0) rate=omega;
            total+=rate*dt;
            motion.applied(rate*dt,dt);
        }
        double error=Math.abs(Math.toDegrees(total)-sign*48);
        check(error<.6,"recover only missing turn entry including confirmation time: "+error);
    }

    private static void interruptedBank() {
        ApproachMotion motion=new ApproachMotion();
        motion.reset(true,T,180);
        long end=T+100*S;
        turn(motion,end,60,false);
        check(motion.rate(end,95,0)>Math.toRadians(2.4),"unpaid entry");
        check(motion.rate(end,95,-.5)==0,"entry cannot bypass lateral opposition");
        float[] pose={1,0,0,0,1,0,0,0,1};
        for (int i=1;i<=40;i++) {
            long t=end+i*S/10;
            motion.observe(t,G,0,0,0,pose,i==1);
            check(motion.rate(t,95,0)==0,"no carry into handling or straight flight");
        }
    }

    public static void main(String[] args) {
        interruptedBank();
        for (int hz:new int[]{10,20}) for (int sign:new int[]{-1,1}) {
            entryAngle(sign,false,hz);
            entryAngle(sign,true,hz);
        }
        interruptedAcceleration();
        flatTurnExpiry();
        check(coast(180)>160,"do not stack short and extended descent losses");
        double extended=coast(600);
        check(extended>=131.9 && extended<140,"bound the long descent by observed speed loss");
        check(Math.abs(coast(720)-extended)<.01,"no continued braking after timeout");
        for(int sign:new int[]{-1,1}) {
            DeadReckoning.Prediction p=arc(true,true,sign,true,true,true);
            check(Math.abs(p.speedMetersPerSecond-95)<10,"steady turn must constrain speed");
            check(Math.abs(Math.IEEEremainder(p.bearingDegrees-sign*48,360))<7,"turn direction and angle");
        }
        check(arc(false,true,1,true,true,true).speedMetersPerSecond>150,"no approach without descent");
        check(arc(true,false,1,true,true,true).speedMetersPerSecond>170,"steady speed must not arm");
        check(arc(true,true,1,false,true,true).speedMetersPerSecond>170,"mount disabled");
        check(arc(true,true,1,true,false,true).speedMetersPerSecond>120,"no turn speed from gyro alone");
        check(arc(true,true,1,true,true,false).speedMetersPerSecond>120,"no attitude confirmation");
        check(arc(true,true,1,true,true,true,50).speedMetersPerSecond>150,
                "sustained acceleration before the first bank must cancel the descent constraint");
        check(arc(true,true,1,true,true,true,1).speedMetersPerSecond<105,
                "a single acceleration spike must not cancel the approach");
        System.out.println("Approach motion checks passed");
    }
}

package org.locationbridge.source;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public final class NmeaMotionTest {
    private static final long START_UTC=Instant.parse("2026-01-02T23:59:57Z").toEpochMilli();
    private static final long START_NS=100_000_000_000L;
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HHmmss.SSS").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("ddMMyy").withZone(ZoneOffset.UTC);
    private static final double M_PER_DEGREE=6_371_000*Math.PI/180;
    private static int checks;

    private static void check(boolean value,String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static String framed(String body) {
        int sum=0;
        for (int i=0;i<body.length();i++) sum^=body.charAt(i);
        return "$"+body+"*"+String.format(Locale.ROOT,"%02X",sum)+"\r\n";
    }

    private static String position(double distance,boolean longitude) {
        double angle=Math.abs(distance/M_PER_DEGREE);
        int deg=(int)angle;
        double minutes=(angle-deg)*60;
        String format=longitude?"%03d%010.7f,%s":"%02d%010.7f,%s";
        String direction=longitude ? (distance<0?"W":"E") : (distance<0?"S":"N");
        return String.format(Locale.ROOT,format,deg,minutes,direction);
    }

    private static String rmc(long utc,double e,double n,double speed,double course,String suffix) {
        return "GNRMC,"+CLOCK.format(Instant.ofEpochMilli(utc))+",A,"+position(n,false)+","
               +position(e,true)+","+String.format(Locale.ROOT,"%.4f,%.4f",speed*3600/1852,course)
               +","+DATE.format(Instant.ofEpochMilli(utc))+",,"+suffix;
    }

    private static String gga(long utc,double e,double n,int quality) {
        return "GPGGA,"+CLOCK.format(Instant.ofEpochMilli(utc))+","+position(n,false)+","
               +position(e,true)+","+quality+",10,0.9,10.0,M,-2.0,M,,";
    }

    private static NmeaMotionConfirm.Velocity send(NmeaMotionConfirm target,String body,long fixUtc,long receiptDelayMs,
                                                    long processDelayMs) {
        long receipt=START_NS+(fixUtc-START_UTC+receiptDelayMs)*1_000_000L;
        return target.offer(framed(body),fixUtc,receipt,receipt+processDelayMs*1_000_000L,fixUtc+receiptDelayMs);
    }

    private static NmeaMotionConfirm.Velocity measuredPair(NmeaMotionConfirm target,long fixUtc,double e,double n,
                                                           double speed,double course,boolean ggaFirst) {
        String a=rmc(fixUtc,e,n,speed,course,",A,V");
        String b=gga(fixUtc,e,n,1);
        check(send(target,ggaFirst?b:a,fixUtc,40,3)==null,"An incomplete epoch cannot emit.");
        return send(target,ggaFirst?a:b,fixUtc,60,4);
    }

    private static void strictParser() {
        String body=rmc(START_UTC,0,0,64,359.8,",A,V");
        String gga=gga(START_UTC,0,0,1);
        check(NmeaMotionSentence.parse(framed(body),START_UTC)!=null,"NMEA 4 nav-status V does not invalidate status A.");
        check(NmeaMotionSentence.parse(framed(body.replace(",A,V",",D,S")),START_UTC)!=null,"Differential measured fix.");
        check(NmeaMotionSentence.parse(framed(body.replace(",A,V","")),START_UTC)!=null,"Legacy no mode is allowed with GGA.");
        check(NmeaMotionSentence.parse(framed(gga),START_UTC)!=null,"A quality GGA can be read.");
        for (String bad : new String[]{
                body.replace(",A,",",V,"), body.replace(",A,V",",E,V"),body.replace(",A,V",",M,V"),
                body.replace(",A,V",",S,V"),body.replace(",A,V",",N,V"),body.replace(",A,V",",R,U"),
                body.replace("0000.0000000","0060.0000000"),body.replace("359.8000","360.0000"),
                body.replace("359.8000","NaN"),body.replace("359.8000","2e2"),
                body.replace("235957.000","235960.000"),body.replace("020126","310226"),
                body.replace("0000.0000000,N","9100.0000000,N"),
                gga(START_UTC,0,0,0),gga(START_UTC,0,0,6),gga(START_UTC,0,0,7),gga(START_UTC,0,0,8),
                gga.replace(",10,0.9,",",03,0.9,"),gga.replace(",10,0.9,",",10,6.8,")})
            check(NmeaMotionSentence.parse(framed(bad),START_UTC)==null,"Invalid navigation data must fail closed.");
        check(NmeaMotionSentence.parse(framed(body).replace("359.8000","350.8000"),START_UTC)==null,
                "The checksum must cover payload bytes.");
        check(NmeaMotionSentence.parse("$"+body,START_UTC)==null,"Missing checksum.");
        check(NmeaMotionSentence.parse(framed(body)+framed(gga),START_UTC)==null,"Do not join lines.");
        check(NmeaMotionSentence.parse(framed(body.replace(",N,",",N\t,")),START_UTC)==null,"Control bytes invalid.");
        check(NmeaMotionSentence.parse(framed(body),0)==null,"Require a chipset epoch.");
        check(NmeaMotionSentence.parse(framed(gga(START_UTC+3000,0,0,1)),START_UTC+2999).utcMillis==START_UTC+3000,
                "Resolve GGA across midnight with chipset date.");
    }

    static NmeaMotionConfirm.Velocity[] turningBrakeAndMidnight() {
        NmeaMotionConfirm.Velocity[] accepted=new NmeaMotionConfirm.Velocity[5];
        NmeaMotionConfirm parser=new NmeaMotionConfirm();
        double e=0,n=0,previousE=0,previousN=0;
        for (int i=0;i<7;i++) {
            long t=START_UTC+i*1000;
            double speed=94-2.5*i,course=(357+2*i)%360;
            double ve=speed*Math.sin(Math.toRadians(course)),vn=speed*Math.cos(Math.toRadians(course));
            if (i>0) { e+=(ve+previousE)*.5; n+=(vn+previousN)*.5; }
            NmeaMotionConfirm.Velocity v=measuredPair(parser,t,e,n,speed,course,i%2==0);
            if (i<2) check(v==null,"Only confirmed epochs may emit.");
            else {
                check(v!=null,"A measured brake and turn must continue across midnight.");
                accepted[i-2]=v;
                check(Math.abs(v.eastMetersPerSecond-ve)<.002 && Math.abs(v.northMetersPerSecond-vn)<.002,
                        "Return the true-course velocity components.");
                long expected=START_NS+(t-START_UTC)*1_000_000L;
                check(v.measuredNanos==expected && v.fresh(expected+500_000_000L)
                        && !v.fresh(expected+500_000_001L) && !v.fresh(expected-1),"Use measurement age, not receipt age.");
            }
            previousE=ve; previousN=vn;
        }
        return accepted;
    }

    static NmeaMotionConfirm.Velocity[] slowingThroughTaxi() {
        NmeaMotionConfirm.Velocity[] accepted=new NmeaMotionConfirm.Velocity[13];
        NmeaMotionConfirm parser=new NmeaMotionConfirm();
        for(int i=0;i<15;i++) {
            long utc=START_UTC+i*1000;
            double speed=60-4*i;
            NmeaMotionConfirm.Velocity v=measuredPair(parser,utc,60*i-2*i*i,0,speed,90,false);
            if (i>=2) {
                check(v!=null,"continued slowdown should have usable measurements");
                accepted[i-2]=v;
            }
        }
        return accepted;
    }

    private static void duplicateAndVeto() {
        NmeaMotionConfirm gate=new NmeaMotionConfirm();
        long a=START_UTC,b=a+1000,c=b+1000,d=c+1000,e=d+1000,f=e+1000;
        check(measuredPair(gate,a,0,0,70,0,true)==null,"First distinct epoch.");
        for (int i=0;i<3;i++) {
            check(send(gate,rmc(a,0,0,70,0,",A,V"),a,80+2*i,1)==null,"Duplicate RMC must not count.");
            check(send(gate,gga(a,0,0,1),a,81+2*i,1)==null,"Duplicate GGA must not count.");
        }
        check(measuredPair(gate,b,0,70,70,0,false)==null,"Second distinct epoch.");
        check(measuredPair(gate,c,0,140,70,0,true)!=null,"Third distinct epoch.");
        long revision=gate.confirmationRevision();
        check(send(gate,rmc(d,0,210,70,0,",E,V"),d,30,1)==null,"Estimated receiver mode rejected.");
        check(gate.confirmationRevision()>revision,"Consumer must discard its pending sample after invalidation.");
        check(measuredPair(gate,d,0,210,70,0,true)==null,"Must rebuild after invalid mode.");
        check(measuredPair(gate,e,0,280,70,0,true)==null,"Need two observations after invalid mode.");
        check(measuredPair(gate,f,0,350,70,0,true)!=null,"Can reacquire valid stream.");
        gate.reset();
        check(measuredPair(gate,f,0,350,70,0,true)==null,"Reset must not make a recent epoch reusable.");
    }

    static NmeaMotionConfirm.Velocity nextEastbound(double speed) {
        NmeaMotionConfirm confirm=new NmeaMotionConfirm();
        measuredPair(confirm,START_UTC,0,0,speed,90,true);
        measuredPair(confirm,START_UTC+1000,speed,0,speed,90,false);
        measuredPair(confirm,START_UTC+2000,2*speed,0,speed,90,true);
        return measuredPair(confirm,START_UTC+2200,2.2*speed,0,speed,90,false);
    }

    static NmeaMotionConfirm.Velocity confirmedEastboundSpeed(double speed) {
        NmeaMotionConfirm confirm=new NmeaMotionConfirm();
        measuredPair(confirm,START_UTC,0,0,speed,90,true);
        measuredPair(confirm,START_UTC+1000,speed,0,speed,90,false);
        return measuredPair(confirm,START_UTC+2000,2*speed,0,speed,90,true);
    }

    private static void timeAndDisplacementFailures() {
        NmeaMotionConfirm gate=new NmeaMotionConfirm();
        long t=START_UTC;
        check(send(gate,rmc(t,0,0,70,0,",A,V"),t,700,0)==null,"An old measurement cannot look newly received.");
        check(send(gate,gga(t,0,0,1),t,40,300)==null,"Overdue callback rejected.");
        long receipt=START_NS+50_000_000L;
        check(gate.offer(framed(rmc(t,0,0,70,0,",A,V")),t+1000,receipt,receipt,t+50)==null,
                "Chipset-reported epoch must match the sentence.");
        check(gate.offer(framed(gga(t,0,0,1)),t,receipt,receipt,t-100)==null,"Future measurement rejected.");
        check(send(gate,rmc(t,0,0,70,0,",A,V"),t,50,0)==null,"Start incomplete run.");
        check(send(gate,gga(t,0,60,1),t,60,0)==null,"Same UTC is insufficient when position contradicts.");
        check(measuredPair(gate,t+1000,0,70,70,0,true)==null,"Position mismatch cannot start a run.");
        check(measuredPair(gate,t+2000,0,140,70,0,false)==null,"Second after position mismatch.");
        check(measuredPair(gate,t+3000,0,140,70,0,false)==null,"Frozen position contradicts measured motion.");
        check(measuredPair(gate,t+4000,0,210,70,0,true)==null,"No pass after frozen position.");
        check(measuredPair(gate,t+5000,0,850,70,0,false)==null,"Position jump does not confirm a velocity.");
        check(measuredPair(gate,t+6000,0,920,70,0,true)==null,"Reconfirm after position jump.");
        check(measuredPair(gate,t+7000,0,990,70,0,false)!=null,"Recover after a physically coherent run.");
        check(measuredPair(gate,t+9000,0,1130,70,0,false)==null,"A long gap abandons confirmation.");
        check(measuredPair(gate,t+10000,0,1200,70,0,false)==null,"Reacquisition must reconfirm.");
        check(measuredPair(gate,t+11000,0,1270,70,0,false)!=null,"Reconnect with observed continuity.");
        long revision=gate.confirmationRevision();
        long next=t+12000, when=START_NS+12_070_000_000L;
        check(gate.offer(framed(rmc(next,0,1340,70,0,",A,V")),next,when,when,next+400)==null,
                "Clock jump rejects current sample.");
        check(gate.confirmationRevision()>revision,"Clock discontinuity clears confirmation.");
    }

    private static void providerConflict() {
        NmeaMotionConfirm gate=new NmeaMotionConfirm();
        for(int i=0;i<3;i++) measuredPair(gate,START_UTC+1000*i,80*i,0,80,90,true);
        gate.discardThrough(START_NS+3_050_000_000L);
        check(measuredPair(gate,START_UTC+3000,240,0,80,90,true)==null,
                "queued sentence predating a GPS conflict remains excluded");
        for (int i=4;i<=6;i++) {
            NmeaMotionConfirm.Velocity v=measuredPair(gate,START_UTC+1000*i,80*i,0,80,90,true);
            check((v!=null)==(i==6),"a conflict requires a full new confirmation sequence");
        }
    }

    public static void main(String[] args) {
        providerConflict();
        strictParser();
        turningBrakeAndMidnight();
        duplicateAndVeto();
        timeAndDisplacementFailures();
        System.out.println("Passed "+checks+" NMEA parser and confirmation assertions.");
    }
}

package org.locationbridge.source;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.regex.Pattern;

/** Parse one checksummed GNSS sentence. Coordinates remain internal to motion confirmation. */
final class NmeaMotionSentence {
    enum Kind { RMC, GGA }
    private static final long DAY_MILLIS = 86_400_000L;
    static final long MIN_UTC_MILLIS = 946_684_800_000L; // 2000-01-01
    static final long MAX_UTC_MILLIS = 7_258_118_400_000L; // 2200-01-01
    private static final Pattern DECIMAL = Pattern.compile("[0-9]{1,10}(?:\\.[0-9]{1,8})?");
    private static final Pattern SIGNED = Pattern.compile("-?[0-9]{1,10}(?:\\.[0-9]{1,8})?");
    private static final Pattern TIME = Pattern.compile("[0-9]{6}(?:\\.[0-9]{1,6})?");
    private static final Pattern DATE = Pattern.compile("[0-9]{6}");
    private static final Pattern LATITUDE = Pattern.compile("[0-9]{4}(?:\\.[0-9]{1,8})?");
    private static final Pattern LONGITUDE = Pattern.compile("[0-9]{5}(?:\\.[0-9]{1,8})?");
    private static final Pattern SATELLITES = Pattern.compile("[0-9]{1,2}");
    private static final double KNOT_TO_METERS_PER_SECOND = 1852.0 / 3600;

    final Kind kind;
    final long utcMillis;
    final double latitude, longitude, speed, trueCourse;

    private NmeaMotionSentence(Kind kind,long utcMillis,double latitude,double longitude,
                               double speed,double trueCourse) {
        this.kind=kind;
        this.utcMillis=utcMillis;
        this.latitude=latitude;
        this.longitude=longitude;
        this.speed=speed;
        this.trueCourse=trueCourse;
    }

    static Kind kindOf(String raw) {
        if (raw==null) return null;
        if (raw.startsWith("$GPRMC,") || raw.startsWith("$GNRMC,")) return Kind.RMC;
        if (raw.startsWith("$GPGGA,") || raw.startsWith("$GNGGA,")) return Kind.GGA;
        return null;
    }

    static boolean validEpoch(long utcMillis) {
        return utcMillis>=MIN_UTC_MILLIS && utcMillis<MAX_UTC_MILLIS;
    }

    static NmeaMotionSentence parse(String raw,long chipsetUtcMillis) {
        Kind kind=kindOf(raw);
        if (kind==null || raw.length()>160 || !validEpoch(chipsetUtcMillis)) return null;
        int end=raw.length();
        if (raw.charAt(end-1)=='\n') end--;
        if (end>0 && raw.charAt(end-1)=='\r') end--;
        int star=end-3;
        if (star<=7 || raw.charAt(star)!='*') return null;
        int hi=hex(raw.charAt(star+1)),lo=hex(raw.charAt(star+2));
        if (hi<0 || lo<0) return null;
        int sum=0;
        for (int i=1;i<star;i++) {
            char ch=raw.charAt(i);
            if (ch<0x20 || ch>0x7e || ch=='$' || ch=='*') return null;
            sum^=ch;
        }
        if (sum!=((hi<<4)|lo)) return null;
        String[] fields=raw.substring(1,star).split(",",-1);
        if (kind==Kind.RMC && (fields.length<12 || fields.length>14)
                || kind==Kind.GGA && fields.length!=15) return null;
        long time=timeOfDay(fields[1]);
        if (time<0) return null;
        return kind==Kind.RMC ? rmc(fields,time,chipsetUtcMillis) : gga(fields,time,chipsetUtcMillis);
    }

    private static NmeaMotionSentence rmc(String[] f,long time,long chipsetUtcMillis) {
        if (!"A".equals(f[2]) || !magneticVariationValid(f[10],f[11])) return null;
        if (f.length>=13 && !f[12].isEmpty() && !oneOf(f[12],"ADFR")) return null;
        // Optional NMEA 4.10 nav-status V can mean "not provided" even on a valid
        // measured fix. The separate RMC status must have been A.
        if (f.length==14 && !f[13].isEmpty() && !oneOf(f[13],"SV")) return null;
        double lat=coordinate(f[3],f[4],true), lon=coordinate(f[5],f[6],false);
        double speed=decimal(f[7])*KNOT_TO_METERS_PER_SECOND;
        double course=decimal(f[8]);
        if (!Double.isFinite(lat) || !Double.isFinite(lon) || !(speed>=2.5 && speed<=450)
                || !(course>=0 && course<360)) return null;
        if (!DATE.matcher(f[9]).matches()) return null;
        try {
            int chipYear=Instant.ofEpochMilli(chipsetUtcMillis).atOffset(ZoneOffset.UTC).getYear();
            int year=(chipYear/100)*100+Integer.parseInt(f[9].substring(4));
            if (year-chipYear>50) year-=100;
            if (chipYear-year>50) year+=100;
            LocalDate date=LocalDate.of(year,Integer.parseInt(f[9].substring(2,4)),
                    Integer.parseInt(f[9].substring(0,2)));
            long utc=date.toEpochDay()*DAY_MILLIS+time;
            if (!validEpoch(utc)) return null;
            return new NmeaMotionSentence(Kind.RMC,utc,lat,lon,speed,course);
        } catch (DateTimeException ex) {
            return null;
        }
    }

    private static NmeaMotionSentence gga(String[] f,long time,long chipsetUtcMillis) {
        if (!oneOf(f[6],"1245") || !SATELLITES.matcher(f[7]).matches()) return null;
        int satellites=Integer.parseInt(f[7]);
        double hdop=decimal(f[8]);
        if (satellites<4 || !(hdop>0 && hdop<=4)
                || !heightValid(f[9],f[10]) || !heightValid(f[11],f[12])) return null;
        double lat=coordinate(f[2],f[3],true), lon=coordinate(f[4],f[5],false);
        if (!Double.isFinite(lat) || !Double.isFinite(lon)) return null;
        long day=Math.floorDiv(chipsetUtcMillis,DAY_MILLIS)*DAY_MILLIS;
        long utc=day+time;
        if (utc-chipsetUtcMillis>DAY_MILLIS/2) utc-=DAY_MILLIS;
        else if (chipsetUtcMillis-utc>DAY_MILLIS/2) utc+=DAY_MILLIS;
        return validEpoch(utc) ? new NmeaMotionSentence(Kind.GGA,utc,lat,lon,Double.NaN,Double.NaN) : null;
    }

    private static long timeOfDay(String value) {
        if (!TIME.matcher(value).matches()) return -1;
        int hh=Integer.parseInt(value.substring(0,2)),mm=Integer.parseInt(value.substring(2,4));
        int ss=Integer.parseInt(value.substring(4,6));
        if (hh>23 || mm>59 || ss>59) return -1;
        int fraction=0;
        for (int i=7;i<10;i++) fraction=10*fraction+(i<value.length()?value.charAt(i)-'0':0);
        return ((hh*60L+mm)*60+ss)*1000+fraction;
    }

    private static double coordinate(String value,String direction,boolean latitude) {
        Pattern shape=latitude?LATITUDE:LONGITUDE;
        if (!shape.matcher(value).matches() || !oneOf(direction,latitude?"NS":"EW")) return Double.NaN;
        int degreeDigits=latitude?2:3;
        int degrees=Integer.parseInt(value.substring(0,degreeDigits));
        double minutes=Double.parseDouble(value.substring(degreeDigits));
        double limit=latitude?90:180;
        if (minutes>=60 || degrees>limit || degrees==limit && minutes!=0) return Double.NaN;
        double angle=degrees+minutes/60;
        return direction.equals("S") || direction.equals("W") ? -angle : angle;
    }

    private static boolean magneticVariationValid(String value,String direction) {
        if (value.isEmpty()) return direction.isEmpty();
        double variation=decimal(value);
        return variation>=0 && variation<=180 && oneOf(direction,"EW");
    }

    private static boolean heightValid(String value,String unit) {
        if (value.isEmpty()) return unit.isEmpty() || unit.equals("M");
        return unit.equals("M") && SIGNED.matcher(value).matches() && Math.abs(Double.parseDouble(value))<=100_000;
    }

    private static boolean oneOf(String value,String allowed) {
        return value.length()==1 && allowed.indexOf(value.charAt(0))>=0;
    }

    private static double decimal(String value) {
        return DECIMAL.matcher(value).matches() ? Double.parseDouble(value) : Double.NaN;
    }

    private static int hex(char ch) {
        if (ch>='0' && ch<='9') return ch-'0';
        if (ch>='A' && ch<='F') return ch-'A'+10;
        if (ch>='a' && ch<='f') return ch-'a'+10;
        return -1;
    }
}

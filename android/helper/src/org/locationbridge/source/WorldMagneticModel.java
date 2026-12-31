package org.locationbridge.source;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/** Degree-12 WMM2025. Geodetic WGS84 input, east-positive declination. */
final class WorldMagneticModel {
    static final class Field {
        final double declination,horizontal;
        Field(double north,double east) {
            declination=Math.toDegrees(Math.atan2(east,north));
            horizontal=Math.hypot(east,north);
        }
    }

    static double year(long utcMillis) {
        ZonedDateTime time=Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC);
        return time.getYear()+(time.getDayOfYear()-1+time.toLocalTime().toNanoOfDay()/86_400_000_000_000.0)
                /time.toLocalDate().lengthOfYear();
    }

    static Field field(double latitude,double longitude,double altitudeMeters,double year) {
        if (!(year>=2025 && year<2030 && Math.abs(latitude)<90 && Math.abs(longitude)<=180
                && altitudeMeters>=-1000 && altitudeMeters<=850000)) return null;
        double lat=Math.toRadians(latitude), lon=Math.toRadians(longitude), h=altitudeMeters/1000;
        double sin=Math.sin(lat),cos=Math.cos(lat),e2=6.6943799901413165e-3;
        double radius=6378.137/Math.sqrt(1-e2*sin*sin);
        double x=(radius+h)*cos,z=(radius*(1-e2)+h)*sin;
        double r=Math.hypot(x,z), tilt=lat-Math.atan2(z,x);
        double s=x/r,c=z/r,ratio=6371.2/r, radial=ratio*ratio;
        double[] p=new double[91],dp=new double[91],cm=new double[13],sm=new double[13];
        p[0]=cm[0]=1;
        double north=0,east=0,down=0,scale0=1,dt=year-2025;
        int index=0;
        for (int n=1;n<=12;n++) {
            cm[n]=Math.cos(n*lon);
            sm[n]=Math.sin(n*lon);
            radial*=ratio;
            scale0*=(2.0*n-1)/n;
            double scale=scale0;
            for (int m=0;m<=n;m++) {
                // Associated Legendre terms and colatitude derivatives, in triangular order.
                int i=++index, prev=i-n;
                if (n==m) {
                    p[i]=s*p[prev-1];
                    dp[i]=c*p[prev-1]+s*dp[prev-1];
                } else {
                    p[i]=c*p[prev];
                    dp[i]=c*dp[prev]-s*p[prev];
                    if (m<=n-2) {
                        double k=((n-1)*(n-1)-m*m)/(double)((2*n-1)*(2*n-3));
                        p[i]-=k*p[prev-n+1];
                        dp[i]-=k*dp[prev-n+1];
                    }
                }
                if (m>0) scale*=Math.sqrt((n-m+1.0)*(m==1?2:1)/(n+m));
                int j=(i-1)*4;
                double g=TERMS[j]+dt*TERMS[j+2], b=TERMS[j+1]+dt*TERMS[j+3];
                double w=radial*scale, field=w*(g*cm[m]+b*sm[m]);
                north+=field*dp[i];
                east+=w*m*(g*sm[m]-b*cm[m])*p[i]/s;
                down-=(n+1)*field*p[i];
            }
        }
        return new Field(north*Math.cos(tilt)+down*Math.sin(tilt),east);
    }

    // NOAA NCEI / British Geological Survey, WMM2025.COF, 2024-11-13.
    // Schmidt quasi-normalized g, h, dg/dt, dh/dt in nT and nT/year.
    private static final double[] TERMS={
        -29351.8, 0.0, 12.0, 0.0,  // 1, 0
        -1410.8, 4545.4, 9.7, -21.5,  // 1, 1
        -2556.6, 0.0, -11.6, 0.0,  // 2, 0
        2951.1, -3133.6, -5.2, -27.7,  // 2, 1
        1649.3, -815.1, -8.0, -12.1,  // 2, 2
        1361.0, 0.0, -1.3, 0.0,  // 3, 0
        -2404.1, -56.6, -4.2, 4.0,  // 3, 1
        1243.8, 237.5, 0.4, -0.3,  // 3, 2
        453.6, -549.5, -15.6, -4.1,  // 3, 3
        895.0, 0.0, -1.6, 0.0,  // 4, 0
        799.5, 278.6, -2.4, -1.1,  // 4, 1
        55.7, -133.9, -6.0, 4.1,  // 4, 2
        -281.1, 212.0, 5.6, 1.6,  // 4, 3
        12.1, -375.6, -7.0, -4.4,  // 4, 4
        -233.2, 0.0, 0.6, 0.0,  // 5, 0
        368.9, 45.4, 1.4, -0.5,  // 5, 1
        187.2, 220.2, 0.0, 2.2,  // 5, 2
        -138.7, -122.9, 0.6, 0.4,  // 5, 3
        -142.0, 43.0, 2.2, 1.7,  // 5, 4
        20.9, 106.1, 0.9, 1.9,  // 5, 5
        64.4, 0.0, -0.2, 0.0,  // 6, 0
        63.8, -18.4, -0.4, 0.3,  // 6, 1
        76.9, 16.8, 0.9, -1.6,  // 6, 2
        -115.7, 48.8, 1.2, -0.4,  // 6, 3
        -40.9, -59.8, -0.9, 0.9,  // 6, 4
        14.9, 10.9, 0.3, 0.7,  // 6, 5
        -60.7, 72.7, 0.9, 0.9,  // 6, 6
        79.5, 0.0, -0.0, 0.0,  // 7, 0
        -77.0, -48.9, -0.1, 0.6,  // 7, 1
        -8.8, -14.4, -0.1, 0.5,  // 7, 2
        59.3, -1.0, 0.5, -0.8,  // 7, 3
        15.8, 23.4, -0.1, 0.0,  // 7, 4
        2.5, -7.4, -0.8, -1.0,  // 7, 5
        -11.1, -25.1, -0.8, 0.6,  // 7, 6
        14.2, -2.3, 0.8, -0.2,  // 7, 7
        23.2, 0.0, -0.1, 0.0,  // 8, 0
        10.8, 7.1, 0.2, -0.2,  // 8, 1
        -17.5, -12.6, 0.0, 0.5,  // 8, 2
        2.0, 11.4, 0.5, -0.4,  // 8, 3
        -21.7, -9.7, -0.1, 0.4,  // 8, 4
        16.9, 12.7, 0.3, -0.5,  // 8, 5
        15.0, 0.7, 0.2, -0.6,  // 8, 6
        -16.8, -5.2, -0.0, 0.3,  // 8, 7
        0.9, 3.9, 0.2, 0.2,  // 8, 8
        4.6, 0.0, -0.0, 0.0,  // 9, 0
        7.8, -24.8, -0.1, -0.3,  // 9, 1
        3.0, 12.2, 0.1, 0.3,  // 9, 2
        -0.2, 8.3, 0.3, -0.3,  // 9, 3
        -2.5, -3.3, -0.3, 0.3,  // 9, 4
        -13.1, -5.2, 0.0, 0.2,  // 9, 5
        2.4, 7.2, 0.3, -0.1,  // 9, 6
        8.6, -0.6, -0.1, -0.2,  // 9, 7
        -8.7, 0.8, 0.1, 0.4,  // 9, 8
        -12.9, 10.0, -0.1, 0.1,  // 9, 9
        -1.3, 0.0, 0.1, 0.0,  // 10, 0
        -6.4, 3.3, 0.0, 0.0,  // 10, 1
        0.2, 0.0, 0.1, -0.0,  // 10, 2
        2.0, 2.4, 0.1, -0.2,  // 10, 3
        -1.0, 5.3, -0.0, 0.1,  // 10, 4
        -0.6, -9.1, -0.3, -0.1,  // 10, 5
        -0.9, 0.4, 0.0, 0.1,  // 10, 6
        1.5, -4.2, -0.1, 0.0,  // 10, 7
        0.9, -3.8, -0.1, -0.1,  // 10, 8
        -2.7, 0.9, -0.0, 0.2,  // 10, 9
        -3.9, -9.1, -0.0, -0.0,  // 10, 10
        2.9, 0.0, 0.0, 0.0,  // 11, 0
        -1.5, 0.0, -0.0, -0.0,  // 11, 1
        -2.5, 2.9, 0.0, 0.1,  // 11, 2
        2.4, -0.6, 0.0, -0.0,  // 11, 3
        -0.6, 0.2, 0.0, 0.1,  // 11, 4
        -0.1, 0.5, -0.1, -0.0,  // 11, 5
        -0.6, -0.3, 0.0, -0.0,  // 11, 6
        -0.1, -1.2, -0.0, 0.1,  // 11, 7
        1.1, -1.7, -0.1, -0.0,  // 11, 8
        -1.0, -2.9, -0.1, 0.0,  // 11, 9
        -0.2, -1.8, -0.1, 0.0,  // 11, 10
        2.6, -2.3, -0.1, 0.0,  // 11, 11
        -2.0, 0.0, 0.0, 0.0,  // 12, 0
        -0.2, -1.3, 0.0, -0.0,  // 12, 1
        0.3, 0.7, -0.0, 0.0,  // 12, 2
        1.2, 1.0, -0.0, -0.1,  // 12, 3
        -1.3, -1.4, -0.0, 0.1,  // 12, 4
        0.6, -0.0, -0.0, -0.0,  // 12, 5
        0.6, 0.6, 0.1, -0.0,  // 12, 6
        0.5, -0.1, -0.0, -0.0,  // 12, 7
        -0.1, 0.8, 0.0, 0.0,  // 12, 8
        -0.4, 0.1, 0.0, -0.0,  // 12, 9
        -0.2, -1.0, -0.1, -0.0,  // 12, 10
        -1.3, 0.1, -0.0, 0.0,  // 12, 11
        -0.7, 0.2, -0.1, -0.1,  // 12, 12
    };
}

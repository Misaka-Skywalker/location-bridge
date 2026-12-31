package org.locationbridge.source;

import java.time.Instant;

public final class WorldMagneticModelTest {
    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }
    // NOAA NCEI WMM2025 reference vectors, degrees east and nT. Height is above the ellipsoid.
    private static void vector(double year,double lat,double lon,double height,double d,double h) {
        WorldMagneticModel.Field field=WorldMagneticModel.field(lat,lon,height,year);
        check(field!=null && Math.abs(field.declination-d)<=.0051,"declination for "+lat+", "+lon);
        check(Math.abs(field.horizontal-h)<.15,"horizontal field for "+lat+", "+lon);
    }
    public static void main(String[] args) {
        vector(2025,80,0,0,1.28,6523.2);
        vector(2025,0,120,0,-.16,39677.9);
        vector(2026,-57,3,74000,-22.51,14362.206593);
        vector(2026.5,29,66,19000,2.24,32749.959268);
        vector(2029.5,-18,138,77000,4.45,31847.600506);
        check(WorldMagneticModel.field(0,0,0,2031)==null,"expired coefficients");
        check(WorldMagneticModel.field(Double.NaN,0,0,2026)==null,"invalid coordinates");
        check(WorldMagneticModel.field(0,0,Double.NaN,2026)==null,"invalid height");
        check(WorldMagneticModel.field(89,-121,28000,2025).horizontal<2000,"low horizontal field");
        check(WorldMagneticModel.year(Instant.parse("2028-07-02T00:00:00Z").toEpochMilli())==2028.5,
                "leap year in UTC");
        System.out.println("WMM2025 tests passed");
    }
}

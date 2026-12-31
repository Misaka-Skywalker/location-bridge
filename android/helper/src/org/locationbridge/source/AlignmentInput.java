package org.locationbridge.source;

/** WGS84 signed decimal degrees, with the same latitude limit as the propagator. */
final class AlignmentInput {
    static final String INSTRUCTIONS="请静止 3 秒，核对或输入十进制度坐标，南纬和西经用负号。确认后以此位置重新对准，假定初始地速为零。误差可能迅速累积。";

    private static double coordinate(String text) {
        if (text==null) return Double.NaN;
        String value=text.trim().replace(',','.');
        if (!value.matches("[+-]?(?:[0-9]{1,3}(?:[.][0-9]{1,12})?|[.][0-9]{1,12})")) return Double.NaN;
        return Double.parseDouble(value);
    }

    static double[] parse(String latitude,String longitude) {
        double lat=coordinate(latitude),lon=coordinate(longitude);
        return Math.abs(lat)<=85 && Math.abs(lon)<=180 ? new double[]{lat,lon}:null;
    }
}

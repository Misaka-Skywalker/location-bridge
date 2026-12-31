package org.locationbridge.source;

import java.util.Locale;

/** Display-only conversions. No scratchpad input can enter a location sample. */
final class McduFormat {
    static final String NONE="---";
    static final int WIDTH=24;
    static String coordinate(double degrees,boolean latitude) {
        if(!Double.isFinite(degrees) || Math.abs(degrees)>(latitude?90:180)) return NONE;
        // Round before splitting degrees and minutes, including the 59.995' carry.
        int total=(int)Math.round(Math.abs(degrees)*6000);
        char hemi=latitude?(degrees<0?'S':'N'):(degrees<0?'W':'E');
        return String.format(Locale.ROOT,latitude?"%02d°%02d.%02d%c":"%03d°%02d.%02d%c",
                total/6000,total/100%60,total%100,hemi);
    }
    static boolean trackAvailable(double speed,boolean disputed) {
        return !disputed && Double.isFinite(speed) && speed>.2;
    }
    static String speed(double mps) {
        if(!Double.isFinite(mps) || mps<0) return NONE;
        return String.format(Locale.ROOT,"%.1fKT",mps*3600/1852);
    }
    static String age(long now,long then) {
        return then<=0 || now<then?NONE:DisplayUnits.duration((now-then)/1e9);
    }
    static String edit(String line,String key) {
        switch(key) {
            case "CLEAR":return "";
            case "CLR":return line.isEmpty()?"":line.substring(0,line.length()-1);
            case "+/−":
                if(line.endsWith("+")) return line.substring(0,line.length()-1)+"-";
                if(line.endsWith("-")) return line.substring(0,line.length()-1)+"+";
                key="+"; break;
            case "SP":key=" "; break;
            default:if(key.length()!=1) return line;
        }
        return line.length()<WIDTH?line+key:line;
    }
    private McduFormat() {}
}

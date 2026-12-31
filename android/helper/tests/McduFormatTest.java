package org.locationbridge.source;

public final class McduFormatTest {
    public static void main(String[] args) {
        check("48°51.40N",McduFormat.coordinate(48.85661,true));
        check("002°21.13E",McduFormat.coordinate(2.35223,false));
        check("90°00.00S",McduFormat.coordinate(-89.99999999,true));
        check("180°00.00W",McduFormat.coordinate(-180,false));
        check("---",McduFormat.coordinate(91,true));
        check("---",McduFormat.coordinate(Double.NaN,false));
        check("---",McduFormat.coordinate(Double.NEGATIVE_INFINITY,false));
        check("---",McduFormat.age(100,0));
        check("---",McduFormat.age(100,101));
        check("0.4 s",McduFormat.age(10_000_000_000L,9_600_000_000L));
        check("1.0KT",McduFormat.speed(1852/3600.0));
        if (McduFormat.trackAvailable(.001,false) || McduFormat.trackAvailable(.2,false)
                || McduFormat.trackAvailable(5,true) || McduFormat.trackAvailable(Double.NaN,false)
                || !McduFormat.trackAvailable(.35,false)) throw new AssertionError("stationary track flicker");
        check("---",McduFormat.speed(-1));
        check("---",McduFormat.speed(Double.NaN));

        String entry="";
        for(String key:new String[]{"A","SP","+/−","+/−","1","2",".","0","CLR","5"})
            entry=McduFormat.edit(entry,key);
        check("A -12.5",entry);
        check("",McduFormat.edit(entry,"CLEAR"));
        check("",McduFormat.edit("","CLR"));
        check("X",McduFormat.edit("X","CONNECT"));
        entry="012345678901234567890123";
        check(entry,McduFormat.edit(entry,"A"));
        check(entry,McduFormat.edit(entry,"SP"));
        check(entry,McduFormat.edit(entry,"+/−"));
        System.out.println("McduFormatTest passed");
    }

    private static void check(String expected,String actual) {
        if(!expected.equals(actual)) throw new AssertionError(actual+" != "+expected);
    }
}

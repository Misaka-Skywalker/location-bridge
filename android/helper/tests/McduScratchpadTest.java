package org.locationbridge.source;

public final class McduScratchpadTest {
    private static void expect(String text,String actual) {
        if (!text.equals(actual)) throw new AssertionError("Expected "+text+", got "+actual);
    }

    public static void main(String[] args) {
        McduScratchpad pad=new McduScratchpad();
        pad.update("WAITING FOR POSITION","",false);
        expect("WAITING FOR POSITION",pad.alert(false));
        pad.input("CLR",false);
        for (int i=0;i<50;i++) {
            pad.update("WAITING FOR POSITION","",false);
            expect("",pad.alert(false));
        }
        pad.update("","",false);
        pad.update("WAITING FOR POSITION","",false);
        expect("WAITING FOR POSITION",pad.alert(false));
        pad.input("A",false);
        pad.input("1",false);
        expect("",pad.alert(false));
        pad.update("CHECK TERMUX","first",true);
        expect("CHECK TERMUX",pad.alert(true));
        pad.input("CLR",false);
        expect("A1",pad.entry());
        expect("",pad.alert(false));
        pad.update("CHECK TERMUX","first",true);
        expect("",pad.alert(false));
        pad.input("CLR",false);
        expect("A",pad.entry());
        pad.update("CHECK TERMUX","second",true);
        expect("CHECK TERMUX",pad.alert(false));
        pad.input("CLEAR",false);
        expect("A",pad.entry());
        pad.input("CLEAR",false);
        expect("",pad.entry());
        pad.update("CHECK STATUS","",true);
        expect("CHECK STATUS",pad.alert(true));
        pad.input("CLR",true);
        expect("",pad.alert(true));
        pad.update("INS IN USE","",false);
        expect("",pad.alert(true));
        expect("INS IN USE",pad.alert(false));
        pad.input("CLR",false);
        pad.write("123");
        pad.input("CLR",true);
        expect("123",pad.entry());
        pad.input("CLEAR",false);
        expect("",pad.entry());
        pad.updateLink(1,2,"wifi","run1");
        expect("LINK 1/2   WIFI",pad.alert(false));
        if (!pad.input("CLR",false)) throw new AssertionError("white LINK status consumes CLR");
        for (int i=0;i<50;i++) {
            pad.updateLink(1,2,"wifi","run1");
            expect("",pad.alert(false));
        }
        pad.updateLink(2,2,"wifi","run1");
        expect("LINK 2/2   WIFI",pad.alert(false));
        pad.input("CLEAR",false);
        expect("",pad.alert(false));
        pad.updateLink(2,2,"wifi","run2");
        expect("LINK 2/2   WIFI",pad.alert(false));
        pad.input("X",false);
        expect("X",pad.entry());
        expect("",pad.alert(false));
        pad.input("CLR",false);
        expect("",pad.entry());
        expect("LINK 2/2   WIFI",pad.alert(false));
        pad.input("CLR",false);
        pad.update("CHECK LINK","run2",true);
        expect("CHECK LINK",pad.alert(false));
        System.out.println("MCDU scratchpad alerts passed");
    }
}

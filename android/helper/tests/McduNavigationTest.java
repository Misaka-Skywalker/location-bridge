package org.locationbridge.source;

import org.locationbridge.source.McduNavigation.Page;

public final class McduNavigationTest {
    public static void main(String[] args) {
        McduNavigation navigation = new McduNavigation();
        check(Page.POS, navigation.back());
        navigation.remember(Page.POS, Page.INS);
        navigation.remember(Page.INS, Page.INS);
        check(Page.GNSS, Page.INS.step(-1));
        check(Page.POS, navigation.back());

        navigation.remember(Page.POS, Page.LINK);
        navigation.remember(Page.LINK, Page.MENU);
        navigation.remember(Page.MENU, Page.RX);
        check(Page.MENU, navigation.back());
        check(Page.LINK, navigation.back());
        check(Page.POS, navigation.back());

        navigation.remember(Page.POS, Page.SYS);
        for (int i = 0; i < 20; i++) {
            navigation.remember(Page.SYS, Page.DATA);
            navigation.remember(Page.DATA, Page.SYS);
        }
        check(Page.DATA, navigation.back());
        check(Page.POS, navigation.back());
        check(Page.POS, navigation.back());
        check(Page.DATA, Page.POS.step(-1));
        check(Page.POS, Page.DATA.step(1));
        check(Page.DATA, Page.MENU.step(-1));
        check(Page.POS, Page.MENU.step(1));
        System.out.println("McduNavigationTest passed");
    }

    private static void check(Page expected, Page actual) {
        if (expected != actual) throw new AssertionError(actual + " != " + expected);
    }
}

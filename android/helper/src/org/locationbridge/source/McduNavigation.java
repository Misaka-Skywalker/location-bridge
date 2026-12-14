package org.locationbridge.source;

import java.util.ArrayDeque;

/** Arrows follow the instrument page order. RETURN follows this session's visits. */
final class McduNavigation {
    enum Page {
        POS("POS MONITOR","位置"), GNSS("GPS MONITOR","高度速度"), INS("INS MONITOR","惯性"),
        SYS("SYSTEM STATUS","系统"), RX("GNSS STATUS","接收机"), LINK("BRIDGE STATUS","桥接状态"),
        DATA("POSITION DATA","数据详情"), MENU("MCDU MENU","定位与连接");
        final String title, description;
        Page(String title,String key){this.title=title;description=key;}
        static Page from(String name) {
            for(Page p:values()) if(p.name().equals(name)) return p;
            return POS;
        }
        Page step(int by) {
            int n=MENU.ordinal();
            return values()[Math.floorMod((this==MENU?(by>0?-1:0):ordinal())+by,n)];
        }
    }

    private final ArrayDeque<Page> history = new ArrayDeque<>();

    void remember(Page current, Page destination) {
        if (current == destination) return;
        // Keep each page at most once, so repeated shortcuts cannot build a loop.
        history.remove(destination);
        history.addFirst(current);
    }

    Page back() {
        return history.isEmpty() ? Page.POS : history.removeFirst();
    }
}

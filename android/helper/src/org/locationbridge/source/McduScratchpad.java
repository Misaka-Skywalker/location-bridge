package org.locationbridge.source;

/** Session-local scratchpad. Clearing an alert never acknowledges a bridge operation. */
final class McduScratchpad {
    private String entry="",message="",event="";
    private boolean priority,dismissed;

    void update(String text,String identity,boolean priority) {
        if (!message.equals(text) || !event.equals(identity)) dismissed=false;
        message=text;
        event=identity;
        this.priority=priority;
    }

    void updateLink(int connected,int total,String transport,String runId) {
        update("LINK "+connected+"/"+total+"   "+transport.toUpperCase(java.util.Locale.ROOT),runId,false);
    }

    String alert(boolean rowSelected) {
        if (dismissed || !priority && (rowSelected || !entry.isEmpty())) return "";
        return message;
    }

    String entry() { return entry; }
    void write(String text) { entry=text; }

    // Return true when the key belongs to a message. Keep any underlying
    // entry or row selection so it becomes visible again on this keypress.
    boolean input(String key,boolean rowSelected) {
        if ("CLR".equals(key) || "CLEAR".equals(key)) {
            if (!alert(rowSelected).isEmpty()) {
                dismissed=true;
                return true;
            }
            if (rowSelected && "CLR".equals(key)) return false;
        }
        entry=McduFormat.edit(entry,key);
        return false;
    }
}

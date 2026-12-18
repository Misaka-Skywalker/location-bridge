package org.locationbridge.source;

/** Two request slots retain start deduplication while displaying the latest command. */
final class TermuxLaunchSlots {
    private static final String UNRECOGNIZED_STOP_GUARD = "bridge_service.py: error: unrecognized arguments: --expected-run ";
    TermuxLaunchState start = empty(), auxiliary = empty();
    String latest = "none";
    static TermuxLaunchState empty() { return new TermuxLaunchState("none",0,null,null,null); }
    boolean busy(TermuxCommand command,long now) { return busy(command,now,null); }
    boolean busy(TermuxCommand command,long now,String replaceRun) {
        boolean switchingLive = command.isTest() && TermuxCommand.validRun(replaceRun)
                && ("auto".equals(start.operation) || "usb".equals(start.operation) || "wifi".equals(start.operation));
        return !switchingLive && start.busy(command,now);
    }
    TermuxLaunchState slot(TermuxCommand command) { return command.isStart() ? start : auxiliary; }
    void issue(TermuxCommand command,long now,String nonce) {
        TermuxLaunchState next=new TermuxLaunchState("pending",now,command.operation(),nonce,null);
        if (command.isStart()) { start=next; latest="start"; } else { auxiliary=next; latest="auxiliary"; }
    }
    TermuxLaunchState display() { return "start".equals(latest) ? start : "auxiliary".equals(latest) ? auxiliary : empty(); }
    boolean receive(String nonce,long now,Integer err,Integer exit,String stdout,String stderr) {
        if (start.accepts(nonce,now)) { start=finish(start,err,exit,null,null); return true; }
        if (auxiliary.accepts(nonce,now)) { auxiliary=finish(auxiliary,err,exit,stdout,stderr); return true; }
        return false;
    }
    private TermuxLaunchState finish(TermuxLaunchState s,Integer err,Integer exit,String stdout,String stderr) {
        String state=TermuxLaunchState.result(err,exit);
        String error="failed".equals(state)?"command_failed":null;
        if ("stop".equals(s.operation) && Integer.valueOf(-1).equals(err)) {
            if (Integer.valueOf(31).equals(exit)) error="session_changed";
            if (Integer.valueOf(2).equals(exit)
                    && ((stdout != null && stdout.contains(UNRECOGNIZED_STOP_GUARD))
                    || (stderr != null && stderr.contains(UNRECOGNIZED_STOP_GUARD))))
                error="stop_guard_unsupported";
        }
        return new TermuxLaunchState(state,s.issued,s.operation,null,error);
    }
    static TargetPickerText.Key stopErrorText(String error) {
        if ("session_changed".equals(error)) return TargetPickerText.Key.STALE_SESSION;
        if ("stop_guard_unsupported".equals(error)) return TargetPickerText.Key.UPDATE;
        return null;
    }
}

package org.locationbridge.source;
public final class TermuxLaunchStateTest {
    static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
    public static void main(String[] args){
        check(TermuxCommand.USB.arguments()[2].equals("fusion"),"fixed mode");
        check(TermuxCommand.AUTO.arguments()[4].equals("auto"),"fixed automatic transport");
        check(TermuxCommand.WIFI.arguments()[4].equals("wifi"),"fixed transport");
        check(TermuxCommand.STOP.arguments().length==1,"stop fixed");
        TermuxLaunchState state = new TermuxLaunchState("pending",100,"usb","abc",null);
        check(state.view(12100).equals("pending"),"pending deadline inclusive");
        check(state.view(12101).equals("unconfirmed"),"timeout not success");
        check(state.view(99).equals("unconfirmed"),"clock reset");
        check(state.busy(TermuxCommand.WIFI,101),"repeated start blocked");
        check(new TermuxLaunchState("pending",100,"auto","abc",null).busy(TermuxCommand.USB,101),"automatic start occupies start slot");
        check(!state.busy(TermuxCommand.STOP,101),"stop always allowed");
        TermuxLaunchState stop = new TermuxLaunchState("pending",100,"stop","stop-token",null);
        check(stop.view(50_100).equals("pending"),"receiver cleanup is still in progress at the stop wait limit");
        check(stop.view(55_101).equals("unconfirmed"),"an unanswered stop eventually times out in the dashboard");
        check(!state.busy(TermuxCommand.STATUS,101),"status allowed");
        check(!state.accepts("other",101),"wrong nonce denied");
        check(state.accepts("abc",101),"same nonce accepted");
        check(!state.accepts("abc",99),"reboot result denied");
        check(TermuxLaunchState.result(null,null).equals("failed"),"missing result failed");
        check(TermuxLaunchState.result(-1,0).equals("completed"),"success recognized");
        check(TermuxLaunchState.result(-1,2).equals("failed"),"nonzero failed");
        check(TermuxLaunchState.result(1,null).equals("failed"),"internal error failed");
        check(!TermuxLaunchState.showCommand(1000,1500,10500,false),"expired report still supersedes earlier command");
        check(!TermuxLaunchState.showCommand(1500,1500,1600,false),"report wins a timestamp tie");
        check(TermuxLaunchState.showCommand(2000,1500,2100,false),"newer command visible while waiting");
        check(TermuxLaunchState.showCommand(2000,0,16000,false),"show unconfirmed command briefly without a report");
        check(!TermuxLaunchState.showCommand(2000,0,62001,false),"unanswered command eventually yields to link state");
        check(!TermuxLaunchState.showCommand(2000,0,1500,false),"future command never wins");
        check(TermuxLaunchState.showCommand(2000,2100,2200,true),"a newer report does not hide the update request");
        check(!TermuxLaunchState.showCommand(2000,60000,62001,true),"the update request uses the same display deadline");
        TermuxLaunchSlots slots = new TermuxLaunchSlots();
        slots.issue(TermuxCommand.USB,100,"start-token");
        slots.issue(TermuxCommand.STATUS,101,"status-token");
        check(slots.busy(TermuxCommand.USB,102),"status must not clear start");
        slots.issue(TermuxCommand.STOP,103,"stop-token");
        check(slots.receive("start-token",104,-1,0,null,null),"old start accepted in its slot");
        check(slots.display().operation.equals("stop") && slots.display().state.equals("pending"),"old start cannot override stop display");
        check(!slots.receive("status-token",104,-1,0,null,null),"replaced auxiliary callback ignored");
        check(slots.receive("stop-token",105,-1,31,null,null)
                        && TermuxLaunchSlots.stopErrorText(slots.display().error)==TargetPickerText.Key.STALE_SESSION,
                "a stale selection asks the user to choose again");
        slots.issue(TermuxCommand.STATUS,106,"next-token");
        check(slots.receive("next-token",107,-1,31,null,null) && "command_failed".equals(slots.display().error),
                "the guard response belongs only to disconnect");
        String oldScript = "usage: bridge_service.py [-h] {start,stop,status} ...\n"
                + "bridge_service.py: error: unrecognized arguments: --expected-run run-0123456789abcdef0123456789abcdef\n";
        for (boolean merged : new boolean[]{true,false}) {
            slots.issue(TermuxCommand.STOP,108,"guarded-stop");
            check(slots.receive("guarded-stop",109,-1,2,merged?oldScript:null,merged?null:oldScript),
                    "the old script's result is accepted from either output stream");
            check("failed".equals(slots.display().state)
                            && TermuxLaunchSlots.stopErrorText(slots.display().error)==TargetPickerText.Key.UPDATE,
                    "the rejected stop remains failed and prompts a component update");
        }
        slots.issue(TermuxCommand.STOP,110,"malformed-stop");
        check(slots.receive("malformed-stop",111,-1,2,null,"bridge_service.py: error: invalid device identifier")
                        && "command_failed".equals(slots.display().error),
                "another argument error does not imply outdated components");
        slots.issue(TermuxCommand.STOP,112,"cleanup-failed");
        check(slots.receive("cleanup-failed",113,-1,1,oldScript,null)
                        && "command_failed".equals(slots.display().error),
                "a cleanup failure is not interpreted as an argument error");
        System.out.println("Termux launch state tests passed");
    }
}

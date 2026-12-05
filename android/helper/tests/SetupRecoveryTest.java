package org.locationbridge.source;
public final class SetupRecoveryTest {
    static void check(boolean value,String what) { if(!value) throw new AssertionError(what); }
    public static void main(String[] args) {
        long start=1000;
        check(!SetupRecovery.expired("running","install",false,start,start+19*60_000),"installation keeps its longer wait");
        check(SetupRecovery.expired("running","install",false,start,start+20*60_000),"installation eventually expires");
        check(!SetupRecovery.expired("running","usb_pair",false,start,start+206_000),"USB waits for permission, confirmation and cleanup");
        check(SetupRecovery.expired("running","usb_pair",false,start,start+220_000),"USB recovers at the pairing deadline");
        check(!SetupRecovery.expired("running","wifi_pair",false,start,start+233_000),"Wi-Fi waits for broadcast and record validation");
        check(SetupRecovery.expired("running","wifi_pair",false,start,start+260_000),"untargeted Wi-Fi recovers at the pairing deadline");
        check(!SetupRecovery.expired("running","wifi_pair",true,start,start+313_000),"targeted Wi-Fi allows an extra record lookup");
        check(SetupRecovery.expired("running","wifi_pair",true,start,start+340_000),"targeted Wi-Fi still has a deadline");
        check(!SetupRecovery.expired("running","wifi_repair",true,start,start+313_000),"repair waits through record verification and replacement");
        check(SetupRecovery.expired("running","wifi_repair",true,start,start+340_000),"repair has the targeted Wi-Fi deadline");
        check(SetupRecovery.canAbandonPair("running","wifi_repair","current","current"),"repair counts as pairing for recovery");
        check(SetupRecovery.remainingSeconds("usb_pair",false,start,start+219_999)==1,"display never rounds down to zero during a wait");
        check(SetupRecovery.remainingSeconds("usb_pair",false,start,start+220_000)==0,"display ends at the same deadline as recovery");
        check(SetupRecovery.expired("running","install",false,start,start-1),"reboot expires old monotonic start");
        check(!SetupRecovery.expired("installed","install",false,start,Long.MAX_VALUE),"only running expires");
        check(SetupRecovery.accepts("new","new"),"current callback accepted");
        check(!SetupRecovery.accepts("new","old") && !SetupRecovery.accepts(null,"old"),"replaced and abandoned callbacks rejected");
        check(SetupRecovery.canAbandonPair("running","usb_pair","current","current"),"pairing screen can abandon its visible attempt");
        check(!SetupRecovery.canAbandonPair("running","wifi_pair","new","old"),"stale button cannot abandon the new attempt");
        check(!SetupRecovery.canAbandonPair("running","install","current","current"),"pairing screen cannot abandon installation");
        check(!SetupRecovery.canAbandonPair("wifi_paired","wifi_pair","current","current"),"end waiting cannot overwrite a finished result");
        check(SetupRecovery.current(true,"v1","v1","fingerprint","fingerprint"),"matching installation ready");
        check(!SetupRecovery.current(true,"v1","v2","fingerprint","fingerprint"),"new bundle needs install");
        check(!SetupRecovery.current(true,"v1","v1","fingerprint","other"),"changed key needs reconfiguration");
        check(!SetupRecovery.current(true,null,"v1","fingerprint","fingerprint"),"legacy installation needs install");
        check(!SetupRecovery.current(true,"v1",null,"fingerprint","fingerprint"),"unreadable bundle fails closed");
        check("update_required".equals(SetupRecovery.view("usb_paired",true,"v1","v2","f","f")),"update invalidates previous success");
        check("key_changed".equals(SetupRecovery.view("wifi_paired",true,"v1","v1","f","g")),"key invalidates previous success");
        check("running".equals(SetupRecovery.view("running",true,"v1","v2","f","g")),"running remains visible for recovery");
        check("busy".equals(SetupRecovery.view("busy",false,"v1","v1","f","f")),"shell lock failure visible");
        check("update_required".equals(SetupRecovery.view("expired",true,"v1","v2","f","f")),"expired pairing never hides the bundle update");
        System.out.println("Setup recovery tests passed");
    }
}

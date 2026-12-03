package org.locationbridge.source;
public final class SetupRecoveryTest {
    static void check(boolean value,String what) { if(!value) throw new AssertionError(what); }
    public static void main(String[] args) {
        long start=1000;
        check(!SetupRecovery.expired("running","install",start,start+SetupRecovery.INSTALL_TIMEOUT_MS),"installation within lease");
        check(SetupRecovery.expired("running","install",start,start+SetupRecovery.INSTALL_TIMEOUT_MS+1),"installation eventually expires");
        check(SetupRecovery.expired("running","usb_pair",start,start+SetupRecovery.PAIR_TIMEOUT_MS+1),"pair eventually expires");
        check(SetupRecovery.expired("running","install",start,start-1),"reboot expires old monotonic start");
        check(!SetupRecovery.expired("installed","install",start,Long.MAX_VALUE),"only running expires");
        check(SetupRecovery.accepts("new","new"),"current callback accepted");
        check(!SetupRecovery.accepts("new","old") && !SetupRecovery.accepts(null,"old"),"replaced and abandoned callbacks rejected");
        check(SetupRecovery.current(true,"v1","v1","fingerprint","fingerprint"),"matching installation ready");
        check(!SetupRecovery.current(true,"v1","v2","fingerprint","fingerprint"),"new bundle needs install");
        check(!SetupRecovery.current(true,"v1","v1","fingerprint","other"),"changed key needs reconfiguration");
        check(!SetupRecovery.current(true,null,"v1","fingerprint","fingerprint"),"legacy installation needs install");
        check(!SetupRecovery.current(true,"v1",null,"fingerprint","fingerprint"),"unreadable bundle fails closed");
        check("update_required".equals(SetupRecovery.view("usb_paired",true,"v1","v2","f","f")),"update invalidates previous success");
        check("key_changed".equals(SetupRecovery.view("wifi_paired",true,"v1","v1","f","g")),"key invalidates previous success");
        check("running".equals(SetupRecovery.view("running",true,"v1","v2","f","g")),"running remains visible for recovery");
        check("busy".equals(SetupRecovery.view("busy",false,"v1","v1","f","f")),"shell lock failure visible");
        System.out.println("Setup recovery tests passed");
    }
}

package org.locationbridge.source;

import java.util.Map;

public final class FlightLogDiagnosticsTest {
    private static final long S=Selector.SECOND;
    private static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }
    private static Map<?,?> child(Map<?,?> map,String key) {
        return (Map<?,?>)map.get(key);
    }
    public static void main(String[] args) {
        FlightLogDiagnostics log=new FlightLogDiagnostics();
        NativeLocationPolicy policy=new NativeLocationPolicy();
        Selector.Fix first=new Selector.Fix("gps",12.34567,23.45678,8,S,false,123,1);
        check(policy.offer(first,S),"initial GPS");
        log.callback("gps",S,S,8,"eligible");
        Selector.Fix rejected=new Selector.Fix("gps",12.34567,23.45678,1200,13*S,false,124,2);
        check(!policy.offer(rejected,13*S),"accuracy rejection");
        check("stale".equals(policy.sourceReason("gps",13*S)),"retained provider is stale");
        String reason=policy.lastOfferReason("gps");
        check("inaccurate".equals(reason),"diagnose rejected callback independently of old position age");
        log.callback("gps",13*S,13*S,1200,reason);
        log.callback("gps",14*S,13*S,Double.NaN,"no_accuracy");
        log.callback("fused",14*S,13*S,9,"eligible");
        Map<?,?> before=log.snapshot();
        Map<?,?> gps=child(child(before,"providers"),"gps");
        check(gps.get("callbacks").equals(3L) && gps.get("accepted").equals(1L),"per-provider counts");
        check(gps.get("last_accepted_ns").equals(S) && gps.get("last_callback_ns").equals(14*S)
                && gps.get("last_measurement_ns").equals(13*S),"measurement and callback clocks");
        check(!gps.containsKey("last_accuracy_m"),"nonfinite accuracy cannot break a navigation line");
        check(child(gps,"rejected").size()==2 && child(gps,"rejected").get("inaccurate").equals(1L),
                "separate rejection reasons");
        check(child(before,"polls").isEmpty(),"recording alone must not synthesize polls");
        PositionPublication pub=new PositionPublication();
        PositionPublication.Output out=pub.select(first,null,S);
        log.poll("ui",S,out,false);
        log.poll("socket",S+1,out,false);
        log.poll("socket",S+2,out,false);
        log.poll("control",S+3,null,false);
        Map<?,?> polls=child(log.snapshot(),"polls");
        check(child(polls,"socket").get("count").equals(2L) && child(polls,"socket").get("sequence").equals(1L),
                "repeated polls do not imply new positions");
        check(child(polls,"ui").get("count").equals(1L) && !child(polls,"control").containsKey("sequence"),
                "callers independent and empty polls explicit");
        log.poll("socket",2*S,null,false);
        check(!child(child(log.snapshot(),"polls"),"socket").containsKey("sequence"),"do not reuse old sequence on no output");
        pub.observeGpsMotion(S,S,80,1,90,1,8);
        double[] east=DeadReckoning.offset(first.latitude,first.longitude,160,0);
        DeadReckoning.Prediction ins=new DeadReckoning.Prediction(east[0],east[1],15,80,90,
                3*S,S,2123,2000,false,0,"unavailable",0,null,0);
        log.poll("socket",3*S,pub.select(first,ins,3*S),pub.earlyHandoverActive());
        log.poll("socket",4*S,null,false);
        Map<?,?> socket=child(child(log.snapshot(),"polls"),"socket");
        check(socket.get("early_count").equals(1L) && socket.get("last_early_ns").equals(3*S)
                && socket.get("empty").equals(2L),"early handover remains visible across navigation ticks");
        check(child(before,"polls").isEmpty() && !polls.toString().contains("12.34567")
                && !polls.toString().contains("23.45678"),"immutable history without duplicate coordinates");
        check(child(new FlightLogDiagnostics().snapshot(),"providers").isEmpty(),"new recording starts clean");
        System.out.println("Flight log diagnostics tests passed");
    }
}

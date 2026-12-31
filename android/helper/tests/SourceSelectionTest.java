package org.locationbridge.source;

/** Cross-source decisions at the publication boundary, including replay of an airborne outage. */
public final class SourceSelectionTest {
    private static final long S=Selector.SECOND, T=200*S;
    private static Selector.Fix fix(String source,double east,double accuracy,long time) {
        return new Selector.Fix(source,0,east/111320,accuracy,time,false,time/1_000_000,time);
    }
    private static DeadReckoning.Prediction ins(long now,long anchor,double east,double uncertainty,String speedCheck) {
        return new DeadReckoning.Prediction(0,east/111320,uncertainty,210,90,now,anchor,now/1_000_000,
                (now-anchor)/1e6,false,0,speedCheck,0,null,0);
    }
    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void outage() {
        PositionPublication pub=new PositionPublication();
        for (int i=0;i<20;i++) {
            long now=T+i*S;
            DeadReckoning.Prediction p=ins(now,T-102*S,210*i,31000,"no_alert");
            Selector.Fix bogus=fix(i%2==0?"network":"fused",-62000,17,now);
            check(pub.select(bogus,p,now).prediction==p,"a fallback must never preempt continuous INS");
        }
        Selector.Fix fresh=fix("gps",4200,12,T+20*S);
        check(pub.select(fresh,ins(T+20*S,T-102*S,4190,44000,"no_alert"),T+20*S).measured==fresh,
                "GNSS resumes immediately");
        Selector.Fix nearby=fix("network",4410,17,T+21*S);
        check(pub.select(nearby,ins(T+21*S,T-102*S,4410,44000,"disagree"),T+21*S).measured==nearby,
                "a disputed INS speed does not take priority");
    }
    private static void measuredOrder() {
        NativeLocationPolicy policy=new NativeLocationPolicy();
        Selector.Fix gps=fix("gps",0,180,T);
        check(policy.offer(gps,T),"weak GPS admitted");
        for(int i=0;i<5;i++) {
            check(policy.offer(fix("network",0,1,T+i*S),T+i*S),"network stored");
            check(policy.offer(fix("fused",0,3,T+i*S),T+i*S),"fused stored");
            check(policy.selected(T+i*S)==gps,"accuracy cannot promote fallback over a valid GNSS point");
        }
        policy.remove("gps",T+5*S);
        check("fused".equals(policy.selected(T+5*S).source),"fused before network");
        policy.remove("fused",T+5*S);
        check("network".equals(policy.selected(T+5*S).source),"network last");
    }
    private static void overrides() {
        SourcePreferences auto=SourcePreferences.AUTO;
        PositionPublication pub=new PositionPublication();
        Selector.Fix weak=fix("gps",50,190,T);
        DeadReckoning.Prediction recent=ins(T,T-3*S,0,30,"no_alert");
        check(pub.select(weak,recent,T).prediction==recent,"use a better recent INS during weak GNSS");
        pub.setSourcePreferences(auto.withPreferred("gps"));
        check(pub.select(weak,recent,T).measured==weak,"prefer weak but valid GNSS on request");
        pub.setSourcePreferences(auto.withPreferred("inertial"));
        DeadReckoning.Prediction aligned=ins(T+S,T+S/2,210,10,"no_alert");
        check(pub.select(fix("gps",206,6,T+S/2),aligned,T+S).prediction==aligned,
                "manual INS can propagate between healthy GNSS calibrations");
        pub.setSourcePreferences(auto.withRejected("inertial",true));
        check(pub.select(null,ins(T+2*S,T-S,420,40,"no_alert"),T+2*S)==null,"rejected INS cannot publish");
        pub=new PositionPublication();
        NativeLocationPolicy policy=new NativeLocationPolicy();
        policy.offer(weak,T);
        Selector.Fix network=fix("network",55,17,T);
        check(policy.offer(network,T),"normal network standby");
        SourcePreferences preferred=auto.withPreferred("network");
        policy.setSourcePreferences(preferred,T);
        pub.setSourcePreferences(preferred);
        check(pub.select(policy.selected(T),recent,T).measured==network,"manual network before GNSS and INS");
        policy.setSourcePreferences(auto.withRejected("network",true),T);
        check(policy.selected(T)==weak && !policy.offer(fix("network",45,5,T+S),T+S),
                "manual rejection withdraws retained position and blocks new aid input");
        policy.setSourcePreferences(auto,T+2*S);
        policy.remove("gps",T+2*S);
        check(policy.selected(T+2*S)==null,"re-enabling cannot revive cached fixes");
        check(!policy.offer(fix("network",50,17,T+S),T+2*S),"reject cached callback from before re-enable");
        check(policy.offer(fix("network",50,17,T+3*S),T+3*S),"fresh callbacks resume");
    }
    private static void consistency() {
        NativeLocationPolicy policy=new NativeLocationPolicy();
        check(policy.offer(fix("gps",0,8,T),T,null,210,.5,90,1),"initialize fast track");
        check(!policy.offer(fix("gps",550,12,T+S),T+S,null,210,.5,90,1),
                "impossible innovation rejected before INS alignment");
        check(policy.offer(fix("gps",420,12,T+2*S),T+2*S,null,210,.5,90,1),
                "outlier did not move the track");
        check(!policy.offer(fix("fused",30,8,T+2*S),T+2*S),"recent GNSS history excludes bad fallback");
        for(int k=0;k<5;k++) {
            long now=T+(102+k)*S;
            DeadReckoning.Prediction p=ins(now,T,21420+210*k,31000,"no_alert");
            for(String source:new String[]{"network","fused"}) {
                check(!policy.offer(fix(source,-41000,17,now),now,p,0,1,0,1),
                        "a repeated remote cluster cannot re-anchor against current INS");
                check("track_conflict".equals(policy.lastOfferReason(source)),"diagnostic for discarded aids");
            }
            check(policy.selected(now)==null,"no unsafe cached fallback");
        }
        long t=T+108*S;
        check(policy.offer(fix("fused",22470,20,t-S),t,ins(t,T,22680,12,"no_alert"),210,1,90,1),
                "compare providers at matching measurement times");
        check(policy.offer(fix("gps",22680,10,t),t,null,210,.5,90,1),"normal GNSS recovery");
        check("gps".equals(policy.selected(t).source),"return directly to primary");
    }
    private static void overrideDuringHandover() {
        for(SourcePreferences next:new SourcePreferences[]{SourcePreferences.AUTO.withPreferred("gps"),
                SourcePreferences.AUTO.withRejected("inertial",true)}) {
            PositionPublication pub=new PositionPublication();
            Selector.Fix gps=fix("gps",0,12,T);
            pub.observeGpsMotion(T,T,210,.3,90,1);
            pub.select(gps,null,T);
            PositionPublication.Output before=pub.select(gps,ins(T+2*S,T,420,30,"no_alert"),T+2*S);
            check(before.prediction!=null,"early handover");
            pub.setSourcePreferences(next);
            PositionPublication.Output after=pub.select(gps,ins(T+3*S,T,630,40,"no_alert"),T+3*S);
            check(after!=null && after.measured==gps && after.sequence>before.sequence && after.elapsed==T,
                    "manual override can restore the retained, unexpired GPS point");
        }
        PositionPublication pub=new PositionPublication();
        Selector.Fix weak=fix("gps",0,80,T);
        check(pub.select(weak,ins(T,T-3*S,0,72,"no_alert"),T).prediction!=null,"more precise INS");
        check(pub.select(weak,ins(T+S,T-3*S,210,86,"no_alert"),T+S).prediction!=null,
                "growing uncertainty cannot roll back to the same weak GPS point");
    }
    private static void briefInsGap() {
        NativeLocationPolicy policy=new NativeLocationPolicy();
        PositionPublication pub=new PositionPublication();
        pub.selectFrom(policy,ins(T,T-102*S,0,31000,"no_alert"),T);
        check(pub.selectFrom(policy,null,T+S)==null,"stale INS must not be published");
        check(!policy.offer(fix("network",-62000,17,T+S),T+S),
                "last published INS still excludes remote network across a brief sensor gap");
        Selector.Fix fused=fix("fused",222,30,T+S);
        check(policy.offer(fused,T+S) && pub.selectFrom(policy,null,T+S).measured==fused,
                "a consistent fallback can take over without a fresh INS");
        check(policy.offer(fix("network",4500,20,T+12*S),T+12*S),
                "last INS position cannot indefinitely veto a reachable fallback");
    }
    private static void missingVelocityHistory() {
        NativeLocationPolicy policy=new NativeLocationPolicy();
        policy.offer(fix("gps",0,6,T),T);
        policy.offer(fix("gps",2,6,T+S),T+S);
        check(!policy.offer(fix("network",500,17,T+2*S),T+2*S),
                "recent slow GNSS history excludes remote network even without a speed field");
        check(policy.offer(fix("gps",5,6,T+2*S),T+2*S),"small movement remains eligible");
        policy=new NativeLocationPolicy();
        policy.offer(fix("gps",0,6,T),T);
        policy.offer(fix("gps",230,6,T+S),T+S);
        check(policy.offer(fix("fused",460,15,T+2*S),T+2*S),"missing speed does not imply rest");
    }
    private static void callbackOrder() {
        NativeLocationPolicy policy=new NativeLocationPolicy();
        check(policy.offer(fix("network",500,17,T+S),T+S),"network arrived before GPS");
        check(policy.offer(fix("gps",0,5,T),T+S,null,0,.1,0,1),"late stationary GNSS");
        policy.setSourcePreferences(SourcePreferences.AUTO.withPreferred("network"),T+S);
        check("gps".equals(policy.selected(T+S).source),"cannot manually prefer an inconsistent cached network fix");
        check(policy.selected(T+10*S+S/2)==null,"conflicting network must not reappear after GNSS expiry");
    }
    private static void reacquireAgainstIns() {
        for(double accuracy:new double[]{10,150}) {
            NativeLocationPolicy policy=new NativeLocationPolicy();
            policy.offer(fix("gps",0,10,T),T,null,210,.5,90,1);
            for(int i=0;i<3;i++) {
                long now=T+(11+i)*S;
                DeadReckoning.Prediction p=ins(now,T,2310+210*i,235,"no_alert");
                boolean accepted=policy.offer(fix("gps",4500+210*i,accuracy,now),now,p,210,.5,90,1);
                check(accepted==(i==2),"single displaced GNSS must not overwrite active INS, persistent track may recover");
            }
        }
    }
    private static void standbyWhileInsStale() {
        NativeLocationPolicy policy=new NativeLocationPolicy();
        PositionPublication pub=new PositionPublication();
        Selector.Fix gps=fix("gps",0,12,T);
        policy.offer(gps,T,null,210,.3,90,1);
        pub.observeGpsMotion(T,T,210,.3,90,1);
        pub.selectFrom(policy,null,T);
        check(pub.selectFrom(policy,ins(T+2*S,T,420,30,"no_alert"),T+2*S).prediction!=null,"start handover");
        Selector.Fix fused=fix("fused",610,35,T+3*S);
        check(policy.offer(fused,T+3*S),"plausible standby");
        check(pub.selectFrom(policy,null,T+3*S).measured==fused,"both primary sources now unavailable");
        check(pub.selectFrom(policy,ins(T+4*S,T,840,60,"no_alert"),T+4*S).prediction!=null,"INS resumes");
    }

    private static void lateInsAndReacquisition() {
        java.util.List<String> discarded=new java.util.ArrayList<>();
        NativeLocationPolicy policy=new NativeLocationPolicy(discarded::add);
        PositionPublication pub=new PositionPublication();
        policy.offer(fix("network",-62000,17,T),T);
        DeadReckoning.Prediction p=ins(T,T-100*S,0,31500,"no_alert");
        check(pub.selectFrom(policy,p,T).prediction==p,"INS displaces a cached remote source");
        check(discarded.contains("network") && policy.selected(T)==null,"remove inconsistent cached aid");
        check(pub.selectFrom(policy,null,T+S)==null,"stale INS cannot release known-bad cache");
        for(int i=0;i<6;i++) {
            long now=T+(i+2)*S;
            double east=210*(i+2);
            p=ins(now,T-100*S,east,32000,"no_alert");
            double offset=i<3 && i%2==1 ? 2350:2000;
            boolean accepted=policy.offer(fix("gps",east+offset,10,now),now,p,210,.5,90,1);
            check(accepted==(i>=4),"inconsistent points reset GNSS confirmation");
            PositionPublication.Output out=pub.selectFrom(policy,p,now);
            check((out.prediction!=null)==!accepted,"old anchor cannot compete after confirmed recovery");
        }
        policy.remove("gps",T+8*S);
        check(pub.selectFrom(policy,ins(T+8*S,T-100*S,1680,34000,"no_alert"),T+8*S)==null,
                "old displaced INS stays suppressed until realignment");
        check(pub.selectFrom(policy,ins(T+9*S,T+7*S,3890,20,"no_alert"),T+9*S).prediction!=null,
                "new alignment is eligible");
    }

    private static void distantStandbyAfterExpiry() {
        for (String source:new String[]{"network","fused"}) {
            NativeLocationPolicy policy=new NativeLocationPolicy();
            check(policy.offer(fix("gps",0,5,T),T,null,0,.1,0,1),"initial stationary GNSS");
            for (int i=9;i<=13;i++) {
                long now=T+i*S;
                check(!policy.offer(fix(source,62000,17,now),now),"repetition cannot replace GNSS");
                if (i>10) check(policy.selected(now)==null,"remote standby remains blocked");
            }
            long now=T+14*S;
            Selector.Fix near=fix(source,20,17,now);
            check(policy.offer(near,now) && policy.selected(now)==near,"reachable standby stays available");
        }
    }

    public static void main(String[] args) {
        distantStandbyAfterExpiry();
        standbyWhileInsStale();
        lateInsAndReacquisition();
        overrideDuringHandover();
        callbackOrder();
        missingVelocityHistory();
        briefInsGap();
        reacquireAgainstIns();
        outage();
        measuredOrder();
        overrides();
        consistency();
        System.out.println("Source selection tests passed");
    }
}

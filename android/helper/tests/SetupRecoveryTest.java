package org.locationbridge.source;
public final class SetupRecoveryTest {
    private static final String OLD_KEY="00".repeat(32);
    private static final String NEW_KEY="11".repeat(32);
    private static final String WRONG_KEY="22".repeat(32);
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
        check("02d449a31fbb".equals(SetupRecovery.installFingerprint("Preparing...\r\nLB_SETUP_FINGERPRINT=02d449a31fbb\r\n")),
                "accept the structured fingerprint from a Termux terminal transcript");
        check(SetupRecovery.installFingerprint("LB_SETUP_FINGERPRINT=02d449a31fbb\nLB_SETUP_FINGERPRINT=66687aadf862\n") == null,
                "conflicting setup fingerprints cannot authorize a replacement");
        rePairNeedsAssociatedSetupResult();
        rePairRechecksExactlyWhatWasDisplayed();
        rejectedOrExpiredRePairCannotBeConfirmed();
        System.out.println("Setup recovery tests passed");
    }

    private static void rePairNeedsAssociatedSetupResult() {
        SetupRecovery.RePair attempt = new SetupRecovery.RePair("request", OLD_KEY, 1000);
        check(attempt.offer(NEW_KEY, 1100), "local attempt captures the offered credential");
        check(attempt.review(OLD_KEY, 1200) == null, "an external offer alone cannot be reviewed");
        check(!attempt.verify("other", "02d449a31fbb", 1200), "another setup result cannot authorize a replacement");
        check(attempt.review(OLD_KEY, 1200) == null, "the credential is still unverified");
        check(attempt.verify("request", "02d449a31fbb", 1300), "the matching setup result is accepted");
        SetupRecovery.RePair.Review review = attempt.review(OLD_KEY, 1400);
        check(review != null && "66687aadf862".equals(review.previousFingerprint)
                && "02d449a31fbb".equals(review.newFingerprint), "the review contains both fingerprints");
        check(NEW_KEY.equals(attempt.approvedKey(review, OLD_KEY, 1500)), "only the reviewed credential can be saved");
    }

    private static void rePairRechecksExactlyWhatWasDisplayed() {
        SetupRecovery.RePair attempt = new SetupRecovery.RePair("request", OLD_KEY, 1000);
        check(attempt.verify("request", "02d449a31fbb", 1100), "the result may arrive before the offer");
        check(!attempt.offer(WRONG_KEY, 1200), "a mismatched offer cannot be reviewed");
        check(attempt.review(OLD_KEY, 1200) == null, "mismatch has no approval action");
        check(attempt.offer(NEW_KEY, 1300), "a matching offer can still arrive");
        SetupRecovery.RePair.Review review = attempt.review(OLD_KEY, 1300);
        check(!attempt.offer(WRONG_KEY, 1400), "a later external intent cannot change the reviewed credential");
        check(NEW_KEY.equals(attempt.approvedKey(review, OLD_KEY, 1400)), "the original review remains valid");
        check(attempt.approvedKey(review, WRONG_KEY, 1400) == null, "an intervening credential change invalidates the review");
        SetupRecovery.RePair replacement = new SetupRecovery.RePair("replacement", OLD_KEY, 1500);
        replacement.offer(NEW_KEY, 1600);
        replacement.verify("replacement", "02d449a31fbb", 1700);
        check(replacement.approvedKey(review, OLD_KEY, 1800) == null, "a dismissed review cannot approve another attempt");
    }

    private static void rejectedOrExpiredRePairCannotBeConfirmed() {
        SetupRecovery.RePair mismatch = new SetupRecovery.RePair("request", OLD_KEY, 1000);
        check(!mismatch.offer("invalid", 1050), "a malformed credential cannot be captured");
        mismatch.offer(WRONG_KEY, 1100);
        mismatch.verify("request", "02d449a31fbb", 1200);
        check(mismatch.review(OLD_KEY, 1200) == null, "an offer before validation must also match the setup result");
        SetupRecovery.RePair unchanged = new SetupRecovery.RePair("unchanged", OLD_KEY, 1000);
        unchanged.offer(OLD_KEY, 1100);
        unchanged.verify("unchanged", "66687aadf862", 1200);
        check(unchanged.review(OLD_KEY, 1200) == null, "the existing credential needs no replacement");
        SetupRecovery.RePair attempt = new SetupRecovery.RePair("request", OLD_KEY, 1000);
        attempt.offer(NEW_KEY, 1100);
        attempt.verify("request", "02d449a31fbb", 1200);
        SetupRecovery.RePair.Review review = attempt.review(OLD_KEY, 1300);
        check(attempt.approvedKey(review, OLD_KEY, 1200 + 5 * 60_000) == null, "confirmation cannot outlive the verified result");
        check(attempt.approvedKey(review, OLD_KEY, 1199) == null, "a reset monotonic clock invalidates confirmation");
    }
}

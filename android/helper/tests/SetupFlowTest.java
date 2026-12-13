package org.locationbridge.source;

import java.util.Locale;

/** Exercises setup presentation on a regular JVM. */
public final class SetupFlowTest {
    private static void check(boolean condition, String message) {
        if(!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        String[] languages={"zh","en","ja","ko","ru","es"};
        for(SetupText.Key key:SetupText.Key.values()) for(String language:languages) {
            String text=SetupText.get(language,key);
            check(text!=null && !text.trim().isEmpty(),key+" missing "+language);
        }
        for (String language : languages) {
            Locale locale = Locale.forLanguageTag(language);
            check(String.format(locale, SetupText.get(language, SetupText.Key.WAIT_TIME_LEFT), "2:03").contains("2:03"),
                    "countdown value appears in " + language);
            check(String.format(locale, SetupText.get(language, SetupText.Key.LAST_PAIR_RESULT), "USB").contains("USB"),
                    "retained result appears in " + language);
            check(String.format(locale, SetupText.get(language, SetupText.Key.WIFI_REPAIR_CONFIRM), "iPad 12345678").contains("iPad 12345678"),
                    "repair confirmation identifies the selected device in " + language);
            String localReview = String.format(locale, SetupText.get(language, SetupText.Key.LOCAL_REPAIR_COMPARE),
                    "0123456789ab", "fedcba987654");
            check(localReview.contains("0123456789ab") && localReview.contains("fedcba987654"),
                    "local replacement shows both fingerprints in " + language);
        }
        check(!SetupText.get("zh",SetupText.Key.TITLE).equals(SetupText.get("en",SetupText.Key.TITLE)),"language selection");
        for(SetupFlow.State state:SetupFlow.State.values()) {
            SetupFlow before=new SetupFlow(state.wire,false);
            SetupFlow after=new SetupFlow(state.wire,true);
            check(before.state==state,"wire mapping "+state);
            check(before.canInstall()==(state!=SetupFlow.State.RUNNING),"install availability "+state);
            check(!before.canPair(),"pairing requires install "+state);
            check(after.canInstall()==(state!=SetupFlow.State.RUNNING),"repair availability "+state);
            check(after.canPair()==(state!=SetupFlow.State.RUNNING),"pair availability "+state);
            check(after.completed()==(state==SetupFlow.State.USB_PAIRED || state==SetupFlow.State.WIFI_PAIRED
                    || state==SetupFlow.State.WIFI_REPAIRED),"completion "+state);
            for(String language:languages) check(!SetupText.get(language,state.text).trim().isEmpty(),"state text "+state+" "+language);
        }
        check("already_paired".equals(SetupCommand.result("wifi_pair",29)),"existing Wi-Fi record result");
        check("wifi_repaired".equals(SetupCommand.result("wifi_repair",0)),"repair reports success separately");
        check("wifi_repair_missing".equals(SetupCommand.result("wifi_repair",30)),"repair reports an unavailable original");
        check("wifi_repair_target".equals(SetupCommand.result("wifi_repair",23)),"repair reports a target that could not be confirmed");
        check(!SetupCommand.validTarget("wifi_repair", ""),"repair requires one target");
        String syntheticId = "00112233" + "-" + "0123456789ABCDEF";
        check(SetupCommand.validTarget("wifi_repair", syntheticId),"repair accepts an ID from the directory");
        check(new SetupFlow("idle",true).pairMessage(true)==SetupText.Key.CHOOSE_TRANSPORT,"guide pairing before the first attempt");
        check(new SetupFlow("installed",true,"wifi_paired").pairMessage(true)==SetupText.Key.WIFI_PAIRED,"return to the last pair result after other setup work");
        check(new SetupFlow("failed",true,"failed").pairMessage(true)==SetupText.Key.FAILED,"return to the last pairing failure");
        check(new SetupFlow("running",true,"usb_paired").pairMessage(true)==SetupText.Key.RUNNING,"new attempt takes precedence while running");
        SetupFlow stale=new SetupFlow("update_required",false,"expired");
        check(stale.pairMessage(true)==SetupText.Key.UPDATE_REQUIRED,"explain stale components");
        check(stale.lastPairMessage()==SetupText.Key.EXPIRED,"previous timeout remains visible with the update");
        check(new SetupFlow("expired",true,"expired").canPair(),"pairing can retry after timeout");
        check(new SetupFlow("abandoned",true,"abandoned").pairMessage(true)==SetupText.Key.PAIR_STOPPED,"show when the user stopped waiting");
        check(new SetupFlow("abandoned",true,"abandoned").canPair(),"pairing can retry after stopping");
        check(new SetupFlow("idle",true).pairMessage(false)==SetupText.Key.PERMISSION_ERROR,"explain missing permission");
        check(SetupFlow.waitMessage("install",false,0)==SetupText.Key.WAIT_INSTALL,"identify shared installation wait");
        check(SetupFlow.waitMessage("usb_pair",false,0)==SetupText.Key.WAIT_USB,"identify USB wait");
        check(SetupFlow.waitMessage("wifi_pair",false,167_999)==SetupText.Key.WAIT_WIFI_DISCOVERY,"early Wi-Fi wait is a possible discovery window");
        check(SetupFlow.waitMessage("wifi_pair",false,168_000)==SetupText.Key.WAIT_WIFI_RESULT,"later Wi-Fi wait no longer suggests looking for the broadcast");
        check(SetupFlow.waitMessage("wifi_pair",true,168_000)==SetupText.Key.WAIT_WIFI_DISCOVERY,"target lookup extends possible discovery window");
        check(SetupFlow.waitMessage("wifi_pair",true,248_000)==SetupText.Key.WAIT_WIFI_RESULT,"targeted discovery window also ends");
        check(SetupFlow.waitMessage("wifi_repair",true,168_000)==SetupText.Key.WAIT_WIFI_DISCOVERY,"repair waits for the old record check and PIN");
        check(SetupFlow.waitMessage("wifi_repair",true,248_000)==SetupText.Key.WAIT_WIFI_RESULT,"repair discovery eventually ends");
        check(new SetupFlow(null,false).state==SetupFlow.State.FAILED,"null state fails safely");
        check(new SetupFlow("unexpected",false).state==SetupFlow.State.FAILED,"unknown state fails safely");
        System.out.println("Setup flow and six-language text tests passed");
    }
}

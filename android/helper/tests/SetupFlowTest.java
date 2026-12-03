package org.locationbridge.source;

/** Runs on a regular JVM: javac SetupText.java SetupFlow.java SetupFlowTest.java. */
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
        check(!SetupText.get("zh",SetupText.Key.TITLE).equals(SetupText.get("en",SetupText.Key.TITLE)),"language selection");
        for(SetupFlow.State state:SetupFlow.State.values()) {
            SetupFlow before=new SetupFlow(state.wire,false);
            SetupFlow after=new SetupFlow(state.wire,true);
            check(before.state==state,"wire mapping "+state);
            check(before.canInstall()==(state!=SetupFlow.State.RUNNING),"install availability "+state);
            check(!before.canPair(),"pairing requires install "+state);
            check(after.canInstall()==(state!=SetupFlow.State.RUNNING),"repair availability "+state);
            check(after.canPair()==(state!=SetupFlow.State.RUNNING),"pair availability "+state);
            check(after.completed()==(state==SetupFlow.State.USB_PAIRED || state==SetupFlow.State.WIFI_PAIRED),"completion "+state);
            for(String language:languages) check(!SetupText.get(language,state.text).trim().isEmpty(),"state text "+state+" "+language);
        }
        check(new SetupFlow(null,false).state==SetupFlow.State.FAILED,"null state fails safely");
        check(new SetupFlow("unexpected",false).state==SetupFlow.State.FAILED,"unknown state fails safely");
        System.out.println("Setup flow and six-language text tests passed");
    }
}

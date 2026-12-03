package org.locationbridge.source;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Private target of a one-shot Termux result capability. */
public final class TermuxResultReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent!=null && intent.getData()!=null && "locationbridge-targets".equals(intent.getData().getScheme()))
            TargetDirectory.receive(intent);
        else if (intent!=null && intent.getData()!=null && PairReceipt.SCHEME.equals(intent.getData().getScheme()))
            PairReceipt.receive(context,intent);
        else if (intent!=null && intent.getData()!=null && "locationbridge-setup".equals(intent.getData().getScheme()))
            SetupRunner.receive(context,intent);
        else TermuxBridge.receive(context,intent);
    }
}

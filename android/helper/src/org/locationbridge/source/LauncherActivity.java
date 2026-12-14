package org.locationbridge.source;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Keep the dashboard task independent of the alias Android disables on a mode change. */
public final class LauncherActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            startActivity(new Intent(this, MainActivity.class)
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } finally {
            finish();
        }
    }
}

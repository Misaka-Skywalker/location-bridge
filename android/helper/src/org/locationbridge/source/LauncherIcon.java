package org.locationbridge.source;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Arrays;

/** Only the launcher aliases change. MainActivity remains available to explicit intents. */
final class LauncherIcon {
    private LauncherIcon() {}

    static synchronized boolean sync(Context context, boolean pro) {
        try {
            PackageManager pm = context.getPackageManager();
            String pkg = context.getPackageName();
            ComponentName standard = new ComponentName(pkg, pkg + ".StandardLauncher");
            ComponentName professional = new ComponentName(pkg, pkg + ".ProLauncher");
            ComponentName next = pro ? professional : standard;
            ComponentName previous = pro ? standard : professional;
            boolean nextEnabled = enabled(pm, next, !pro);
            boolean previousEnabled = enabled(pm, previous, pro);
            if (nextEnabled && !previousEnabled) return true;

            if (Build.VERSION.SDK_INT >= 33) {
                Api33.switchAliases(pm, next, previous);
            } else {
                // If either write fails, keep a working entry and reconcile on the next sync.
                if (!nextEnabled) {
                    pm.setComponentEnabledSetting(next, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP);
                    if (!enabled(pm, next, !pro)) return false;
                }
                if (previousEnabled) {
                    pm.setComponentEnabledSetting(previous, PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP);
                }
            }
            return enabled(pm, next, !pro) && !enabled(pm, previous, pro);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    // PackageManager reports DEFAULT until an override exists, including upgrades from 1.0.0.
    private static boolean enabled(PackageManager pm, ComponentName alias, boolean manifestDefault) {
        int state = pm.getComponentEnabledSetting(alias);
        return state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                ? manifestDefault : state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    private static final class Api33 {
        static void switchAliases(PackageManager pm, ComponentName next, ComponentName previous) {
            pm.setComponentEnabledSettings(Arrays.asList(
                    new PackageManager.ComponentEnabledSetting(next,
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP),
                    new PackageManager.ComponentEnabledSetting(previous,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)));
        }
    }
}

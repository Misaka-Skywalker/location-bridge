package org.locationbridge.source;

import android.content.Context;
import java.util.Locale;

/** Instrument language selection is shared with the services that post notifications. */
final class Language {
    private static final String PREFS="location_bridge_language", KEY="language";
    private static volatile String selected="zh";

    static void init(Context context) {
        String saved=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(KEY,null);
        selected=LanguageCatalog.resolve(saved,context.getResources().getConfiguration().getLocales().get(0));
    }
    static void set(Context context,int index) {
        String code=LanguageCatalog.codeAt(index);
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putString(KEY,code).apply();
        selected=code;
    }
    static String code() { return selected; }
    static Locale locale() { return "zh".equals(selected)?Locale.SIMPLIFIED_CHINESE:Locale.forLanguageTag(selected); }
    static String tr(String chinese) { return LanguageCatalog.translate(chinese,selected); }
}

/** Read the current selection on every lookup, including after a language change. */
final class DashboardText {
    static String get(String chinese) {
        return DashboardCatalog.translate(chinese, Language.code());
    }
}

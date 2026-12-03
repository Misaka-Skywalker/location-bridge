package org.locationbridge.source;

/** Checks the translated aviation labels and Chinese fallback without an Android runtime. */
public final class LanguageTest {
    public static void main(String[] args) throws Exception {
        require("纬度".equals(LanguageCatalog.translate("纬度", "zh")));
        require("LAT".equals(LanguageCatalog.translate("纬度", "en")));
        require("LON".equals(LanguageCatalog.translate("经度", "en")));
        require("TRK TRUE".equals(LanguageCatalog.translate("真航迹角", "en")));
        require("TRK MAG".equals(LanguageCatalog.translate("磁航迹角", "en")));
        require("MAG VAR (EST)".equals(LanguageCatalog.translate("磁差（估算）", "en")));
        require("unmapped".equals(LanguageCatalog.translate("unmapped", "en")));
        for(int i=0;i<LanguageCatalog.names().length;i++) {
            String code=LanguageCatalog.codeAt(i);
            require(LanguageCatalog.index(code)==i);
            if (!code.equals("zh")) {
                java.util.Map<String,String> entries=LanguageCatalog.entries(code);
                require(entries.keySet().equals(LanguageCatalog.entries("en").keySet()));
                for(String value:entries.values()) require(!value.trim().isEmpty());
            }
        }
        require("ja".equals(LanguageCatalog.resolve(null,java.util.Locale.JAPAN)));
        require("en".equals(LanguageCatalog.resolve(null,java.util.Locale.ITALY)));
        require("zh".equals(LanguageCatalog.resolve("zh",java.util.Locale.US)));
        System.out.println("LanguageTest passed");
    }
    private static void require(boolean value) { if (!value) throw new AssertionError(); }
}

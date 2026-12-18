package erp.fw.web;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.ResourceBundle;
import java.util.Set;

/**
 * UTF-8 ResourceBundle localization helper supporting de, en, fr, and sv with Java 21 Locale.of().
 */
public final class I18n {

    private static final String BASE_NAME = "i18n.messages";
    public static final List<String> SUPPORTED_CODES = List.of("de", "en", "fr", "sv");

    private static final Map<String, ResourceBundle> BUNDLES = Map.of(
            "de", ResourceBundle.getBundle(BASE_NAME, Locale.of("de")),
            "en", ResourceBundle.getBundle(BASE_NAME, Locale.of("en")),
            "fr", ResourceBundle.getBundle(BASE_NAME, Locale.of("fr")),
            "sv", ResourceBundle.getBundle(BASE_NAME, Locale.of("sv"))
    );

    private I18n() {
    }

    public static String normalizeCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return "de";
        }
        String code = raw.trim().toLowerCase(Locale.ROOT);
        if (code.length() >= 2) {
            code = code.substring(0, 2);
        }
        return BUNDLES.containsKey(code) ? code : "de";
    }

    public static Locale toLocale(String raw) {
        return Locale.of(normalizeCode(raw));
    }

    public static String t(String localeCode, String key) {
        if (key == null) {
            return "";
        }
        ResourceBundle bundle = BUNDLES.getOrDefault(normalizeCode(localeCode), BUNDLES.get("de"));
        try {
            return bundle.getString(key);
        } catch (MissingResourceException e) {
            return key;
        }
    }

    public static String t(Locale locale, String key) {
        return t(locale == null ? "de" : locale.getLanguage(), key);
    }

    public static Set<String> keysFor(String localeCode) {
        return BUNDLES.get(normalizeCode(localeCode)).keySet();
    }
}

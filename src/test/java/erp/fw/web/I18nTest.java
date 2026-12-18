package erp.fw.web;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@Tag("unit")
class I18nTest {

    @Test
    void allFourLanguageBundlesHaveIdenticalNonBlankKeyCoverage() {
        Set<String> germanKeys = I18n.keysFor("de");
        assertFalse(germanKeys.isEmpty());

        for (String lang : I18n.SUPPORTED_CODES) {
            Set<String> langKeys = I18n.keysFor(lang);
            assertEquals(germanKeys, langKeys, "Key mismatch between 'de' and '" + lang + "'");
            for (String key : langKeys) {
                String value = I18n.t(lang, key);
                assertFalse(value.isBlank(), "Blank translation for key '" + key + "' in locale '" + lang + "'");
            }
        }
    }

    @Test
    void normalizesRegionalAndFallbackLocaleCodes() {
        assertEquals("en", I18n.normalizeCode("en-US"));
        assertEquals("fr", I18n.normalizeCode("FR_fr"));
        assertEquals("sv", I18n.normalizeCode("sv"));
        assertEquals("de", I18n.normalizeCode("jp"));
        assertEquals("de", I18n.normalizeCode(null));
    }
}

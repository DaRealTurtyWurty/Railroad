package dev.railroadide.railroad.ide.language;

import dev.railroadide.railroad.ide.language.impl.JavaLanguageSupport;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class LanguageSupportsTest {

    @Test
    public void resetClearsRegisteredSupports() {
        try {
            LanguageSupports.reset();
            LanguageSupports.initialize();

            assertFalse(LanguageSupportRegistry.all().isEmpty());

            LanguageSupports.reset();

            assertTrue(LanguageSupportRegistry.all().isEmpty());
            assertFalse(LanguageSupportRegistry.contains(JavaLanguageSupport.LANGUAGE_ID));
        } finally {
            LanguageSupports.reset();
            LanguageSupports.initialize();
        }
    }
}

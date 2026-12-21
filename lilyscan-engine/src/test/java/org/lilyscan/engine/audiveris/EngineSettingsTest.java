package org.lilyscan.engine.audiveris;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lilyscan.core.runtime.Config;

class EngineSettingsTest {
    private static final Map<String, String> OLD_PLATES = Map.of(
            Config.AUDIVERIS_QUALITY_KEY, "Poor", Config.AUDIVERIS_MUSIC_FONT_KEY, "Leland");

    @Test
    void bornDigitalBooksKeepTheEngineDefaults() {
        assertEquals(Map.of(), EngineSettings.forBook(true));
    }

    @Test
    void otherBooksArePoorAndLeland() {
        assertEquals(OLD_PLATES, EngineSettings.forBook(false));
    }

    @Test
    void aJobsOwnConstantsWin() {
        assertEquals(Map.of(Config.AUDIVERIS_QUALITY_KEY, "Standard", Config.AUDIVERIS_MUSIC_FONT_KEY, "Leland",
                "org.audiveris.omr.sheet.Scale.x", "1"),
                EngineSettings.forBook(false, Map.of(Config.AUDIVERIS_QUALITY_KEY, "Standard",
                        "org.audiveris.omr.sheet.Scale.x", "1")));
        assertEquals(Map.of(Config.AUDIVERIS_MUSIC_FONT_KEY, "Bravura"),
                EngineSettings.forBook(true, Map.of(Config.AUDIVERIS_MUSIC_FONT_KEY, "Bravura")));
    }
}

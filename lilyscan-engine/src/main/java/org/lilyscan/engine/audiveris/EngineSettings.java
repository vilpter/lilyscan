package org.lilyscan.engine.audiveris;

import java.util.Map;
import java.util.TreeMap;
import org.lilyscan.core.runtime.Config;

/**
 * The Audiveris constants Lilyscan reads a book with, chosen by the kind of input (design-java.md,
 * 2026-12-20). Jobs and the eval harness both take them from here, so an eval measures what a job
 * does.
 *
 * <p>A book whose pages are all born-digital (Stage 1 found only vector pages) is read with the
 * engine's own defaults. Any other book, which means scans, photos, images and raster PDFs, is
 * read with the {@code Poor} input quality and the {@code Leland} font. Old engravings need both:
 * their stems are thin and broken, and their note heads are wider than Bravura's. On the
 * 1860s hymnals of batch 3 (dev) note F1 rose from 35.7 to 47.9%, while modern scans stayed
 * within a point. The font costs born-digital PDFs a little (OpenScore and seed PDFs, 0.1 to 0.3
 * points), so they keep the defaults.
 */
public final class EngineSettings {

    /** The input quality for a book that is not born-digital. */
    public static final String QUALITY = "Poor";

    /** The music font for a book that is not born-digital. */
    public static final String MUSIC_FONT = "Leland";

    private EngineSettings() {}

    /** The constants for a book, all of whose pages are born-digital or not. */
    public static Map<String, String> forBook(boolean bornDigital) {
        return forBook(bornDigital, Map.of());
    }

    /**
     * The constants for a book, with {@code overrides} (a job's own constants, or an eval's)
     * replacing those of the same key; sorted by key.
     */
    public static Map<String, String> forBook(boolean bornDigital, Map<String, String> overrides) {
        Map<String, String> constants = new TreeMap<>();
        if (!bornDigital) {
            constants.put(Config.AUDIVERIS_QUALITY_KEY, QUALITY);
            constants.put(Config.AUDIVERIS_MUSIC_FONT_KEY, MUSIC_FONT);
        }
        if (overrides != null) constants.putAll(overrides);
        return constants;
    }
}

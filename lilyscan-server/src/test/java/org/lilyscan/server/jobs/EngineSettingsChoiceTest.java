package org.lilyscan.server.jobs;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A job is born-digital when Stage 1 found every one of its pages so. */
class EngineSettingsChoiceTest {
    @TempDir
    Path root;

    private void report(String json) throws Exception {
        Files.createDirectories(root.resolve("prepared"));
        Files.writeString(root.resolve("prepared/report.json"), json);
    }

    @Test
    void everyPageBornDigital() throws Exception {
        report("[{\"input\": \"a.pdf\", \"page\": 0, \"kind\": \"vector\", \"born_digital\": true},"
                + " {\"input\": \"a.pdf\", \"page\": 1, \"kind\": \"vector\", \"born_digital\": true}]");
        assertTrue(Tasks.bornDigital(root));
    }

    @Test
    void oneScannedPageIsEnough() throws Exception {
        report("[{\"input\": \"a.pdf\", \"page\": 0, \"kind\": \"vector\", \"born_digital\": true},"
                + " {\"input\": \"a.pdf\", \"page\": 1, \"kind\": \"raster\", \"page_found\": false}]");
        assertFalse(Tasks.bornDigital(root));
    }

    @Test
    void imagesAndUnpreparedJobsAreNot() throws Exception {
        assertFalse(Tasks.bornDigital(root)); // no report
        report("[]"); // not prepared
        assertFalse(Tasks.bornDigital(root));
        report("[{\"input\": \"p.png\", \"page_found\": true}]");
        assertFalse(Tasks.bornDigital(root));
    }
}

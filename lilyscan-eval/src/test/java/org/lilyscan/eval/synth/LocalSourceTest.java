package org.lilyscan.eval.synth;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lilyscan.core.ir.Measure;
import org.lilyscan.core.ir.MusicXml;
import org.lilyscan.core.ir.Score;
import org.lilyscan.core.runtime.Settings;

/** Corpus pieces whose ground truth is a MusicXML file beside the spec ({@code "source": "local"}). */
class LocalSourceTest {
    @TempDir
    Path dir;

    /** A one-staff work: a quarter-note pickup (measure 0), then measures 1 and 2. */
    private static final String WORK = """
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <work><work-title>Hymn</work-title></work>
              <identification><rights>Public domain (hand transcription)</rights></identification>
              <part-list><score-part id="P1"><part-name>Voice</part-name></score-part></part-list>
              <part id="P1">
                <measure number="0" implicit="yes">
                  <attributes><divisions>1</divisions><key><fifths>1</fifths></key>
                    <time><beats>4</beats><beat-type>4</beat-type></time><clef><sign>G</sign><line>2</line></clef></attributes>
                  <note><pitch><step>D</step><octave>5</octave></pitch><duration>1</duration><type>quarter</type></note>
                </measure>
                <measure number="1">
                  <note><pitch><step>G</step><octave>4</octave></pitch><duration>4</duration><type>whole</type></note>
                </measure>
                <measure number="2">
                  <note><pitch><step>A</step><octave>4</octave></pitch><duration>4</duration><type>whole</type></note>
                </measure>
              </part>
            </score-partwise>
            """;

    private Path spec(String name, String piece) throws Exception {
        return Files.writeString(dir.resolve(name), "{\"pieces\": [" + piece + "]}");
    }

    /** A one-page PDF holding one scanned image with a line on it. */
    private Path scannedPdf(Path pdf) throws Exception {
        Files.createDirectories(pdf.getParent());
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            BufferedImage img = new BufferedImage(850, 1100, BufferedImage.TYPE_BYTE_GRAY);
            var g = img.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, img.getWidth(), img.getHeight());
            g.setColor(java.awt.Color.BLACK);
            g.fillRect(50, 100, 750, 3);
            g.dispose();
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.drawImage(LosslessFactory.createFromImage(doc, img), 0, 0, 612, 792);
            }
            doc.save(pdf.toFile());
        }
        return pdf;
    }

    @Test
    void theSpecReadsALocalWork() throws Exception {
        Path spec = spec("local.json", """
                {"id": "hymn-1", "category": "choir", "seed": 0, "measures": 2, "first": 1,
                 "work": "Hymn", "source": "local", "file": "truth/hymn.musicxml"}
                """);
        CorpusSpec.Piece p = CorpusSpec.load(spec).get(0);
        assertEquals(Sources.LOCAL, p.source());
        assertEquals("truth/hymn.musicxml", p.path());
        assertFalse(p.generated());
        assertEquals("local", p.toMap().get("source"));
    }

    @Test
    void aLocalWorkNeedsAFileAndAWork() throws Exception {
        Path noFile = spec("nofile.json", """
                {"id": "x", "category": "choir", "seed": 0, "measures": 2, "work": "Hymn", "source": "local"}
                """);
        assertThrows(IllegalArgumentException.class, () -> CorpusSpec.load(noFile));
        Path noWork = spec("nowork.json", """
                {"id": "x", "category": "choir", "seed": 0, "measures": 2, "source": "local", "file": "a.musicxml"}
                """);
        assertThrows(IllegalArgumentException.class, () -> CorpusSpec.load(noWork));
    }

    @Test
    void aLocalWorkIsNotFetched() {
        assertThrows(IllegalArgumentException.class, () -> Sources.fetch(Sources.LOCAL, "a.musicxml", dir));
    }

    @Test
    void theGroundTruthIsCutFromTheLocalFile() throws Exception {
        Path work = dir.resolve("truth").resolve("hymn.musicxml");
        Files.createDirectories(work.getParent());
        Files.writeString(work, WORK);
        scannedPdf(dir.resolve("pages").resolve("book.pdf"));
        Path spec = spec("local.json", """
                {"id": "hymn-1", "category": "choir", "seed": 0, "measures": 2, "first": 1,
                 "work": "Hymn", "source": "local", "file": "truth/hymn.musicxml",
                 "scan": {"pdf": "pages/book.pdf", "page": 1}}
                """);
        Path out = dir.resolve("built");
        var items = CorpusBuilder.build(spec, out, null, false, dir.resolve("cache"), Settings.fromEnv(), line -> { });
        assertEquals(1, items.size());

        // Measures 1 and 2 of the file, with the key, meter and clef of the pickup restated.
        Score gt = MusicXml.load(out.resolve("hymn-1").resolve("ground_truth.musicxml"), "ground-truth");
        var measures = gt.parts.get(0).staves.get(0).measures;
        assertEquals(2, measures.size());
        assertEquals("1", measures.get(0).number);
        assertEquals("2", measures.get(1).number);
        Measure head = measures.get(0);
        assertNotNull(head.key);
        assertNotNull(head.time);
        assertFalse(head.clefs.isEmpty());
        assertTrue(Files.isRegularFile(out.resolve("hymn-1").resolve("scan.png")));
        assertFalse(Files.exists(dir.resolve("cache")), "nothing is fetched for a local work");

        // The manifest names the file and pins it by digest; the rights are the file's own.
        JsonNode item = new ObjectMapper().readTree(out.resolve("manifest.json").toFile()).get("items").get(0);
        assertEquals("local file: Hymn (truth/hymn.musicxml, sha256 " + Sources.digest(work) + ")",
                item.get("source").asText());
        assertEquals("Public domain (hand transcription)", item.get("rights").asText());
    }

    @Test
    void aMissingLocalFileIsAnError() throws Exception {
        scannedPdf(dir.resolve("pages").resolve("book.pdf"));
        Path spec = spec("local.json", """
                {"id": "hymn-1", "category": "choir", "seed": 0, "measures": 2, "first": 1,
                 "work": "Hymn", "source": "local", "file": "truth/missing.musicxml",
                 "scan": {"pdf": "pages/book.pdf", "page": 1}}
                """);
        assertThrows(UncheckedIOException.class, () -> CorpusBuilder.build(spec, dir.resolve("built"), null, false,
                dir.resolve("cache"), Settings.fromEnv(), line -> { }));
    }
}

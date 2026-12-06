package org.lilyscan.eval.synth;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lilyscan.eval.Corpus;

/** Corpus pieces that are real printed pages ({@code scan} in the spec). */
class ScanPageTest {
    @TempDir
    Path dir;

    /** A PDF of {@code pages} letter pages, each one image scanned at 200 DPI. */
    private Path scannedPdf(int pages) throws Exception {
        Path pdf = dir.resolve("book.pdf");
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage(PDRectangle.LETTER);
                doc.addPage(page);
                BufferedImage img = new BufferedImage(1700, 2200, BufferedImage.TYPE_BYTE_GRAY); // 8.5 x 11 in at 200 DPI
                var g = img.createGraphics();
                g.setColor(java.awt.Color.WHITE);
                g.fillRect(0, 0, img.getWidth(), img.getHeight());
                g.setColor(java.awt.Color.BLACK);
                g.fillRect(100, 100 + 200 * i, 1500, 4); // a different line on each page
                g.dispose();
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(LosslessFactory.createFromImage(doc, img), 0, 0, 612, 792);
                }
            }
            doc.save(pdf.toFile());
        }
        return pdf;
    }

    @Test
    void theSpecReadsAScan() throws Exception {
        Path spec = Files.writeString(dir.resolve("real.json"), """
                {"pieces": [{"id": "mozart-k387", "category": "quartet", "seed": 0, "measures": 31, "first": 0,
                             "work": "w", "source": "openscore-quartets",
                             "scan": {"pdf": "sources/mozart.pdf", "page": 1}}]}
                """);
        CorpusSpec.Piece p = CorpusSpec.load(spec).get(0);
        assertEquals(new CorpusSpec.Scan("sources/mozart.pdf", 1), p.scan());
        assertEquals(0, p.first());
        assertEquals(List.of("pdf", "scan"), CorpusBuilder.variants(p));
        assertEquals(1, ((java.util.Map<?, ?>) p.toMap().get("scan")).get("page"));
    }

    @Test
    void aScanNeedsAWork() throws Exception {
        Path spec = Files.writeString(dir.resolve("bad.json"), """
                {"pieces": [{"id": "x", "category": "solo", "seed": 0, "measures": 8,
                             "scan": {"pdf": "a.pdf", "page": 1}}]}
                """);
        assertThrows(IllegalArgumentException.class, () -> CorpusSpec.load(spec));
    }

    @Test
    void thePageIsTheInput() throws Exception {
        Path pdf = scannedPdf(3);
        Path root = dir.resolve("item");
        CorpusBuilder.scanInputs(pdf, 2, root);
        try (PDDocument one = org.apache.pdfbox.Loader.loadPDF(root.resolve("score.pdf").toFile())) {
            assertEquals(1, one.getNumberOfPages());
        }
        BufferedImage png = javax.imageio.ImageIO.read(root.resolve("scan.png").toFile());
        // The scan's own resolution: 200 DPI on a letter page.
        assertEquals(1700, png.getWidth());
        assertEquals(2200, png.getHeight());
        // Page 2's line, not page 1's.
        assertTrue((png.getRGB(800, 302) & 0xff) < 128, "page 2 line");
        assertTrue((png.getRGB(800, 102) & 0xff) > 128, "no page 1 line");
        // The harness sees only the inputs a real page has.
        Corpus.Item item = new Corpus.Item("x", "quartet", null, root);
        assertTrue(item.has("pdf"));
        assertTrue(item.has("scan"));
        assertFalse(item.has("png"));
        assertFalse(item.has("photo"));
    }

    @Test
    void aBlankPageIsRefused() throws Exception {
        Path pdf = dir.resolve("blank.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage(PDRectangle.LETTER));
            doc.save(pdf.toFile());
        }
        assertThrows(java.io.IOException.class, () -> CorpusBuilder.scanInputs(pdf, 1, dir.resolve("b")));
        assertFalse(Files.exists(dir.resolve("b").resolve("scan.png")));
    }
}

package org.lilyscan.core.ingest;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lilyscan.core.testing.Repo;

class BookTest {
    @TempDir Path dir;

    private static Path repro(String name) {
        return Repo.root().resolve("docs/upstream/audiveris/repro/" + name);
    }

    /** Page kinds and render sizes as PyMuPDF gives them for the same files. */
    @Test
    void bornDigitalPdfPagesRenderAt400Dpi() throws Exception {
        for (var c : Map.of("last-measure.pdf", new int[] {3400, 4400}, "satb-01.pdf", new int[] {3308, 4678}).entrySet()) {
            List<PdfPages.Page> pages = PdfPages.pages(repro(c.getKey()));
            assertEquals(1, pages.size(), c.getKey());
            assertEquals("vector", pages.get(0).kind());
            assertEquals(c.getValue()[0], pages.get(0).pixels().getWidth(), c.getKey());
            assertEquals(c.getValue()[1], pages.get(0).pixels().getHeight(), c.getKey());
        }
    }

    /** A scanned page (one image over the whole page) renders at the image's resolution. */
    @Test
    void scannedPdfPageKeepsItsResolution() throws Exception {
        Path pdf = dir.resolve("scan.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            doc.addPage(new PDPage(PDRectangle.LETTER)); // empty: left out
            BufferedImage img = new BufferedImage(1700, 2200, BufferedImage.TYPE_BYTE_GRAY); // 200 DPI
            try (var cs = new PDPageContentStream(doc, page)) {
                cs.drawImage(LosslessFactory.createFromImage(doc, img), 0, 0, 612, 792);
            }
            doc.save(pdf.toFile());
        }
        List<PdfPages.Page> pages = PdfPages.pages(pdf);
        assertEquals(1, pages.size());
        assertEquals("raster", pages.get(0).kind());
        assertEquals(1700, pages.get(0).pixels().getWidth());
    }

    @Test
    void assemblesEveryPageIntoOneTiff() throws Exception {
        Path png = repro("no-clef.png");
        Path bogus = Files.writeString(dir.resolve("notes.txt"), "x");
        Book book = Book.assemble(List.of(repro("satb-01.pdf"), png, bogus, repro("two-movements.pdf")), dir.resolve("prepared"));
        assertEquals(dir.resolve("prepared/pages.tif"), book.prepared);
        // The image went through Stage 1: its entry carries the preparation report.
        assertEquals("no-clef.png", book.pages.get(1).get("source"));
        assertTrue(book.pages.get(1).containsKey("page_found"));
        assertEquals(book.scanLike(), book.uploaded != null);
        assertEquals(4, book.pages.size());
        assertEquals(Map.of("input", "satb-01.pdf", "page", 0, "kind", "vector", "born_digital", true,
                "rendered_dpi", 400, "passed", true), book.pages.get(0));
        assertEquals("image", book.pages.get(1).get("kind"));
        assertEquals(Map.of("input", "notes.txt", "error", "unsupported input notes.txt", "passed", false),
                book.pages.get(2));
        assertEquals(3, Book.imagePages(book.prepared).size());

        Path kept = Book.withoutPages(book.prepared, List.of(1, 3), dir.resolve("kept"));
        List<Book.Gray> pages = Book.imagePages(kept);
        assertEquals(2, pages.size());
        assertEquals(3308, pages.get(0).w());
        assertEquals(dir.resolve("kept/pages.tif"), kept);
    }

    /** A page the engine would refuse (over 20 MP) is rendered at a lower resolution instead. */
    @Test
    void largePdfPageRendersWithinTheEngineLimit() throws Exception {
        Path pdf = dir.resolve("folio.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(13 * 72, 17 * 72)); // 400 DPI: 5200 x 6800
            doc.addPage(page);
            try (var cs = new PDPageContentStream(doc, page)) {
                cs.addRect(72, 72, 500, 2);
                cs.fill();
            }
            doc.save(pdf.toFile());
        }
        List<PdfPages.Page> pages = PdfPages.pages(pdf);
        BufferedImage img = pages.get(0).pixels();
        assertTrue((long) img.getWidth() * img.getHeight() <= 20_000_000L, img.getWidth() + "x" + img.getHeight());
        assertEquals(300, pages.get(0).dpi()); // the highest that fits: 3900 x 5100
        assertEquals(3900, img.getWidth());

        Book book = Book.assemble(List.of(pdf), dir.resolve("prepared"));
        assertEquals(300, book.pages.get(0).get("rendered_dpi"));
        Map<String, Object> report = Book.renderPdf(pdf, dir.resolve("rendered.tif"), 400);
        assertEquals(300, report.get("rendered_dpi"));
        assertEquals(3900, Book.imagePages(dir.resolve("rendered.tif")).get(0).w());
    }

    /** A large image is prepared, and kept as uploaded, within the engine limit too. */
    @Test
    void largeImageIsScaledDownForTheEngine() throws Exception {
        Path png = dir.resolve("big.png");
        BufferedImage img = new BufferedImage(5000, 6000, BufferedImage.TYPE_BYTE_GRAY); // 30 MP
        var g = img.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, 5000, 6000);
        g.dispose();
        javax.imageio.ImageIO.write(img, "png", png.toFile());
        Book book = Book.assemble(List.of(png), dir.resolve("prepared"));
        for (Path tif : java.util.Arrays.asList(book.prepared, book.uploaded)) {
            if (tif == null) continue;
            Book.Gray page = Book.imagePages(tif).get(0);
            assertTrue((long) page.w() * page.h() <= 20_000_000L, tif + ": " + page.w() + "x" + page.h());
            assertEquals(1.2, (double) Math.max(page.w(), page.h()) / Math.min(page.w(), page.h()), 1e-3); // turned or not
        }
        assertNotNull(book.uploaded); // a blank page has no page edges: it counts as a scan
    }

    @Test
    void withoutPagesOfAPdf() throws Exception {
        Path kept = Book.withoutPages(repro("satb-01.pdf"), List.of(1), dir);
        assertEquals(1, PdfPages.pages(kept).size());
    }

    /** Most scanned PDFs store their pages as JBIG2; PDFBox decodes it through ImageIO (#105). */
    @Test
    void jbig2DecoderIsInstalled() {
        assertTrue(javax.imageio.ImageIO.getImageReadersByFormatName("JBIG2").hasNext());
    }
}

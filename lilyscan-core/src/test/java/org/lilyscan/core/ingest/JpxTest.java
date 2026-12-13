package org.lilyscan.core.ingest;

import static org.bytedeco.leptonica.global.leptonica.IFF_JP2;
import static org.bytedeco.leptonica.global.leptonica.lept_free;
import static org.bytedeco.leptonica.global.leptonica.pixCreate;
import static org.bytedeco.leptonica.global.leptonica.pixDestroy;
import static org.bytedeco.leptonica.global.leptonica.pixSetAllArbitrary;
import static org.bytedeco.leptonica.global.leptonica.pixSetPixel;
import static org.bytedeco.leptonica.global.leptonica.pixWriteMem;
import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.OutputStream;
import java.nio.file.Path;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacpp.PointerPointer;
import org.bytedeco.javacpp.SizeTPointer;
import org.bytedeco.leptonica.PIX;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** JPEG 2000 pages (as HathiTrust scans store them) render through {@link Jpx}. */
class JpxTest {
    @TempDir
    Path dir;

    /** A white 8-bit page image, 8.5 x 11 in at 200 DPI, with a black bar at rows 300 to 309. */
    private static byte[] jp2() {
        PIX pix = pixCreate(1700, 2200, 8);
        pixSetAllArbitrary(pix, 255);
        for (int y = 300; y < 310; y++) for (int x = 100; x < 1600; x++) pixSetPixel(pix, x, y, 0);
        return encode(pix);
    }

    /** A page-sized 8-bit image that is black all over, as the colour layer of a layered scan can be. */
    private static byte[] darkJp2() {
        PIX pix = pixCreate(1700, 2200, 8);
        pixSetAllArbitrary(pix, 0);
        return encode(pix);
    }

    private static byte[] encode(PIX pix) {
        PointerPointer<BytePointer> out = new PointerPointer<>(1);
        SizeTPointer size = new SizeTPointer(1);
        assertEquals(0, pixWriteMem(out, size, pix, IFF_JP2));
        BytePointer p = out.get(BytePointer.class, 0);
        byte[] bytes = new byte[(int) size.get()];
        p.get(bytes);
        lept_free(p);
        pixDestroy(pix);
        return bytes;
    }

    @Test
    void decodesAJp2File() {
        BufferedImage img = Jpx.decode(jp2());
        assertNotNull(img);
        assertEquals(1700, img.getWidth());
        assertEquals(2200, img.getHeight());
        assertTrue((img.getRGB(800, 305) & 0xff) < 64);
        assertTrue((img.getRGB(800, 200) & 0xff) > 192);
        assertNull(Jpx.decode(new byte[] {1, 2, 3}));
    }

    /** A JPEG 2000 image XObject of the page's size, from {@code data}. */
    private static PDImageXObject jpxImage(PDDocument doc, byte[] data) throws Exception {
        COSStream s = doc.getDocument().createCOSStream();
        try (OutputStream o = s.createRawOutputStream()) {
            o.write(data);
        }
        s.setItem(COSName.TYPE, COSName.XOBJECT);
        s.setItem(COSName.SUBTYPE, COSName.IMAGE);
        s.setItem(COSName.FILTER, COSName.JPX_DECODE);
        s.setInt(COSName.WIDTH, 1700);
        s.setInt(COSName.HEIGHT, 2200);
        s.setInt(COSName.BITS_PER_COMPONENT, 8);
        s.setItem(COSName.COLORSPACE, COSName.DEVICEGRAY);
        return new PDImageXObject(new PDStream(s), null);
    }

    /**
     * A page compressed in layers, as Internet Archive scans are: the JPEG 2000 colour layer is
     * dark all over and only its explicit mask, a 1-bit stencil, says where it is painted. The
     * mask paints rows 300 to 309; the rest of the page must stay white.
     */
    @Test
    void aMaskedJpxPageRendersOnlyWhereTheMaskPaints() throws Exception {
        Path pdf = dir.resolve("masked.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            int rowBytes = (1700 + 7) / 8;
            byte[] stencil = new byte[rowBytes * 2200];
            java.util.Arrays.fill(stencil, (byte) 0xff); // 1: masked out
            java.util.Arrays.fill(stencil, 300 * rowBytes, 310 * rowBytes, (byte) 0); // 0: painted
            COSStream m = doc.getDocument().createCOSStream();
            try (OutputStream o = m.createOutputStream(COSName.FLATE_DECODE)) {
                o.write(stencil);
            }
            m.setItem(COSName.TYPE, COSName.XOBJECT);
            m.setItem(COSName.SUBTYPE, COSName.IMAGE);
            m.setInt(COSName.WIDTH, 1700);
            m.setInt(COSName.HEIGHT, 2200);
            m.setBoolean(COSName.IMAGE_MASK, true);
            PDImageXObject image = jpxImage(doc, darkJp2());
            image.getCOSObject().setItem(COSName.MASK, m);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.drawImage(image, 0, 0, 612, 792);
            }
            doc.save(pdf.toFile());
        }
        BufferedImage img = PdfPages.renderNative(pdf, 1);
        assertTrue((img.getRGB(800, 305) & 0xff) < 64, "painted where the mask paints");
        assertTrue((img.getRGB(800, 200) & 0xff) > 192, "white where it masks the layer out");
        assertTrue((img.getRGB(800, 2200 - 305) & 0xff) > 192, "not flipped");
    }

    @Test
    void aJpxPageRenders() throws Exception {
        Path pdf = dir.resolve("jpx.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            COSStream s = doc.getDocument().createCOSStream();
            try (OutputStream o = s.createRawOutputStream()) {
                o.write(jp2());
            }
            s.setItem(COSName.TYPE, COSName.XOBJECT);
            s.setItem(COSName.SUBTYPE, COSName.IMAGE);
            s.setItem(COSName.FILTER, COSName.JPX_DECODE);
            s.setInt(COSName.WIDTH, 1700);
            s.setInt(COSName.HEIGHT, 2200);
            s.setInt(COSName.BITS_PER_COMPONENT, 8);
            s.setItem(COSName.COLORSPACE, COSName.DEVICEGRAY);
            PDImageXObject image = new PDImageXObject(new PDStream(s), null);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.drawImage(image, 0, 0, 612, 792);
            }
            doc.save(pdf.toFile());
        }
        BufferedImage img = PdfPages.renderNative(pdf, 1);
        assertEquals(1700, img.getWidth());
        assertEquals(2200, img.getHeight());
        assertTrue((img.getRGB(800, 305) & 0xff) < 64, "the bar, the right way up");
        assertTrue((img.getRGB(800, 2200 - 305) & 0xff) > 192, "not flipped");
        assertTrue((img.getRGB(800, 200) & 0xff) > 192);
        // A job reads it as a page (Book's path).
        assertEquals("raster", PdfPages.pages(pdf).get(0).kind());
    }
}

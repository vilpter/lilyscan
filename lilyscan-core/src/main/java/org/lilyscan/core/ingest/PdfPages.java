package org.lilyscan.core.ingest;

import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;
import org.lilyscan.core.prepare.EngineLimit;
import org.lilyscan.core.runtime.Config;

/**
 * Stage 0 for PDFs (port of {@code lilyscan/ingest/pdf.py} and the PDF half of
 * {@code book.py}, with PDFBox in place of PyMuPDF): tell born-digital pages from scanned ones
 * and render them, born-digital pages at {@link Config#PDF_RENDER_DPI}, scans at their own
 * resolution.
 */
public final class PdfPages {
    private PdfPages() {}

    /** One page: {@code vector}, {@code raster} (a scanned image) or {@code empty}, rendered at {@code dpi}. */
    public record Page(String kind, BufferedImage pixels, int dpi) {}

    /** The images a page draws and whether it paints any path. */
    private static final class Survey extends PDFGraphicsStreamEngine {
        final List<double[]> images = new ArrayList<>(); // x0, y0, x1, y1, pixel width
        boolean drawings;

        Survey(PDPage page) {
            super(page);
        }

        @Override
        public void drawImage(PDImage image) {
            Matrix m = getGraphicsState().getCurrentTransformationMatrix();
            double[] xs = new double[4], ys = new double[4];
            double[][] corners = {{0, 0}, {1, 0}, {0, 1}, {1, 1}};
            for (int k = 0; k < 4; k++) {
                Point2D.Float p = m.transformPoint((float) corners[k][0], (float) corners[k][1]);
                xs[k] = p.x;
                ys[k] = p.y;
            }
            images.add(new double[] {min(xs), min(ys), max(xs), max(ys), image.getWidth()});
        }

        private static double min(double[] a) {
            double r = a[0];
            for (double v : a) r = Math.min(r, v);
            return r;
        }

        private static double max(double[] a) {
            double r = a[0];
            for (double v : a) r = Math.max(r, v);
            return r;
        }

        @Override public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {}
        @Override public void clip(int windingRule) {}
        @Override public void moveTo(float x, float y) {}
        @Override public void lineTo(float x, float y) {}
        @Override public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {}
        @Override public Point2D getCurrentPoint() { return new Point2D.Float(); }
        @Override public void closePath() {}
        @Override public void endPath() {}
        @Override public void strokePath() { drawings = true; }
        @Override public void fillPath(int windingRule) { drawings = true; }
        @Override public void fillAndStrokePath(int windingRule) { drawings = true; }
        @Override public void shadingFill(COSName shadingName) { drawings = true; }
    }

    private static Survey survey(PDPage page) throws IOException {
        Survey s = new Survey(page);
        s.processPage(page);
        return s;
    }

    static String pageKind(PDDocument doc, int index) throws IOException {
        PDPage page = doc.getPage(index);
        PDRectangle r = page.getCropBox();
        double area = Math.abs(r.getWidth() * r.getHeight());
        Survey s = survey(page);
        for (double[] b : s.images) {
            if (area > 0 && (b[2] - b[0]) * (b[3] - b[1]) / area >= Config.PDF_RASTER_COVER) return "raster";
        }
        if (s.drawings) return "vector";
        PDFTextStripper text = new PDFTextStripper();
        text.setStartPage(index + 1);
        text.setEndPage(index + 1);
        return text.getText(doc).strip().isEmpty() ? "empty" : "vector";
    }

    /** The resolution of the page's largest image (a scanned page), 150 to 600 DPI. */
    static int nativeDpi(PDPage page) throws IOException {
        double best = 0;
        for (double[] b : survey(page).images) {
            if (b[2] > b[0] && b[4] > 0) best = Math.max(best, b[4] / ((b[2] - b[0]) / 72.0));
        }
        return (int) Math.rint(Math.max(150.0, Math.min(best == 0 ? 300.0 : best, 600.0)));
    }

    /**
     * The page in grayscale at {@code dpi}, sized as MuPDF sizes it (a partial pixel counts, as in
     * its {@code fz_round_rect}; PDFBox's own {@code renderImageWithDPI} drops it).
     */
    static BufferedImage render(PDFRenderer renderer, PDPage page, int index, int dpi) throws IOException {
        PDRectangle box = page.getCropBox();
        boolean sideways = page.getRotation() % 180 != 0;
        double w = sideways ? box.getHeight() : box.getWidth();
        double h = sideways ? box.getWidth() : box.getHeight();
        BufferedImage img = new BufferedImage(pixels(w, dpi), pixels(h, dpi),
                BufferedImage.TYPE_BYTE_GRAY);
        java.awt.Graphics2D g = img.createGraphics();
        g.setBackground(java.awt.Color.WHITE);
        g.clearRect(0, 0, img.getWidth(), img.getHeight());
        renderer.renderPageToGraphics(index, g, dpi / 72f);
        g.dispose();
        return img;
    }

    /**
     * The highest resolution up to {@code dpi} at which the page fits the engine's size limit
     * ({@link EngineLimit}); {@code dpi} itself for any ordinary page.
     */
    public static int engineDpi(PDPage page, int dpi) {
        PDRectangle box = page.getCropBox();
        int d = dpi;
        while (d > 1 && !EngineLimit.fits(pixels(box.getWidth(), d), pixels(box.getHeight(), d))) d--;
        return d;
    }

    private static int pixels(double points, int dpi) {
        return (int) Math.ceil(points * dpi / 72.0 - 0.001);
    }

    /**
     * ImageIO formats PDFBox needs for these stream filters (it decodes the others itself, and
     * {@link #renderer} decodes JPEG 2000 with {@link Jpx}).
     */
    private static final java.util.Map<COSName, String> IMAGEIO_FILTERS =
            java.util.Map.of(COSName.JBIG2_DECODE, "JBIG2");

    /**
     * A renderer that decodes JPEG 2000 images ({@code JPXDecode} as their only filter, with no
     * mask or an explicit one) with {@link Jpx}; every other image is PDFBox's.
     */
    public static PDFRenderer renderer(PDDocument doc) {
        return new PDFRenderer(doc) {
            @Override
            protected org.apache.pdfbox.rendering.PageDrawer createPageDrawer(
                    org.apache.pdfbox.rendering.PageDrawerParameters parameters) throws IOException {
                return new org.apache.pdfbox.rendering.PageDrawer(parameters) {
                    @Override
                    public void drawImage(PDImage pdImage) throws IOException {
                        BufferedImage img = jpx(pdImage);
                        if (img == null) {
                            super.drawImage(pdImage);
                            return;
                        }
                        // As PDFBox draws an image: the unit square, through the current matrix.
                        java.awt.geom.AffineTransform at = getGraphicsState().getCurrentTransformationMatrix()
                                .createAffineTransform();
                        at.scale(1.0 / img.getWidth(), -1.0 / img.getHeight());
                        at.translate(0, -img.getHeight());
                        getGraphics().drawImage(img, at, null);
                    }
                };
            }
        };
    }

    /**
     * A JPEG 2000 image decoded with {@link Jpx}, or null for any other image (or when it fails).
     * An explicit mask is applied, as PDFBox applies it: a page compressed in layers, as Internet
     * Archive scans are, keeps its music in the mask, a JBIG2 stencil over a colour layer that is
     * a smear without it. An image with a soft or colour-key mask is left to PDFBox.
     */
    private static BufferedImage jpx(PDImage pdImage) throws IOException {
        if (!(pdImage instanceof PDImageXObject x) || x.getSoftMask() != null || x.getColorKeyMask() != null) {
            return null;
        }
        COSStream stream = x.getCOSObject();
        if (!filters(stream).equals(List.of(COSName.JPX_DECODE))) return null;
        byte[] data;
        try (java.io.InputStream in = stream.createRawInputStream()) {
            data = in.readAllBytes();
        }
        BufferedImage img = Jpx.decode(data);
        PDImageXObject mask = x.getMask();
        return img == null || mask == null ? img : masked(img, mask.getOpaqueImage());
    }

    /**
     * {@code img} painted only where the stencil is dark ({@code stencil} as PDFBox reads an
     * explicit mask: 0 paints, 255 masks out), at the larger of the two sizes. Drawn rather than
     * read pixel by pixel, so a gray image keeps its values (no linear-to-sRGB conversion).
     */
    static BufferedImage masked(BufferedImage img, BufferedImage stencil) {
        int w = Math.max(img.getWidth(), stencil.getWidth());
        int h = Math.max(img.getHeight(), stencil.getHeight());
        BufferedImage out = drawn(img, w, h, BufferedImage.TYPE_INT_ARGB);
        java.awt.image.Raster mask = drawn(stencil, w, h, BufferedImage.TYPE_BYTE_GRAY).getRaster();
        java.awt.image.WritableRaster alpha = out.getAlphaRaster();
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            mask.getSamples(0, y, w, 1, 0, row);
            for (int i = 0; i < w; i++) row[i] = 255 - row[i];
            alpha.setSamples(0, y, w, 1, 0, row);
        }
        return out;
    }

    /** {@code img} drawn at {@code w} x {@code h} into a new image of {@code type}. */
    private static BufferedImage drawn(BufferedImage img, int w, int h, int type) {
        BufferedImage out = new BufferedImage(w, h, type);
        java.awt.Graphics2D g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(img, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    /**
     * Fails clearly when a scanned page's images need an ImageIO decoder that is not installed.
     * PDFBox would log the error and draw nothing, and the blank page would fail later on.
     */
    static void requireDecoders(PDPage page, java.nio.file.Path path, int index) throws IOException {
        PDResources res = page.getResources();
        if (res == null) return;
        for (COSName name : res.getXObjectNames()) {
            if (!(res.getXObject(name) instanceof PDImageXObject image)) continue;
            List<COSStream> streams = new ArrayList<>(List.of(image.getCOSObject()));
            if (image.getSoftMask() != null) streams.add(image.getSoftMask().getCOSObject());
            if (image.getMask() != null) streams.add(image.getMask().getCOSObject());
            for (COSStream stream : streams) {
                for (COSName filter : filters(stream)) {
                    String format = IMAGEIO_FILTERS.get(filter);
                    if (format != null && !javax.imageio.ImageIO.getImageReadersByFormatName(format).hasNext()) {
                        throw new IOException(String.format(Locale.ROOT,
                                "%s, page %d: its image is %s-compressed, and no %s decoder is installed",
                                path.getFileName(), index + 1, format, format));
                    }
                }
            }
        }
    }

    private static List<COSName> filters(COSStream stream) {
        COSBase f = stream.getDictionaryObject(COSName.FILTER);
        if (f instanceof COSName n) return List.of(n);
        List<COSName> out = new ArrayList<>();
        if (f instanceof COSArray a) for (COSBase b : a) if (b instanceof COSName n) out.add(n);
        return out;
    }

    /**
     * Every non-empty page, grayscale: born-digital pages at 400 DPI, scans at their own, either
     * lower when the page would be too large for the engine ({@link #engineDpi}).
     */
    public static List<Page> pages(java.nio.file.Path path) throws IOException {
        List<Page> out = new ArrayList<>();
        try (PDDocument doc = org.apache.pdfbox.Loader.loadPDF(path.toFile())) {
            PDFRenderer renderer = renderer(doc);
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                String kind = pageKind(doc, i);
                if (kind.equals("empty")) continue;
                if (kind.equals("raster")) requireDecoders(doc.getPage(i), path, i);
                int dpi = engineDpi(doc.getPage(i), kind.equals("raster") ? nativeDpi(doc.getPage(i)) : Config.PDF_RENDER_DPI);
                out.add(new Page(kind, render(renderer, doc.getPage(i), i, dpi), dpi));
            }
        }
        return out;
    }

    /**
     * Page {@code number} (from 1) of a PDF in grayscale at its own resolution ({@link #nativeDpi}:
     * a scanned page keeps its pixels), as a scan of it would be.
     */
    public static BufferedImage renderNative(java.nio.file.Path src, int number) throws IOException {
        try (PDDocument doc = org.apache.pdfbox.Loader.loadPDF(src.toFile())) {
            if (number < 1 || number > doc.getNumberOfPages()) throw new IOException("no page " + number + " in " + src);
            PDPage page = doc.getPage(number - 1);
            return render(renderer(doc), page, number - 1, nativeDpi(page));
        }
    }

    /** A copy of the PDF holding only the pages {@code keep} (numbered from 1), in that order. */
    public static void select(java.nio.file.Path src, List<Integer> keep, java.nio.file.Path dst) throws IOException {
        try (PDDocument doc = org.apache.pdfbox.Loader.loadPDF(src.toFile()); PDDocument out = new PDDocument()) {
            for (int n : keep) {
                if (n > 0 && n <= doc.getNumberOfPages()) out.importPage(doc.getPage(n - 1));
            }
            out.save(dst.toFile());
        }
    }
}

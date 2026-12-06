package org.lilyscan.core.ingest;

import static org.bytedeco.leptonica.global.leptonica.IFF_PNG;
import static org.bytedeco.leptonica.global.leptonica.lept_free;
import static org.bytedeco.leptonica.global.leptonica.pixDestroy;
import static org.bytedeco.leptonica.global.leptonica.pixReadMem;
import static org.bytedeco.leptonica.global.leptonica.pixWriteMem;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacpp.PointerPointer;
import org.bytedeco.javacpp.SizeTPointer;
import org.bytedeco.leptonica.PIX;

/**
 * JPEG 2000 images (a PDF's {@code JPXDecode} streams), decoded with OpenJPEG through Leptonica,
 * the build Audiveris already ships for Tesseract. PDFBox's own decoder (JJ2000, through ImageIO)
 * fails on some scans, such as HathiTrust's, and the page then renders blank.
 */
public final class Jpx {
    private Jpx() {}

    /** The image in {@code data} (a JP2 file or a raw JPEG 2000 codestream), or null when it cannot be read. */
    public static BufferedImage decode(byte[] data) {
        PIX pix = pixReadMem(data, data.length);
        if (pix == null) return null;
        PointerPointer<BytePointer> out = new PointerPointer<>(1);
        SizeTPointer size = new SizeTPointer(1);
        try {
            if (pixWriteMem(out, size, pix, IFF_PNG) != 0) return null;
            BytePointer png = out.get(BytePointer.class, 0);
            byte[] bytes = new byte[(int) size.get()];
            png.get(bytes);
            lept_free(png);
            return javax.imageio.ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException e) {
            return null;
        } finally {
            pixDestroy(pix);
            out.close();
            size.close();
        }
    }
}

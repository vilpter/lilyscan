package org.lilyscan.core.prepare;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bytedeco.opencv.opencv_core.Mat;
import org.bytedeco.opencv.opencv_core.Size;
import org.lilyscan.core.runtime.Config;
import static org.bytedeco.opencv.global.opencv_imgcodecs.IMREAD_UNCHANGED;
import static org.bytedeco.opencv.global.opencv_imgcodecs.imread;
import static org.bytedeco.opencv.global.opencv_imgcodecs.imwrite;
import static org.bytedeco.opencv.global.opencv_imgproc.INTER_AREA;
import static org.bytedeco.opencv.global.opencv_imgproc.resize;

/**
 * The engine's image size limit ({@link Config#ENGINE_MAX_PIXELS}): Audiveris drops a sheet
 * with more pixels than that, so every page Lilyscan hands it is scaled down to fit first.
 */
public final class EngineLimit {
    private EngineLimit() {}

    /** Whether a {@code w} x {@code h} page is small enough for the engine. */
    public static boolean fits(long w, long h) {
        return w * h <= Config.ENGINE_MAX_PIXELS;
    }

    /**
     * The size a {@code w} x {@code h} page is scaled down to so that it fits (the same aspect,
     * to the pixel), or null when it already fits.
     */
    public static int[] size(int w, int h) {
        if (fits(w, h)) return null;
        double s = Math.sqrt((double) Config.ENGINE_MAX_PIXELS / ((double) w * h));
        return new int[] {Math.max(1, (int) Math.floor(w * s)), Math.max(1, (int) Math.floor(h * s))};
    }

    /** {@code gray} scaled down to fit (area-averaged), or {@code gray} itself when it fits. */
    static Np.F fit(Np.F gray) {
        int[] size = size(gray.w, gray.h);
        return size == null ? gray : PageImage.resize(gray, size[0], size[1], INTER_AREA);
    }

    /** Where {@link #fitImage} writes the scaled-down copy of {@code src} in {@code dir}. */
    public static Path fittedPath(Path src, Path dir) {
        String name = src.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dir.resolve((dot > 0 ? name.substring(0, dot) : name) + "-fit.png");
    }

    /**
     * The image {@code src} as the engine can read it: {@code src} itself when it fits, else a
     * scaled-down PNG copy written into {@code dir}.
     */
    public static Path fitImage(Path src, Path dir) throws IOException {
        Mat img = imread(src.toString(), IMREAD_UNCHANGED);
        if (img == null || img.empty()) return src; // not an image OpenCV reads: the engine says why
        int[] size = size(img.cols(), img.rows());
        if (size == null) return src;
        Mat out = new Mat();
        resize(img, out, new Size(size[0], size[1]), 0, 0, INTER_AREA);
        Files.createDirectories(dir);
        Path dst = fittedPath(src, dir);
        if (!imwrite(dst.toString(), out)) throw new IOException("cannot write " + dst);
        return dst;
    }
}

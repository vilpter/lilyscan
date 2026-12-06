package org.lilyscan.core.prepare;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineLimitTest {
    @TempDir Path dir;

    @Test
    void pagesWithinTheLimitAreLeftAlone() {
        assertNull(EngineLimit.size(4000, 5000)); // exactly 20 MP
        assertNull(EngineLimit.size(3400, 4400));
    }

    @Test
    void largerPagesAreScaledDownKeepingTheirShape() {
        int[] s = EngineLimit.size(5400, 7000);
        assertTrue((long) s[0] * s[1] <= 20_000_000L);
        assertTrue((long) (s[0] + 1) * (s[1] + 1) > 20_000_000L, "as large as fits");
        assertEquals(5400.0 / 7000, (double) s[0] / s[1], 1e-3);
    }

    @Test
    void fitImageCopiesOnlyWhatIsTooLarge() throws Exception {
        Path small = dir.resolve("small.png"), big = dir.resolve("big.png");
        ImageIO.write(new BufferedImage(100, 100, BufferedImage.TYPE_BYTE_GRAY), "png", small.toFile());
        ImageIO.write(new BufferedImage(6000, 4000, BufferedImage.TYPE_BYTE_GRAY), "png", big.toFile());
        assertEquals(small, EngineLimit.fitImage(small, dir.resolve("out")));
        Path fitted = EngineLimit.fitImage(big, dir.resolve("out"));
        assertEquals(EngineLimit.fittedPath(big, dir.resolve("out")), fitted);
        BufferedImage img = ImageIO.read(fitted.toFile());
        assertTrue((long) img.getWidth() * img.getHeight() <= 20_000_000L);
        assertEquals(1.5, (double) img.getWidth() / img.getHeight(), 1e-3);
    }
}

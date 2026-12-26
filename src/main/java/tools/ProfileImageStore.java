package tools;

import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Profile photos and profile backgrounds: one JPEG per account and kind. */
@ApplicationScoped
public class ProfileImageStore {

    public enum Kind {
        PHOTO(".jpg", 400), BACKGROUND("_background.jpg", 1200);

        private final String suffix;
        private final int maxEdge;

        Kind(String suffix, int maxEdge) {
            this.suffix = suffix;
            this.maxEdge = maxEdge;
        }
    }

    @ConfigProperty(name = "user.photos.upload-dir", defaultValue = "${user.home}/wildrovers-uploads/user-photos")
    String photoDir;

    @ConfigProperty(name = "user.backgrounds.upload-dir", defaultValue = "${user.home}/wildrovers-uploads/profile-backgrounds")
    String backgroundDir;

    /** Where the image of the account is stored, whether or not there is one. */
    public Path file(Kind kind, Long userId) {
        return Path.of(kind == Kind.PHOTO ? photoDir : backgroundDir, userId + kind.suffix);
    }

    /** Scales and stores an upload; false when it is not a readable image. */
    public boolean save(Kind kind, Long userId, Path upload) throws IOException {
        BufferedImage original = SafeImageReader.readOriented(upload.toFile(), 25_000_000L);
        if (original == null) return false;
        Path destination = file(kind, userId);
        Files.createDirectories(destination.getParent());
        // Converts alpha to a white background and fails loudly if nothing was written.
        SafeImageReader.write(scale(original, kind.maxEdge), "jpg", destination);
        return true;
    }

    public void delete(Kind kind, Long userId) throws IOException {
        Files.deleteIfExists(file(kind, userId));
    }

    private static BufferedImage scale(BufferedImage src, int maxDim) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= maxDim && h <= maxDim) return src;
        double ratio = (double) maxDim / Math.max(w, h);
        int newW = (int) Math.round(w * ratio);
        int newH = (int) Math.round(h * ratio);
        BufferedImage scaled = new BufferedImage(newW, newH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scaled.createGraphics();
        // JPEG has no alpha: paint transparent areas white instead of black.
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, newW, newH);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, newW, newH, null);
        g.dispose();
        return scaled;
    }
}

package tools;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Files of treasury receipts (Belege). Uploads are decoded and written again as JPEG or PNG, so
 * only plain image data is stored, under a random name chosen here. The directory should lie
 * outside any web root: the files are only served through the treasury resource.
 */
@ApplicationScoped
public class TreasuryReceiptStore {

    /** Long edge of a stored receipt: enough to read small print on a phone photo of a till receipt. */
    public static final int MAX_EDGE = 2560;
    /** Largest accepted source image; bigger ones are refused before their pixels are decoded. */
    public static final long MAX_PIXELS = 40_000_000L;

    private static final Pattern FILE_NAME = Pattern.compile("[0-9a-f-]{36}\\.(jpg|png)");

    @ConfigProperty(name = "treasury.receipts.upload-dir",
            defaultValue = "${user.home}/wildrovers-uploads/treasury-receipts")
    String uploadDir;

    /** A stored receipt: its file name and size after scaling. */
    public record Stored(String fileName, int width, int height) { }

    /**
     * Decodes the upload (upright, scaled to {@link #MAX_EDGE}) and stores it.
     *
     * @param requestedExtension extension of the uploaded file name, only used to keep PNGs as PNG
     * @return the stored file, or null when the upload is not an image ImageIO can read or has
     *         more than {@link #MAX_PIXELS} pixels
     * @throws IOException when the file cannot be written
     */
    public Stored save(java.io.File upload, String requestedExtension) throws IOException {
        String format = SafeImageReader.outputFormat(requestedExtension);
        BufferedImage image;
        try {
            image = SafeImageReader.readOriented(upload, MAX_PIXELS, MAX_EDGE, format);
        } catch (IOException | RuntimeException e) {
            // Corrupt data or too many pixels: not an image we accept.
            return null;
        }
        if (image == null) return null;
        String fileName = UUID.randomUUID() + "." + format;
        Path dir = dir();
        Files.createDirectories(dir);
        SafeImageReader.write(image, format, dir.resolve(fileName));
        return new Stored(fileName, image.getWidth(), image.getHeight());
    }

    /** The stored file, or null for a name this store would never have chosen. */
    public Path path(String fileName) {
        if (fileName == null || !FILE_NAME.matcher(fileName).matches()) return null;
        return dir().resolve(fileName);
    }

    /** Removes the file; a missing file is not an error. */
    public void delete(String fileName) {
        Path path = path(fileName);
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            Telemetry.warn("Could not delete treasury receipt file", "treasury.receipt.file", fileName);
        }
    }

    private Path dir() {
        return Paths.get(uploadDir.replace("${user.home}", System.getProperty("user.home")));
    }
}

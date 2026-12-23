package tools;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.awt.image.BufferedImage;
import java.util.Base64;
import java.util.UUID;
import io.opentelemetry.instrumentation.annotations.WithSpan;

/**
 * Extracts base64-encoded images from HTML content, saves them as files,
 * generates thumbnails, and replaces data: URIs with canonical image URLs.
 *
 * Upload layout:
 *   {uploadDir}/posts/{postId}/full/b64-{random}.{png|jpg}  — full resolution
 *   {uploadDir}/posts/{postId}/thumb/b64-{random}.{png|jpg} — max 400 px wide thumbnail
 *
 * Decoding is bounded: at most {@value #MAX_IMAGES} images per document, at most
 * {@value #MAX_IMAGE_BYTES} decoded bytes per image and {@value #MAX_PIXELS} pixels,
 * checked from the image header before any pixel data is allocated. Content beyond a limit is
 * refused with a message: an image that silently disappears is only noticed by the readers.
 */
@ApplicationScoped
public class ImageExtractor {


    static final int MAX_IMAGES = 10;
    static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    static final long MAX_PIXELS = 25_000_000L;
    /** Base64 inflates by 4/3; reject oversized payloads before decoding them. */
    private static final int MAX_BASE64_CHARS = (MAX_IMAGE_BYTES / 3 + 1) * 4;

    private static final String IMG_OPEN = "<img";
    private static final String DATA_SRC = "src=\"data:image/";
    private static final String BASE64_MARKER = ";base64,";

    /** An {@code <img ... src="data:image/TYPE;base64,DATA" ...>} tag: where it is and what it carries. */
    record DataImageTag(int start, int end, String type, String data) { }

    /**
     * Finds the next {@code <img>} tag at or after {@code from} that embeds a base64 image. A linear
     * replacement for the former regex {@code <img[^>]+src="data:image/TYPE;base64,DATA"[^>]*>}, whose
     * backtracking made input such as a megabyte of {@code "<img "} take minutes (ReDoS). Every
     * {@code <img} is looked at once: its tag ends at the next {@code '>'} (no {@code '>'} left: no
     * more tags), and inside that tag the last well-formed {@code src="data:image/..."} wins, as it
     * did with the greedy {@code [^>]+}.
     *
     * @return the tag, or null when there is none
     */
    static DataImageTag findDataImageTag(String html, int from) {
        int pos = from;
        while (true) {
            int start = indexOfIgnoreCase(html, IMG_OPEN, pos);
            if (start < 0) return null;
            int end = html.indexOf('>', start + IMG_OPEN.length());
            if (end < 0) return null;

            String type = null;
            String data = null;
            // At least one character must sit between "<img" and "src".
            int search = start + IMG_OPEN.length() + 1;
            while (search < end) {
                int src = indexOfIgnoreCase(html, DATA_SRC, search);
                if (src < 0 || src >= end) break;
                int typeStart = src + DATA_SRC.length();
                int typeEnd = typeStart;
                while (typeEnd < end && isTypeChar(html.charAt(typeEnd))) typeEnd++;
                int dataStart = typeEnd + BASE64_MARKER.length();
                if (typeEnd > typeStart && html.regionMatches(true, typeEnd, BASE64_MARKER, 0, BASE64_MARKER.length())
                        && dataStart <= end) {
                    int quote = html.indexOf('"', dataStart);
                    if (quote > dataStart && quote < end) {
                        type = html.substring(typeStart, typeEnd);
                        data = html.substring(dataStart, quote);
                    }
                }
                search = src + 1;
            }
            if (type != null) return new DataImageTag(start, end, type, data);
            pos = end + 1;
        }
    }

    private static boolean isTypeChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '+';
    }

    /** Like {@code String.indexOf}, ignoring case, in time linear in the text length. */
    private static int indexOfIgnoreCase(String text, String needle, int from) {
        int last = text.length() - needle.length();
        for (int i = Math.max(0, from); i <= last; i++) {
            if (text.regionMatches(true, i, needle, 0, needle.length())) return i;
        }
        return -1;
    }

    private static jakarta.ws.rs.WebApplicationException refused(String message) {
        return new jakarta.ws.rs.WebApplicationException(jakarta.ws.rs.core.Response.status(400).entity(message).build());
    }

    @Inject
    ForumImageStore imageStore;

    @Inject
    ImageDecodeGate decodeGate;

    /**
     * Scans HTML for base64 images, saves them to disk, and returns the content with
     * data: URIs replaced by canonical /forum/img/... URLs. Answers 400 when an image exceeds
     * the limits or cannot be read.
     */
    @WithSpan
    public String extractAndSaveImages(String html, Long postId, Long authorId) {
        return extractAndSaveImages(html, postId == null ? null : String.valueOf(postId), authorId, null);
    }

    /**
     * Like {@link #extractAndSaveImages(String, Long, Long)} for any image directory id (a post id
     * or a {@code tmp_{user}_{ts}} id). The file name of every saved image is added to
     * {@code savedFiles} when it is not null, so a caller can delete them again if the request fails.
     */
    @WithSpan
    public String extractAndSaveImages(String html, String dirId, Long authorId, java.util.List<String> savedFiles) {
        if (html == null || dirId == null || !html.contains("data:image")) {
            return html;
        }
        String postId = dirId;

        StringBuilder sb = new StringBuilder();
        int imgIndex = 0;
        int copied = 0;
        java.util.Map<Integer, String> savedNames = new java.util.HashMap<>();

        DataImageTag tag;
        while ((tag = findDataImageTag(html, copied)) != null) {
            String b64data = tag.data();
            String format = SafeImageReader.outputFormat(tag.type());
            String replacement = "";
            if (imgIndex >= MAX_IMAGES) {
                Telemetry.warn("Too many embedded images", "forum.post.id", postId, "image.index", imgIndex, "image.limit", MAX_IMAGES);
                throw refused("Höchstens " + MAX_IMAGES + " Bilder können auf einmal eingefügt werden."
                        + " Lade weitere Bilder über den Bild-Knopf hoch.");
            } else if (b64data.length() > MAX_BASE64_CHARS) {
                Telemetry.warn("Oversized embedded image", "forum.post.id", postId, "image.index", imgIndex, "image.base64_length", b64data.length());
                throw refused("Eingefügtes Bild " + (imgIndex + 1) + " ist zu groß (eingefügt höchstens 5 MB)."
                        + " Lade es über den Bild-Knopf hoch.");
            } else {
                try {
                    byte[] imageBytes = Base64.getMimeDecoder().decode(b64data);
                    final int index = imgIndex;
                    BufferedImage original = imageBytes.length > MAX_IMAGE_BYTES ? null : decodeGate.call(() -> {
                        BufferedImage decoded = SafeImageReader.readOriented(imageBytes, MAX_PIXELS, ForumImageStore.FULL_MAX_EDGE, format);
                        if (decoded != null) {
                            // Saved while the slot is held: encoding the scaled copies needs memory too.
                            String name = "b64-" + UUID.randomUUID() + "." + format;
                            imageStore.saveImage(decoded, format, dirId, name, authorId);
                            savedNames.put(index, name);
                            if (savedFiles != null) savedFiles.add(name);
                        }
                        return decoded;
                    });
                    if (original == null) {
                        Telemetry.warn("Could not decode embedded image", "forum.post.id", postId, "image.index", imgIndex, "image.format", format);
                        throw refused("Eingefügtes Bild " + (imgIndex + 1) + " konnte nicht gelesen werden. Entferne es oder füge es"
                                + " als JPG oder PNG ein.");
                    } else {
                        String filename = savedNames.get(imgIndex);

                        String fullUrl = ForumImageStore.canonicalPath(dirId, "full", filename);
                        String thumbUrl = ForumImageStore.canonicalPath(dirId, "thumb", filename);
                        replacement = "<a href=\"" + fullUrl + "\" target=\"_blank\">"
                            + "<img src=\"" + thumbUrl + "\" alt=\"Beitragsbild\">"
                            + "</a>";
                        Telemetry.event("image.saved", "forum.post.id", postId, "image.index", imgIndex, "image.format", format,
                                "image.width", original.getWidth(), "image.height", original.getHeight());
                    }
                } catch (jakarta.ws.rs.WebApplicationException e) {
                    throw e;
                } catch (Exception e) {
                    Telemetry.warn("Rejected embedded image", e, "forum.post.id", postId, "image.index", imgIndex);
                    throw refused("Eingefügtes Bild " + (imgIndex + 1) + " konnte nicht gelesen werden. Entferne es oder füge es"
                            + " als JPG oder PNG ein.");
                }
            }
            imgIndex++;
            sb.append(html, copied, tag.start()).append(replacement);
            copied = tag.end() + 1;
        }
        sb.append(html, copied, html.length());
        return sb.toString();
    }
}

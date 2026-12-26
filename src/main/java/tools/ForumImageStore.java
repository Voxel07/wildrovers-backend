package tools;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Storage and upload lifecycle of forum images; {@link ForumImageUrls} handles their URLs.
 *
 * <p>
 * Editor uploads land in {@code posts/tmp_{userId}_{ts}/} and are only readable by the uploader.
 * When a post or answer is saved, the uploader's referenced uploads are moved into
 * {@code posts/{postId}/} so that reads are authorised by that post's category.
 */
@ApplicationScoped
public class ForumImageStore {

    public static final String ID_PATTERN = "[0-9]{1,18}|tmp_[0-9]{1,18}_[0-9]{1,18}";
    public static final String FILE_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,120}";
    private static final Pattern TMP_ID = Pattern.compile("tmp_([0-9]{1,18})_([0-9]{1,18})");

    /** Any mention of a forum image path, used to decide which files are still in use. */
    private static final Pattern IMAGE_REFERENCE = Pattern.compile(
            "/forum/img/(" + ID_PATTERN + ")/(?:full|thumb)/(" + FILE_PATTERN + ")", Pattern.CASE_INSENSITIVE);
    /** Longest stored post or answer (HTML after image extraction and sanitising), in characters. */
    public static final int MAX_CONTENT_CHARS = 200_000;
    public static final String CONTENT_TOO_LONG = "Der Beitrag ist zu lang.";
    public static final String ATTACH_FAILED = "Ein Bild konnte nicht gespeichert werden. Bitte versuche es erneut.";
    /** Longest side of stored full-size images; larger uploads are scaled down. */
    public static final int FULL_MAX_EDGE = 2560;

    @ConfigProperty(name = "forum.images.upload-dir", defaultValue = "${user.home}/wildrovers-uploads/forum")
    String uploadDir;

    @Inject
    jakarta.transaction.TransactionSynchronizationRegistry transactions;

    @Inject
    ImageExtractor imageExtractor;

    @Inject
    HtmlSanitizer htmlSanitizer;

    @Inject
    ForumImageUrls imageUrls;

    @Inject
    ForumImageQuota imageQuota;

    // ── Content preparation (write path) ────────────────────────────────────────

    /**
     * Content that went through the CPU- and IO-heavy part of saving (image decoding, resizing and
     * writing, sanitising) before a database transaction was opened. Its images live in a temporary
     * upload directory of the author; {@link #attachPrepared} moves them into the post's directory
     * inside the (short) transaction. If the request fails, {@link #discard} deletes the files that
     * were written for it.
     */
    private record UploadMove(Path source, Path target) { }

    public static final class PreparedContent {
        private final String html;
        private final String tmpId;
        private final java.util.List<String> extractedFiles;
        private volatile Long attachedPostId;
        private final java.util.List<UploadMove> moves = new java.util.ArrayList<>();

        PreparedContent(String html, String tmpId, java.util.List<String> extractedFiles) {
            this.html = html;
            this.tmpId = tmpId;
            this.extractedFiles = extractedFiles;
        }

        /** Sanitised content; embedded images already point at the (temporary) stored files. */
        public String html() {
            return html;
        }

        /** Files this request extracted from base64 images (empty when the content had none). */
        public java.util.List<String> extractedFiles() {
            return extractedFiles;
        }
    }


    /**
     * First half of saving content, to be run <em>before</em> a database transaction is opened:
     * embedded base64 images are decoded, resized and saved (into a temporary directory of the
     * author, because the post id is not known yet), then the HTML is sanitised and made canonical
     * and the length limit is checked. Fails with 400/429/503/507 like {@link #prepareContent}.
     */
    public PreparedContent prepareDetached(String rawHtml, Long authorId) {
        String tmpId = null;
        java.util.List<String> saved = new java.util.ArrayList<>();
        if (rawHtml != null && authorId != null && rawHtml.contains("data:image")) {
            // Millisecond timestamp as everywhere else; the random file names keep parallel requests apart.
            tmpId = "tmp_" + authorId + "_" + System.currentTimeMillis();
        }
        try {
            String html = imageExtractor.extractAndSaveImages(rawHtml, tmpId, authorId, saved);
            html = htmlSanitizer.sanitize(html);
            html = imageUrls.canonicalize(html);
            checkLength(html);
            return new PreparedContent(html, tmpId, saved);
        } catch (RuntimeException e) {
            deleteExtracted(tmpId, saved, null);
            throw e;
        }
    }

    /**
     * Second half, run inside the transaction once the post id is known: moves the author's
     * temporary uploads (including the ones just extracted) into the post's directory and
     * rewrites the URLs. Only cheap file moves happen here.
     */
    public String attachPrepared(PreparedContent prepared, Long postId, Long authorId) {
        // Also cover a rollback of an enclosing transaction, including a failure at commit.
        if (transactions.getTransactionKey() != null) {
            transactions.registerInterposedSynchronization(new jakarta.transaction.Synchronization() {
                public void beforeCompletion() { }
                public void afterCompletion(int status) {
                    if (status != jakarta.transaction.Status.STATUS_COMMITTED) discard(prepared);
                }
            });
        }
        prepared.attachedPostId = postId;
        String html = attachUploads(prepared.html, postId, authorId, prepared.moves);
        checkLength(html);
        return html;
    }

    /** Deletes the files written for content whose transaction did not commit. */
    public void discard(PreparedContent prepared) {
        if (prepared == null) return;
        // Restore editor uploads first; extracted files are then removed from their original tmp paths.
        for (int i = prepared.moves.size() - 1; i >= 0; i--) {
            UploadMove move = prepared.moves.get(i);
            try {
                if (Files.exists(move.target())) {
                    Files.createDirectories(move.source().getParent());
                    Files.move(move.target(), move.source(), StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                Telemetry.warn("Could not restore upload after rollback", e, "forum.upload.path", move.target());
            }
        }
        prepared.moves.clear();
        deleteExtracted(prepared.tmpId, prepared.extractedFiles, prepared.attachedPostId);
    }

    private void deleteExtracted(String tmpId, java.util.List<String> files, Long attachedPostId) {
        if (tmpId == null || files == null || files.isEmpty()) return;
        Matcher tmp = TMP_ID.matcher(tmpId);
        if (!tmp.matches()) return;
        long freed = 0;
        try {
            Path root = postsRoot();
            for (String file : files) {
                for (String variant : new String[] { "full", "thumb" }) {
                    freed += deleteCounting(root.resolve(tmpId).resolve(variant).resolve(file));
                    if (attachedPostId != null) {
                        freed += deleteCounting(root.resolve(String.valueOf(attachedPostId)).resolve(variant)
                                .resolve(tmp.group(2) + "-" + file));
                    }
                }
            }
            for (String variant : new String[] { "full", "thumb" }) deleteIfEmpty(root.resolve(tmpId).resolve(variant));
            deleteIfEmpty(root.resolve(tmpId));
        } catch (IOException | RuntimeException e) {
            Telemetry.warn("Could not delete images of a failed request", e, "forum.upload.id", tmpId);
        } finally {
            imageQuota.released(freed);
        }
    }

    private static long deleteCounting(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return 0;
        long size = Files.size(file);
        return Files.deleteIfExists(file) ? size : 0;
    }

    private static void checkLength(String html) {
        if (html != null && html.length() > MAX_CONTENT_CHARS) {
            throw new jakarta.ws.rs.WebApplicationException(
                    jakarta.ws.rs.core.Response.status(400).entity(CONTENT_TOO_LONG).build());
        }
    }

    /**
     * Turns user-submitted HTML into the stored representation in one go (for callers that are
     * already inside a transaction and only handle generated content): extraction, sanitising,
     * canonical URLs and attaching the author's uploads.
     */
    public String prepareContent(String rawHtml, Long postId, Long authorId) {
        PreparedContent prepared = prepareDetached(rawHtml, authorId);
        try {
            return attachPrepared(prepared, postId, authorId);
        } catch (RuntimeException e) {
            discard(prepared);
            throw e;
        }
    }

    /**
     * Moves the author's referenced temporary uploads into the post's directory and rewrites the
     * URLs. Uploads of other users are never moved.
     */
    private String attachUploads(String html, Long postId, Long authorId, java.util.List<UploadMove> moves) {
        if (html == null || postId == null || authorId == null || !html.contains("/forum/img/tmp_")) return html;
        Map<String, String> moved = new HashMap<>();
        Matcher m = ForumImageUrls.IMAGE_URL_ATTRIBUTE.matcher(html);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String id = m.group(3);
            Matcher tmp = TMP_ID.matcher(id);
            String replacement = m.group(0);
            if (tmp.matches() && tmp.group(1).equals(String.valueOf(authorId))) {
                String file = m.group(5);
                String key = id + "/" + file;
                String newName = moved.computeIfAbsent(key, _ -> moveUpload(id, tmp.group(2), file, postId, moves));
                if (newName != null) {
                    replacement = m.group(1) + "=" + m.group(2)
                            + ForumImageUrls.canonicalPath(String.valueOf(postId), m.group(4), newName) + m.group(2);
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String moveUpload(String tmpId, String timestamp, String file, Long postId, java.util.List<UploadMove> moves) {
        String newName = timestamp + "-" + file;
        try {
            Path tmpDir = postsRoot().resolve(tmpId);
            boolean any = false;
            for (String variant : new String[] { "full", "thumb" }) {
                Path source = tmpDir.resolve(variant).resolve(file);
                if (!Files.isRegularFile(source)) continue;
                Path target = createDir(String.valueOf(postId), variant).resolve(newName);
                try {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                } catch (NoSuchFileException _) {
                    continue; // gone since the check above: nothing to attach
                }
                moves.add(new UploadMove(source, target));
                any = true;
            }
            deleteIfEmpty(tmpDir.resolve("full"));
            deleteIfEmpty(tmpDir.resolve("thumb"));
            deleteIfEmpty(tmpDir);
            return any ? newName : null;
        } catch (IOException e) {
            // Saving anyway would leave a temporary URL that no reader is allowed to load.
            Telemetry.warn("Could not attach upload to post", e, "forum.post.id", postId, "forum.upload.id", tmpId);
            throw new jakarta.ws.rs.WebApplicationException(
                    jakarta.ws.rs.core.Response.status(500).entity(ATTACH_FAILED).build());
        }
    }

    private static void deleteIfEmpty(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            if (entries.iterator().hasNext()) return;
        }
        Files.deleteIfExists(dir);
    }

    public void saveImage(java.awt.image.BufferedImage image, String format, String id, String filename, Long userId)
            throws IOException {
        imageQuota.store(image, format, postsRoot(), id, filename, userId);
    }

    /**
     * Adds every forum image referenced by {@code html} to {@code into}, keyed by image directory
     * id (post id or tmp id) with the set of referenced file names.
     */
    public static void collectReferences(String html, Map<String, java.util.Set<String>> into) {
        if (html == null || !html.contains("/forum/img/")) return;
        // Deliberately loose (any origin, attribute or quoting): a missed reference deletes a live image.
        Matcher m = IMAGE_REFERENCE.matcher(html);
        while (m.find()) {
            into.computeIfAbsent(m.group(1), _ -> new java.util.HashSet<>()).add(m.group(2));
        }
    }

    /** Owner (user id) of a temporary upload directory, or null for post directories. */
    public static Long tmpOwner(String id) {
        Matcher tmp = TMP_ID.matcher(id);
        return tmp.matches() ? Long.valueOf(tmp.group(1)) : null;
    }

    // ── Files ───────────────────────────────────────────────────────────────────

    public Path postsRoot() {
        String base = uploadDir.replace("${user.home}", System.getProperty("user.home"));
        return Paths.get(base, "posts").toAbsolutePath().normalize();
    }

    /** Resolves an image file, or null if the path is invalid. */
    public Path resolve(String id, String variant, String file) {
        if (id == null || variant == null || file == null || !id.matches(ID_PATTERN)
                || !("full".equals(variant) || "thumb".equals(variant)) || !file.matches(FILE_PATTERN)
                || file.contains("..")) {
            return null;
        }
        Path root = postsRoot();
        Path requested = root.resolve(id).resolve(variant).resolve(file).normalize();
        return requested.startsWith(root) ? requested : null;
    }

    public Path createDir(String id, String variant) throws IOException {
        Path dir = postsRoot().resolve(id).resolve(variant);
        Files.createDirectories(dir);
        try {
            Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (UnsupportedOperationException _) { /* Windows */ }
        return dir;
    }
}

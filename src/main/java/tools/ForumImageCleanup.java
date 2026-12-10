package tools;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import io.quarkus.narayana.jta.QuarkusTransaction;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Removes forum image files that no post or answer references any more: images of deleted
 * posts/topics/categories/users, images edited out of a post, and editor uploads that were never
 * attached to a post. A file is only deleted when no stored content mentions its path. Running as a sweep covers every deletion path (including native SQL bulk
 * deletes) without coupling file I/O to database transactions.
 */
@ApplicationScoped
public class ForumImageCleanup {

    /** Files younger than this are kept: their post/answer may not be committed yet. */
    static final Duration MIN_AGE = Duration.ofHours(1);
    /** Unattached editor uploads are kept this long so drafts can still be saved. */
    static final Duration TMP_MAX_AGE = Duration.ofHours(24);

    @Inject
    ForumImageStore imageStore;

    @Inject
    ForumImageQuota imageQuota;

    @Inject
    EntityManager em;

    @Scheduled(cron = "${forum.images.cleanup-cron:0 30 3 * * ?}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void scheduledCleanup() {
        try {
            int removed = cleanup(Instant.now());
            Telemetry.attr("forum.images.removed", removed);
        } catch (Exception e) {
            Telemetry.error("Forum image cleanup failed", e);
        }
    }

    /**
     * Runs one sweep and returns the number of deleted files. The references are read in a short
     * transaction, page by page (never the whole content of the forum in memory); the file sweep
     * itself runs outside any transaction.
     */
    public int cleanup(Instant now) throws IOException {
        Path root = imageStore.postsRoot();
        if (!Files.isDirectory(root)) return 0;

        Map<String, Set<String>> referenced = new HashMap<>();
        QuarkusTransaction.requiringNew().run(() -> {
            collect("ForumPost p", "p", referenced);
            collect("ForumAnswer a", "a", referenced);
        });

        int removed = 0;
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(root)) {
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir)) continue;
                String id = dir.getFileName().toString();
                if (!id.matches(ForumImageStore.ID_PATTERN)) continue;
                // Older posts reference tmp_* uploads directly, so tmp files are kept while referenced.
                Duration minAge = id.startsWith("tmp_") ? TMP_MAX_AGE : MIN_AGE;
                Set<String> keep = referenced.getOrDefault(id, Set.of());
                for (String variant : new String[] { "full", "thumb" }) {
                    Path variantDir = dir.resolve(variant);
                    if (!Files.isDirectory(variantDir)) continue;
                    try (DirectoryStream<Path> files = Files.newDirectoryStream(variantDir)) {
                        for (Path file : files) {
                            if (Files.isRegularFile(file) && !keep.contains(file.getFileName().toString())
                                    && olderThan(file, now, minAge)) {
                                Files.deleteIfExists(file);
                                removed++;
                            }
                        }
                    }
                    deleteIfEmpty(variantDir);
                }
                deleteIfEmpty(dir);
            }
        }
        // The sweep changed the disk; bring the running quota total in line with it.
        imageQuota.recompute(root);
        return removed;
    }

    private static final int PAGE_SIZE = 200;

    /** Reads the contents that mention forum images in id-ordered pages and keeps only the file references. */
    private void collect(String from, String alias, Map<String, Set<String>> into) {
        long lastId = 0;
        while (true) {
            List<Object[]> page = em.createQuery("SELECT " + alias + ".id, " + alias + ".content FROM " + from
                    + " WHERE " + alias + ".content LIKE '%/forum/img/%' AND " + alias + ".id > :last ORDER BY "
                    + alias + ".id", Object[].class)
                    .setParameter("last", lastId)
                    .setMaxResults(PAGE_SIZE)
                    .getResultList();
            for (Object[] row : page) {
                lastId = (Long) row[0];
                ForumImageStore.collectReferences((String) row[1], into);
            }
            if (page.size() < PAGE_SIZE) return;
        }
    }

    /** True when the path and everything below it were last modified before {@code now - age}. */
    private static boolean olderThan(Path path, Instant now, Duration age) throws IOException {
        Instant limit = now.minus(age);
        try (Stream<Path> paths = Files.walk(path)) {
            return paths.allMatch(p -> {
                try {
                    return Files.getLastModifiedTime(p).toInstant().isBefore(limit);
                } catch (IOException e) {
                    return false;
                }
            });
        }
    }

    private static void deleteIfEmpty(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            if (entries.iterator().hasNext()) return;
        }
        Files.deleteIfExists(dir);
    }
}

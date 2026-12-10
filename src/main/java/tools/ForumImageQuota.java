package tools;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

/** Disk-backed limits shared by editor and base64 uploads, retained across restarts. */
@ApplicationScoped
public class ForumImageQuota {
    @ConfigProperty(name = "forum.images.max-storage-bytes", defaultValue = "2147483648")
    long maxStorageBytes;

    @ConfigProperty(name = "forum.images.max-user-daily-bytes", defaultValue = "52428800")
    long maxUserDailyBytes;

    /** Serialises the quota decision (check and reservation) inside this process. */
    private final Object lock = new Object();

    /**
     * Bytes under the upload root, kept as a running total instead of walking the whole tree on
     * every upload. Initialised lazily by one walk (and for another root only when the root
     * changes, which tests do), adjusted by {@link #store} and {@link #released}, and recomputed
     * by the nightly cleanup ({@link #recompute}). Guarded by {@link #lock} for initialisation.
     */
    private final AtomicLong usedBytes = new AtomicLong();
    private volatile Path totalRoot;
    /** Guarded by lock; includes reservations, completed writes and releases. */
    private long generation;
    private int writesInProgress;

    /**
     * Encodes the image (full size and thumbnail) into temporary files first, then holds the lock
     * only for the quota check and the reservation, and copies the files into place afterwards.
     */
    public void store(BufferedImage image, String format, Path root, String id, String filename, Long userId)
            throws IOException {
        if (userId == null || userId <= 0 || !id.matches(ForumImageStore.ID_PATTERN)
                || !filename.matches(ForumImageStore.FILE_PATTERN)) throw new IOException("Invalid image owner or path");
        // Encode outside the upload volume and outside any lock, so rejected files never exceed its
        // storage budget and a slow encode never blocks other uploads.
        Path full = Files.createTempFile("forum-full-", "." + format);
        Path thumb = Files.createTempFile("forum-thumb-", "." + format);
        try {
            SafeImageReader.write(image, format, full);
            SafeImageReader.write(SafeImageReader.scaleToWidth(image, 400, format), format, thumb);
            long bytes = Files.size(full) + Files.size(thumb);
            Path fullTarget = root.resolve(id).resolve("full").resolve(filename);
            Path thumbTarget = root.resolve(id).resolve("thumb").resolve(filename);
            reserve(root, userId, bytes, fullTarget, thumbTarget);
            try {
                Files.createDirectories(fullTarget.getParent());
                Files.createDirectories(thumbTarget.getParent());
                Files.copy(full, fullTarget);
                Files.copy(thumb, thumbTarget);
            } catch (IOException | RuntimeException e) {
                Files.deleteIfExists(fullTarget);
                Files.deleteIfExists(thumbTarget);
                released(bytes);
                throw e;
            } finally {
                synchronized (lock) {
                    writesInProgress--;
                    generation++;
                }
            }
        } finally {
            Files.deleteIfExists(full);
            Files.deleteIfExists(thumb);
        }
    }

    /** Quota check plus reservation of {@code bytes}; the only part that runs under the lock. */
    private void reserve(Path root, Long userId, long bytes, Path fullTarget, Path thumbTarget) throws IOException {
        Path usageDir = root.getParent().resolve("upload-usage");
        Files.createDirectories(usageDir);
        synchronized (lock) {
            // Also serialises writers in other backend processes sharing the same upload volume.
            try (FileChannel channel = FileChannel.open(usageDir.resolve("quota.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var fileLock = channel.lock()) {
                Path counter = usageDir.resolve(userId + ".txt");
                String day = LocalDate.now(ZoneOffset.UTC).toString();
                long daily = 0;
                if (Files.exists(counter)) {
                    String[] stored = Files.readString(counter).split("\n");
                    if (stored.length != 2) throw new IOException("Invalid upload usage counter");
                    if (stored[0].equals(day)) daily = Long.parseLong(stored[1]);
                }
                if (maxUserDailyBytes <= 0 || bytes > maxUserDailyBytes - daily) {
                    throw new WebApplicationException(Response.status(429)
                            .entity("Das tägliche Bilderlimit wurde erreicht.").build());
                }
                long used = currentTotal(root);
                if (maxStorageBytes <= 0 || bytes > maxStorageBytes - used) {
                    throw new WebApplicationException(Response.status(507)
                            .entity("Der Bildspeicher ist voll. Bitte die Administration kontaktieren.").build());
                }
                if (Files.exists(fullTarget) || Files.exists(thumbTarget)) {
                    throw new java.nio.file.FileAlreadyExistsException(fullTarget.getFileName().toString());
                }
                // Reserve before copying; failed writes conservatively count towards today's limit.
                Files.writeString(counter, day + "\n" + (daily + bytes));
                usedBytes.addAndGet(bytes);
                generation++;
                writesInProgress++;
            }
        }
    }

    /** The running total; walks the tree only the first time (or for a different root). Call under {@link #lock}. */
    private long currentTotal(Path root) throws IOException {
        if (!root.equals(totalRoot)) {
            usedBytes.set(walk(root));
            totalRoot = root;
        }
        return usedBytes.get();
    }

    /** Called after image files were deleted outside the nightly cleanup (e.g. a rolled-back post). */
    public void released(long bytes) {
        synchronized (lock) {
            generation++;
            if (bytes > 0 && totalRoot != null) usedBytes.addAndGet(-bytes);
        }
    }

    /** Recomputes the running total from disk; the nightly cleanup calls it after its sweep. */
    public void recompute(Path root) throws IOException {
        long started;
        synchronized (lock) {
            if (writesInProgress != 0) return;
            started = generation;
        }
        long fresh = walkTotal(root);
        synchronized (lock) {
            // Keep the reservation-aware running total if any mutation overlapped this walk.
            if (generation != started || writesInProgress != 0) return;
            usedBytes.set(fresh);
            totalRoot = root;
            generation++;
        }
    }

    long walkTotal(Path root) throws IOException {
        return walk(root);
    }

    private static long walk(Path root) throws IOException {
        long used = 0;
        if (Files.isDirectory(root)) {
            try (var paths = Files.walk(root)) {
                for (Path file : (Iterable<Path>) paths::iterator) {
                    if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                        try { used += Files.size(file); }
                        catch (java.nio.file.NoSuchFileException ignored) { /* concurrent delete */ }
                    }
                }
            }
        }
        return used;
    }
}

package tools;

import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ForumImageRollbackTest {
    @TempDir Path directory;

    @Test void aFailedMoveFailsTheSaveAndRestoresTheUploads() throws Exception {
        ForumImageStore store = new ForumImageStore();
        store.uploadDir = directory.toString(); store.imageQuota = new ForumImageQuota();
        store.transactions = (TransactionSynchronizationRegistry) java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] { TransactionSynchronizationRegistry.class },
            (proxy, method, args) -> null);
        for (String variant : List.of("full", "thumb")) {
            Path file = store.postsRoot().resolve("tmp_1_100").resolve(variant).resolve("a.png");
            Files.createDirectories(file.getParent()); Files.writeString(file, variant);
        }
        // A file where the post's thumbnail directory belongs: the second move fails.
        Files.createDirectories(store.postsRoot().resolve("42"));
        Files.writeString(store.postsRoot().resolve("42/thumb"), "in the way");
        ForumImageStore.PreparedContent content = new ForumImageStore.PreparedContent(
            "<img src=\"/forum/img/tmp_1_100/thumb/a.png\">", null, List.of());

        var failure = assertThrows(jakarta.ws.rs.WebApplicationException.class,
            () -> store.attachPrepared(content, 42L, 1L));
        assertEquals(500, failure.getResponse().getStatus());
        store.discard(content);
        for (String variant : List.of("full", "thumb")) {
            assertEquals(variant, Files.readString(store.postsRoot().resolve("tmp_1_100").resolve(variant).resolve("a.png")));
        }
        assertFalse(Files.exists(store.postsRoot().resolve("42/full/100-a.png")));
    }

    @Test void rollbackRestoresEditorUploadsAndDeletesOnlyNewlyExtractedFiles() throws Exception {
        ForumImageStore store = new ForumImageStore();
        store.uploadDir = directory.toString(); store.imageQuota = new ForumImageQuota();
        Synchronization[] callback = new Synchronization[1];
        store.transactions = (TransactionSynchronizationRegistry) java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] { TransactionSynchronizationRegistry.class },
            (proxy, method, args) -> {
                if (method.getName().equals("getTransactionKey")) return this;
                if (method.getName().equals("registerInterposedSynchronization")) callback[0] = (Synchronization) args[0];
                return null;
            });
        String editor = "tmp_1_100", extracted = "tmp_1_200";
        for (String id : List.of(editor, extracted)) {
            for (String variant : List.of("full", "thumb")) {
                Path file = store.postsRoot().resolve(id).resolve(variant).resolve("a.png");
                Files.createDirectories(file.getParent()); Files.writeString(file, id + variant);
            }
        }
        ForumImageStore.PreparedContent content = new ForumImageStore.PreparedContent(
            "<img src=\"/forum/img/" + editor + "/thumb/a.png\"><img src=\"/forum/img/" + extracted + "/thumb/a.png\">",
            extracted, List.of("a.png"));
        String attached = store.attachPrepared(content, 42L, 1L);
        assertTrue(attached.contains("/42/thumb/100-a.png"));
        assertFalse(Files.exists(store.postsRoot().resolve(editor).resolve("full/a.png")));
        assertNotNull(callback[0]);
        callback[0].afterCompletion(Status.STATUS_ROLLEDBACK);
        store.discard(content);
        for (String variant : List.of("full", "thumb")) {
            assertEquals(editor + variant, Files.readString(store.postsRoot().resolve(editor).resolve(variant).resolve("a.png")));
            assertFalse(Files.exists(store.postsRoot().resolve(extracted).resolve(variant).resolve("a.png")));
            assertFalse(Files.exists(store.postsRoot().resolve("42").resolve(variant).resolve("100-a.png")));
            assertFalse(Files.exists(store.postsRoot().resolve("42").resolve(variant).resolve("200-a.png")));
        }
    }
}

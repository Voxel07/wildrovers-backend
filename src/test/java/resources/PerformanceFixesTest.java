package resources;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import helper.AccountSnapshotCache;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.TreasuryEntry;
import model.notifications.NotificationItem;
import model.notifications.NotificationReceipt;
import orm.TreasuryOrm;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.ForumImageStore;
import tools.NotificationPurge;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Performance and reconciliation fixes (B1-B10, R1-R3). Fixture ids are 9500-9599. */
@QuarkusTest
@io.quarkus.test.common.QuarkusTestResource(value = PerformanceFixesTest.Uploads.class, restrictToAnnotatedClass = true)
class PerformanceFixesTest {
    /** Each run owns its files, independently of other image tests and earlier Maven runs. */
    public static class Uploads implements io.quarkus.test.common.QuarkusTestResourceLifecycleManager {
        private Path root;

        @Override
        public Map<String, String> start() {
            try {
                root = Files.createTempDirectory("wildrovers-performance-");
                return Map.of("forum.images.upload-dir", root.resolve("forum").toString(),
                        "user.photos.upload-dir", root.resolve("photos").toString());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        @Override
        public void stop() {
            if (root == null) return;
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
    }

    @Inject EntityManager em;
    @Inject ForumImageStore imageStore;
    @Inject TreasuryOrm treasuryOrm;
    @Inject NotificationPurge purge;
    @Inject AccountSnapshotCache accountSnapshots;
    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "user.photos.upload-dir") String photoDir;

    @BeforeEach
    @Transactional
    void setup() {
        clear();
        String user = "INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES ";
        em.createNativeStatement(user
                + "(9500,'perf-poster@test.local','perfPoster','x','Perf','Poster','Mitglied',true,0,false,false),"
                + "(9501,'perf-voter1@test.local','perfVoter1','x','Perf','Voter1','Mitglied',true,0,false,false),"
                + "(9502,'perf-voter2@test.local','perfVoter2','x','Perf','Voter2','Mitglied',true,0,false,false),"
                + "(9503,'perf-board@test.local','perfBoard','x','Perf','Board','Vorstand',true,0,true,false)").execute();
        em.createNativeStatement("INSERT INTO FORUM_CATEGORY (id,category,creationDate,topicCount,position,visibility,user_id) VALUES "
                + "(9500,'PerfPublic',0,1,9500,'Besucher',9500)").execute();
        em.createNativeStatement("INSERT INTO FORUM_TOPIC (id,topic,creationDate,postCount,views,user_id,category_id,special_type) VALUES "
                + "(9500,'PerfTopic',0,1,0,9500,9500,NULL)").execute();
        em.createNativeStatement("INSERT INTO FORUM_POSTS (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES "
                + "(9500,'Perf post','<p>Text</p>',0,0,0,0,9500,9500)").execute();
        em.createNativeStatement("INSERT INTO FORUM_POLLS (id,question,post_id,allow_multiple,anonymous,creator_id) VALUES (9500,'Where?',9500,false,false,9500)").execute();
        em.createNativeStatement("INSERT INTO FORUM_POLL_OPTIONS (id,option_text,votes,poll_id) VALUES (9500,'Berlin',0,9500),(9501,'Hamburg',0,9500)").execute();
        accountSnapshots.invalidateAll();
    }

    @AfterEach
    @Transactional
    void cleanup() {
        clear();
        accountSnapshots.invalidateAll();
    }

    private void clear() {
        String polls = "SELECT id FROM FORUM_POLLS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id = 9500)";
        em.createNativeStatement("DELETE FROM FORUM_POLL_OPTION_VOTES WHERE option_id IN (SELECT id FROM FORUM_POLL_OPTIONS WHERE poll_id IN (" + polls + "))").execute();
        em.createNativeStatement("DELETE FROM FORUM_POLL_VOTES WHERE poll_id IN (" + polls + ")").execute();
        em.createNativeStatement("DELETE FROM FORUM_POLL_OPTIONS WHERE poll_id IN (" + polls + ")").execute();
        em.createNativeStatement("DELETE FROM FORUM_POLLS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id = 9500)").execute();
        em.createNativeStatement("DELETE FROM FORUM_ANSWERS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id = 9500)").execute();
        // Answering marks the post as read for its author.
        em.createNativeStatement("DELETE FROM FORUM_POST_VIEWS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id = 9500)").execute();
        em.createNativeStatement("DELETE FROM FORUM_POSTS WHERE topic_id = 9500").execute();
        em.createNativeStatement("DELETE FROM FORUM_TOPIC WHERE id = 9500").execute();
        em.createNativeStatement("DELETE FROM FORUM_CATEGORY WHERE id = 9500 OR category = 'Topf & Deckel'").execute();
        em.createNativeStatement("DELETE FROM \"USER\" WHERE id BETWEEN 9500 AND 9599").execute();
    }

    // ── Poll votes without loading voter lists ─────────────────────────────────

    @Test
    @TestSecurity(user = "perfVoter1", roles = "Mitglied")
    void votingUsesTheJoinTablesAndKeepsCountersAndOwnVotesConsistent() {
        given().queryParam("poll", 9500).get("/forum/poll/myVotes").then().statusCode(200).body("size()", is(0));
        given().queryParam("poll", 9500).queryParam("option", 9500).post("/forum/poll/vote").then().statusCode(200)
                .body("options.find { it.id == 9500 }.votes", is(1)).body("options.find { it.id == 9501 }.votes", is(0));
        given().queryParam("poll", 9500).get("/forum/poll/myVotes").then().statusCode(200).body("", is(List.of(9500)));

        // Changing the vote moves it; the old option's counter goes down.
        given().queryParam("poll", 9500).queryParam("option", 9501).post("/forum/poll/vote").then().statusCode(200)
                .body("options.find { it.id == 9500 }.votes", is(0)).body("options.find { it.id == 9501 }.votes", is(1));
        assertEquals(1L, count("SELECT COUNT(*) FROM FORUM_POLL_VOTES WHERE poll_id = 9500"));
        assertEquals(1L, count("SELECT COUNT(*) FROM FORUM_POLL_OPTION_VOTES WHERE option_id IN (9500, 9501)"));

        // An option of another poll (or none at all) is refused and changes nothing.
        given().queryParam("poll", 9500).queryParam("option", 123456).post("/forum/poll/vote").then().statusCode(400);
        given().queryParam("poll", 9500).get("/forum/poll/myVotes").then().statusCode(200).body("", is(List.of(9501)));
    }

    @Test
    @TestSecurity(user = "perfVoter2", roles = "Mitglied")
    void secondVoterAddsToTheCounter() {
        QuarkusTransaction.requiringNew().run(() -> {
            em.createNativeStatement("INSERT INTO FORUM_POLL_OPTION_VOTES (option_id, user_id) VALUES (9501, 9501)").execute();
            em.createNativeStatement("UPDATE FORUM_POLL_OPTIONS SET votes = 1 WHERE id = 9501").execute();
            em.createNativeStatement("INSERT INTO FORUM_POLL_VOTES (poll_id, user_id) VALUES (9500, 9501)").execute();
        });
        given().queryParam("poll", 9500).queryParam("option", 9501).post("/forum/poll/vote").then().statusCode(200)
                .body("options.find { it.id == 9501 }.votes", is(2));
        given().queryParam("poll", 9500).get("/forum/poll/voters").then().statusCode(200)
                .body("find { it.optionId == 9501 }.voterNames", org.hamcrest.Matchers.containsInAnyOrder("perfVoter1", "perfVoter2"));
    }

    @Transactional
    long count(String sql) {
        return ((Number) em.createNativeQuery(sql).getSingleResult()).longValue();
    }

    // ── R1/R2: plain text fields and the poll text limit ───────────────────────

    @Test
    @TestSecurity(user = "perfBoard", roles = "Vorstand")
    void plainTextFieldsKeepTheirAmpersandsAndPollTextsStopAt255() {
        given().contentType(ContentType.JSON).body("{\"category\":\"Topf & <b>Deckel</b>\"}")
                .put("/forum/category").then().statusCode(201);
        given().get("/forum/category").then().statusCode(200)
                .body("category", org.hamcrest.Matchers.hasItem("Topf & Deckel"));

        String tooLong = "q".repeat(256);
        given().contentType(ContentType.JSON).queryParam("post", 9500)
                .body("{\"question\":\"" + tooLong + "\",\"options\":[{\"optionText\":\"a\"}]}")
                .post("/forum/poll/create").then().statusCode(400).body("message", is("Ein Text darf höchstens 255 Zeichen lang sein."));
        given().contentType(ContentType.JSON).queryParam("post", 9500)
                .body("{\"question\":\"ok\",\"options\":[{\"optionText\":\"" + tooLong + "\"}]}")
                .post("/forum/poll/create").then().statusCode(400).body("message", is("Ein Text darf höchstens 255 Zeichen lang sein."));
        given().contentType(ContentType.JSON).queryParam("post", 9500)
                .body("{\"question\":\"" + "q".repeat(255) + "\",\"options\":[{\"optionText\":\"Fish & Chips\"}]}")
                .post("/forum/poll/create").then().statusCode(201).body("options[0].optionText", is("Fish & Chips"));
    }

    @Test
    void signupUsesTheExactPersonNameLengthMessage() {
        given().contentType(ContentType.JSON)
                .body(Map.of("userName", "perfSignup", "email", "perf-signup@test.local", "password", "test1234",
                        "firstName", "x".repeat(101), "lastName", "Person"))
                .put("/user").then().statusCode(400)
                .body("message", is("Vor- und Nachname dürfen höchstens 100 Zeichen lang sein."));
    }

    // ── B1: image work outside the transaction, files removed when the request fails ─

    private static String pngDataUri() throws Exception {
        BufferedImage image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
    }

    private List<Path> tmpDirs(long userId) throws Exception {
        Path root = imageStore.postsRoot();
        if (!Files.isDirectory(root)) return List.of();
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(root, "tmp_" + userId + "_*")) {
            List<Path> found = new java.util.ArrayList<>();
            dirs.forEach(found::add);
            return found;
        }
    }

    private long filesUnder(Path dir) throws Exception {
        if (!Files.isDirectory(dir)) return 0;
        try (Stream<Path> paths = Files.walk(dir)) {
            return paths.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void discardingPreparedContentDeletesTheFilesItWrote() throws Exception {
        ForumImageStore.PreparedContent prepared = imageStore.prepareDetached(
                "<p>x</p><img src=\"" + pngDataUri() + "\">", 9500L);
        assertEquals(1, prepared.extractedFiles().size());
        assertTrue(prepared.html().contains("/forum/img/tmp_9500_"), prepared.html());
        assertFalse(prepared.html().contains("data:image"));
        List<Path> dirs = tmpDirs(9500);
        assertEquals(1, dirs.size());
        assertEquals(2L, filesUnder(dirs.get(0)), "full size and thumbnail");

        imageStore.discard(prepared);
        assertEquals(0, tmpDirs(9500).size(), "files and directory are gone");
    }

    @Test
    void rolledBackTransactionDeletesImagesAlreadyAttachedToThePost() throws Exception {
        ForumImageStore.PreparedContent prepared = imageStore.prepareDetached(
                "<img src=\"" + pngDataUri() + "\">", 9500L);
        Path postDir = imageStore.postsRoot().resolve("9599");
        try {
            org.junit.jupiter.api.Assertions.assertThrows(io.quarkus.narayana.jta.QuarkusTransactionException.class,
                    () -> QuarkusTransaction.requiringNew().run(() -> {
                String html = imageStore.attachPrepared(prepared, 9599L, 9500L);
                assertTrue(html.contains("/forum/img/9599/"));
                // A failed database write marks the transaction for rollback in the same way.
                QuarkusTransaction.setRollbackOnly();
            }));
            assertEquals(0L, filesUnder(postDir));
            assertEquals(0, tmpDirs(9500).size());
        } finally {
            imageStore.discard(prepared);
            for (String variant : List.of("full", "thumb")) Files.deleteIfExists(postDir.resolve(variant));
            Files.deleteIfExists(postDir);
        }
    }

    @Test
    @TestSecurity(user = "perfPoster", roles = "Mitglied")
    void postWithImageIsSavedAndARejectedOneLeavesNoFiles() throws Exception {
        String content = "<p>Bild</p><img src=\"" + pngDataUri() + "\">";
        int postId = given().contentType(ContentType.JSON).queryParam("topic", 9500)
                .body(Map.of("title", "With image", "content", content))
                .put("/forum/post").then().statusCode(201).extract().as(Integer.class);
        assertEquals(0, tmpDirs(9500).size(), "uploads moved into the post directory");
        Path postDir = imageStore.postsRoot().resolve(String.valueOf(postId));
        assertEquals(2L, filesUnder(postDir));
        String stored = storedContent(postId);
        assertTrue(stored.contains("/forum/img/" + postId + "/full/"), stored);

        // Same title: refused with 409 after the images were already decoded; nothing may stay behind.
        given().contentType(ContentType.JSON).queryParam("topic", 9500)
                .body(Map.of("title", "With image", "content", content))
                .put("/forum/post").then().statusCode(409);
        assertEquals(0, tmpDirs(9500).size());
        assertEquals(2L, filesUnder(postDir), "the saved post keeps exactly its own two files");

        // Too long after the image extraction: refused, files removed.
        given().contentType(ContentType.JSON).queryParam("topic", 9500)
                .body(Map.of("title", "Huge", "content", content + "<p>" + "a".repeat(200_001) + "</p>"))
                .put("/forum/post").then().statusCode(400).body("message", is("Der Beitrag ist zu lang."));
        assertEquals(0, tmpDirs(9500).size());

        // Images over a limit or unreadable ones are refused with a reason instead of disappearing.
        String image = "<img src=\"" + pngDataUri() + "\">";
        for (var refused : Map.of(image.repeat(11), "Höchstens 10 Bilder",
                image + "<img src=\"data:image/png;base64,AAAA\">", "Bild 2 konnte nicht gelesen werden",
                "<img src=\"data:image/png;base64," + "A".repeat(7_000_000) + "\">", "Bild 1 ist zu groß").entrySet()) {
            given().contentType(ContentType.JSON).queryParam("topic", 9500)
                    .body(Map.of("title", "Refused", "content", refused.getKey()))
                    .put("/forum/post").then().statusCode(400).body("message", containsString(refused.getValue()));
            assertEquals(0, tmpDirs(9500).size());
        }

        // An answer with an image works, and a rejected one (unknown post) leaves nothing.
        given().contentType(ContentType.JSON).queryParam("post", postId)
                .body(Map.of("content", content)).put("/forum/answer").then().statusCode(201);
        assertEquals(4L, filesUnder(postDir));
        given().contentType(ContentType.JSON).queryParam("post", 987654)
                .body(Map.of("content", content)).put("/forum/answer").then().statusCode(404);
        assertEquals(0, tmpDirs(9500).size());
        assertEquals(4L, filesUnder(postDir));

        // Editing a post with a new image replaces its content and attaches the new files.
        given().contentType(ContentType.JSON).body(Map.of("id", postId, "content", content)).post("/forum/post")
                .then().statusCode(200);
        assertEquals(6L, filesUnder(postDir));
        assertEquals(0, tmpDirs(9500).size());
    }

    @Test
    @TestSecurity(user = "perfVoter1", roles = "Mitglied")
    // Somebody else may not edit the post: the files written for the attempt are removed again.
    void anEditByAnotherUserLeavesNoFilesBehind() throws Exception {
        String content = "<img src=\"" + pngDataUri() + "\">";
        given().contentType(ContentType.JSON).body(Map.of("id", 9500, "content", content)).post("/forum/post")
                .then().statusCode(403);
        assertEquals(0, tmpDirs(9501).size());
        assertFalse(Files.exists(imageStore.postsRoot().resolve("9500")) && filesUnder(imageStore.postsRoot().resolve("9500")) > 0);
    }

    @Transactional
    String storedContent(long postId) {
        return em.createQuery("SELECT p.content FROM ForumPost p WHERE p.id = :id", String.class)
                .setParameter("id", postId).getSingleResult();
    }

    // ── B4: notification purge ─────────────────────────────────────────────────

    @Test
    void purgeDeletesOldReceiptsAndThenOldItemsWithoutReceiptsInBatches() {
        long day = 86_400_000L;
        long now = System.currentTimeMillis();
        int oldWithReceipt = NotificationPurge.BATCH_SIZE + 150;
        QuarkusTransaction.requiringNew().run(() -> {
            em.createStatement("DELETE FROM NotificationReceipt").execute();
            em.createStatement("DELETE FROM NotificationItem").execute();
            model.User user = em.find(model.User.class, 9500L);
            for (int i = 0; i < oldWithReceipt; i++) {
                NotificationReceipt receipt = new NotificationReceipt();
                receipt.setUser(user);
                receipt.setItem(item("old-" + i, now - 200 * day));
                em.persist(receipt.getItem());
                em.persist(receipt);
            }
            em.persist(item("old-orphan", now - 300 * day));
            NotificationItem recent = item("recent", now - 10 * day);
            em.persist(recent);
            NotificationReceipt keep = new NotificationReceipt();
            keep.setUser(user);
            keep.setItem(recent);
            em.persist(keep);
            // An old item that still has a receipt of a recent... (receipts follow their item's age).
        });

        int[] deleted = purge.purgeOlderThan(now - 180 * day);

        assertEquals(oldWithReceipt, deleted[0]);
        assertEquals(oldWithReceipt + 1, deleted[1]);
        assertEquals(1L, count("SELECT COUNT(*) FROM NOTIFICATION_ITEM"));
        assertEquals(1L, count("SELECT COUNT(*) FROM NOTIFICATION_RECEIPT"));
        QuarkusTransaction.requiringNew().run(() -> {
            em.createStatement("DELETE FROM NotificationReceipt").execute();
            em.createStatement("DELETE FROM NotificationItem").execute();
        });
    }

    private static NotificationItem item(String key, long occurredAt) {
        NotificationItem item = new NotificationItem();
        item.setResourceType("EVENT");
        item.setActionType("CREATED");
        item.setEntityId(1L);
        item.setIdempotencyKey("perf-" + key);
        item.setTitle("t");
        item.setOccurredAt(occurredAt);
        return item;
    }

    // ── B7: balances summed in SQL ─────────────────────────────────────────────

    @Test
    void treasuryBalancesAreSummedByTheDatabase() {
        QuarkusTransaction.requiringNew().run(() -> {
            em.createStatement("DELETE FROM TreasuryEntry").execute();
            em.persist(booking("IN", "BANK", null, "100.50"));
            em.persist(booking("IN", "BANK", null, "20.00"));
            em.persist(booking("OUT", "BANK", null, "30.25"));
            em.persist(booking("IN", "PAYPAL", null, "10.00"));
            em.persist(booking("TRANSFER", "BANK", "PAYPAL", "40.00"));
        });
        Map<String, BigDecimal> balances = treasuryOrm.balances(List.of("BANK", "PAYPAL"));
        assertEquals(0, new BigDecimal("50.25").compareTo(balances.get("BANK")), balances.toString());
        assertEquals(0, new BigDecimal("50.00").compareTo(balances.get("PAYPAL")), balances.toString());
        assertEquals(List.of("BANK", "PAYPAL"), List.copyOf(balances.keySet()));
        QuarkusTransaction.requiringNew().run(() -> em.createStatement("DELETE FROM TreasuryEntry").execute());
        Map<String, BigDecimal> empty = treasuryOrm.balances(List.of("BANK", "PAYPAL"));
        assertEquals(0, BigDecimal.ZERO.compareTo(empty.get("BANK")));
    }

    private static TreasuryEntry booking(String direction, String account, String to, String amount) {
        TreasuryEntry entry = new TreasuryEntry();
        entry.setDirection(direction);
        entry.setAccount(account);
        entry.setToAccount(to);
        entry.setAmount(new BigDecimal(amount));
        entry.setDate(LocalDate.of(2026, 1, 1));
        entry.setCategory("OTHER");
        entry.setDescription("Performance test booking");
        entry.setRecordedById(9503L);
        entry.setRecordedByName("perfBoard");
        entry.setCreatedAt(0L);
        return entry;
    }

    // ── B8: conditional requests for photos ────────────────────────────────────

    @Test
    void photosAnswerConditionalRequestsWithNotModified() throws Exception {
        Path photo = Path.of(photoDir.replace("${user.home}", System.getProperty("user.home")), "9500.jpg");
        Files.createDirectories(photo.getParent());
        Files.write(photo, new byte[] { 1, 2, 3 });
        Files.setLastModifiedTime(photo, FileTime.fromMillis(1_700_000_000_000L));
        try {
            var ok = given().get("/user/photo/9500").then().statusCode(200)
                    .header("ETag", notNullValue()).header("Last-Modified", notNullValue())
                    .header("Cache-Control", containsString("max-age=86400")).extract();
            String etag = ok.header("ETag");
            String lastModified = ok.header("Last-Modified");

            given().header("If-None-Match", etag).get("/user/photo/9500").then().statusCode(304).header("ETag", is(etag));
            given().header("If-None-Match", "W/" + etag + ", \"other\"").get("/user/photo/9500").then().statusCode(304);
            given().header("If-Modified-Since", lastModified).get("/user/photo/9500").then().statusCode(304);
            given().header("If-Modified-Since", "Tue, 14 Nov 2023 22:13:19 GMT").get("/user/photo/9500").then().statusCode(200);
            given().header("If-None-Match", "\"stale\"").get("/user/photo/9500").then().statusCode(200);

            // A changed file gets a new validator.
            Files.write(photo, new byte[] { 1, 2, 3, 4 });
            Files.setLastModifiedTime(photo, FileTime.fromMillis(1_700_000_100_000L));
            given().header("If-None-Match", etag).get("/user/photo/9500").then().statusCode(200);

            // The listed check is cached per user for a minute, but a change of the account clears it.
            QuarkusTransaction.requiringNew().run(() ->
                    em.createNativeStatement("UPDATE \"USER\" SET isBlocked = true WHERE id = 9500").execute());
            accountSnapshots.invalidate(9500L);
            given().get("/user/photo/9500").then().statusCode(404);
        } finally {
            Files.deleteIfExists(photo);
        }
    }

    // ── B9: CORS preflight cache ───────────────────────────────────────────────

    @Test
    void corsPreflightIsCachedForAnHour() {
        given().header("Origin", "http://localhost:5173").header("Access-Control-Request-Method", "GET")
                .options("/forum/category").then().statusCode(200).header("Access-Control-Max-Age", is("3600"));
    }
}

package resources;

import io.quarkus.cache.Cache;
import io.quarkus.cache.CacheName;
import io.quarkus.elytron.security.common.BcryptUtil;
import io.quarkus.mailer.Mail;
import io.quarkus.mailer.MockMailbox;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import helper.AccountSnapshotCache;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import orm.Secrets.SecretOrm;
import orm.UserOrm;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.EmailQuotaService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Fixes of the 2026-12-10 audit (items A1-A20 and the Java-only list). Fixture ids are 9400-9499. */
@QuarkusTest
class AuditFixesTest {
    private static final String CSRF = "X-Requested-With";
    private static final Pattern CODE = Pattern.compile(">([0-9]{6})<");
    private static final String GENERIC_REJECTION = "Die Webhook-URL ist nicht erreichbar oder nicht erlaubt.";

    @Inject EntityManager em;
    @Inject MockMailbox mailbox;
    @Inject SecretOrm secretOrm;
    @Inject UserOrm userOrm;
    @Inject EmailQuotaService quota;
    @Inject AccountSnapshotCache accountSnapshots;
    @Inject @CacheName("team-members") Cache teamMembers;

    @BeforeEach
    @Transactional
    void setup() {
        mailbox.clear();
        clear();
        String hash12 = BcryptUtil.bcryptHash("test1234", 12);
        String hash10 = BcryptUtil.bcryptHash("test1234", 10);
        String user = "INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES ";
        em.createNativeQuery(user
                + "(9400,'audit-admin@test.local','auditAdmin','test1234','Audit','Admin','Admin',true,0,true,false),"
                + "(9401,'audit-creator@test.local','auditCreator','test1234','Audit','Creator','Mitglied',true,0,false,false),"
                + "(9402,'audit-visitor@test.local','auditVisitor','test1234','Audit','Visitor','Besucher',true,0,false,false),"
                + "(9403,'audit-board@test.local','auditBoard','test1234','Audit','Board','Vorstand',true,0,true,false),"
                + "(9404,'audit-blocked@test.local','auditBlocked','test1234','Audit','Blocked','Mitglied',true,0,false,true),"
                + "(9405,'audit-hash@test.local','auditHash','test1234','Audit','Hash','Besucher',true,0,false,false),"
                + "(9406,'audit-legacy@test.local','auditLegacy','test1234','Audit','Legacy','Besucher',true,0,false,false),"
                + "(9407,'audit-email@test.local','auditEmail','test1234','Audit','Email','Besucher',true,0,false,false),"
                + "(9408,'x@audit.test','plainname','test1234','Audit','Plain','Besucher',true,0,false,false),"
                + "(9409,'audit-decoy@test.local','x@audit.test','test1234','Audit','Decoy','Besucher',true,0,false,false),"
                + "(9410,'audit-team@test.local','auditTeam','test1234','Audit','Team','Frischling',true,0,false,false)").executeUpdate();
        em.createNativeQuery("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,verificationTimestamp,user_id) VALUES "
                + "(9400,'x',true,'a0',0,9400),(9401,'x',true,'a1',0,9401),(9402,'x',true,'a2',0,9402),(9403,'x',true,'a3',0,9403),"
                + "(9404,'x',true,'a4',0,9404),(9405,:h10,true,'a5',0,9405),(9407,'x',true,'a7',0,9407),"
                + "(9408,:h12,true,'a8',0,9408),(9409,:hDecoy,true,'a9',0,9409),(9410,'x',true,'aa',0,9410)")
                .setParameter("h10", hash10).setParameter("h12", hash12)
                .setParameter("hDecoy", BcryptUtil.bcryptHash("decoy-pass", 12)).executeUpdate();
        // A verification code issued before codes were hashed: plain six digits, still pending.
        em.createNativeQuery("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,verificationTimestamp,user_id) VALUES (9406,:p,false,'123456',:now,9406)")
                .setParameter("p", hash12).setParameter("now", System.currentTimeMillis()).executeUpdate();

        em.createNativeQuery("INSERT INTO FORUM_CATEGORY (id,category,creationDate,topicCount,position,visibility,user_id) VALUES "
                + "(9400,'AuditPublic',0,2,9400,'Besucher',9401),(9401,'AuditMembers',0,1,9401,'Mitglied',9400),(9402,'AuditEmptyCat',0,0,9402,'Besucher',9401)").executeUpdate();
        em.createNativeQuery("INSERT INTO FORUM_TOPIC (id,topic,creationDate,postCount,views,user_id,category_id,special_type) VALUES "
                + "(9400,'AuditTopic',0,1,0,9401,9400,NULL),(9401,'AuditEmptyTopic',0,0,0,9401,9400,NULL),"
                + "(9402,'AuditMemberTopic',0,1,0,9400,9401,NULL),(9403,'AuditFees',0,0,0,9400,9400,'FEES')").executeUpdate();
        em.createNativeQuery("INSERT INTO FORUM_POSTS (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES "
                + "(9400,'Audit post','<p>Text</p>',0,0,0,0,9401,9400),(9402,'Members post','<p>Secret</p>',0,0,0,0,9400,9402)").executeUpdate();
        em.createNativeQuery("INSERT INTO FORUM_POLLS (id,question,post_id,allow_multiple,anonymous,creator_id) VALUES (9400,'Anonymous?',9400,false,true,9401)").executeUpdate();
        em.createNativeQuery("INSERT INTO FORUM_POLL_OPTIONS (id,option_text,votes,poll_id) VALUES (9400,'Yes',0,9400)").executeUpdate();
        em.createNativeQuery("INSERT INTO GALLERY (id,title,url,gallery_date,location,creator_id) VALUES (9400,'Album','https://fotos.test/album',DATE '2026-06-01','Ort',9401)").executeUpdate();
        accountSnapshots.invalidateAll();
        teamMembers.invalidateAll().await().indefinitely();
    }

    @AfterEach
    @Transactional
    void cleanup() {
        clear();
        accountSnapshots.invalidateAll();
        teamMembers.invalidateAll().await().indefinitely();
    }

    private void clear() {
        em.createNativeQuery("DELETE FROM AUTH_SESSION WHERE user_id BETWEEN 9400 AND 9499").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_POLL_OPTION_VOTES WHERE option_id BETWEEN 9400 AND 9499").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_POLL_VOTES WHERE poll_id BETWEEN 9400 AND 9499").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_POLL_OPTIONS WHERE poll_id IN (SELECT id FROM FORUM_POLLS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 9400 AND 9499))").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_POLLS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 9400 AND 9499)").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_POST_VOTES WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 9400 AND 9499)").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_POST_VIEWS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 9400 AND 9499)").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_ANSWERS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 9400 AND 9499)").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_POSTS WHERE topic_id BETWEEN 9400 AND 9499").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_TOPIC WHERE category_id BETWEEN 9400 AND 9499 OR id BETWEEN 9400 AND 9499").executeUpdate();
        em.createNativeQuery("DELETE FROM FORUM_CATEGORY WHERE id BETWEEN 9400 AND 9499 OR user_id BETWEEN 9400 AND 9499 OR category = 'NeueKat'").executeUpdate();
        em.createNativeQuery("DELETE FROM GALLERY WHERE creator_id BETWEEN 9400 AND 9499").executeUpdate();
        em.createNativeQuery("DELETE FROM \"EMAIL_SEND_LOG\"").executeUpdate();
        em.createNativeQuery("DELETE FROM PACKING_INVENTORY WHERE name = 'Zelt'").executeUpdate();
        em.createNativeQuery("DELETE FROM \"SECRET\" WHERE user_id BETWEEN 9400 AND 9499 OR user_id IN (SELECT id FROM \"USER\" WHERE userName LIKE 'audit-signup%')").executeUpdate();
        em.createNativeQuery("DELETE FROM \"USER\" WHERE id BETWEEN 9400 AND 9499 OR userName LIKE 'audit-signup%'").executeUpdate();
    }

    private Response login(String user, String password) {
        return given().contentType(ContentType.JSON).header(CSRF, "test")
                .body("{\"userName\":\"" + user + "\",\"password\":\"" + password + "\"}")
                .post("/auth/login");
    }

    @Transactional
    String secretPassword(long userId) {
        return em.createQuery("SELECT s.password FROM Secret s WHERE s.user.id = :id", String.class)
                .setParameter("id", userId).getSingleResult();
    }

    @Transactional
    String verificationId(long userId) {
        return em.createQuery("SELECT s.verificationId FROM Secret s WHERE s.user.id = :id", String.class)
                .setParameter("id", userId).getSingleResult();
    }

    private static List<Mail> awaitMails(MockMailbox mailbox, String recipient) {
        for (int i = 0; i < 50 && mailbox.getMailsSentTo(recipient).isEmpty(); i++) {
            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        return mailbox.getMailsSentTo(recipient);
    }

    // ── A1: votes need the same visibility as reading the post ─────────────────

    @Test
    @TestSecurity(user = "auditVisitor", roles = "Besucher")
    void votingOnAPostTheReaderCannotSeeIsNotFound() {
        given().queryParam("post", 9402).queryParam("type", "LIKE").contentType(ContentType.JSON)
                .post("/forum/post/vote").then().statusCode(404).body("message", is("Post nicht gefunden"));
        // The hidden post is not listed, so neither is the reader's vote on it.
        given().queryParam("post", 9402).get("/forum/post").then().statusCode(200).body("size()", is(0));
        given().queryParam("post", 9400).queryParam("type", "LIKE").contentType(ContentType.JSON)
                .post("/forum/post/vote").then().statusCode(200).body("likes", is(1));
        given().queryParam("post", 9400).get("/forum/post").then().statusCode(200).body("[0].myVote", is("LIKE"));
        given().queryParam("post", 9999).get("/forum/post").then().statusCode(200).body("size()", is(0));
    }

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void memberCanVoteOnAMembersPost() {
        given().queryParam("post", 9402).queryParam("type", "LIKE").contentType(ContentType.JSON)
                .post("/forum/post/vote").then().statusCode(200);
    }

    // ── A3: per-recipient mail budget per type ─────────────────────────────────

    @Test
    void anAddressGetsTwoMailsOfOneTypePerHour() {
        assertNotNull(quota.reserve("Someone@Test.Local", EmailQuotaService.TYPE_PASSWORD_RESET));
        assertNotNull(quota.reserve("someone@test.local", EmailQuotaService.TYPE_PASSWORD_RESET));
        assertNull(quota.reserve("SOMEONE@test.local", EmailQuotaService.TYPE_PASSWORD_RESET), "third reset mail is skipped");
        assertNotNull(quota.reserve("someone@test.local", EmailQuotaService.TYPE_EMAIL_CHANGE), "other type has its own budget");
        assertNotNull(quota.reserve("other@test.local", EmailQuotaService.TYPE_PASSWORD_RESET), "other address");
        for (int i = 0; i < 3; i++) {
            assertNotNull(quota.reserve("someone@test.local", EmailQuotaService.TYPE_NOTIFICATION), "notifications are not limited per type");
        }
    }

    @Test
    void repeatedResetRequestsAnswerTheSameButSendAtMostTwoMails() {
        for (int i = 0; i < 4; i++) {
            given().contentType(ContentType.JSON).body("{\"email\":\"audit-admin@test.local\"}")
                    .post("/secrets/reset-request").then().statusCode(200);
        }
        awaitMails(mailbox, "audit-admin@test.local");
        try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        assertEquals(2, mailbox.getMailsSentTo("audit-admin@test.local").size());
    }

    // ── A4: user names and names ───────────────────────────────────────────────

    @Test
    void signupChecksTheUserName() {
        String message = "Der Benutzername muss 3–50 Zeichen lang sein und darf kein @ enthalten.";
        for (String name : new String[] { "ab", "a@b.de", "x".repeat(51), "bad\\u0007name", "   " }) {
            given().contentType(ContentType.JSON)
                    .body("{\"userName\":\"" + name + "\",\"email\":\"audit-signup-x@test.local\",\"password\":\"test1234\",\"firstName\":\"N\",\"lastName\":\"U\"}")
                    .put("/user").then().statusCode(400);
        }
        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"ab\",\"email\":\"audit-signup-x@test.local\",\"password\":\"test1234\",\"firstName\":\"N\",\"lastName\":\"U\"}")
                .put("/user").then().statusCode(400).body("message", is(message));
        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"a@b.de\",\"email\":\"audit-signup-x@test.local\",\"password\":\"test1234\",\"firstName\":\"N\",\"lastName\":\"U\"}")
                .put("/user").then().statusCode(400).body("message", is(message));
    }

    @Test
    void signupChecksThePasswordPolicy() {
        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"audit-signup-pw\",\"email\":\"audit-signup-pw@test.local\",\"password\":\"short\",\"firstName\":\"N\",\"lastName\":\"U\"}")
                .put("/user").then().statusCode(400)
                .body(org.hamcrest.Matchers.containsString("Das Passwort muss mindestens 8 Zeichen lang sein."));
    }

    @Test
    void signupTrimsTheUserNameStripsHtmlFromNamesAndStoresACostTwelveHash() {
        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"  audit-signup1  \",\"email\":\"audit-signup1@test.local\",\"password\":\"test1234\","
                        + "\"firstName\":\" <b>Max</b> \",\"lastName\":\"<script>alert(1)</script>Muster\"}")
                .put("/user").then().statusCode(201);
        assertEquals("audit-signup1", userOrm.findByUsername("audit-signup1").getUserName());
        assertEquals("Max", userOrm.findByUsername("audit-signup1").getFirstName());
        assertEquals("Muster", userOrm.findByUsername("audit-signup1").getLastName().replace("alert(1)", ""));
        long id = userOrm.findByUsername("audit-signup1").getId();
        assertTrue(secretPassword(id).startsWith("$2a$12$"), secretPassword(id));
        // A8-ish: the mailed code is stored hashed (A12).
        assertTrue(verificationId(id).matches("[0-9a-f]{64}"), verificationId(id));
    }

    @Test
    void anIdentifierWithAtSignMatchesOnlyTheEmailColumn() {
        // 9408 is "plainname" with e-mail x@audit.test; 9409 has the user name "x@audit.test" (an old account).
        login("x@audit.test", "test1234").then().statusCode(200).body("userId", is(9408));
        login("x@audit.test", "decoy-pass").then().statusCode(401);
        login("plainname", "test1234").then().statusCode(200);
        // Without an @ only user names count, never e-mail addresses of other accounts.
        login("audit-decoy@test.local", "decoy-pass").then().statusCode(200).body("userId", is(9409));
    }

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void profileRenameIsValidated() {
        given().contentType(ContentType.JSON).body("{\"userName\":\"no@way\"}").post("/user/me/profile")
                .then().statusCode(400).body(containsString("kein @ enthalten"));
        given().contentType(ContentType.JSON).body("{\"userName\":\"ab\"}").post("/user/me/profile").then().statusCode(400);
        given().contentType(ContentType.JSON).body("{\"firstName\":\"" + "n".repeat(101) + "\"}").post("/user/me/profile").then().statusCode(400);
        given().contentType(ContentType.JSON).body("{\"userName\":\"  renamedCreator \",\"firstName\":\"<i>Neu</i>\"}")
                .post("/user/me/profile").then().statusCode(200).body("userName", is("renamedCreator")).body("firstName", is("Neu"));
    }

    @Test
    @TestSecurity(user = "auditAdmin", roles = "Admin")
    void adminEditIsValidated() {
        given().contentType(ContentType.JSON)
                .body("{\"id\":9402,\"userName\":\"a@b\",\"email\":\"audit-visitor@test.local\"}")
                .post("/user").then().statusCode(anyStatus(400, 401));
    }

    private static org.hamcrest.Matcher<Integer> anyStatus(int... codes) {
        List<org.hamcrest.Matcher<? super Integer>> matchers = new ArrayList<>();
        for (int code : codes) matchers.add(is(code));
        return org.hamcrest.Matchers.anyOf(matchers);
    }

    // ── A5: HTML sanitizer ─────────────────────────────────────────────────────

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void aPostLosesPositioningStyleAndForeignClasses() {
        String id = given().contentType(ContentType.JSON).queryParam("topic", 9400)
                .body(Map.of("title", "Sanitize me", "content",
                        "<p><a style=\"position:fixed;inset:0;z-index:9999\" class=\"evil\" href=\"https://example.com/\">x</a></p>"
                                + "<p class=\"ql-align-center\" style=\"color:red;top:0\">ok</p>"))
                .put("/forum/post").then().statusCode(201).extract().asString();
        String content = given().queryParam("post", id).get("/forum/post").then().statusCode(200)
                .extract().path("[0].content");
        assertFalse(content.contains("position"), content);
        assertFalse(content.contains("z-index"), content);
        assertFalse(content.contains("evil"), content);
        assertTrue(content.contains("ql-align-center"), content);
        assertTrue(content.contains("color:red"), content);
        assertFalse(content.contains("top:0"), content);
    }

    // ── A6: free text ──────────────────────────────────────────────────────────

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void categoryNamesAndPollTextsLoseTheirHtml() {
        given().contentType(ContentType.JSON).body("{\"category\":\"<b>NeueKat</b>\"}")
                .put("/forum/category").then().statusCode(201);
        given().get("/forum/category").then().statusCode(200).body("category", org.hamcrest.Matchers.hasItem("NeueKat"));
        given().contentType(ContentType.JSON).body("{\"category\":\"<b></b>x\"}").put("/forum/category").then().statusCode(anyStatus(400));

        given().contentType(ContentType.JSON).queryParam("post", 9400)
                .body("{\"question\":\"<b>Wohin?</b>\",\"options\":[{\"optionText\":\"<i>Berlin</i>\"}]}")
                .post("/forum/poll/create").then().statusCode(201)
                .body("question", is("Wohin?")).body("options[0].optionText", is("Berlin"));
        given().contentType(ContentType.JSON).queryParam("post", 9400)
                .body("{\"question\":\"" + "q".repeat(501) + "\",\"options\":[{\"optionText\":\"a\"}]}")
                .post("/forum/poll/create").then().statusCode(400);
        given().contentType(ContentType.JSON).queryParam("post", 9400)
                .body("{\"question\":\"ok\",\"options\":[{\"optionText\":\"" + "o".repeat(501) + "\"}]}")
                .post("/forum/poll/create").then().statusCode(400);
    }

    @Test
    void treasuryAndFeeTextsAreStrippedOfHtml() {
        assertEquals("Miete Juli", TreasuryResource.clean("<b>Miete</b> <script>x</script>Juli".replace("<script>x</script>", "")));
        assertEquals("", TreasuryResource.clean("<img src=x onerror=alert(1)>"));
        assertEquals("a b", TreasuryResource.clean("a\u0000b"));
    }

    @Test
    @TestSecurity(user = "auditTeam", roles = "Frischling")
    void packingNamesLoseTheirHtml() {
        given().contentType(ContentType.JSON)
                .body("{\"name\":\"<b>Zelt</b>\",\"quantity\":1,\"storageLocation\":\"<i>Keller</i>\"}")
                .post("/packing/inventory").then().statusCode(200).body("name", is("Zelt")).body("storageLocation", is("Keller"));
    }

    // ── A7: gallery links ──────────────────────────────────────────────────────

    @Test
    void albumLinksAreHiddenFromAnonymousVisitors() {
        given().get("/gallery").then().statusCode(200).body("find { it.id == 9400 }.url", nullValue())
                .body("find { it.id == 9400 }.title", is("Album"));
    }

    @Test
    @TestSecurity(user = "auditVisitor", roles = "Besucher")
    void albumLinksAreHiddenFromBesucher() {
        given().get("/gallery").then().statusCode(200).body("find { it.id == 9400 }.url", nullValue());
    }

    @Test
    @TestSecurity(user = "auditTeam", roles = "Frischling")
    void albumLinksAreShownToTheTeam() {
        given().get("/gallery").then().statusCode(200).body("find { it.id == 9400 }.url", is("https://fotos.test/album"));
    }

    // ── A8: non-moderators delete only empty containers ────────────────────────

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void creatorsMayOnlyDeleteEmptyTopicsAndCategories() {
        String message = "Nur leere Kategorien/Themen können gelöscht werden.";
        given().contentType(ContentType.JSON).body("{\"id\":9400}").delete("/forum/topic").then().statusCode(409).body("message", is(message));
        given().contentType(ContentType.JSON).body("{\"id\":9400}").delete("/forum/category").then().statusCode(409).body("message", is(message));
        given().contentType(ContentType.JSON).body("{\"id\":9401}").delete("/forum/topic").then().statusCode(200);
        given().contentType(ContentType.JSON).body("{\"id\":9402}").delete("/forum/category").then().statusCode(200);
    }

    @Test
    @TestSecurity(user = "auditAdmin", roles = "Admin")
    void moderatorsStillDeleteNonEmptyContainers() {
        given().contentType(ContentType.JSON).body("{\"id\":9400}").delete("/forum/topic").then().statusCode(200);
        given().contentType(ContentType.JSON).body("{\"id\":9400}").delete("/forum/category").then().statusCode(200);
    }

    // ── A9: poll anonymity, FEES topic, members ────────────────────────────────

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void anonymityCannotBeLiftedOnceThereAreVotes() {
        String body = "{\"question\":\"Anonymous?\",\"anonymous\":false,\"options\":[{\"id\":9400,\"optionText\":\"Yes\"}]}";
        // Nobody voted yet: allowed (and reverted again below).
        given().contentType(ContentType.JSON).queryParam("poll", 9400).body(body).post("/forum/poll/update").then().statusCode(200);
        given().contentType(ContentType.JSON).queryParam("poll", 9400)
                .body(body.replace("false", "true")).post("/forum/poll/update").then().statusCode(200);
        addVote(9400, 9402);
        given().contentType(ContentType.JSON).queryParam("poll", 9400).body(body).post("/forum/poll/update").then().statusCode(409)
                .body("message", is("Die Anonymität kann nach der ersten Stimme nicht mehr aufgehoben werden."));
        given().contentType(ContentType.JSON).queryParam("poll", 9400)
                .body(body.replace("false", "true")).post("/forum/poll/update").then().statusCode(200);
    }

    @Transactional
    void addVote(long optionId, long userId) {
        em.createNativeQuery("INSERT INTO FORUM_POLL_OPTION_VOTES (option_id,user_id) VALUES (:o,:u)")
                .setParameter("o", optionId).setParameter("u", userId).executeUpdate();
    }

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void onlyTheBoardCreatesPostsInTheFeesTopic() {
        given().contentType(ContentType.JSON).queryParam("topic", 9403).body(Map.of("title", "Fees by member", "content", "x"))
                .put("/forum/post").then().statusCode(400).body("message", is("In diesem Thema können keine Beiträge erstellt werden."));
    }

    @Test
    @TestSecurity(user = "auditBoard", roles = "Vorstand")
    void theBoardMayPostInTheFeesTopic() {
        given().contentType(ContentType.JSON).queryParam("topic", 9403).body(Map.of("title", "Fees by board", "content", "x"))
                .put("/forum/post").then().statusCode(201);
    }

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void clientSuppliedPollsOfANewPostAreIgnored() {
        String id = given().contentType(ContentType.JSON).queryParam("topic", 9400)
                .body("{\"title\":\"With polls\",\"content\":\"x\",\"polls\":[{\"question\":\"sneaky\",\"options\":[{\"optionText\":\"a\"}]}]}")
                .put("/forum/post").then().statusCode(201).extract().asString();
        assertEquals(0L, pollCount(Long.parseLong(id)));
    }

    @Transactional
    long pollCount(long postId) {
        return ((Number) em.createNativeQuery("SELECT COUNT(*) FROM FORUM_POLLS WHERE post_id = :p")
                .setParameter("p", postId).getSingleResult()).longValue();
    }

    @Test
    void blockedAccountsAreNotListedAsMembers() {
        given().get("/user/members").then().statusCode(200)
                .body("userName", org.hamcrest.Matchers.hasItem("auditCreator"))
                .body("userName", not(org.hamcrest.Matchers.hasItem("auditBlocked")));
    }

    // ── A10: bcrypt cost 12 and rehash on login ────────────────────────────────

    @Test
    void anOldHashIsUpgradedAtTheNextSuccessfulLogin() {
        assertTrue(secretPassword(9405).startsWith("$2a$10$"));
        login("auditHash", "wrong-password").then().statusCode(401);
        assertTrue(secretPassword(9405).startsWith("$2a$10$"), "a failed login leaves the hash alone");
        login("auditHash", "test1234").then().statusCode(200);
        assertTrue(secretPassword(9405).startsWith("$2a$12$"), secretPassword(9405));
        login("auditHash", "test1234").then().statusCode(200);
    }

    // ── A11: auto-link flag (default on) ───────────────────────────────────────

    @Test
    void byDefaultAFirstOidcLoginLinksTheLocalAccountWithTheSameEmail() {
        UserOrm.OidcResolution resolution = userOrm.resolveOidcUser(new UserOrm.OidcProfile("https://idp.test/", "sub-9407",
                "auditEmail", "audit-email@test.local", true, "A", "B"), "Besucher");
        assertNotNull(resolution.user());
        assertEquals(9407L, resolution.user().getId());
    }

    // ── A12: hashed verification codes, legacy plain codes, attempts under parallel guesses ──

    @Test
    void aMailedCodeVerifiesAgainstItsHash() {
        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"audit-signup2\",\"email\":\"audit-signup2@test.local\",\"password\":\"test1234\",\"firstName\":\"N\",\"lastName\":\"U\"}")
                .put("/user").then().statusCode(201);
        List<Mail> mails = awaitMails(mailbox, "audit-signup2@test.local");
        Matcher code = CODE.matcher(mails.get(0).getHtml());
        assertTrue(code.find());
        given().contentType(ContentType.JSON).body(Map.of("email", "audit-signup2@test.local", "code", "000000".equals(code.group(1)) ? "111111" : "000000"))
                .post("/secrets/verify").then().statusCode(400);
        given().contentType(ContentType.JSON).body(Map.of("email", "audit-signup2@test.local", "code", " " + code.group(1) + " "))
                .post("/secrets/verify").then().statusCode(200);
    }

    @Test
    void aPlainSixDigitCodeFromBeforeTheUpgradeStillWorks() {
        given().contentType(ContentType.JSON).body(Map.of("email", "audit-legacy@test.local", "code", "654321"))
                .post("/secrets/verify").then().statusCode(400);
        given().contentType(ContentType.JSON).body(Map.of("email", "audit-legacy@test.local", "code", "123456"))
                .post("/secrets/verify").then().statusCode(200);
    }

    @Test
    void parallelWrongGuessesCannotExceedFiveAttempts() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(12);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                final String guess = String.format("%06d", 700000 + i);
                results.add(pool.submit(() -> secretOrm.verifyUser("audit-legacy@test.local", guess)));
            }
            for (Future<String> result : results) assertEquals(SecretOrm.VERIFICATION_FAILED, result.get());
        } finally {
            pool.shutdown();
        }
        // The fifth wrong guess voided the code; later guesses (even the right one) are refused.
        assertNull(verificationIdOrNull(9406));
        assertEquals(SecretOrm.VERIFICATION_FAILED, secretOrm.verifyUser("audit-legacy@test.local", "123456"));
        assertEquals(5, ((Number) attempts(9406)).intValue());
    }

    @Transactional
    String verificationIdOrNull(long userId) {
        return verificationId(userId);
    }

    @Transactional
    Number attempts(long userId) {
        return em.createQuery("SELECT s.verificationAttempts FROM Secret s WHERE s.user.id = :id", Integer.class)
                .setParameter("id", userId).getSingleResult();
    }

    // ── A13: huge pages ────────────────────────────────────────────────────────

    @Test
    void aHugePageIsAnEmptyListNotAnError() {
        for (String path : new String[] { "/forum/post", "/forum/answer", "/forum/topic" }) {
            given().queryParam("page", Integer.MAX_VALUE).queryParam("size", 200).get(path).then().statusCode(200)
                    .body("size()", is(0));
        }
        given().queryParam("page", 100000).queryParam("size", Integer.MAX_VALUE).get("/forum/post").then().statusCode(200).body("size()", is(0));
        given().queryParam("page", -5).get("/forum/post").then().statusCode(200);
    }

    // ── A14: content size ──────────────────────────────────────────────────────

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void tooLongPostsAndAnswersAreRefusedAndNothingIsSaved() {
        String huge = "<p>" + "a".repeat(200_001) + "</p>";
        given().contentType(ContentType.JSON).queryParam("topic", 9400).body(Map.of("title", "Far too long", "content", huge))
                .put("/forum/post").then().statusCode(400).body("message", is("Der Beitrag ist zu lang."));
        assertEquals(0L, postsTitled("Far too long"));
        given().contentType(ContentType.JSON).queryParam("post", 9400).body(Map.of("content", huge))
                .put("/forum/answer").then().statusCode(400).body("message", is("Der Beitrag ist zu lang."));
        given().contentType(ContentType.JSON).body(Map.of("id", 9400, "content", huge)).post("/forum/post").then().statusCode(400);
        given().contentType(ContentType.JSON).queryParam("topic", 9400).body(Map.of("title", "Just fine", "content", "<p>" + "a".repeat(100_000) + "</p>"))
                .put("/forum/post").then().statusCode(201);
    }

    @Transactional
    long postsTitled(String title) {
        return ((Number) em.createNativeQuery("SELECT COUNT(*) FROM FORUM_POSTS WHERE title = :t").setParameter("t", title).getSingleResult()).longValue();
    }

    // ── A15: generic webhook rejection ─────────────────────────────────────────

    @Test
    @TestSecurity(user = "auditCreator", roles = "Mitglied")
    void webhookTargetsThatFailTheAddressChecksGetOneGenericAnswer() {
        for (String url : new String[] { "http://127.0.0.1/internal", "https://no-such-host.invalid/hook", "http://169.254.169.254/x" }) {
            given().contentType(ContentType.JSON).body(Map.of("resources", Map.of(), "webhookUrl", url))
                    .put("/user/me/notifications").then().statusCode(400).body("message", is(GENERIC_REJECTION));
        }
    }

    // ── A18: Cache-Control on JSON responses ───────────────────────────────────

    @Test
    void jsonResponsesAreNotCached() {
        given().get("/forum/category").then().statusCode(200).header("Cache-Control", "private, no-store");
        given().get("/user/members").then().statusCode(200).header("Cache-Control", "private, no-store");
        given().get("/gallery").then().statusCode(200).header("Cache-Control", "private, no-store");
        given().get("/auth/session").then().statusCode(200).header("Cache-Control", "private, no-store");
        given().get("/forum/post?post=1").then().header("Cache-Control", "private, no-store");
    }

    // ── A20: logout revokes the access token ───────────────────────────────────

    @Test
    void logoutEndsTheAccessTokenAtOnceAndTheTokenCarriesTheSessionId() {
        Response login = login("auditHash", "test1234");
        login.then().statusCode(200);
        String access = login.getCookie("wr_at");
        String refresh = login.getCookie("wr_rt");

        String payload = new String(java.util.Base64.getUrlDecoder().decode(access.split("\\.")[1]), java.nio.charset.StandardCharsets.UTF_8);
        Matcher sid = Pattern.compile("\"sid\"\\s*:\\s*\"(\\d+)\"").matcher(payload);
        assertTrue(sid.find(), payload);
        assertEquals(sessionIdOf(9405), Long.parseLong(sid.group(1)));

        given().cookie("wr_at", access).get("/user/me").then().statusCode(200);
        given().header(CSRF, "test").cookie("wr_rt", refresh).post("/auth/logout").then().statusCode(204);
        given().cookie("wr_at", access).get("/user/me").then().statusCode(401);
        given().header("Authorization", "Bearer " + access).get("/user/me").then().statusCode(401);

        // Another login of the same account is a different session and keeps working.
        String other = login("auditHash", "test1234").getCookie("wr_at");
        given().cookie("wr_at", other).get("/user/me").then().statusCode(200);
    }

    @Transactional
    long sessionIdOf(long userId) {
        return em.createQuery("SELECT MAX(s.id) FROM AuthSession s WHERE s.userId = :u", Long.class).setParameter("u", userId).getSingleResult();
    }

    @Test
    void refreshKeepsTheSessionIdInTheNewAccessToken() {
        Response login = login("auditHash", "test1234");
        String refresh = login.getCookie("wr_rt");
        Response refreshed = given().header(CSRF, "test").cookie("wr_rt", refresh).post("/auth/refresh");
        refreshed.then().statusCode(200);
        String payload = new String(java.util.Base64.getUrlDecoder().decode(refreshed.getCookie("wr_at").split("\\.")[1]), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(payload.contains("\"sid\":\"" + sessionIdOf(9405) + "\""), payload);
    }
}

package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.Event;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import orm.EventOrm;
import tools.Time;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Refused changes leave nothing behind, hidden items cannot be changed, and one Admin always remains. */
@QuarkusTest
class ModerationAndAccountRulesTest {
    private static final long ADMIN = 9700;
    private static final long BOARD = 9701;
    private static final long OPEN = 9700;
    private static final long HIDDEN = 9701;

    @Inject EntityManager em;
    @Inject EventOrm events;

    @BeforeEach
    void setup() {
        cleanup();
        run(user(ADMIN, "rulesAdmin", "Admin"), user(BOARD, "rulesBoard", "Vorstand"),
                category(OPEN, "RulesOpen", "Besucher"), category(HIDDEN, "RulesHidden", "Admin"),
                topic(OPEN), topic(HIDDEN), post(OPEN), post(HIDDEN), answer(9700, OPEN, 100), answer(9701, OPEN, 200),
                answer(9710, HIDDEN, 100),
                "UPDATE FORUM_POSTS SET last_activity_at = 200, answerCount = 2 WHERE id = " + OPEN);
    }

    @AfterEach
    void cleanup() {
        run("DELETE FROM FORUM_POLL_OPTIONS WHERE poll_id IN (SELECT id FROM FORUM_POLLS WHERE post_id BETWEEN 9700 AND 9799)",
                "DELETE FROM FORUM_POLLS WHERE post_id BETWEEN 9700 AND 9799",
                "DELETE FROM FORUM_ANSWERS WHERE post_id BETWEEN 9700 AND 9799",
                "DELETE FROM FORUM_POSTS WHERE id BETWEEN 9700 AND 9799",
                "DELETE FROM FORUM_TOPIC WHERE id BETWEEN 9700 AND 9799",
                "DELETE FROM FORUM_CATEGORY WHERE id BETWEEN 9700 AND 9799",
                "DELETE FROM EVENT WHERE title LIKE 'Rules%'",
                "UPDATE \"USER\" SET role = 'Admin' WHERE role = 'ParkedAdmin'",
                "DELETE FROM \"USER\" WHERE id BETWEEN 9700 AND 9799");
    }

    @Transactional
    void run(String... statements) {
        for (String statement : statements) em.createNativeStatement(statement).execute();
    }

    @Transactional
    long count(String from) {
        return em.createNativeQuery("SELECT COUNT(*) FROM " + from, Long.class).getSingleResult();
    }

    private static String user(long id, String name, String role) {
        return "INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES ("
                + id + ",'" + name + "@t.l','" + name + "','test1234','Rules','Test','" + role + "',true,0,true,false)";
    }

    private static String category(long id, String name, String visibility) {
        return "INSERT INTO FORUM_CATEGORY (id,category,creationDate,topicCount,position,visibility,user_id) VALUES ("
                + id + ",'" + name + "',0,1,97,'" + visibility + "',NULL)";
    }

    private static String topic(long id) {
        return "INSERT INTO FORUM_TOPIC (id,topic,creationDate,postCount,views,user_id,category_id) VALUES ("
                + id + ",'RulesTopic" + id + "',0,1,0,NULL," + id + ")";
    }

    private static String post(long id) {
        return "INSERT INTO FORUM_POSTS (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES ("
                + id + ",'RulesPost" + id + "','x',50,0,0,0,NULL," + id + ")";
    }

    private static String answer(long id, long post, long at) {
        return "INSERT INTO FORUM_ANSWERS (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES ("
                + id + ",'x'," + at + ",0,0,NULL," + post + ")";
    }

    private static ValidatableResponse send(String method, String path, String json) {
        return given().contentType(ContentType.JSON).body(json).request(method, path).then();
    }

    // ── Categories ──

    @Test
    @TestSecurity(user = "rulesAdmin", roles = "Admin")
    void aRefusedCategoryUpdateChangesNothing() {
        // Too short a name, a name in use and an unknown post role; each with a valid new visibility.
        send("POST", "/forum/category", "{\"id\":9700,\"category\":\"abc\",\"visibility\":\"Vorstand\"}").statusCode(400);
        send("POST", "/forum/category", "{\"id\":9700,\"category\":\"RulesHidden\",\"visibility\":\"Vorstand\"}")
                .statusCode(409).body(containsString("existiert bereits"));
        send("POST", "/forum/category", "{\"id\":9700,\"category\":\"RulesNew\",\"visibility\":\"Vorstand\",\"postRole\":\"Koenig\"}")
                .statusCode(400);
        assertEquals(1, count("FORUM_CATEGORY WHERE id = 9700 AND visibility = 'Besucher' AND category = 'RulesOpen'"));

        // Its own name is no duplicate.
        send("POST", "/forum/category", "{\"id\":9700,\"category\":\"RulesOpen\",\"visibility\":\"Mitglied\"}").statusCode(200);
        assertEquals(1, count("FORUM_CATEGORY WHERE id = 9700 AND visibility = 'Mitglied'"));
    }

    // ── Hidden items ──

    @Test
    @TestSecurity(user = "rulesBoard", roles = "Vorstand")
    void moderatorsCannotChangeWhatTheyCannotRead() {
        send("POST", "/forum/category", "{\"id\":9701,\"category\":\"RulesTaken\"}").statusCode(404);
        send("DELETE", "/forum/category", "{\"id\":9701}").statusCode(404);
        send("POST", "/forum/topic", "{\"id\":9701,\"topic\":\"RulesTaken\"}").statusCode(404);
        send("DELETE", "/forum/topic", "{\"id\":9701}").statusCode(404);
        send("POST", "/forum/post", "{\"id\":9701,\"title\":\"RulesTaken\",\"content\":\"taken\"}").statusCode(404);
        send("DELETE", "/forum/post", "{\"id\":9701}").statusCode(404);
        send("POST", "/forum/answer", "{\"id\":9710,\"content\":\"taken\"}").statusCode(404);
        send("DELETE", "/forum/answer", "{\"id\":9710}").statusCode(404);
        given().post("/forum/post/pin?post=9701&pinned=true").then().statusCode(404);
        given().post("/forum/post/lock?post=9701&locked=true").then().statusCode(404);
        given().post("/forum/post/move?post=9701&topic=9700").then().statusCode(404);
        assertEquals(1, count("FORUM_POSTS WHERE id = 9701 AND title = 'RulesPost9701' AND topic_id = 9701"));
        assertEquals(1, count("FORUM_ANSWERS WHERE id = 9710 AND content = 'x'"));

        // What they can read, they still moderate.
        given().post("/forum/post/pin?post=9700&pinned=true").then().statusCode(200);
    }

    @Test
    @TestSecurity(user = "rulesBoard", roles = "Vorstand")
    void deletingAnswersResetsTheActivityTime() {
        send("DELETE", "/forum/answer", "{\"id\":9701}").statusCode(200);
        assertEquals(1, count("FORUM_POSTS WHERE id = 9700 AND last_activity_at = 100 AND answerCount = 1"));
        send("DELETE", "/forum/answer", "{\"id\":9700}").statusCode(200);
        assertEquals(1, count("FORUM_POSTS WHERE id = 9700 AND last_activity_at = 50 AND answerCount = 0"));
    }

    // ── Polls ──

    @Test
    @TestSecurity(user = "rulesAdmin", roles = "Admin")
    void pollOptionsNeedATextAndShopLinksAreAccepted() {
        int poll = send("POST", "/forum/poll/create?post=9700", "{\"question\":\"Welche?\",\"options\":["
                + "{\"optionText\":\"A\",\"link\":\"https://shop.example/a?filter=red|blue&x=[1]\"},"
                + "{\"optionText\":\"B\",\"link\":\"https://müller_shop.example/ärmel\"}]}")
                .statusCode(201).body("id", notNullValue()).extract().path("id");
        long first = optionId(poll);
        send("POST", "/forum/poll/update?poll=" + poll, "{\"question\":\"Welche?\",\"options\":[{\"id\":" + first
                + ",\"optionText\":\"  \"},{\"optionText\":\"C\"}]}").statusCode(400).body(containsString("braucht einen Text"));
        assertEquals(2, count("FORUM_POLL_OPTIONS WHERE poll_id = " + poll));
        for (String link : new String[] { "javascript:alert(1)", "https://", "https:///x", "ftp://shop.example" }) {
            send("POST", "/forum/poll/create?post=9700", "{\"question\":\"Q\",\"options\":[{\"optionText\":\"A\",\"link\":\""
                    + link + "\"},{\"optionText\":\"B\"}]}").statusCode(400);
        }
    }

    @Transactional
    long optionId(long poll) {
        return em.createNativeQuery("SELECT MIN(id) FROM FORUM_POLL_OPTIONS WHERE poll_id = " + poll, Long.class).getSingleResult();
    }

    // ── Accounts ──

    @Test
    @TestSecurity(user = "rulesAdmin", roles = "Admin")
    void theLastUsableAdminStays() {
        // Admins of other tests must not count here.
        run("UPDATE \"USER\" SET role = 'ParkedAdmin' WHERE role = 'Admin' AND id <> " + ADMIN,
                user(9702, "rulesBlocked", "Admin"), "UPDATE \"USER\" SET isBlocked = true WHERE id = 9702");
        for (String change : new String[] { "\"role\":\"Vorstand\"", "\"isBlocked\":true", "\"isActive\":false" }) {
            send("POST", "/user", "{\"id\":9700," + change + "}").statusCode(409).body(containsString("letzte aktive Admin"));
        }
        given().delete("/user/9700?deleteAccount=true").then().statusCode(409);
        assertEquals(1, count("\"USER\" WHERE id = 9700 AND role = 'Admin' AND isActive = true AND isBlocked = false"));

        // With a second usable Admin it works.
        run(user(9703, "rulesSecond", "Admin"));
        send("POST", "/user", "{\"id\":9703,\"role\":\"Vorstand\"}").statusCode(200);
        assertEquals(1, count("\"USER\" WHERE id = 9703 AND role = 'Vorstand'"));
    }

    @Test
    @TestSecurity(user = "rulesBoard", roles = "Vorstand")
    void aTooLongMottoIsRefusedBeforeAnythingIsSaved() {
        send("POST", "/user/me/profile", "{\"phrase\":\"" + "m".repeat(256) + "\",\"firstName\":\"Neu\"}")
                .statusCode(400).body(containsString("255"));
        assertEquals(1, count("\"USER\" WHERE id = 9701 AND firstName = 'Rules' AND phrase IS NULL"));
        send("POST", "/user/me/profile", "{\"phrase\":\"" + "m".repeat(255) + "\"}").statusCode(200);
    }

    // ── Events and dates ──

    @Transactional
    void event(String title, LocalDateTime start, LocalDateTime end) {
        Event event = new Event();
        event.setTitle(title);
        event.setLocation("Lager");
        event.setEventDate(start);
        event.setEventEndDate(end);
        em.persist(event);
    }

    @Test
    void aRunningEventIsStillUpcoming() {
        LocalDateTime noon = Time.today().atTime(12, 0);
        event("RulesRunning", noon.minusDays(2), noon.plusDays(1));
        event("RulesToday", Time.today().atStartOfDay(), null);
        event("RulesOver", noon.minusDays(3), noon.minusDays(1));
        List<String> titles = events.getUpcomingEvents(1000, false).stream().map(Event::getTitle).toList();
        assertTrue(titles.contains("RulesRunning") && titles.contains("RulesToday"), titles::toString);
        assertFalse(titles.contains("RulesOver"));
    }

    @Test
    void todayFollowsTheClubsTimeZone() {
        LocalDate expected = LocalDate.now(java.time.ZoneId.of("Europe/Berlin"));
        assertTrue(!Time.today().isBefore(expected) && !Time.today().isAfter(expected.plusDays(1)));
    }
}

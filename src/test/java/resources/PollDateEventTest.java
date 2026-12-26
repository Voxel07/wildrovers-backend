package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.Forum.ForumPost;
import model.Forum.Polls.PollOptions;
import model.Forum.Polls.Polls;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Date options of polls and events created from a poll option. */
@QuarkusTest
class PollDateEventTest {

    private static final long POST_ID = 600;

    @Inject EntityManager em;

    /** Events keep their creators from being deleted by other test classes of the same application. */
    @AfterEach @Transactional
    void removeEvents() {
        em.createNativeStatement("DELETE FROM \"EVENT_ATTENDANCES\"").execute();
        em.createNativeStatement("DELETE FROM \"EVENT\"").execute();
    }

    @BeforeEach @Transactional
    void setup() {
        Number existing = (Number) em.createNativeQuery("SELECT COUNT(*) FROM \"USER\" WHERE id = 600").getSingleResult();
        if (existing.intValue() == 0) {
            insertUser(600, "pollOwner", "Mitglied");
            insertUser(601, "pollOther", "Mitglied");
            insertUser(602, "pollVisitor", "Besucher");
            insertUser(603, "pollMod", "Vorstand");
            em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (600,'PollDateCat',0,1,60,'Besucher',600)").execute();
            em.createNativeStatement("INSERT INTO \"FORUM_TOPIC\" (id,topic,creationDate,postCount,views,user_id,category_id) VALUES (600,'PollDateTopic',0,1,0,600,600)").execute();
            em.createNativeStatement("INSERT INTO \"FORUM_POSTS\" (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES (600,'Welches Wochenende?','<p>C</p>',0,0,0,0,600,600)").execute();
        }
        // Topic for the event discussion posts (app.events.forum-topic-id of the test properties).
        Number eventTopic = (Number) em.createNativeQuery("SELECT COUNT(*) FROM \"FORUM_TOPIC\" WHERE id = 990001").getSingleResult();
        if (eventTopic.intValue() == 0) {
            em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (250,'EventCat',0,1,50,'Besucher',NULL)").execute();
            em.createNativeStatement("INSERT INTO \"FORUM_TOPIC\" (id,topic,creationDate,postCount,views,user_id,category_id) VALUES (990001,'Events',0,0,0,NULL,250)").execute();
        }
    }

    private void insertUser(long id, String name, String role) {
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES ("
                + id + ",'" + name + "@t.l','" + name + "','Poll','Test','" + role + "',true,0,false,false)").execute();
        em.createNativeStatement("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,user_id) VALUES ("
                + id + ",'test1234',true,'v-" + name + "'," + id + ")").execute();
    }

    /** Poll of the owner's post with two weekend options; returns the option ids. */
    @Transactional
    List<Long> createWeekendPoll() {
        Polls poll = new Polls();
        poll.setQuestion("Welches Wochenende?");
        poll.setPost(em.find(ForumPost.class, POST_ID));
        for (int week = 0; week < 2; week++) {
            PollOptions option = new PollOptions("Wochenende " + week);
            option.setOptionDate(LocalDate.of(2031, 11, 8).plusWeeks(week));
            option.setOptionEndDate(LocalDate.of(2031, 11, 9).plusWeeks(week));
            option.setPoll(poll);
            poll.getOptions().add(option);
        }
        em.persist(poll);
        em.flush();
        return poll.getOptions().stream().map(PollOptions::getId).toList();
    }

    @Transactional
    Long eventIdOf(Long optionId) {
        return em.find(PollOptions.class, optionId).getEventId();
    }

    @Transactional
    long eventCount() {
        return em.createQuery("SELECT COUNT(e) FROM Event e", Long.class).getSingleResult();
    }

    /** Event titles must be unique per run: the discussion posts land in one topic. */
    private static String eventBody(String title) {
        return "{\"title\":\"" + title + " " + System.nanoTime() + "\",\"eventDate\":\"2031-11-08T10:00:00\","
                + "\"eventEndDate\":\"2031-11-09T18:00:00\",\"location\":\"Platz\"}";
    }

    // ── Date options ──

    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void dateOptionsAreStoredAndKeptOnUpdate() {
        String body = "{\"question\":\"Wann?\",\"options\":["
                + "{\"optionText\":\"Sa, 07.11. – So, 08.11.2026\",\"optionDate\":\"2026-11-07\",\"optionEndDate\":\"2026-11-08\",\"eventId\":999},"
                + "{\"optionText\":\"Di, 10.11.2026\",\"optionDate\":\"2026-11-10\"}]}";
        var created = given().contentType(ContentType.JSON).queryParam("post", POST_ID).body(body)
                .post("/forum/poll/create").then().statusCode(201)
                .body("options[0].optionDate", is("2026-11-07"))
                .body("options[0].optionEndDate", is("2026-11-08"))
                // Event links are never taken from the client.
                .body("options[0].eventId", nullValue())
                .body("options[1].optionEndDate", nullValue())
                .extract();
        Number pollId = created.path("id");
        Number first = created.path("options[0].id");
        Number second = created.path("options[1].id");

        String update = "{\"question\":\"Wann genau?\",\"options\":["
                + "{\"id\":" + first + ",\"optionText\":\"Erstes Wochenende\",\"optionDate\":\"2026-11-07\",\"optionEndDate\":\"2026-11-08\"},"
                + "{\"id\":" + second + ",\"optionText\":\"Dienstag\",\"optionDate\":\"2026-11-10\"},"
                + "{\"optionText\":\"Freitext\"}]}";
        given().contentType(ContentType.JSON).queryParam("poll", pollId).body(update)
                .post("/forum/poll/update").then().statusCode(200);

        given().queryParam("post", POST_ID).get("/forum/post").then().statusCode(200)
                .body("[0].polls.find { it.id == " + pollId + " }.options.find { it.id == " + first + " }.optionDate", is("2026-11-07"))
                .body("[0].polls.find { it.id == " + pollId + " }.options.find { it.id == " + first + " }.optionText", is("Erstes Wochenende"))
                .body("[0].polls.find { it.id == " + pollId + " }.options.find { it.optionText == 'Freitext' }.optionDate", nullValue());
    }

    /** The update response must list the options as saved, not the ones loaded before the update. */
    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void updateReturnsAddedAndDropsRemovedOptions() {
        List<Long> optionIds = createWeekendPoll();
        Long pollId = pollIdOf(optionIds.get(0));
        Long kept = optionIds.get(0);
        Long removed = optionIds.get(1);
        given().queryParam("poll", pollId).queryParam("option", kept)
                .post("/forum/poll/vote").then().statusCode(200);
        setEventId(kept, 4242L);

        String update = "{\"question\":\"Welches Wochenende?\",\"options\":["
                + "{\"id\":" + kept + ",\"optionText\":\"Wochenende 0\",\"optionDate\":\"2031-11-08\",\"optionEndDate\":\"2031-11-09\"},"
                + "{\"id\":null,\"optionText\":\"Neu\",\"optionDate\":\"2031-11-29\"}]}";
        var response = given().contentType(ContentType.JSON).queryParam("poll", pollId).body(update)
                .post("/forum/poll/update").then().statusCode(200)
                .body("id", is(pollId.intValue()))
                .body("question", is("Welches Wochenende?"))
                .body("options.size()", is(2))
                .body("options.find { it.id == " + removed + " }", nullValue())
                .body("options.find { it.id == " + kept + " }.votes", is(1))
                .body("options.find { it.id == " + kept + " }.eventId", is(4242))
                .body("options.find { it.id == " + kept + " }.optionEndDate", is("2031-11-09"))
                .body("options.find { it.optionText == 'Neu' }.votes", is(0))
                .body("options.find { it.optionText == 'Neu' }.optionDate", is("2031-11-29"))
                .body("options.find { it.optionText == 'Neu' }.eventId", nullValue())
                .extract();
        Number added = response.path("options.find { it.optionText == 'Neu' }.id");
        assertNotNull(added);
        assertEquals(List.of(kept, added.longValue()), storedOptionIds(pollId));
    }

    @Transactional
    void setEventId(Long optionId, Long eventId) {
        em.find(PollOptions.class, optionId).setEventId(eventId);
    }

    @Transactional
    List<Long> storedOptionIds(Long pollId) {
        return em.createQuery("SELECT o.id FROM PollOptions o WHERE o.poll.id = :pollId ORDER BY o.id", Long.class)
                .setParameter("pollId", pollId).getResultList();
    }

    @Test @TestSecurity(user = "pollOther", roles = {"Mitglied"})
    void voteReturnsPollWithOptions() {
        List<Long> optionIds = createWeekendPoll();
        Long pollId = pollIdOf(optionIds.get(0));
        given().queryParam("poll", pollId).queryParam("option", optionIds.get(1))
                .post("/forum/poll/vote").then().statusCode(200)
                .body("options.find { it.id == " + optionIds.get(1) + " }.votes", is(1))
                .body("options.find { it.id == " + optionIds.get(1) + " }.optionDate", is("2031-11-15"));
    }

    @Transactional
    Long pollIdOf(Long optionId) {
        return em.find(PollOptions.class, optionId).getPoll().getId();
    }

    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void endBeforeStartIs400() {
        String body = "{\"question\":\"Wann?\",\"options\":["
                + "{\"optionText\":\"A\",\"optionDate\":\"2026-11-08\",\"optionEndDate\":\"2026-11-07\"},{\"optionText\":\"B\"}]}";
        given().contentType(ContentType.JSON).queryParam("post", POST_ID).body(body)
                .post("/forum/poll/create").then().statusCode(400);
        String endOnly = "{\"question\":\"Wann?\",\"options\":[{\"optionText\":\"A\",\"optionEndDate\":\"2026-11-07\"},{\"optionText\":\"B\"}]}";
        given().contentType(ContentType.JSON).queryParam("post", POST_ID).body(endOnly)
                .post("/forum/poll/create").then().statusCode(400);
    }

    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void tooManyOptionsIs400() {
        List<Map<String, String>> options = new ArrayList<>();
        for (int i = 0; i <= orm.Forum.ForumPollOrm.MAX_OPTIONS; i++) options.add(Map.of("optionText", "O" + i));
        given().contentType(ContentType.JSON).queryParam("post", POST_ID)
                .body(Map.of("question", "Viele?", "options", options))
                .post("/forum/poll/create").then().statusCode(400);
    }

    // ── Vote limit and link ──

    private static final String THREE_OPTIONS = "[{\"optionText\":\"A\"},{\"optionText\":\"B\"},{\"optionText\":\"C\"}]";

    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void voteLimitAndLinkAreStoredAndEnforced() {
        String body = "{\"question\":\"Was mitnehmen?\",\"allowMultiple\":true,\"maxVotes\":2,"
                + "\"link\":\"  https://example.org/liste  \",\"options\":" + THREE_OPTIONS + "}";
        var created = given().contentType(ContentType.JSON).queryParam("post", POST_ID).body(body)
                .post("/forum/poll/create").then().statusCode(201)
                .body("maxVotes", is(2))
                .body("link", is("https://example.org/liste"))
                .extract();
        Number pollId = created.path("id");
        List<Number> ids = created.path("options.id");

        given().queryParam("poll", pollId).queryParam("option", ids.get(0), ids.get(1), ids.get(2))
                .post("/forum/poll/vote").then().statusCode(400);
        // Repeating an option does not count twice.
        given().queryParam("poll", pollId).queryParam("option", ids.get(0), ids.get(1), ids.get(1))
                .post("/forum/poll/vote").then().statusCode(200)
                .body("options.find { it.id == " + ids.get(1) + " }.votes", is(1));

        String update = "{\"question\":\"Was mitnehmen?\",\"allowMultiple\":true,\"maxVotes\":null,\"link\":\"\",\"options\":["
                + "{\"id\":" + ids.get(0) + ",\"optionText\":\"A\"},{\"id\":" + ids.get(1) + ",\"optionText\":\"B\"},"
                + "{\"id\":" + ids.get(2) + ",\"optionText\":\"C\"}]}";
        given().contentType(ContentType.JSON).queryParam("poll", pollId).body(update)
                .post("/forum/poll/update").then().statusCode(200)
                .body("maxVotes", nullValue())
                .body("link", nullValue());
        given().queryParam("poll", pollId).queryParam("option", ids.get(0), ids.get(1), ids.get(2))
                .post("/forum/poll/vote").then().statusCode(200);
    }

    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void voteLimitIsDroppedForSingleChoice() {
        String body = "{\"question\":\"Eins?\",\"allowMultiple\":false,\"maxVotes\":3,\"options\":" + THREE_OPTIONS + "}";
        given().contentType(ContentType.JSON).queryParam("post", POST_ID).body(body)
                .post("/forum/poll/create").then().statusCode(201)
                .body("maxVotes", nullValue());
    }

    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void invalidVoteLimitOrLinkIs400() {
        for (String settings : List.of(
                "\"allowMultiple\":true,\"maxVotes\":1",
                "\"link\":\"javascript:alert(1)\"",
                "\"link\":\"ftp://example.org/x\"",
                "\"link\":\"example.org\"",
                "\"link\":\"https://example.org/" + "x".repeat(model.Forum.Polls.Polls.LINK_MAX_LENGTH) + "\"")) {
            given().contentType(ContentType.JSON).queryParam("post", POST_ID)
                    .body("{\"question\":\"Ungültig?\"," + settings + ",\"options\":" + THREE_OPTIONS + "}")
                    .post("/forum/poll/create").then().statusCode(400);
        }
    }

    // ── Event from a poll option ──

    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void ownerCreatesEventOnceAndDeletingItFreesTheOption() {
        List<Long> options = createWeekendPoll();
        Long optionId = options.get(0);

        Number eventId = given().contentType(ContentType.JSON).queryParam("pollOption", optionId)
                .body(eventBody("Ausflug")).post("/event").then().statusCode(201)
                .body("forumPostId", is((int) POST_ID))
                .extract().path("id");
        assertEquals(eventId.longValue(), eventIdOf(optionId));

        long before = eventCount();
        given().contentType(ContentType.JSON).queryParam("pollOption", optionId)
                .body(eventBody("Nochmal")).post("/event").then().statusCode(409);
        assertEquals(before, eventCount(), "a rejected link must not leave an event behind");

        given().contentType(ContentType.JSON).body(Map.of("id", eventId, "title", "Ausflug aktualisiert",
                        "eventDate", "2031-11-08T10:00:00", "location", "Platz"))
                .put("/event").then().statusCode(200).body("forumPostId", is((int) POST_ID));
        given().get("/event/for-post/" + POST_ID).then().statusCode(200)
                .body("find { it.id == " + eventId + " }.title", is("Ausflug aktualisiert"));
        Number secondId = given().contentType(ContentType.JSON).queryParam("pollOption", options.get(1))
                .body(eventBody("Zweiter Ausflug")).post("/event").then().statusCode(201)
                .body("forumPostId", is((int) POST_ID)).extract().path("id");
        given().get("/event/for-post/" + POST_ID).then().statusCode(200)
                .body("find { it.id == " + secondId + " }.forumPostId", is((int) POST_ID));
        given().delete("/event/" + eventId).then().statusCode(200);
        assertNull(eventIdOf(optionId));
        given().get("/event/for-post/" + POST_ID).then().statusCode(200)
                .body("find { it.id == " + secondId + " }.id", is(secondId.intValue()));
        given().delete("/event/" + secondId).then().statusCode(200);
        given().queryParam("post", POST_ID).get("/forum/post").then().statusCode(200)
                .body("[0].title", is("Welches Wochenende?")).body("[0].content", is("<p>C</p>"));
    }

    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void creatorsCanScheduleAndClearTheDeadlineOnAnOpenPoll() {
        String closingDate = Polls.today().plusDays(1).toString();
        var created = given().contentType(ContentType.JSON).queryParam("post", POST_ID)
                .body(Map.of("question", "Bis morgen?", "closingDate", closingDate,
                        "options", List.of(Map.of("optionText", "Ja"), Map.of("optionText", "Nein"))))
                .post("/forum/poll/create").then().statusCode(201)
                .body("closingDate", is(closingDate)).body("closed", is(false)).extract();
        Number pollId = created.path("id");
        Number optionId = created.path("options[0].id");
        Number otherId = created.path("options[1].id");
        String update = """
                {"closingDate":null,"options":[{"id":%d,"optionText":"Ja"},{"id":%d,"optionText":"Nein"}]}
                """.formatted(optionId.longValue(), otherId.longValue());
        given().contentType(ContentType.JSON).queryParam("poll", pollId).body(update)
                .post("/forum/poll/update").then().statusCode(200)
                .body("closingDate", nullValue()).body("closed", is(false));
    }

    @Test @TestSecurity(user = "pollMod", roles = {"Vorstand"})
    void moderatorWhoCreatesPollOnAnotherMembersPostCanCloseIt() {
        List<Map<String, String>> options = List.of(Map.of("optionText", "A"), Map.of("optionText", "B"));
        var created = given().contentType(ContentType.JSON).queryParam("post", POST_ID)
                .body(Map.of("question", "Schließen?", "options", options))
                .post("/forum/poll/create").then().statusCode(201)
                .body("creatorId", is(603)).body("closed", is(false)).extract();
        Number pollId = created.path("id");
        Number optionId = created.path("options[0].id");
        given().queryParam("poll", pollId).queryParam("option", optionId)
                .post("/forum/poll/vote").then().statusCode(200);
        given().queryParam("poll", pollId).post("/forum/poll/close").then().statusCode(200)
                .body("closed", is(true)).body("options[0].votes", is(1));
        given().queryParam("poll", pollId).queryParam("option", optionId)
                .post("/forum/poll/vote").then().statusCode(409);
    }

    @Test @TestSecurity(user = "pollOther", roles = {"Mitglied"})
    void anExpiredDeadlineBlocksVotingAndANonCreatorCannotCloseAPoll() {
        List<Long> options = createWeekendPoll();
        Long pollId = pollIdOf(options.get(0));
        given().queryParam("poll", pollId).post("/forum/poll/close").then().statusCode(403);
        setDeadline(pollId, Polls.today().minusDays(1));
        given().queryParam("post", POST_ID).get("/forum/post").then().statusCode(200)
                .body("[0].polls.find { it.id == " + pollId + " }.closed", is(true));
        given().queryParam("poll", pollId).queryParam("option", options.get(0))
                .post("/forum/poll/vote").then().statusCode(409);
    }

    @Transactional
    void setDeadline(Long pollId, LocalDate deadline) {
        em.find(Polls.class, pollId).setClosingDate(deadline);
    }

    @Test @TestSecurity(user = "pollOther", roles = {"Mitglied"})
    void otherMemberIsForbidden() {
        Long optionId = createWeekendPoll().get(0);
        long before = eventCount();
        given().contentType(ContentType.JSON).queryParam("pollOption", optionId)
                .body(eventBody("Fremd")).post("/event").then().statusCode(403);
        assertEquals(before, eventCount());
        assertNull(eventIdOf(optionId));
    }

    @Test @TestSecurity(user = "pollVisitor", roles = {"Besucher"})
    void visitorIsForbidden() {
        Long optionId = createWeekendPoll().get(0);
        given().contentType(ContentType.JSON).queryParam("pollOption", optionId)
                .body(eventBody("Besuch")).post("/event").then().statusCode(403);
        assertNull(eventIdOf(optionId));
    }

    @Test @TestSecurity(user = "pollMod", roles = {"Vorstand"})
    void moderatorMayCreateEventFromOthersPoll() {
        Long optionId = createWeekendPoll().get(1);
        given().contentType(ContentType.JSON).queryParam("pollOption", optionId)
                .body(eventBody("Vorstand")).post("/event").then().statusCode(201);
        assertNotNull(eventIdOf(optionId));
    }

    @Test @TestSecurity(user = "pollOwner", roles = {"Mitglied"})
    void unknownOptionIs404() {
        long before = eventCount();
        given().contentType(ContentType.JSON).queryParam("pollOption", 999999)
                .body(eventBody("Unbekannt")).post("/event").then().statusCode(404);
        assertEquals(before, eventCount());
    }
}

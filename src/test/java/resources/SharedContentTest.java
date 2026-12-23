package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.Event;
import model.User;
import model.Forum.ForumPost;
import model.Forum.Polls.Polls;
import orm.EventOrm;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * RSVPs, saving an account and deleting an account: changes to one member must not damage what
 * belongs to others or to the club.
 */
@QuarkusTest
class SharedContentTest {
    private static final long ADMIN = 8800;
    private static final long ANNA = 8801;
    private static final long BEN = 8802;
    private static final long TOPIC = 8800;

    @Inject EntityManager em;
    @Inject EventOrm events;

    @BeforeEach
    void setup() {
        cleanup();
        createFixtures();
    }

    @Transactional
    void createFixtures() {
        user(ADMIN, "sharedAdmin", "Admin");
        user(ANNA, "sharedAnna", "Mitglied");
        user(BEN, "sharedBen", "Mitglied");
        sql("INSERT INTO FORUM_CATEGORY (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (8800,'SharedCat',0,1,88,'Besucher',NULL)");
        sql("INSERT INTO FORUM_TOPIC (id,topic,creationDate,postCount,views,user_id,category_id) VALUES (8800,'SharedTopic',0,0,0,NULL,8800)");
    }

    @AfterEach
    @Transactional
    void cleanup() {
        String posts = "(SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 8800 AND 8899)";
        String polls = "(SELECT id FROM FORUM_POLLS WHERE post_id IN " + posts + ")";
        for (String statement : new String[] {
                "DELETE FROM FORUM_POLL_OPTION_VOTES WHERE option_id IN (SELECT id FROM FORUM_POLL_OPTIONS WHERE poll_id IN " + polls + ")",
                "DELETE FROM FORUM_POLL_VOTES WHERE poll_id IN " + polls,
                "DELETE FROM FORUM_POLL_OPTIONS WHERE poll_id IN " + polls,
                "DELETE FROM FORUM_POLLS WHERE id IN " + polls,
                "DELETE FROM FEE_ROUND WHERE fee_year = 2009",
                "DELETE FROM EVENT_ATTENDANCES WHERE user_id BETWEEN 8800 AND 8899 OR event_id IN (SELECT id FROM EVENT WHERE title LIKE 'Shared%')",
                "DELETE FROM EVENT_CALENDAR_ENTRY WHERE event_id IN (SELECT id FROM EVENT WHERE title LIKE 'Shared%')",
                "DELETE FROM EVENT WHERE title LIKE 'Shared%'",
                "DELETE FROM FORUM_ANSWER_VOTES WHERE user_id BETWEEN 8800 AND 8899",
                "DELETE FROM FORUM_POST_VOTES WHERE user_id BETWEEN 8800 AND 8899",
                "DELETE FROM FORUM_ANSWERS WHERE post_id IN " + posts,
                "DELETE FROM FORUM_POST_VIEWS WHERE post_id IN " + posts,
                "DELETE FROM FORUM_POSTS WHERE topic_id BETWEEN 8800 AND 8899",
                "DELETE FROM FORUM_TOPIC WHERE id BETWEEN 8800 AND 8899",
                "DELETE FROM FORUM_CATEGORY WHERE id = 8800",
                "DELETE FROM YEARLY_FEE WHERE user_id BETWEEN 8800 AND 8899",
                "DELETE FROM NOTIFICATION_RECEIPT WHERE item_id IN (SELECT id FROM NOTIFICATION_ITEM WHERE title LIKE 'Shared%')",
                "DELETE FROM NOTIFICATION_ITEM WHERE title LIKE 'Shared%'",
                "DELETE FROM NOTIFICATION_PREFERENCE WHERE user_id BETWEEN 8800 AND 8899",
                "DELETE FROM NOTIFICATION_RECEIPT WHERE user_id BETWEEN 8800 AND 8899",
                "DELETE FROM USER_WEBHOOK WHERE user_id BETWEEN 8800 AND 8899",
                "DELETE FROM \"USER\" WHERE id BETWEEN 8800 AND 8899" }) {
            sql(statement);
        }
    }

    private void sql(String statement) {
        em.createNativeStatement(statement).execute();
    }

    private void user(long id, String name, String role) {
        sql("INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES ("
                + id + ",'" + name + "@t.l','" + name + "','test1234','Shared','Test','" + role + "',true,0,false,false)");
    }

    @Transactional
    void run(String... statements) {
        for (String statement : statements) sql(statement);
    }

    @Transactional
    long count(String from) {
        return ((Number) em.createNativeQuery("SELECT COUNT(*) FROM " + from).getSingleResult()).longValue();
    }

    @Transactional
    long event(long creator, String title, LocalDateTime date) {
        Event event = new Event();
        event.setTitle(title);
        event.setLocation("Lager");
        event.setEventDate(date);
        event.setCreator(em.find(User.class, creator));
        em.persist(event);
        return event.getId();
    }

    private static String post(long id, Long creator) {
        return "INSERT INTO FORUM_POSTS (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES ("
                + id + ",'SharedPost" + id + "','x',0,0,0,0," + creator + "," + TOPIC + ")";
    }

    @Transactional
    long poll(long postId, long creator, long... voters) {
        Polls poll = new Polls();
        poll.setPost(em.find(ForumPost.class, postId));
        poll.setQuestion("Wann?");
        poll.setCreatorId(creator);
        model.Forum.Polls.PollOptions option = new model.Forum.Polls.PollOptions();
        option.setOptionText("Samstag");
        option.setPoll(poll);
        option.setVotes((long) voters.length);
        poll.getOptions().add(option);
        em.persist(poll);
        em.flush();
        for (long voter : voters) {
            sql("INSERT INTO FORUM_POLL_VOTES (poll_id,user_id) VALUES (" + poll.getId() + "," + voter + ")");
            sql("INSERT INTO FORUM_POLL_OPTION_VOTES (option_id,user_id) VALUES (" + option.getId() + "," + voter + ")");
        }
        return option.getId();
    }

    // ── RSVP ──

    private static io.restassured.response.ValidatableResponse rsvp(long event, String status) {
        return given().contentType(ContentType.JSON).body("{\"status\":\"" + status + "\"}")
                .post("/event/" + event + "/attendance").then();
    }

    @Test
    @TestSecurity(user = "sharedBen", roles = "Mitglied")
    void changingAnAnswerToSomeoneElsesEvent() {
        long event = event(ANNA, "Shared RSVP", LocalDateTime.now().plusDays(30));
        rsvp(event, "YES").statusCode(200).body("creatorName", is("sharedAnna"));
        rsvp(event, "NO").statusCode(200).body("creatorName", is("sharedAnna"))
                .body("attendances.size()", is(1)).body("attendances[0].status", is("NO"));
    }

    @Test
    void simultaneousAnswersAreStoredOnce() throws Exception {
        long event = event(ANNA, "Shared double click", LocalDateTime.now().plusDays(30));
        int clicks = 6;
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(clicks)) {
            List<Future<Event>> answers = new ArrayList<>();
            for (int i = 0; i < clicks; i++) {
                answers.add(pool.submit(() -> {
                    start.await();
                    return events.saveAttendance(event, BEN, "YES");
                }));
            }
            start.countDown();
            for (Future<Event> answer : answers) assertEquals(event, answer.get().getId());
        }
        assertEquals(1, count("EVENT_ATTENDANCES WHERE event_id = " + event));
    }

    // ── Saving an account ──

    @Test
    @TestSecurity(user = "sharedAdmin", roles = "Admin")
    void savingOneFieldKeepsTheOthers() {
        run("INSERT INTO YEARLY_FEE (id,fee_year,user_id) VALUES (880100," + java.time.Year.now().getValue() + "," + ANNA + ")",
                "UPDATE \"USER\" SET isBlocked = true, canCreateCategory = true, isActive = false WHERE id = " + ANNA);
        given().contentType(ContentType.JSON).body("{\"id\":" + ANNA + ",\"role\":\"Vorstand\"}")
                .post("/user").then().statusCode(200);
        assertEquals(1, count("\"USER\" WHERE id = " + ANNA + " AND role = 'Vorstand' AND isBlocked = true "
                + "AND canCreateCategory = true AND isActive = false AND userName = 'sharedAnna' AND email = 'sharedAnna@t.l'"));
        assertEquals(1, count("YEARLY_FEE WHERE user_id = " + ANNA));

        given().contentType(ContentType.JSON).body("{\"id\":" + ANNA + ",\"isActive\":true,\"isBlocked\":false}")
                .post("/user").then().statusCode(200);
        assertEquals(1, count("\"USER\" WHERE id = " + ANNA + " AND role = 'Vorstand' AND isBlocked = false AND isActive = true"));
        given().contentType(ContentType.JSON).body("{\"id\":" + ANNA + ",\"userName\":\" \"}")
                .post("/user").then().statusCode(400);
    }

    // ── Polls of a deleted author ──

    @Test
    @TestSecurity(user = "sharedAdmin", roles = "Admin")
    void moderatorsManagePollsOnAPostWithoutAuthor() {
        run(post(8810, null));
        long option = poll(8810, BEN);
        Number pollId = (Number) em.createNativeQuery("SELECT poll_id FROM FORUM_POLL_OPTIONS WHERE id = " + option).getSingleResult();
        given().delete("/forum/poll/delete?poll=" + pollId).then().statusCode(200);
        given().contentType(ContentType.JSON)
                .body("{\"question\":\"Neu?\",\"options\":[{\"optionText\":\"Ja\"},{\"optionText\":\"Nein\"}]}")
                .queryParam("post", 8810).post("/forum/poll/create").then().statusCode(201);
        assertEquals(1, count("FORUM_POLLS WHERE post_id = 8810"));
    }

    // ── Deleting an account ──

    private static io.restassured.response.ValidatableResponse deleteAnna(boolean events, boolean posts, boolean hard) {
        return given().queryParam("deleteEvents", events).queryParam("deletePosts", posts)
                .queryParam("deleteGallery", false).queryParam("hardDelete", hard)
                .delete("/user/" + ANNA).then();
    }

    @Test
    @TestSecurity(user = "sharedAdmin", roles = "Admin")
    void deletingPostsKeepsWhatOthersUse() {
        run(post(8820, ANNA), post(8821, ANNA), post(8822, ANNA), post(8823, ANNA), post(8824, ANNA), post(8825, BEN),
                "UPDATE FORUM_TOPIC SET postCount = 6 WHERE id = 8800",
                "UPDATE FORUM_POSTS SET answerCount = 2 WHERE id = 8825",
                "UPDATE FORUM_CATEGORY SET topicCount = 3 WHERE id = 8800",
                "INSERT INTO FORUM_TOPIC (id,topic,creationDate,postCount,views,user_id,category_id) VALUES (8801,'SharedEmpty',0,0,0," + ANNA + ",8800)",
                "INSERT INTO FORUM_TOPIC (id,topic,creationDate,postCount,views,user_id,category_id,special_type) VALUES (8802,'SharedSpecial',0,0,0," + ANNA + ",8800,'SHARED_TEST')",
                "INSERT INTO FORUM_ANSWERS (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (8820,'x',0,0,0," + BEN + ",8825)",
                "INSERT INTO FORUM_ANSWERS (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (8821,'x',0,0,0," + ANNA + ",8825)",
                "INSERT INTO FEE_ROUND (id,fee_year,amount,forum_post_id,created_by_name,created_at) VALUES (880900,2009,30,8821,'x',0)");
        // 8820 nothing, 8821 fee list, 8822 poll with Ben's vote, 8823 poll only Anna voted in, 8824 order with Ben's entry.
        long sharedOption = poll(8822, ANNA, ANNA, BEN);
        poll(8823, ANNA, ANNA);
        long order = order(8824);

        deleteAnna(false, true, false).statusCode(200);

        assertEquals(0, count("FORUM_POSTS WHERE id IN (8820, 8823)"));
        assertEquals(3, count("FORUM_POSTS WHERE id IN (8821, 8822, 8824) AND user_id IS NULL"));
        assertEquals(1, count("FORUM_ORDERS WHERE id = " + order));
        assertEquals(1, count("FEE_ROUND WHERE fee_year = 2009 AND forum_post_id = 8821"));
        assertEquals(1, count("FORUM_POLL_OPTIONS WHERE id = " + sharedOption + " AND votes = 1"));
        // Counters follow what was deleted.
        assertEquals(1, count("FORUM_POSTS WHERE id = 8825 AND answerCount = 1"));
        assertEquals(1, count("FORUM_TOPIC WHERE id = 8800 AND postCount = 4"));
        assertEquals(1, count("FORUM_CATEGORY WHERE id = 8800 AND topicCount = 2"));
        assertEquals(0, count("FORUM_TOPIC WHERE id = 8801"));
        assertEquals(1, count("FORUM_TOPIC WHERE id = 8802 AND user_id IS NULL"));
    }

    @Transactional
    long order(long postId) {
        var order = new model.Forum.Orders.CollectiveOrder();
        order.setPost(em.find(ForumPost.class, postId));
        order.setTitle("Hoodies");
        order.setCreatorId(ANNA);
        order.setCreatedAt(0L);
        var item = new model.Forum.Orders.OrderItem();
        item.setCollectiveOrder(order);
        item.setName("Hoodie");
        item.setPosition(0);
        order.getItems().add(item);
        em.persist(order);
        var entry = new model.Forum.Orders.OrderEntry();
        entry.setCollectiveOrder(order);
        entry.setItem(item);
        entry.setUser(em.find(User.class, BEN));
        entry.setQuantity(1);
        entry.setPaid(true);
        entry.setUpdatedAt(0L);
        em.persist(entry);
        return order.getId();
    }

    @Test
    @TestSecurity(user = "sharedAdmin", roles = "Admin")
    void deletingEventsCleansUpLikeASingleDeletion() {
        long coming = event(ANNA, "Shared coming", LocalDateTime.now().plusDays(30));
        long past = event(ANNA, "Shared past", LocalDateTime.now().minusDays(30));
        long bens = event(BEN, "Shared Ben", LocalDateTime.now().plusDays(30));
        run(post(8830, BEN), post(8831, ANNA),
                "UPDATE EVENT SET forum_post_id = 8831 WHERE id = " + coming,
                "INSERT INTO EVENT_ATTENDANCES (id,user_id,event_id,status) VALUES (880001," + BEN + "," + coming + ",'YES')",
                "INSERT INTO EVENT_ATTENDANCES (id,user_id,event_id,status) VALUES (880002," + BEN + "," + bens + ",'YES')");
        long option = poll(8830, BEN);
        calendarEntry(coming);
        run("UPDATE FORUM_POLL_OPTIONS SET event_id = " + coming + " WHERE id = " + option);

        deleteAnna(true, false, false).statusCode(200);

        assertEquals(0, count("EVENT WHERE id IN (" + coming + "," + past + ")"));
        assertEquals(1, count("EVENT_ATTENDANCES WHERE event_id = " + bens));
        assertEquals(1, count("FORUM_POLL_OPTIONS WHERE id = " + option + " AND event_id IS NULL"));
        // The announcement goes with its event; the calendar entry waits for its removal.
        assertEquals(0, count("FORUM_POSTS WHERE id = 8831"));
        assertEquals(List.of(coming), events.getPendingCalendarDeletionIds().stream().filter(id -> id == coming).toList());
        run("DELETE FROM EVENT_CALENDAR_ENTRY WHERE event_id = " + coming);
        // Only the coming event is reported as cancelled.
        assertEquals(1, count("NOTIFICATION_ITEM WHERE action_type = 'DELETED' AND title = 'Shared coming'"));
        assertEquals(0, count("NOTIFICATION_ITEM WHERE title = 'Shared past'"));
    }

    @Transactional
    void calendarEntry(long eventId) {
        em.persist(new model.EventCalendarEntry(eventId, "cal", "{}"));
    }

    @Test
    @TestSecurity(user = "sharedAdmin", roles = "Admin")
    void deletingOnlyTheAccountKeepsEventsWithoutCreator() {
        long event = event(ANNA, "Shared kept", LocalDateTime.now().plusDays(30));
        run("INSERT INTO EVENT_ATTENDANCES (id,user_id,event_id,status) VALUES (880003," + BEN + "," + event + ",'YES')");
        deleteAnna(false, false, true).statusCode(200);
        em.clear();
        assertNull(em.find(User.class, ANNA));
        assertEquals(1, count("EVENT WHERE id = " + event + " AND creator_id IS NULL"));
        assertEquals(1, count("EVENT_ATTENDANCES WHERE event_id = " + event));
    }

    @Test
    @TestSecurity(user = "sharedAdmin", roles = "Admin")
    void likesOfADeletedMemberAreTakenOff() {
        run(post(8840, BEN), "UPDATE FORUM_POSTS SET likes = 2, dislikes = 1 WHERE id = 8840",
                "INSERT INTO FORUM_ANSWERS (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (8840,'x',0,1,2," + BEN + ",8840)");
        vote(8840, ANNA, "LIKE", "DISLIKE");
        vote(8840, BEN, "LIKE", "DISLIKE");
        deleteAnna(false, false, false).statusCode(200);
        assertEquals(1, count("FORUM_POSTS WHERE id = 8840 AND likes = 1 AND dislikes = 1"));
        assertEquals(1, count("FORUM_ANSWERS WHERE id = 8840 AND likes = 1 AND dislikes = 1"));
        assertEquals(1, count("FORUM_POST_VOTES WHERE post_id = 8840"));
        assertEquals(1, count("FORUM_ANSWER_VOTES WHERE answer_id = 8840"));
    }

    @Transactional
    void vote(long id, long userId, String onPost, String onAnswer) {
        var postVote = new model.Forum.ForumPostVote();
        postVote.setPost(em.find(ForumPost.class, id));
        postVote.setUser(em.find(User.class, userId));
        postVote.setVoteType(onPost);
        em.persist(postVote);
        var answerVote = new model.Forum.ForumAnswerVote();
        answerVote.setAnswer(em.find(model.Forum.ForumAnswer.class, id));
        answerVote.setUser(em.find(User.class, userId));
        answerVote.setVoteType(onAnswer);
        em.persist(answerVote);
    }

    @Test
    @TestSecurity(user = "sharedAdmin", roles = "Admin")
    void notificationSettingsGoWithTheAccount() {
        for (boolean hard : new boolean[] { false, true }) {
            run("INSERT INTO NOTIFICATION_PREFERENCE (user_id,resource_type,email_enabled,webhook_enabled,updated_at) VALUES (" + ANNA + ",'EVENT',true,false,0)",
                    "INSERT INTO NOTIFICATION_ITEM (resource_type,action_type,entity_id,idempotency_key,title,occurred_at,requires_response) VALUES ('EVENT','CREATED',1,'shared-" + hard + "','Shared item',0,false)",
                    "INSERT INTO NOTIFICATION_RECEIPT (user_id,item_id,email_requested,webhook_requested,webhook_attempts) SELECT " + ANNA + ", id, false, false, 0 FROM NOTIFICATION_ITEM WHERE idempotency_key = 'shared-" + hard + "'",
                    "INSERT INTO USER_WEBHOOK (user_id,url_encrypted,secret_encrypted,enabled,failure_count) VALUES (" + ANNA + ",'u','s',true,0)");
            deleteAnna(false, false, hard).statusCode(200);
            assertEquals(0, count("NOTIFICATION_PREFERENCE WHERE user_id = " + ANNA));
            assertEquals(0, count("NOTIFICATION_RECEIPT WHERE user_id = " + ANNA));
            assertEquals(0, count("USER_WEBHOOK WHERE user_id = " + ANNA));
            assertEquals(hard ? 0 : 1, count("\"USER\" WHERE id = " + ANNA));
        }
    }
}

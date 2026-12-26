package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Forum activity and read state, pinned/locked/moved posts, search, likes on answers, posting
 * roles, personal notifications and poll option links. Fixtures use ids 7700+ and are reset
 * before every test, so the tests do not depend on each other.
 */
@QuarkusTest
class ForumImprovementsTest {
    static final long AUTHOR = 7700, READER = 7701, MOD = 7702, OUTSIDER = 7703;
    static final long CAT = 7700, BOARD_CAT = 7701, NEWS_CAT = 7702;
    static final long TOPIC = 7700, TOPIC_B = 7701, BOARD_TOPIC = 7702, NEWS_TOPIC = 7703;
    static final long OLD_POST = 7700, NEW_POST = 7701, BOARD_POST = 7702, OTHER_POST = 7703;

    @Inject EntityManager em;

    @BeforeEach @Transactional
    void reset() {
        em.createNativeStatement("DELETE FROM FEE_ROUND WHERE fee_year = 1977").execute();
        em.createStatement("DELETE FROM NotificationReceipt r WHERE r.user.id IN (7700,7701,7702,7703)").execute();
        em.createStatement("DELETE FROM NotificationItem i WHERE i.entityId BETWEEN 7700 AND 7799 OR i.actorUserId IN (7700,7701,7702,7703)").execute();
        em.createStatement("DELETE FROM NotificationPreference p WHERE p.user.id IN (7700,7701,7702,7703)").execute();
        for (String sql : new String[] {
                "DELETE FROM FORUM_ANSWER_VOTES WHERE user_id BETWEEN 7700 AND 7799",
                "DELETE FROM FORUM_POLL_OPTION_VOTES WHERE option_id IN (SELECT id FROM FORUM_POLL_OPTIONS WHERE poll_id IN (SELECT id FROM FORUM_POLLS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 7700 AND 7799)))",
                "DELETE FROM FORUM_POLL_OPTIONS WHERE poll_id IN (SELECT id FROM FORUM_POLLS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 7700 AND 7799))",
                "DELETE FROM FORUM_POLLS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 7700 AND 7799)",
                "DELETE FROM FORUM_POST_VIEWS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 7700 AND 7799)",
                "DELETE FROM FORUM_POST_VOTES WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 7700 AND 7799)",
                "DELETE FROM FORUM_ANSWERS WHERE post_id IN (SELECT id FROM FORUM_POSTS WHERE topic_id BETWEEN 7700 AND 7799)",
                "DELETE FROM FORUM_POSTS WHERE topic_id BETWEEN 7700 AND 7799",
                "DELETE FROM FORUM_TOPIC WHERE id BETWEEN 7700 AND 7799 OR category_id BETWEEN 7700 AND 7799",
                "DELETE FROM FORUM_CATEGORY WHERE id BETWEEN 7700 AND 7799",
                "DELETE FROM \"USER\" WHERE id BETWEEN 7700 AND 7799" }) {
            em.createNativeStatement(sql).execute();
        }
        user(AUTHOR, "fiAuthor", "Mitglied");
        user(READER, "fiReader", "Mitglied");
        user(MOD, "fiMod", "Vorstand");
        user(OUTSIDER, "fiGuest", "Besucher");
        category(CAT, "FiCat", "Besucher", null, 90);
        category(BOARD_CAT, "FiBoard", "Vorstand", null, 91);
        category(NEWS_CAT, "FiNews", "Besucher", "Vorstand", 92);
        topic(TOPIC, "FiTopic", CAT);
        topic(TOPIC_B, "FiTopicB", CAT);
        topic(BOARD_TOPIC, "FiBoardTopic", BOARD_CAT);
        topic(NEWS_TOPIC, "FiNewsTopic", NEWS_CAT);
        // The old post was written first, the new one later; neither has answers yet.
        post(OLD_POST, "Zeltlager", "<p>Wer bringt den <b>Gaskocher</b> mit?</p>", 1_000, TOPIC);
        post(NEW_POST, "Kanutour", "<p>Treffpunkt am Bootshaus</p>", 2_000, TOPIC);
        post(BOARD_POST, "Kassenprüfung", "<p>Gaskocher Rechnung intern</p>", 3_000, BOARD_TOPIC);
        post(OTHER_POST, "Zeltlager", "<p>Anderes Thema, gleicher Titel</p>", 4_000, TOPIC_B);
    }

    private void user(long id, String name, String role) {
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) "
                + "VALUES (:id,:email,:name,'F','I',:role,true,0,false,false)")
                .setParameter("id", id).setParameter("email", name + "@t.l").setParameter("name", name)
                .setParameter("role", role).execute();
    }

    private void category(long id, String name, String visibility, String postRole, long position) {
        em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,post_role,user_id) "
                + "VALUES (:id,:name,0,1,:pos,:vis,:postRole,7702)")
                .setParameter("id", id).setParameter("name", name).setParameter("pos", position)
                .setParameter("vis", visibility).setParameter("postRole", postRole).execute();
    }

    private void topic(long id, String name, long categoryId) {
        em.createNativeStatement("INSERT INTO \"FORUM_TOPIC\" (id,topic,creationDate,postCount,views,user_id,category_id) "
                + "VALUES (:id,:name,0,0,0,7702,:cat)")
                .setParameter("id", id).setParameter("name", name).setParameter("cat", categoryId).execute();
    }

    /** A post written through the entity, so its search text and activity are set as in production. */
    private void post(long id, String title, String content, long created, long topicId) {
        em.createNativeStatement("INSERT INTO \"FORUM_POSTS\" (id,title,content,creationDate,last_activity_at,likes,dislikes,answerCount,views,pinned,locked,user_id,topic_id) "
                + "VALUES (:id,:title,:content,:created,:created,0,0,0,0,false,false,7700,:topic)")
                .setParameter("id", id).setParameter("title", title).setParameter("content", content)
                .setParameter("created", created).setParameter("topic", topicId).execute();
        em.createNativeStatement("UPDATE \"FORUM_POSTS\" SET search_text = :text WHERE id = :id")
                .setParameter("text", title + " " + tools.HtmlSanitizer.searchText(content)).setParameter("id", id)
                .execute();
        em.createNativeStatement("UPDATE \"FORUM_TOPIC\" SET postCount = postCount + 1 WHERE id = :topic")
                .setParameter("topic", topicId).execute();
    }

    @Transactional
    void subscribe(long userId, String resource) {
        em.createNativeStatement("INSERT INTO NOTIFICATION_PREFERENCE (user_id,resource_type,email_enabled,webhook_enabled,updated_at) "
                + "VALUES (:user,:type,true,false,0)")
                .setParameter("user", userId).setParameter("type", resource).execute();
    }

    @Transactional
    List<Object[]> notifications(String resource) {
        return em.createQuery("SELECT i.actionType, i.targetUserId, i.targetUrl, i.title FROM NotificationItem i "
                + "WHERE i.resourceType = :type AND i.entityId BETWEEN 7700 AND 7799 ORDER BY i.id", Object[].class)
                .setParameter("type", resource).getResultList();
    }

    @Transactional
    Object scalar(String sql) {
        return em.createNativeQuery(sql).getSingleResult();
    }

    @Transactional
    void execute(String sql) {
        em.createNativeStatement(sql).execute();
    }

    private static Number answer(String content) {
        return given().contentType(ContentType.JSON).queryParam("post", OLD_POST)
                .body("{\"content\":\"" + content + "\"}").put("/forum/answer")
                .then().statusCode(201).extract().as(Number.class);
    }

    // ── Activity and read state ──

    @Test @TestSecurity(user = "fiReader", roles = "Mitglied")
    void anAnswerMovesThePostUpAndMakesItUnreadAgain() {
        // Newest post first before any answer.
        given().queryParam("topic", TOPIC).get("/forum/post").then().statusCode(200)
                .body("id", is(List.of((int) NEW_POST, (int) OLD_POST)));
        given().queryParam("post", OLD_POST).post("/forum/post/view").then().statusCode(200)
                .body("previousViewedAt", nullValue());
        execute("UPDATE FORUM_POST_VIEWS SET viewed_at = 5000 WHERE post_id = 7700");
        given().queryParam("topic", TOPIC).get("/forum/post").then().statusCode(200)
                .body("find { it.id == 7700 }.viewed", is(true));

        // Another member answers later: the old post is on top and unread again.
        execute("INSERT INTO FORUM_ANSWERS (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (7700,'<p>Ich!</p>',9000,0,0,7700,7700)");
        execute("UPDATE FORUM_POSTS SET last_activity_at = 9000, answerCount = 1 WHERE id = 7700");
        given().queryParam("topic", TOPIC).get("/forum/post").then().statusCode(200)
                .body("id", is(List.of((int) OLD_POST, (int) NEW_POST)))
                .body("[0].viewed", is(false))
                .body("[0].lastActivityAt", is(9000))
                .body("[0].lastAnswerCreator", is("fiAuthor"))
                .body("[0].lastAnswerAt", is(9000));
        given().queryParam("category", CAT).get("/forum/topic").then().statusCode(200)
                .body("find { it.id == 7700 }.allViewed", is(false))
                .body("find { it.id == 7700 }.latestPost.id", is((int) OLD_POST));

        // Opening it tells the page where the reader stopped, and the first new answer can be located.
        given().queryParam("post", OLD_POST).post("/forum/post/view").then().statusCode(200)
                .body("previousViewedAt", is(5000));
        given().queryParam("post", OLD_POST).queryParam("since", 5000).get("/forum/answer/locate").then().statusCode(200)
                .body("answerId", is(7700)).body("index", is(0));
        given().queryParam("post", OLD_POST).queryParam("since", 9000).get("/forum/answer/locate").then().statusCode(204);
        given().queryParam("topic", TOPIC).get("/forum/post").then().statusCode(200)
                .body("find { it.id == 7700 }.viewed", is(true));
    }

    @Test @TestSecurity(user = "fiAuthor", roles = "Mitglied")
    void ownAnswerKeepsThePostReadForTheAuthor() {
        given().queryParam("post", OLD_POST).post("/forum/post/view").then().statusCode(200);
        Number id = answer("<p>Meine Antwort</p>");
        given().queryParam("topic", TOPIC).get("/forum/post").then().statusCode(200)
                .body("[0].id", is((int) OLD_POST))
                .body("[0].viewed", is(true))
                .body("[0].answerCount", is(1));
        given().queryParam("post", OLD_POST).queryParam("answer", id).get("/forum/answer/locate").then().statusCode(200)
                .body("index", is(0));
        // Answers of another post cannot be located through this one.
        given().queryParam("post", NEW_POST).queryParam("answer", id).get("/forum/answer/locate").then().statusCode(404);
    }

    @Test
    void hiddenPostsCannotBeLocated() {
        given().queryParam("post", BOARD_POST).queryParam("since", 0).get("/forum/answer/locate").then().statusCode(404);
    }

    // ── Pin, lock, move ──

    @Test @TestSecurity(user = "fiMod", roles = "Vorstand")
    void pinnedPostsComeFirst() {
        given().queryParam("post", OLD_POST).queryParam("pinned", true).post("/forum/post/pin").then().statusCode(200)
                .body("pinned", is(true));
        given().queryParam("topic", TOPIC).get("/forum/post").then().statusCode(200)
                .body("id", is(List.of((int) OLD_POST, (int) NEW_POST))).body("[0].pinned", is(true));
        // The topic's latest post is the most recently active one, pinned or not.
        given().queryParam("topicId", TOPIC).get("/forum/topic").then().statusCode(200)
                .body("[0].latestPost.id", is((int) NEW_POST));
        execute("UPDATE FORUM_POSTS SET last_activity_at = 99999 WHERE id = 7700");
        given().queryParam("topicId", TOPIC).get("/forum/topic").then().statusCode(200)
                .body("[0].latestPost.id", is((int) OLD_POST));
        execute("UPDATE FORUM_POSTS SET last_activity_at = 1000 WHERE id = 7700");
        given().queryParam("post", OLD_POST).queryParam("pinned", false).post("/forum/post/pin").then().statusCode(200);
        given().queryParam("topic", TOPIC).get("/forum/post").then().statusCode(200)
                .body("id", is(List.of((int) NEW_POST, (int) OLD_POST)));
    }

    @Test @TestSecurity(user = "fiAuthor", roles = "Mitglied")
    void membersCannotModerate() {
        given().queryParam("post", OLD_POST).queryParam("pinned", true).post("/forum/post/pin").then().statusCode(403);
        given().queryParam("post", OLD_POST).queryParam("locked", true).post("/forum/post/lock").then().statusCode(403);
        given().queryParam("post", OLD_POST).queryParam("topic", TOPIC_B).post("/forum/post/move").then().statusCode(403);
    }

    @Test @TestSecurity(user = "fiAuthor", roles = "Mitglied")
    void lockedPostsTakeNoAnswersFromMembers() {
        execute("UPDATE FORUM_POSTS SET locked = true WHERE id = 7700");
        given().contentType(ContentType.JSON).queryParam("post", OLD_POST).body("{\"content\":\"<p>x</p>\"}")
                .put("/forum/answer").then().statusCode(409);
        given().queryParam("post", OLD_POST).get("/forum/post").then().statusCode(200).body("[0].locked", is(true));
    }

    @Test @TestSecurity(user = "fiMod", roles = "Vorstand")
    void moderatorsStillAnswerLockedPostsAndCanUnlock() {
        given().queryParam("post", OLD_POST).queryParam("locked", true).post("/forum/post/lock").then().statusCode(200)
                .body("locked", is(true));
        answer("<p>Letztes Wort</p>");
        given().queryParam("post", OLD_POST).queryParam("locked", false).post("/forum/post/lock").then().statusCode(200)
                .body("locked", is(false));
    }

    @Test @TestSecurity(user = "fiMod", roles = "Vorstand")
    void movingAPostKeepsTitlesUniqueAndCountsInStep() {
        // TOPIC_B already has a "Zeltlager".
        given().queryParam("post", OLD_POST).queryParam("topic", TOPIC_B).post("/forum/post/move").then().statusCode(409);
        given().queryParam("post", NEW_POST).queryParam("topic", TOPIC).post("/forum/post/move").then().statusCode(400);
        given().queryParam("post", NEW_POST).queryParam("topic", 987654).post("/forum/post/move").then().statusCode(404);
        given().queryParam("post", NEW_POST).queryParam("topic", TOPIC_B).post("/forum/post/move").then().statusCode(200)
                .body("topicId", is((int) TOPIC_B));
        given().queryParam("post", NEW_POST).get("/forum/post").then().statusCode(200).body("[0].topicId", is((int) TOPIC_B));
        assertEquals(1L, ((Number) scalar("SELECT postCount FROM FORUM_TOPIC WHERE id = 7700")).longValue());
        assertEquals(2L, ((Number) scalar("SELECT postCount FROM FORUM_TOPIC WHERE id = 7701")).longValue());
    }

    // ── Search ──

    @Test
    void searchFindsWordsInTextAndAnswersButOnlyVisibleOnes() {
        execute("INSERT INTO FORUM_ANSWERS (id,content,search_text,creationDate,likes,dislikes,user_id,post_id) "
                + "VALUES (7701,'<p>Ich habe ein Paddel</p>','Ich habe ein Paddel',5000,0,0,7701,7701)");
        // "Gaskocher" is in a public post and in a Vorstand-only post; visitors see only the first.
        given().queryParam("q", "gaskocher").get("/forum/search").then().statusCode(200)
                .header("X-Total-Count", "1")
                .body("[0].postId", is((int) OLD_POST))
                .body("[0].postMatches", is(true))
                .body("[0].snippet", containsString("Gaskocher"))
                .body("[0].categoryName", is("FiCat"));
        // Words in answers find the post and name the answer; all words must match.
        given().queryParam("q", "paddel habe").get("/forum/search").then().statusCode(200)
                .body("[0].postId", is((int) NEW_POST))
                .body("[0].postMatches", is(false))
                .body("[0].answerId", is(7701))
                .body("[0].answerCreator", is("fiReader"));
        given().queryParam("q", "paddel gaskocher").get("/forum/search").then().statusCode(200).body("size()", is(0));
        // LIKE wildcards are plain characters.
        given().queryParam("q", "%%").get("/forum/search").then().statusCode(200).body("size()", is(0));
        given().queryParam("q", "a").get("/forum/search").then().statusCode(400);
    }

    @Test @TestSecurity(user = "fiMod", roles = "Vorstand")
    void searchShowsBoardPostsToTheBoard() {
        given().queryParam("q", "gaskocher").get("/forum/search").then().statusCode(200)
                .header("X-Total-Count", "2");
    }

    @Test @TestSecurity(user = "fiAuthor", roles = "Mitglied")
    void writtenPostsAreSearchableByPlainText() {
        Number postId = given().contentType(ContentType.JSON).queryParam("topic", TOPIC)
                .body("{\"title\":\"Topf &amp; Deckel\",\"content\":\"<p>Erste Zeile</p><p>zweite&nbsp;Zeile</p>\"}")
                .put("/forum/post").then().statusCode(201).extract().as(Number.class);
        // Paragraphs do not run together ("Zeilezweite").
        given().queryParam("q", "zeile zweite").get("/forum/search").then().statusCode(200)
                .body("postId", hasItem(postId.intValue()));
        given().queryParam("q", "zeilezweite").get("/forum/search").then().statusCode(200).body("size()", is(0));
        given().queryParam("q", "topf & deckel").get("/forum/search").then().statusCode(200)
                .body("postId", hasItem(postId.intValue()));
    }

    @Test @TestSecurity(user = "fiAuthor", roles = "Mitglied")
    void titlesKeepTheirCharactersThroughEdits() {
        Number postId = given().contentType(ContentType.JSON).queryParam("topic", TOPIC)
                .body("{\"title\":\"Grillen & Chillen @Team\",\"content\":\"<p>x</p>\"}")
                .put("/forum/post").then().statusCode(201).extract().as(Number.class);
        given().queryParam("post", postId).get("/forum/post").then().statusCode(200)
                .body("[0].title", is("Grillen & Chillen @Team"));
        // Saving the shown title again changes nothing (it used to become "&amp;amp;").
        given().contentType(ContentType.JSON)
                .body("{\"id\":" + postId + ",\"title\":\"Grillen & Chillen @Team\",\"content\":\"<p>x</p>\"}")
                .post("/forum/post").then().statusCode(200);
        given().queryParam("post", postId).get("/forum/post").then().statusCode(200)
                .body("[0].title", is("Grillen & Chillen @Team"));
        given().contentType(ContentType.JSON).queryParam("category", CAT).body("{\"topic\":\"Kaffee & Kuchen\"}")
                .put("/forum/topic").then().statusCode(201).body("topic", is("Kaffee & Kuchen"));
    }

    // ── Likes on answers ──

    @Test @TestSecurity(user = "fiReader", roles = "Mitglied")
    void answersCanBeLikedOncePerMember() {
        execute("INSERT INTO FORUM_ANSWERS (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (7702,'<p>a</p>',1,0,0,7700,7700)");
        given().queryParam("answer", 7702).queryParam("type", "like").post("/forum/answer/vote").then().statusCode(200)
                .body("likes", is(1)).body("myVote", is("LIKE"));
        given().queryParam("post", OLD_POST).get("/forum/answer").then().statusCode(200)
                .body("[0].likes", is(1)).body("[0].myVote", is("LIKE")).body("[0].postId", is((int) OLD_POST));
        given().queryParam("answer", 7702).queryParam("type", "dislike").post("/forum/answer/vote").then().statusCode(200)
                .body("likes", is(0)).body("dislikes", is(1)).body("myVote", is("DISLIKE"));
        given().queryParam("answer", 7702).queryParam("type", "dislike").post("/forum/answer/vote").then().statusCode(200)
                .body("dislikes", is(0)).body("myVote", nullValue());
        given().queryParam("answer", 7702).queryParam("type", "love").post("/forum/answer/vote").then().statusCode(400);
    }

    @Test @TestSecurity(user = "fiReader", roles = "Mitglied")
    void hiddenAnswersCannotBeLiked() {
        execute("INSERT INTO FORUM_ANSWERS (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (7703,'<p>b</p>',1,0,0,7702,7702)");
        given().queryParam("answer", 7703).queryParam("type", "like").post("/forum/answer/vote").then().statusCode(404);
    }

    @Test @TestSecurity(user = "fiMod", roles = "Vorstand")
    void deletingALikedAnswerRemovesItsVotes() {
        execute("INSERT INTO FORUM_ANSWERS (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (7704,'<p>c</p>',1,0,0,7700,7700)");
        execute("UPDATE FORUM_POSTS SET answerCount = 1 WHERE id = 7700");
        given().queryParam("answer", 7704).queryParam("type", "like").post("/forum/answer/vote").then().statusCode(200);
        given().contentType(ContentType.JSON).body("{\"id\":7704}").delete("/forum/answer").then().statusCode(200);
        assertEquals(0L, ((Number) scalar("SELECT COUNT(*) FROM FORUM_ANSWER_VOTES WHERE answer_id = 7704")).longValue());
        // Deleting a whole topic takes answers and their votes along.
        execute("INSERT INTO FORUM_ANSWERS (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (7705,'<p>d</p>',1,0,0,7700,7700)");
        given().queryParam("answer", 7705).queryParam("type", "like").post("/forum/answer/vote").then().statusCode(200);
        given().contentType(ContentType.JSON).body("{\"id\":7700}").delete("/forum/topic").then().statusCode(200);
        assertEquals(0L, ((Number) scalar("SELECT COUNT(*) FROM FORUM_ANSWER_VOTES WHERE answer_id = 7705")).longValue());
        assertEquals(0L, ((Number) scalar("SELECT COUNT(*) FROM FORUM_TOPIC WHERE id = 7700")).longValue());
    }

    // ── Posting role per category ──

    @Test @TestSecurity(user = "fiAuthor", roles = "Mitglied")
    void onlyThePostRoleCreatesTopicsAndPostsButEveryReaderAnswers() {
        given().queryParam("topicId", NEWS_TOPIC).get("/forum/topic").then().statusCode(200)
                .body("[0].postRole", is("Vorstand"));
        given().contentType(ContentType.JSON).queryParam("topic", NEWS_TOPIC)
                .body("{\"title\":\"Hallo\",\"content\":\"<p>x</p>\"}").put("/forum/post").then().statusCode(403);
        given().contentType(ContentType.JSON).queryParam("category", NEWS_CAT)
                .body("{\"topic\":\"Neues Thema\"}").put("/forum/topic").then().statusCode(403);
        execute("INSERT INTO FORUM_POSTS (id,title,content,creationDate,last_activity_at,likes,dislikes,answerCount,views,pinned,locked,user_id,topic_id) "
                + "VALUES (7704,'Ankündigung','<p>News</p>',1,1,0,0,0,0,false,false,7702,7703)");
        given().contentType(ContentType.JSON).queryParam("post", 7704).body("{\"content\":\"<p>Danke</p>\"}")
                .put("/forum/answer").then().statusCode(201);
    }

    @Test @TestSecurity(user = "fiMod", roles = "Vorstand")
    void boardSetsAndClearsThePostRole() {
        given().contentType(ContentType.JSON).body("{\"id\":7700,\"postRole\":\"Vorstand\"}").post("/forum/category")
                .then().statusCode(200);
        given().queryParam("categoryId", CAT).get("/forum/category").then().statusCode(200).body("[0].postRole", is("Vorstand"));
        given().contentType(ContentType.JSON).body("{\"id\":7700,\"postRole\":\"Admin\"}").post("/forum/category")
                .then().statusCode(403);
        given().contentType(ContentType.JSON).body("{\"id\":7700,\"postRole\":\"Kaiser\"}").post("/forum/category")
                .then().statusCode(400);
        given().contentType(ContentType.JSON).body("{\"id\":7700,\"postRole\":\"\"}").post("/forum/category")
                .then().statusCode(200);
        given().queryParam("categoryId", CAT).get("/forum/category").then().statusCode(200).body("[0].postRole", nullValue());
    }

    // ── Personal notifications ──

    @Test @TestSecurity(user = "fiReader", roles = "Mitglied")
    void answersNotifyTheAuthorAndMentionsTheirMember() {
        subscribe(AUTHOR, "FORUM_REPLY");
        subscribe(MOD, "FORUM_REPLY");
        Number id = answer("<p>Frag mal @fiMod, der weiß das.</p>");
        List<Object[]> items = notifications("FORUM_REPLY");
        assertEquals(2, items.size(), "one item for the author, one for the mentioned member");
        Object[] mention = items.stream().filter(i -> "MENTIONED".equals(i[0])).findFirst().orElseThrow();
        assertEquals(MOD, ((Number) mention[1]).longValue());
        assertTrue(((String) mention[2]).endsWith("/Forum/Post/7700#answer-" + id));
        assertTrue(((String) mention[3]).startsWith("fiReader hat dich in „Zeltlager“"));
        Object[] reply = items.stream().filter(i -> "ANSWERED".equals(i[0])).findFirst().orElseThrow();
        assertEquals(AUTHOR, ((Number) reply[1]).longValue());

        // Editing the answer does not notify the same members again.
        given().contentType(ContentType.JSON).body("{\"id\":" + id + ",\"content\":\"<p>Frag @fiMod oder @fiAuthor</p>\"}")
                .post("/forum/answer").then().statusCode(200);
        List<Object[]> after = notifications("FORUM_REPLY");
        assertEquals(3, after.size(), "only the newly mentioned author is added");

        // A webhook receipt exists only for members with webhooks; e-mail receipts come at the morning run.
        assertEquals(0L, ((Number) scalar("SELECT COUNT(*) FROM NOTIFICATION_RECEIPT WHERE user_id = 7701")).longValue());
    }

    @Test @TestSecurity(user = "fiAuthor", roles = "Mitglied")
    void quickEditsOfAPostAreOneUpdate() {
        given().contentType(ContentType.JSON).body("{\"id\":7700,\"title\":\"Zeltlager\",\"content\":\"<p>1</p>\"}")
                .post("/forum/post").then().statusCode(200);
        given().contentType(ContentType.JSON).body("{\"id\":7700,\"title\":\"Zeltlager\",\"content\":\"<p>2</p>\"}")
                .post("/forum/post").then().statusCode(200);
        long updates = notifications("FORUM").stream().filter(i -> "UPDATED".equals(i[0])).count();
        assertEquals(1, updates);
    }

    // ── Deleting a topic keeps fee years consistent ──

    @Test @TestSecurity(user = "fiMod", roles = "Vorstand")
    void deletingATopicUnlinksFeeYearsOfItsPosts() {
        execute("INSERT INTO FEE_ROUND (fee_year,amount,forum_post_id,created_by_name,created_at) VALUES (1977,30,7703,'t',0)");
        given().contentType(ContentType.JSON).body("{\"id\":7701}").delete("/forum/topic").then().statusCode(200);
        assertNull(scalar("SELECT forum_post_id FROM FEE_ROUND WHERE fee_year = 1977"));
        assertEquals(0L, ((Number) scalar("SELECT COUNT(*) FROM FORUM_POSTS WHERE id = 7703")).longValue());
    }

    // ── Poll option links ──

    @Test @TestSecurity(user = "fiAuthor", roles = "Mitglied")
    void pollOptionsCarryTheirOwnLinks() {
        int pollId = given().contentType(ContentType.JSON).queryParam("post", OLD_POST)
                .body("{\"question\":\"Welches Zelt?\",\"options\":[{\"optionText\":\"Kuppel\",\"link\":\" https://example.org/kuppel \"},"
                        + "{\"optionText\":\"Tunnel\",\"link\":\"\"}]}")
                .post("/forum/poll/create").then().statusCode(201)
                .body("options[0].link", is("https://example.org/kuppel"))
                .body("options[1].link", nullValue())
                .extract().path("id");
        given().contentType(ContentType.JSON).queryParam("post", OLD_POST)
                .body("{\"question\":\"x\",\"options\":[{\"optionText\":\"a\",\"link\":\"javascript:alert(1)\"},{\"optionText\":\"b\"}]}")
                .post("/forum/poll/create").then().statusCode(400);
        int optionId = given().queryParam("post", OLD_POST).get("/forum/post").then().statusCode(200)
                .extract().path("[0].polls[0].options[0].id");
        given().contentType(ContentType.JSON).queryParam("poll", pollId)
                .body("{\"question\":\"Welches Zelt?\",\"options\":[{\"id\":" + optionId + ",\"optionText\":\"Kuppel\",\"link\":\"https://example.org/neu\"}]}")
                .post("/forum/poll/update").then().statusCode(200)
                .body("options[0].link", is("https://example.org/neu"));
    }

    // ── Mention suggestions ──

    @Test @TestSecurity(user = "fiReader", roles = "Mitglied")
    void mentionSuggestionsListTeamMembersOnly() {
        given().queryParam("q", "fi").get("/forum/mentions").then().statusCode(200)
                .body("userName", hasItems("fiAuthor", "fiMod", "fiReader"))
                .body("userName", not(hasItem("fiGuest")));
    }

    @Test
    void mentionSuggestionsNeedASignIn() {
        given().queryParam("q", "fi").get("/forum/mentions").then().statusCode(401);
    }

    // ── Rejected requests ──

    @Test @TestSecurity(user = "fiMod", roles = "Vorstand")
    void writesWithoutAnIdAreRejectedWithAReason() {
        given().contentType(ContentType.JSON).body("{\"title\":\"x\",\"content\":\"<p>x</p>\"}")
                .post("/forum/post").then().statusCode(400).body("message", is("Es muss ein Post angegeben werden"));
        given().contentType(ContentType.JSON).body("{}").delete("/forum/post").then().statusCode(400).body("message", is("Es muss ein Post angegeben werden"));
        given().contentType(ContentType.JSON).body("{\"topic\":\"Neu\"}")
                .post("/forum/topic").then().statusCode(400).body("message", is("Es muss ein Thema angegeben werden"));
        given().contentType(ContentType.JSON).body("{}").delete("/forum/topic").then().statusCode(400).body("message", is("Es muss ein Thema angegeben werden"));
        given().contentType(ContentType.JSON).body("{\"category\":\"Neu\",\"visibility\":\"Besucher\"}")
                .post("/forum/category").then().statusCode(400).body("message", is("Es muss eine Kategorie angegeben werden"));
        given().contentType(ContentType.JSON).body("{}").delete("/forum/category").then().statusCode(400).body("message", is("Es muss eine Kategorie angegeben werden"));
    }

    @Test @TestSecurity(user = "fiMod", roles = "Vorstand")
    void aTopicCannotBeRenamedBeyondTheAllowedLength() {
        given().contentType(ContentType.JSON)
                .body("{\"id\":" + TOPIC + ",\"topic\":\"" + "x".repeat(36) + "\"}")
                .post("/forum/topic").then().statusCode(400)
                .body("message", is("Der Name des Themas muss 3 bis 35 Zeichen lang sein."));
        org.junit.jupiter.api.Assertions.assertEquals("FiTopic",
                scalar("SELECT topic FROM \"FORUM_TOPIC\" WHERE id = " + TOPIC));
    }

    @Test @TestSecurity(user = "fiAuthor", roles = "Mitglied")
    void aPollWithoutOptionsIsRejectedAndKeepsItsOptions() {
        given().contentType(ContentType.JSON).queryParam("post", OLD_POST)
                .body("{\"question\":\"Welches Zelt?\",\"options\":null}")
                .post("/forum/poll/create").then().statusCode(400).body("message", is("Die Optionen fehlen."));
        int pollId = given().contentType(ContentType.JSON).queryParam("post", OLD_POST)
                .body("{\"question\":\"Welches Zelt?\",\"options\":[{\"optionText\":\"Kuppel\"},{\"optionText\":\"Tunnel\"}]}")
                .post("/forum/poll/create").then().statusCode(201).extract().path("id");
        for (String body : new String[] { "{\"question\":\"Neu?\"}", "{\"question\":\"Neu?\",\"options\":null}" }) {
            given().contentType(ContentType.JSON).queryParam("poll", pollId).body(body)
                    .post("/forum/poll/update").then().statusCode(400).body("message", is("Die Optionen fehlen."));
        }
        given().queryParam("post", OLD_POST).get("/forum/post").then().statusCode(200)
                .body("[0].polls[0].question", is("Welches Zelt?"))
                .body("[0].polls[0].options.size()", is(2));
    }
}

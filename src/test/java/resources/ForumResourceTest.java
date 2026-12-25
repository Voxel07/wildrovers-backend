package resources;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
class ForumResourceTest {
    @Inject EntityManager em;

    /**
     * Own accounts and content (ids 410+), inserted once per test database.
     */
    @BeforeEach @Transactional
    void setupStatusFixtures() {
        Number existing = (Number) em.createNativeQuery("SELECT COUNT(*) FROM \"FORUM_POSTS\" WHERE id = 410").getSingleResult();
        if (existing.intValue() > 0) return;
        em.createNativeStatement("DELETE FROM \"USER\" WHERE id IN (410,411,412)").execute();
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES (410,'forum-owner@t.l','forumOwner','test1234','Forum','Owner','Mitglied',true,0,true,false)").execute();
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES (411,'forum-other@t.l','forumOther','test1234','Forum','Other','Mitglied',true,0,false,false)").execute();
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES (412,'forum-blocked@t.l','forumBlocked','test1234','Forum','Blocked','Mitglied',true,0,false,true)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (410,'StatusCat',0,1,99,'Besucher',410)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_TOPIC\" (id,topic,creationDate,postCount,views,user_id,category_id) VALUES (410,'StatusTopic',0,1,0,410,410)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_POSTS\" (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES (410,'StatusPost','<p>C</p>',0,0,0,1,410,410)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_ANSWERS\" (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (410,'<p>A</p>',0,0,0,410,410)").execute();
        // Answers inserted out of creation order: the API must return 410, 412, 411.
        em.createNativeStatement("INSERT INTO \"FORUM_ANSWERS\" (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (411,'<p>late</p>',20,0,0,410,410)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_ANSWERS\" (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (412,'<p>early</p>',10,0,0,410,410)").execute();
        // Moderator, a Vorstand-only category and a second public category for the topic-name tests.
        em.createNativeStatement("DELETE FROM \"USER\" WHERE id = 416").execute();
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES (416,'forum-mod@t.l','forumMod','test1234','Forum','Mod','Vorstand',true,0,true,false)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (413,'BoardCat',0,1,98,'Vorstand',410)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_TOPIC\" (id,topic,creationDate,postCount,views,user_id,category_id) VALUES (413,'BoardTopic',0,1,0,410,413)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_POSTS\" (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES (413,'BoardPost','<p>secret</p>',0,0,0,0,410,413)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (414,'SecondCat',0,0,97,'Besucher',410)").execute();
    }

    // ── Pagination and visibility in the query (2.2) ──
    @Test void pagedPostListCarriesTotal() {
        given().queryParam("topic",410).queryParam("size",1).get("/forum/post").then().statusCode(200)
                .header("X-Total-Count", "1").body("size()", is(1));
    }
    @Test void hiddenCategoryIsNotListedForVisitors() {
        given().queryParam("post",413).get("/forum/post").then().statusCode(200)
                .header("X-Total-Count", "0").body("size()", is(0));
        given().queryParam("topicId",413).get("/forum/topic").then().statusCode(200).body("size()", is(0));
    }
    @Test @TestSecurity(user="forumMod",roles={"Vorstand"})
    void hiddenCategoryIsListedForItsRole() {
        given().queryParam("post",413).get("/forum/post").then().statusCode(200).body("[0].id", is(413));
    }

    // ── Answer order (2.3) ──
    @Test void answersAreOrderedByCreation() {
        given().queryParam("post",410).get("/forum/answer").then().statusCode(200)
                .body("id", is(java.util.List.of(410, 412, 411)));
    }

    // ── Topic names per category and topic count (2.4, 2.7) ──
    @Test @TestSecurity(user="forumOwner",roles={"Mitglied"})
    void topicNamesAreUniquePerCategory() {
        given().contentType(ContentType.JSON).queryParam("category",410).body("{\"topic\":\"StatusTopic\"}")
                .put("/forum/topic").then().statusCode(409);
        given().contentType(ContentType.JSON).queryParam("category",414).body("{\"topic\":\"StatusTopic\"}")
                .put("/forum/topic").then().statusCode(201);
        // The count is updated in the database and the category cache is invalidated.
        given().queryParam("categoryId",414).get("/forum/category").then().statusCode(200)
                .body("[0].topicCount", is(1));
    }

    // ── View counter (2.5) and votes (2.6) ──
    @Test @TestSecurity(user="forumOther",roles={"Mitglied"})
    void everyOpeningCountsAsAViewAndTheReadMarkerStaysOnePerUser() {
        int before = views("FORUM_POSTS");
        int topicBefore = views("FORUM_TOPIC");
        given().queryParam("post",410).get("/forum/post").then().statusCode(200).body("[0].viewed", is(false));
        given().queryParam("post",410).post("/forum/post/view").then().statusCode(200)
                .body("previousViewedAt", nullValue());
        given().queryParam("post",410).post("/forum/post/view").then().statusCode(200)
                .body("previousViewedAt", notNullValue());
        given().queryParam("post",410).get("/forum/post").then().statusCode(200)
                .body("[0].views", is(before + 2)).body("[0].viewed", is(true));
        assertEquals(topicBefore + 2, views("FORUM_TOPIC"));
        assertEquals(1, readMarkers(411));
    }
    @Test
    void visitorsCountAsViewsWithoutAReadMarker() {
        int before = views("FORUM_POSTS");
        int topicBefore = views("FORUM_TOPIC");
        long markers = readMarkers(null);
        given().queryParam("post",410).post("/forum/post/view/visitor").then().statusCode(204);
        given().queryParam("post",410).post("/forum/post/view/visitor").then().statusCode(204);
        assertEquals(before + 2, views("FORUM_POSTS"));
        assertEquals(topicBefore + 2, views("FORUM_TOPIC"));
        assertEquals(markers, readMarkers(null));
        given().post("/forum/post/view/visitor").then().statusCode(400);
        given().queryParam("post",413).post("/forum/post/view/visitor").then().statusCode(404);
        // An expired session must get 401 here, so that the frontend renews it and repeats the request.
        given().queryParam("post",410).post("/forum/post/view").then().statusCode(401);
    }

    /** Views of the post or the topic 410. */
    private int views(String table) {
        return QuarkusTransaction.requiringNew().call(() -> ((Number) em
                .createNativeQuery("SELECT COALESCE(views, 0) FROM \"" + table + "\" WHERE id = 410").getSingleResult()).intValue());
    }

    /** Read markers of post 410, of one user or (null) of all. */
    private long readMarkers(Integer userId) {
        return QuarkusTransaction.requiringNew().call(() -> ((Number) em
                .createNativeQuery("SELECT COUNT(*) FROM \"FORUM_POST_VIEWS\" WHERE post_id = 410"
                        + (userId != null ? " AND user_id = " + userId : "")).getSingleResult()).longValue());
    }
    @Test @TestSecurity(user="forumOther",roles={"Mitglied"})
    void viewOfHiddenPostIs404() {
        given().queryParam("post",413).post("/forum/post/view").then().statusCode(404);
    }
    @Test @TestSecurity(user="forumOther",roles={"Mitglied"})
    void secondIdenticalVoteRemovesIt() {
        given().queryParam("post",410).get("/forum/post").then().statusCode(200).body("[0].myVote", nullValue());
        given().contentType(ContentType.JSON).queryParam("post",410).queryParam("type","like").post("/forum/post/vote").then().statusCode(200)
                .body("likes", is(1)).body("myVote", is("LIKE"));
        // The single-post request carries the reader's own vote.
        given().queryParam("post",410).get("/forum/post").then().statusCode(200).body("[0].myVote", is("LIKE"));
        // The other type switches the vote.
        given().contentType(ContentType.JSON).queryParam("post",410).queryParam("type","dislike").post("/forum/post/vote").then().statusCode(200)
                .body("likes", is(0)).body("dislikes", is(1)).body("myVote", is("DISLIKE"));
        // The same type again removes it.
        given().contentType(ContentType.JSON).queryParam("post",410).queryParam("type","dislike").post("/forum/post/vote").then().statusCode(200)
                .body("likes", is(0)).body("dislikes", is(0)).body("myVote", nullValue());
        given().queryParam("post",410).get("/forum/post").then().statusCode(200).body("[0].myVote", nullValue());
    }
    @Test void anonymousPostHasNoVote() {
        given().queryParam("post",410).get("/forum/post").then().statusCode(200).body("[0].myVote", nullValue());
    }

    // ── Moderation (section 1) ──
    @Test @TestSecurity(user="forumMod",roles={"Vorstand"})
    void vorstandMayEditForeignPosts() {
        given().contentType(ContentType.JSON).body("{\"id\":410,\"title\":\"StatusPost\",\"content\":\"<p>C</p>\"}")
                .post("/forum/post").then().statusCode(200);
    }

    // ── Status codes ──
    @Test @TestSecurity(user="forumOther",roles={"Mitglied"})
    void updateForeignPostIsForbiddenWithoutAccountHeader() {
        given().contentType(ContentType.JSON).body("{\"id\":410,\"title\":\"Hijack\",\"content\":\"<p>x</p>\"}").post("/forum/post")
                .then().statusCode(403).header("X-Account-Status", nullValue());
    }
    @Test @TestSecurity(user="forumOther",roles={"Mitglied"})
    void deleteForeignAnswerIsForbidden() {
        given().contentType(ContentType.JSON).body("{\"id\":410}").delete("/forum/answer").then().statusCode(403);
    }
    @Test @TestSecurity(user="forumOther",roles={"Mitglied"})
    void updateMissingPostIs404() {
        given().contentType(ContentType.JSON).body("{\"id\":987654,\"title\":\"x\",\"content\":\"<p>x</p>\"}").post("/forum/post").then().statusCode(404);
    }
    @Test @TestSecurity(user="forumBlocked",roles={"Mitglied"})
    void blockedAccountGetsAccountHeader() {
        given().contentType(ContentType.JSON).queryParam("post",410).body("{\"content\":\"<p>x</p>\"}").put("/forum/answer")
                .then().statusCode(403).header("X-Account-Status", "denied");
    }

    // ── Topic summaries ──
    @Test void topicListCarriesLatestPost() {
        // Visitors have no read state: nothing is highlighted as unread for them.
        given().queryParam("category",410).get("/forum/topic").then().statusCode(200)
                .body("find { it.id == 410 }.latestPost.id", is(410))
                .body("find { it.id == 410 }.allViewed", is(true));
    }
    // forumMod never opens post 410 (forumOther does, in another test, in any order).
    @Test @TestSecurity(user="forumMod",roles={"Vorstand"})
    void unreadTopicIsMarkedForMembers() {
        given().queryParam("category",410).get("/forum/topic").then().statusCode(200)
                .body("find { it.id == 410 }.allViewed", is(false));
    }
    @Test void listsCarryCreatorIds() {
        given().queryParam("categoryId",410).get("/forum/category").then().statusCode(200).body("[0].creatorId", is(410));
        given().queryParam("topicId",410).get("/forum/topic").then().statusCode(200).body("[0].creatorId", is(410));
        given().queryParam("post",410).get("/forum/post").then().statusCode(200).body("[0].creatorId", is(410));
        given().queryParam("post",410).get("/forum/answer").then().statusCode(200).body("[0].creatorId", is(410));
    }

    // ── Reads ──
    @Test void getCategories() {
        given().get("/forum/category").then().statusCode(200).body("find { it.id == 410 }.category", is("StatusCat"));
    }
    @Test void getCategoryByName() {
        given().queryParam("category","StatusCat").get("/forum/category").then().statusCode(200).body("[0].id", is(410));
    }
    @Test void getAnswerById() {
        given().queryParam("answer",410).get("/forum/answer").then().statusCode(200).body("[0].id", is(410));
    }

    // ── Bad input is 400, a missing session 401 ──
    @Test @TestSecurity(user="forumOwner",roles={"Mitglied"})
    void missingBodyIsBadRequestNotUnauthorized() {
        given().contentType(ContentType.JSON).queryParam("category",410).body("{}").put("/forum/topic").then().statusCode(400);
        given().contentType(ContentType.JSON).queryParam("post",410).post("/forum/post/vote").then().statusCode(400);
    }
    @Test void writesWithoutSessionAreUnauthorized() {
        given().contentType(ContentType.JSON).body("{\"category\":\"x\"}").put("/forum/category").then().statusCode(401);
        given().contentType(ContentType.JSON).queryParam("post",410).queryParam("type","like").post("/forum/post/vote").then().statusCode(401);
    }

    // ── Writes by owner and others ──
    @Test @TestSecurity(user="forumOwner",roles={"Mitglied"})
    void ownerUpdatesOwnContent() {
        given().contentType(ContentType.JSON).body("{\"id\":410,\"title\":\"StatusPost\",\"content\":\"<p>C2</p>\"}")
                .post("/forum/post").then().statusCode(200);
        given().contentType(ContentType.JSON).body("{\"id\":410,\"content\":\"<p>A2</p>\"}")
                .post("/forum/answer").then().statusCode(200);
        given().contentType(ContentType.JSON).body("{\"id\":410,\"topic\":\"StatusTopic\"}")
                .post("/forum/topic").then().statusCode(200);
    }
    @Test @TestSecurity(user="forumOther",roles={"Mitglied"})
    void othersCannotChangeForeignContent() {
        given().contentType(ContentType.JSON).body("{\"id\":410,\"content\":\"<p>x</p>\"}").post("/forum/answer").then().statusCode(403);
        given().contentType(ContentType.JSON).body("{\"id\":410,\"topic\":\"Hijack\"}").post("/forum/topic").then().statusCode(403);
        given().contentType(ContentType.JSON).body("{\"id\":410,\"category\":\"Hijack\",\"visibility\":\"Besucher\"}")
                .post("/forum/category").then().statusCode(403);
    }
    @Test @TestSecurity(user="forumOwner",roles={"Mitglied"})
    void ownerAddsPostAndAnswer() {
        Number postId = given().contentType(ContentType.JSON).queryParam("topic",410)
                .body("{\"title\":\"NewPost\",\"content\":\"<p>NP</p>\"}").put("/forum/post")
                .then().statusCode(201).extract().as(Number.class);
        given().contentType(ContentType.JSON).queryParam("post",postId)
                .body("{\"content\":\"<p>NA</p>\"}").put("/forum/answer").then().statusCode(201);
        given().contentType(ContentType.JSON).body("{\"id\":" + postId + "}").delete("/forum/post").then().statusCode(200);
    }

    // ── Polls ──
    @Test @TestSecurity(user="forumOwner",roles={"Mitglied"})
    void ownerCreatesVotesAndDeletesPoll() {
        Number pollId = given().contentType(ContentType.JSON).queryParam("post",410)
                .body("{\"question\":\"Q?\",\"options\":[{\"optionText\":\"A\"},{\"optionText\":\"B\"}]}")
                .post("/forum/poll/create").then().statusCode(201).extract().path("id");
        given().queryParam("poll",pollId).get("/forum/poll/myVotes").then().statusCode(200).body("size()", is(0));
        given().queryParam("poll",pollId).delete("/forum/poll/delete").then().statusCode(200);
        given().queryParam("poll",pollId).delete("/forum/poll/delete").then().statusCode(404);
    }
    @Test @TestSecurity(user="forumOther",roles={"Mitglied"})
    void othersCannotDeleteAPoll() {
        insertPoll(415);
        given().queryParam("poll",415).delete("/forum/poll/delete").then().statusCode(403);
    }

    void insertPoll(long id) {
        QuarkusTransaction.requiringNew().run(() -> {
        em.createNativeStatement("DELETE FROM FORUM_POLL_OPTIONS WHERE poll_id = :id").setParameter("id", id).execute();
        em.createNativeStatement("DELETE FROM FORUM_POLLS WHERE id = :id").setParameter("id", id).execute();
        em.createNativeStatement("INSERT INTO FORUM_POLLS (id,question,post_id,allow_multiple,anonymous,creator_id) VALUES (:id,'Q?',410,false,false,410)")
                .setParameter("id", id).execute();
        em.createNativeStatement("INSERT INTO FORUM_POLL_OPTIONS (id,option_text,votes,poll_id) VALUES (:id,'A',0,:id)")
                .setParameter("id", id).execute();
        });
    }

    // ── Search ──
    @Test void searchSaysWhetherItWasCapped() {
        given().queryParam("q","StatusPost").get("/forum/search").then().statusCode(200)
                .header("X-Search-Capped", "false");
    }

    // ── Images ──
    @Test void img404() { given().get("/forum/img/99999/full/x.jpg").then().statusCode(404); }
    @Test void imgBadVariant() { given().get("/forum/img/1/invalid/x.jpg").then().statusCode(400); }
    @Test void imgTraversal() { given().get("/forum/img/1/full/../etc/passwd").then().statusCode(anyOf(is(400), is(404))); }
}

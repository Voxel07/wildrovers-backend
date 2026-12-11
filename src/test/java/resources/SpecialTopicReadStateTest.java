package resources;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.FeeRound;
import model.Forum.ForumTopic;
import orm.Forum.ForumPostOrm;
import orm.Forum.ForumTopicOrm;

/**
 * The Teamkasse and the Mitgliedsbeiträge posts change without new posts; readers who have not
 * seen a change get them shown as unread, and Teamkasse bookings reach the forum news.
 */
@QuarkusTest
class SpecialTopicReadStateTest {
    private static final long BOARD = 780;
    private static final long MEMBER = 781;
    private static final long CATEGORY = 780;

    @Inject EntityManager em;
    @Inject ForumTopicOrm topics;
    @Inject ForumPostOrm posts;

    @BeforeEach
    @Transactional
    void setup() {
        if (em.find(model.User.class, BOARD) == null) {
            addUser(BOARD, "readBoard", "Vorstand");
            addUser(MEMBER, "readMember", "Mitglied");
        }
        if (em.find(model.Forum.ForumCategory.class, CATEGORY) == null) {
            em.createNativeQuery("""
                    INSERT INTO "FORUM_CATEGORY" (id,category,creationDate,topicCount,position,visibility,user_id)
                    VALUES (780,'Lesestand',0,0,78,'Besucher',780)
                    """).executeUpdate();
        }
        // Each special topic exists once; another test class may have created it already.
        if (topics.findSpecialTopic(ForumTopic.TREASURY) == null) {
            em.createNativeQuery("""
                    INSERT INTO "FORUM_TOPIC" (id,topic,creationDate,postCount,views,user_id,category_id,special_type)
                    VALUES (780,'Teamkasse',0,0,0,780,780,'TREASURY')
                    """).executeUpdate();
        }
        if (topics.findSpecialTopic(ForumTopic.FEES) == null) {
            em.createNativeQuery("""
                    INSERT INTO "FORUM_TOPIC" (id,topic,creationDate,postCount,views,user_id,category_id,special_type)
                    VALUES (781,'Mitgliedsbeiträge',0,0,0,780,780,'FEES')
                    """).executeUpdate();
        }
    }

    private void addUser(long id, String name, String role) {
        em.createNativeQuery("""
                INSERT INTO "USER"
                (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked)
                VALUES (:id,:email,:name,'test1234','Read','Test',:role,true,0,false,false)
                """).setParameter("id", id).setParameter("email", name + "@t.l")
                .setParameter("name", name).setParameter("role", role).executeUpdate();
    }

    @Transactional
    Long treasuryTopicId() {
        return topics.findSpecialTopic(ForumTopic.TREASURY).getId();
    }

    /** The read state the topic list shows to {@code userId}. */
    @Transactional
    boolean topicRead(Long topicId, long userId) {
        ForumTopic topic = em.find(ForumTopic.class, topicId);
        em.refresh(topic);
        topics.attachSummaries(List.of(topic), userId);
        return Boolean.TRUE.equals(topic.getAllViewed());
    }

    @Transactional
    boolean postRead(Long postId, long userId) {
        return posts.getViewedPostIds(List.of(postId), userId).contains(postId);
    }

    @Transactional
    long postViews(Long postId) {
        return em.createQuery("SELECT p.views FROM ForumPost p WHERE p.id = :id", Long.class)
                .setParameter("id", postId).getSingleResult();
    }

    @Transactional
    long notifications(String action, long entityId) {
        return em.createQuery("SELECT COUNT(i) FROM NotificationItem i WHERE i.resourceType = 'FORUM' "
                + "AND i.actionType = :action AND i.entityId = :id", Long.class)
                .setParameter("action", action).setParameter("id", entityId).getSingleResult();
    }

    @Transactional
    FeeRound round(int year) {
        return em.createQuery("SELECT r FROM FeeRound r WHERE r.feeYear = :year", FeeRound.class)
                .setParameter("year", year).getResultStream().findFirst().orElse(null);
    }

    @Test
    @TestSecurity(user = "readBoard", roles = "Vorstand")
    void aBookingIsUnreadForOthersUntilTheyOpenTheTeamkasse() throws InterruptedException {
        Long topicId = treasuryTopicId();
        topics.recordTopicView(topicId, MEMBER);
        assertTrue(topicRead(topicId, MEMBER));
        Thread.sleep(5);

        Number id = given().contentType(ContentType.JSON)
                .body(Map.of("direction", "OUT", "account", "BANK", "amount", 12.5,
                        "date", LocalDate.now().toString(), "category", "EXPENSE",
                        "description", "Lesestand-Test", "partyName", "Baumarkt"))
                .post("/treasury").then().statusCode(201).extract().path("id");

        assertFalse(topicRead(topicId, MEMBER), "the member has not seen the new booking");
        assertTrue(topicRead(topicId, BOARD), "whoever booked it has seen it");
        assertEquals(1, notifications("TREASURY_CREATED", id.longValue()), "the booking is forum news");

        Thread.sleep(5);
        topics.recordTopicView(topicId, MEMBER);
        assertTrue(topicRead(topicId, MEMBER));

        given().post("/treasury/seen").then().statusCode(204);
        given().delete("/treasury/" + id).then().statusCode(204);
        assertEquals(1, notifications("TREASURY_DELETED", id.longValue()));
    }

    @Test
    @TestSecurity(user = "readBoard", roles = "Vorstand")
    void aChangedFeeListMakesTheYearsPostUnreadAgain() throws InterruptedException {
        int year = LocalDate.now().getYear() + 2;
        FeeRound round = round(year);
        Long roundId;
        Long postId;
        if (round == null) {
            roundId = ((Number) given().contentType(ContentType.JSON).body(Map.of("year", year, "amount", 40))
                    .post("/fees/rounds").then().statusCode(201).extract().path("id")).longValue();
            postId = round(year).getForumPostId();
        } else {
            roundId = round.getId();
            postId = round.getForumPostId();
        }

        posts.recordPostView(postId, MEMBER);
        assertTrue(postRead(postId, MEMBER));
        Thread.sleep(5);

        given().contentType(ContentType.JSON).body(Map.of("amount", 45))
                .put("/fees/rounds/" + roundId).then().statusCode(200);

        assertFalse(postRead(postId, MEMBER), "the member has not seen the changed list");
        assertTrue(postRead(postId, BOARD), "whoever changed it has seen it");

        long views = postViews(postId);
        posts.recordPostView(postId, MEMBER);
        assertTrue(postRead(postId, MEMBER));
        assertEquals(views, postViews(postId), "reading it again renews the marker without counting a new view");
    }
}

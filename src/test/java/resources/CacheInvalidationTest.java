package resources;

import helper.AccountSnapshotCache;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import orm.UserOrm;
import orm.EventOrm;
import orm.GalleryOrm;
import orm.Forum.ForumCategoryOrm;
import model.Event;
import model.Gallery;
import model.User;
import model.Forum.ForumCategory;


import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Scalar caches remain invalidated on writes. Entity reads must be fresh on each request.
 */
@QuarkusTest
public class CacheInvalidationTest {

    @Inject
    EntityManager em;

    @Inject
    UserOrm userOrm;

    @Inject
    EventOrm eventOrm;

    @Inject
    GalleryOrm galleryOrm;

    @Inject
    ForumCategoryOrm forumCategoryOrm;

    @Inject
    TestDbHelper dbHelper;

    @Inject
    AccountSnapshotCache accountSnapshots;

    @org.junit.jupiter.api.AfterEach
    @Transactional
    void cleanup() {
        // Leave no rows that reference the test users; later test classes delete all users.
        em.createNativeStatement("DELETE FROM \"EVENT\"").execute();
        em.createNativeStatement("DELETE FROM \"GALLERY\"").execute();
    }

    @BeforeEach
    @Transactional
    void setup() {
        ForumTestData.clear(em);
        // Clean up to ensure test isolation
        em.createNativeStatement("DELETE FROM \"SECRET\"").execute();
        em.createNativeStatement("DELETE FROM \"EVENT\"").execute();
        em.createNativeStatement("DELETE FROM \"GALLERY\"").execute();
        em.createNativeStatement("DELETE FROM \"USER\"").execute();
        em.flush();

        // Insert test users
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES (100,'besucher@test.local','testBesucher','Besucher','Test','Besucher',true,0,false,false),(104,'admin@test.local','testAdmin','Admin','Test','Admin',true,0,true,false)").execute();
        em.createNativeStatement("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,user_id) VALUES (100,'test1234',true,'v-b',100),(104,'test1234',true,'v-a',104)").execute();

        // Insert Category
        em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (100,'TestCat',0,0,0,'Besucher',104)").execute();

        // Insert Event (column: creator_id, event_date)
        em.createNativeStatement("INSERT INTO \"EVENT\" (id,title,description,location,event_date,creator_id) VALUES (100,'TestEvent','Desc','Location',TIMESTAMPADD(DAY, 2, CURRENT_TIMESTAMP),104)").execute();

        // Insert Gallery (column: creator_id, gallery_date)
        em.createNativeStatement("INSERT INTO \"GALLERY\" (id,title,location,url,gallery_date,creator_id) VALUES (100,'TestGallery','Location','http://url.com','2026-06-20',104)").execute();

        em.flush();
    }

    // ── Account snapshots ──

    /** A request between the role change and its commit still reads the old role; it must not stay cached. */
    @Test
    void testRoleReadBeforeCommitIsForgotten() {
        accountSnapshots.invalidateAll();
        QuarkusTransaction.requiringNew().run(() -> {
            em.find(User.class, 104L).setRole("Besucher");
            accountSnapshots.invalidate(104L);
            em.flush();
            assertEquals("Admin", cachedRole(104L));
        });
        assertEquals("Besucher", cachedRole(104L));
    }

    /** Read in a transaction of its own, like another request. */
    private String cachedRole(Long id) {
        return QuarkusTransaction.requiringNew().call(() -> accountSnapshots.get(id).role());
    }

    // ── Team Members cache ──

    @Test
    void testTeamMembersCacheAndInvalidation() {
        // 1. Initial fetch to populate cache (unauthenticated → names stripped)
        given()
            .get("/user/members")
            .then()
            .statusCode(200)
            .body("userName", hasItem("testAdmin"));

        // 2. Perform direct DB update bypassing JPA lifecycle and cache invalidations
        dbHelper.updateUserNameDirectly(104L, "renamedAdmin");

        // 3. Fetch again. The cache TTL is 5m, so it should still return the cached data
        given()
            .get("/user/members")
            .then()
            .statusCode(200)
            .body("userName", hasItem("testAdmin"));

        // 4. Trigger cache invalidation
        dbHelper.invalidateTeamMembersCache(userOrm, 104L);

        // 5. Fetch again. Cache invalidated, so the new name shows
        given()
            .get("/user/members")
            .then()
            .statusCode(200)
            .body("userName", hasItem("renamedAdmin"));
    }

    // ── Events cache ──

    /** The year of the seeded event, two days from now. */
    private static int eventYear() {
        return java.time.LocalDate.now().plusDays(2).getYear();
    }


    @Test
    void testEventsCacheAndInvalidation() {
        // 1. Initial fetch to populate cache
        given()
            .queryParam("year", eventYear()).get("/event")
            .then()
            .statusCode(200)
            .body("title", hasItem("TestEvent"))
            .body("title", not(hasItem("EventModifiedDirectly")));

        // 2. Update DB directly
        dbHelper.updateEventTitleDirectly(100L, "EventModifiedDirectly");

        // 3. Entity reads bypass shared caches and observe the committed update.
        given()
            .queryParam("year", eventYear()).get("/event")
            .then()
            .statusCode(200)
            .body("title", hasItem("EventModifiedDirectly"))
            .body("title", not(hasItem("TestEvent")));

        // 4. Invalidate cache
        dbHelper.invalidateEventsCache(eventOrm, 100L);

        // 5. Fetch again (should be updated)
        given()
            .queryParam("year", eventYear()).get("/event")
            .then()
            .statusCode(200)
            .body("title", hasItem("EventModifiedDirectly"))
            .body("title", not(hasItem("TestEvent")));
    }

    // ── Galleries cache ──

    @Test
    void testGalleriesCacheAndInvalidation() {
        // 1. Initial fetch to populate cache
        given()
            .get("/gallery")
            .then()
            .statusCode(200)
            .body("title", hasItem("TestGallery"))
            .body("title", not(hasItem("GalleryModifiedDirectly")));

        // 2. Update DB directly
        dbHelper.updateGalleryTitleDirectly(100L, "GalleryModifiedDirectly");

        // 3. Entity reads observe the committed update.
        given()
            .get("/gallery")
            .then()
            .statusCode(200)
            .body("title", hasItem("GalleryModifiedDirectly"))
            .body("title", not(hasItem("TestGallery")));

        // 4. Invalidate cache
        dbHelper.invalidateGalleriesCache(galleryOrm, 100L);

        // 5. Fetch again (updated)
        given()
            .get("/gallery")
            .then()
            .statusCode(200)
            .body("title", hasItem("GalleryModifiedDirectly"))
            .body("title", not(hasItem("TestGallery")));
    }

    // ── Forum Categories cache ──

    @Test
    void testForumCategoriesCacheAndInvalidation() {
        // 1. Initial fetch to populate cache
        given()
            .get("/forum/category")
            .then()
            .statusCode(200)
            .body("category", hasItem("TestCat"))
            .body("category", not(hasItem("CategoryModifiedDirectly")));

        // 2. Update DB directly
        dbHelper.updateCategoryNameDirectly(100L, "CategoryModifiedDirectly");

        // 3. Entity reads observe the committed update.
        given()
            .get("/forum/category")
            .then()
            .statusCode(200)
            .body("category", hasItem("CategoryModifiedDirectly"))
            .body("category", not(hasItem("TestCat")));

        // 4. Invalidate cache
        dbHelper.invalidateForumCategoriesCache(forumCategoryOrm, 100L);

        // 5. Fetch again (updated)
        given()
            .get("/forum/category")
            .then()
            .statusCode(200)
            .body("category", hasItem("CategoryModifiedDirectly"))
            .body("category", not(hasItem("TestCat")));
    }

    // ── Upcoming events cache ──

    @Test
    void testUpcomingEventsCacheAndInvalidation() {
        // 1. Initial fetch to populate upcoming-events cache
        given()
            .get("/event/upcoming")
            .then()
            .statusCode(200);

        // 2. Update DB directly
        dbHelper.updateEventTitleDirectly(100L, "UpcomingModified");

        // 3. Entity reads observe the committed update.
        given()
            .get("/event/upcoming")
            .then()
            .statusCode(200)
            .body("title", hasItem("UpcomingModified"))
            .body("title", not(hasItem("TestEvent")));

        // 4. Invalidate via update
        dbHelper.invalidateEventsCache(eventOrm, 100L);

        // 5. Fetch again (updated)
        given()
            .get("/event/upcoming")
            .then()
            .statusCode(200)
            .body("title", hasItem("UpcomingModified"))
            .body("title", not(hasItem("TestEvent")));
    }
}

/**
 * Helper bean for direct DB manipulation and cache invalidation during tests.
 */
@ApplicationScoped
class TestDbHelper {
    @Inject
    EntityManager em;

    @Transactional
    public void updateUserNameDirectly(Long id, String newName) {
        em.createNativeStatement("UPDATE \"USER\" SET userName = :name WHERE id = :id")
          .setParameter("name", newName)
          .setParameter("id", id)
          .execute();
    }

    @Transactional
    public void invalidateTeamMembersCache(UserOrm userOrm, Long userId) {
        userOrm.updateUserPhotoUrl(userId, null);
    }

    @Transactional
    public void updateEventTitleDirectly(Long id, String newTitle) {
        em.createNativeStatement("UPDATE \"EVENT\" SET title = :title WHERE id = :id")
          .setParameter("title", newTitle)
          .setParameter("id", id)
          .execute();
    }

    @Transactional
    public void invalidateEventsCache(EventOrm eventOrm, Long eventId) {
        Event event = eventOrm.getEventById(eventId);
        if (event != null) {
            eventOrm.updateEvent(eventId, event, null, null, null);
        }
    }

    @Transactional
    public void updateGalleryTitleDirectly(Long id, String newTitle) {
        em.createNativeStatement("UPDATE \"GALLERY\" SET title = :title WHERE id = :id")
          .setParameter("title", newTitle)
          .setParameter("id", id)
          .execute();
    }

    @Transactional
    public void invalidateGalleriesCache(GalleryOrm galleryOrm, Long galleryId) {
        Gallery gallery = galleryOrm.getGalleryById(galleryId);
        if (gallery != null) {
            galleryOrm.updateGallery(gallery);
        }
    }

    @Transactional
    public void updateCategoryNameDirectly(Long id, String newName) {
        em.createNativeStatement("UPDATE \"FORUM_CATEGORY\" SET category = :name WHERE id = :id")
          .setParameter("name", newName)
          .setParameter("id", id)
          .execute();
    }

    @Transactional
    public void invalidateForumCategoriesCache(ForumCategoryOrm categoryOrm, Long categoryId) {
        categoryOrm.updateCategory(em.find(ForumCategory.class, categoryId), 104L);
    }
}

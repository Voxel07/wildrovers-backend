package resources;

import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.*;

@QuarkusTest
class GalleryResourceTest {
    @Inject EntityManager em;

    @BeforeEach @Transactional
    void setup() {
        insertUserIfMissing(300, "galTest", "gal@t.l", "Frischling");
        insertUserIfMissing(301, "visitorTest", "visitor@t.l", "Besucher");
    }

    private void insertUserIfMissing(long id, String name, String email, String role) {
        if (em.createQuery("SELECT COUNT(u) FROM User u WHERE u.userName = :name", Long.class)
                .setParameter("name", name).getSingleResult() > 0) return;
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES ("
                + id + ",'" + email + "','" + name + "','Gal','Test','" + role + "',true,0,false,false)").execute();
        em.createNativeStatement("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,user_id) VALUES ("
                + id + ",'test1234',true,'v-" + id + "'," + id + ")").execute();
    }

    /** The galleries created here would keep their creators from being deleted by other test classes. */
    @AfterEach @Transactional
    void removeGalleries() {
        em.createNativeStatement("DELETE FROM \"GALLERY\"").execute();
    }

    @Test void getAll() { given().get("/gallery").then().statusCode(200); }

    @Test @TestSecurity(user="galTest",roles={"Frischling"})
    void create() {
        given().contentType(ContentType.JSON).body("{\"title\":\"Gal\",\"url\":\"https://x.com/g\",\"location\":\"Loc\",\"date\":\"2026-06-12\"}").post("/gallery").then().statusCode(201);
    }
    /** The response used to fail with a 500 while serialising the creator name, after the change was saved. */
    @Test @TestSecurity(user="galTest",roles={"Frischling"})
    void updateReturnsChangedGallery() {
        Integer id = given().contentType(ContentType.JSON).body("{\"title\":\"Vorher\",\"url\":\"https://x.com/g\",\"location\":\"Loc\",\"date\":\"2026-06-12\"}")
                .post("/gallery").then().statusCode(201).extract().path("id");
        given().contentType(ContentType.JSON).body("{\"title\":\"Nachher\",\"url\":\"https://x.com/h\",\"location\":\"Ort\",\"date\":\"2026-06-13\"}")
                .put("/gallery/" + id).then().statusCode(200)
                .body("title", is("Nachher")).body("url", is("https://x.com/h")).body("location", is("Ort"))
                .body("creatorName", is("galTest"));
    }
    /** A title of tags only is empty once sanitised; updating refuses it like creating does. */
    @Test @TestSecurity(user="galTest",roles={"Frischling"})
    void updateRefusesFieldsThatAreBlankAfterSanitising() {
        Integer id = given().contentType(ContentType.JSON).body("{\"title\":\"Voll\",\"url\":\"https://x.com/g\",\"location\":\"Loc\",\"date\":\"2026-06-12\"}")
                .post("/gallery").then().statusCode(201).extract().path("id");
        given().contentType(ContentType.JSON).body("{\"title\":\"<b></b>\",\"url\":\"https://x.com/g\",\"location\":\"Loc\",\"date\":\"2026-06-12\"}")
                .put("/gallery/" + id).then().statusCode(400).body("message", is("Alle Felder müssen ausgefüllt sein."));
        given().contentType(ContentType.JSON).body("{\"title\":\"Voll\",\"url\":\"https://x.com/g\",\"location\":\"<i> </i>\",\"date\":\"2026-06-12\"}")
                .put("/gallery/" + id).then().statusCode(400);
    }
    /** The album is saved by then, so a failing notification must not turn the answer into a 500. */
    @Test @TestSecurity(user="galTest",roles={"Frischling"})
    void aFailingNotificationDoesNotFailTheSavedAlbum() {
        QuarkusMock.installMockForType(new tools.NotificationService() {
            @Override
            public void record(String resourceType, String action, Long entityId, String title, String targetUrl,
                    Long eventStartAt, boolean requiresResponse, Long actorUserId) {
                throw new IllegalStateException("notification store is down");
            }
        }, tools.NotificationService.class);
        Integer id = given().contentType(ContentType.JSON).body("{\"title\":\"Still\",\"url\":\"https://x.com/g\",\"location\":\"Loc\",\"date\":\"2026-06-12\"}")
                .post("/gallery").then().statusCode(201).extract().path("id");
        given().contentType(ContentType.JSON).body("{\"title\":\"Neu\",\"url\":\"https://x.com/g\",\"location\":\"Loc\",\"date\":\"2026-06-12\"}")
                .put("/gallery/" + id).then().statusCode(200);
        given().delete("/gallery/" + id).then().statusCode(200);
    }
    @Test void createUnauth() {
        given().contentType(ContentType.JSON).body("{\"title\":\"x\",\"url\":\"https://x.com\",\"location\":\"x\",\"date\":\"2026-01-01\"}").post("/gallery").then().statusCode(401);
    }
    @Test @TestSecurity(user="galTest",roles={"Frischling"})
    void createMissing() {
        given().contentType(ContentType.JSON).body("{\"title\":\"\"}").post("/gallery").then().statusCode(400);
    }
    @Test @TestSecurity(user="visitorTest",roles={"Besucher"})
    void createAsBesucherForbidden() {
        given().contentType(ContentType.JSON).body("{\"title\":\"Gal\",\"url\":\"https://x.com/g\",\"location\":\"Loc\",\"date\":\"2026-06-12\"}").post("/gallery").then().statusCode(403);
    }
    @Test void updateUnauth() {
        given().contentType(ContentType.JSON).body("{\"title\":\"x\",\"url\":\"https://x.com\",\"location\":\"x\",\"date\":\"2026-01-01\"}").put("/gallery/1").then().statusCode(401);
    }
    @Test void deleteUnauth() {
        given().delete("/gallery/1").then().statusCode(401);
    }
    @Test @TestSecurity(user="visitorTest",roles={"Besucher"})
    void updateAsBesucherForbidden() {
        given().contentType(ContentType.JSON).body("{\"title\":\"x\",\"url\":\"https://x.com\",\"location\":\"x\",\"date\":\"2026-01-01\"}").put("/gallery/1").then().statusCode(403);
    }
    @Test @TestSecurity(user="visitorTest",roles={"Besucher"})
    void deleteAsBesucherForbidden() {
        given().delete("/gallery/1").then().statusCode(403);
    }
    @Test @TestSecurity(user="galTest",roles={"Frischling"})
    void update404() {
        given().contentType(ContentType.JSON).body("{\"title\":\"x\",\"url\":\"https://x.com\",\"location\":\"x\",\"date\":\"2026-01-01\"}").put("/gallery/99999").then().statusCode(404);
    }
    @Test @TestSecurity(user="galTest",roles={"Frischling"})
    void delete404() {
        given().delete("/gallery/99999").then().statusCode(404);
    }

    @Test void uploadUrlUnauth() {
        given().get("/gallery/upload-url").then().statusCode(401);
    }
    @Test @TestSecurity(user="galTest",roles={"Besucher"})
    void uploadUrlVisitorForbidden() {
        given().get("/gallery/upload-url").then().statusCode(403);
    }
}

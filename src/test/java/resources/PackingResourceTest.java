package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.Event;
import model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import orm.PackingOrm;
import orm.PackingOrm.CheckInput;
import orm.PackingOrm.EntryData;
import orm.PackingOrm.TemplateData;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
@TestProfile(EventResourceTest.Profile.class)
class PackingResourceTest {
    private static final long OWNER = 620;
    private static final long TEAMMATE = 621;
    private static final long VISITOR = 622;
    private static final int EVENT_YEAR = 2045;

    @Inject EntityManager em;
    @Inject PackingOrm packing;

    @BeforeEach
    @Transactional
    void setupUsers() {
        if (em.find(User.class, OWNER) != null) return;
        addUser(OWNER, "packingOwner", "Frischling");
        addUser(TEAMMATE, "packingTeammate", "Mitglied");
        addUser(VISITOR, "packingVisitor", "Besucher");
        em.createNativeQuery("""
                INSERT INTO "FORUM_CATEGORY" (id,category,creationDate,topicCount,position,visibility,user_id)
                VALUES (620,'Packing',0,1,62,'Besucher',620)
                """).executeUpdate();
        em.createNativeQuery("""
                INSERT INTO "FORUM_TOPIC" (id,topic,creationDate,postCount,views,user_id,category_id)
                VALUES (620,'Packing',0,1,0,620,620)
                """).executeUpdate();
        em.createNativeQuery("""
                INSERT INTO "FORUM_POSTS" (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id)
                VALUES (620,'Sommerlager','Planung',0,0,0,0,620,620)
                """).executeUpdate();
    }

    private void addUser(long id, String name, String role) {
        em.createNativeQuery("""
                INSERT INTO "USER"
                (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked)
                VALUES (:id,:email,:name,'test1234','Packing','Test',:role,true,0,false,false)
                """).setParameter("id", id).setParameter("email", name + "@t.l")
                .setParameter("name", name).setParameter("role", role).executeUpdate();
    }

    @Transactional
    Long event() {
        Event event = new Event();
        event.setTitle("Sommerlager");
        event.setLocation("Zeltplatz");
        event.setEventDate(LocalDateTime.of(EVENT_YEAR, 6, 1, 10, 0));
        event.setCreator(em.find(User.class, OWNER));
        event.setForumPostId(620L);
        event.setReusesForumPost(true);
        em.persist(event);
        return event.getId();
    }

    @Transactional
    Long eventWithList() {
        Long id = event();
        TemplateData template = packing.saveTemplate(null,
                new TemplateData(null, "Privater Packplan", List.of(new EntryData(null, "Zelt", 1, true, null))));
        packing.attach(id, template.id(), em.find(User.class, OWNER));
        return id;
    }

    @Test
    @TestSecurity(user = "packingOwner", roles = "Frischling")
    void membersCanReuseInventoryAndTemplatesAndSeeOnlyTheirOwnPersonalChecks() {
        Number inventory = given().contentType(ContentType.JSON)
                .body(Map.of("name", "Generator", "quantity", 2, "storageLocation", "Halle",
                        "purchaseDate", "2026-10-25", "purchasePrice", 199.99, "purchaseLocation", "Werkzeugladen"))
                .post("/packing/inventory").then().statusCode(200)
                .body("purchaseDate", is("2026-10-25")).extract().path("id");
        List<Map<String, Object>> items = List.of(
                Map.of("name", "Generator", "quantity", 2, "shared", true, "inventoryId", inventory),
                Map.of("name", "Schlafsack", "quantity", 1, "shared", false));
        Number template = given().contentType(ContentType.JSON).body(Map.of("name", "Lager", "items", items))
                .post("/packing/templates").then().statusCode(200).extract().path("id");
        given().get("/packing/templates").then().statusCode(200)
                .header("Cache-Control", is("private, no-store"))
                .body("find { it.id == " + template + " }.items.find { it.shared }.inventoryId", is(inventory.intValue()));

        Long event = event();
        String path = "/packing/events/" + event;
        var created = given().contentType(ContentType.JSON).body(Map.of("templateId", template))
                .post(path).then().statusCode(200).body("items.size()", is(2))
                .body("items.find { it.shared }.storageLocation", is("Halle")).extract();
        Number shared = created.path("items.find { it.shared }.id");
        Number personal = created.path("items.find { !it.shared }.id");

        User teammate = teammate();
        packing.saveCheck(event, shared.longValue(), teammate, new CheckInput(1, 0, true));
        packing.saveCheck(event, personal.longValue(), teammate, new CheckInput(1, 1, false));
        given().get(path).then().statusCode(200)
                .body("items.find { !it.shared }.checked", is(false))
                .body("items.find { !it.shared }.contributions.size()", is(0))
                .body("items.find { it.shared }.contributions[0].member", is("packingTeammate"));
        given().contentType(ContentType.JSON).body(Map.of("quantity", 2, "packedQuantity", 1))
                .put(path + "/items/" + shared).then().statusCode(409);
        given().contentType(ContentType.JSON).body(Map.of("quantity", 1, "packedQuantity", 1))
                .put(path + "/items/" + shared).then().statusCode(200)
                .body("items.find { it.shared }.contributions.size()", is(2));
        given().contentType(ContentType.JSON).body(Map.of("quantity", 1, "packedQuantity", 1))
                .put(path + "/items/" + personal).then().statusCode(200)
                .body("items.find { !it.shared }.checked", is(true));
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .header("Cache-Control", is("private, no-store"))
                .body("find { it.id == " + event + " }.packingProgress.sharedRequired", is(2))
                .body("find { it.id == " + event + " }.packingProgress.sharedPacked", is(1));
        given().get("/event/for-post/620").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress.name", is("Lager"));

        Long nextEvent = event();
        given().contentType(ContentType.JSON).body(Map.of("templateId", template))
                .post("/packing/events/" + nextEvent).then().statusCode(200)
                .body("items.find { it.shared }.contributions.size()", is(0))
                .body("items.find { !it.shared }.checked", is(false));
        given().delete("/packing/templates/" + template).then().statusCode(204);
        given().delete("/packing/inventory/" + inventory).then().statusCode(204);
        given().get(path).then().statusCode(200).body("name", is("Lager"))
                .body("items.find { it.shared }.name", is("Generator"))
                .body("items.find { it.shared }.storageLocation", nullValue());
        given().delete("/event/" + event).then().statusCode(200);
        given().get(path).then().statusCode(404);
        given().delete("/event/" + nextEvent).then().statusCode(200);
    }

    @Transactional
    User teammate() {
        return em.find(User.class, TEAMMATE);
    }

    @Test
    @TestSecurity(user = "packingOwner", roles = "Frischling")
    void creatorEditsAndDetachesTheEventListWithoutLosingKeptPledges() {
        List<Map<String, Object>> items = List.of(
                Map.of("name", "Topf", "quantity", 3, "shared", true),
                Map.of("name", "Schlafsack", "quantity", 1, "shared", false),
                Map.of("name", "Plane", "quantity", 1, "shared", true));
        Number template = given().contentType(ContentType.JSON).body(Map.of("name", "Wochenende", "items", items))
                .post("/packing/templates").then().statusCode(200).extract().path("id");
        Long event = event();
        String path = "/packing/events/" + event;
        var attached = given().contentType(ContentType.JSON).body(Map.of("templateId", template))
                .post(path).then().statusCode(200).body("canManage", is(true)).extract();
        long pot = ((Number) attached.path("items.find { it.name == 'Topf' }.id")).longValue();
        long bag = ((Number) attached.path("items.find { it.name == 'Schlafsack' }.id")).longValue();
        long tarp = ((Number) attached.path("items.find { it.name == 'Plane' }.id")).longValue();

        User teammate = teammate();
        packing.saveCheck(event, pot, teammate, new CheckInput(2, 1, false));
        packing.saveCheck(event, bag, teammate, new CheckInput(1, 1, false));
        packing.saveCheck(event, tarp, teammate, new CheckInput(1, 1, false));

        // Members other than the creator or a moderator may not change the list.
        TemplateData unchanged = new TemplateData(null, "Wochenende", List.of(new EntryData(pot, "Topf", 3, true, null)));
        assertEquals(403, assertThrows(jakarta.ws.rs.WebApplicationException.class,
                () -> packing.updateEventList(event, unchanged, teammate)).getResponse().getStatus());
        assertEquals(403, assertThrows(jakarta.ws.rs.WebApplicationException.class,
                () -> packing.detach(event, teammate)).getResponse().getStatus());

        // Shared items cannot drop below the pledges, and items with pledges keep their kind.
        given().contentType(ContentType.JSON).body(Map.of("name", "Wochenende", "items", List.of(
                        Map.of("id", pot, "name", "Topf", "quantity", 1, "shared", true))))
                .put(path).then().statusCode(409);
        given().contentType(ContentType.JSON).body(Map.of("name", "Wochenende", "items", List.of(
                        Map.of("id", bag, "name", "Schlafsack", "quantity", 1, "shared", true))))
                .put(path).then().statusCode(409);
        given().contentType(ContentType.JSON).body(Map.of("name", "Wochenende", "items", List.of(
                        Map.of("id", 999999, "name", "Fremd", "quantity", 1, "shared", true))))
                .put(path).then().statusCode(400);

        // Rename the list, lower the pot to what is pledged, need two sleeping bags each,
        // drop the tarp and add a stove.
        given().contentType(ContentType.JSON).body(Map.of("name", "Sommerwochenende", "items", List.of(
                        Map.of("id", pot, "name", "Kochtopf", "quantity", 2, "shared", true),
                        Map.of("id", bag, "name", "Schlafsack", "quantity", 2, "shared", false),
                        Map.of("name", "Kocher", "quantity", 1, "shared", true))))
                .put(path).then().statusCode(200)
                .body("name", is("Sommerwochenende"))
                .body("items.size()", is(3))
                .body("items.find { it.id == " + pot + " }.name", is("Kochtopf"))
                .body("items.find { it.id == " + pot + " }.contributions[0].quantity", is(2))
                .body("items.find { it.name == 'Kocher' }.contributions.size()", is(0))
                .body("items.find { it.id == " + tarp + " }", nullValue());
        // The teammate's tick on the sleeping bag now covers both.
        var forTeammate = packing.eventList(event, teammate);
        var sleepingBag = forTeammate.items().stream().filter(item -> item.id() == bag).findFirst().orElseThrow();
        assertEquals(true, sleepingBag.checked());
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress.name", is("Sommerwochenende"))
                .body("find { it.id == " + event + " }.packingProgress.sharedRequired", is(3))
                .body("find { it.id == " + event + " }.packingProgress.sharedPacked", is(1));

        // Detaching removes the list and its pledges; another template can be attached afterwards.
        given().delete(path).then().statusCode(200)
                .body("name", nullValue()).body("canAttach", is(true)).body("items.size()", is(0));
        given().delete(path).then().statusCode(404);
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress", nullValue());
        given().contentType(ContentType.JSON).body(Map.of("templateId", template))
                .post(path).then().statusCode(200)
                .body("items.find { it.name == 'Topf' }.contributions.size()", is(0));
        given().delete("/event/" + event).then().statusCode(200);
        given().delete("/packing/templates/" + template).then().statusCode(204);
    }

    @Test
    @TestSecurity(user = "packingVisitor", roles = "Besucher")
    void registeredGuestCannotReadOrWritePackingLists() {
        Long event = eventWithList();
        given().get("/packing/inventory").then().statusCode(403);
        given().get("/packing/templates").then().statusCode(403);
        given().get("/packing/events/" + event).then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("templateId", 1))
                .post("/packing/events/" + event).then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("quantity", 1, "packedQuantity", 1))
                .put("/packing/events/" + event + "/items/1").then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("name", "X", "items", List.of()))
                .put("/packing/events/" + event).then().statusCode(403);
        given().delete("/packing/events/" + event).then().statusCode(403);
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress", nullValue());
        given().get("/event/for-post/620").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress", nullValue());
    }

    @Test
    void signedOutUsersCannotReadPackingLists() {
        Long event = eventWithList();
        given().get("/packing/events/" + event).then().statusCode(401);
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress", nullValue());
    }
}

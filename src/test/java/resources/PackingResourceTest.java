package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.Event;
import model.User;
import org.junit.jupiter.api.AfterEach;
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
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class PackingResourceTest {
    private static final long OWNER = 620;
    private static final long TEAMMATE = 621;
    private static final long VISITOR = 622;
    private static final int EVENT_YEAR = 2045;

    @Inject EntityManager em;
    @Inject PackingOrm packing;

    /** Events keep their creators from being deleted by other test classes of the same application. */
    @AfterEach @Transactional
    void removeEvents() {
        em.createNativeStatement("DELETE FROM \"EVENT_ATTENDANCES\"").execute();
        em.createNativeStatement("DELETE FROM \"EVENT\"").execute();
    }

    @BeforeEach
    @Transactional
    void setupUsers() {
        if (em.find(User.class, OWNER) != null) return;
        addUser(OWNER, "packingOwner", "Frischling");
        addUser(TEAMMATE, "packingTeammate", "Mitglied");
        addUser(VISITOR, "packingVisitor", "Besucher");
        em.createNativeStatement("""
                INSERT INTO "FORUM_CATEGORY" (id,category,creationDate,topicCount,position,visibility,user_id)
                VALUES (620,'Packing',0,1,62,'Besucher',620)
                """).execute();
        em.createNativeStatement("""
                INSERT INTO "FORUM_TOPIC" (id,topic,creationDate,postCount,views,user_id,category_id)
                VALUES (620,'Packing',0,1,0,620,620)
                """).execute();
        em.createNativeStatement("""
                INSERT INTO "FORUM_POSTS" (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id)
                VALUES (620,'Sommerlager','Planung',0,0,0,0,620,620)
                """).execute();
    }

    private void addUser(long id, String name, String role) {
        em.createNativeStatement("""
                INSERT INTO "USER"
                (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked)
                VALUES (:id,:email,:name,'Packing','Test',:role,true,0,false,false)
                """).setParameter("id", id).setParameter("email", name + "@t.l")
                .setParameter("name", name).setParameter("role", role).execute();
    }

    @Transactional
    Long event() {
        return event("Sommerlager");
    }

    @Transactional
    Long event(String title) {
        Event event = new Event();
        event.setTitle(title);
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
                new TemplateData(null, "Privater Packplan " + id,
                        List.of(new EntryData(null, "Zelt", 1, true, null, null, null)), null, null, null));
        packing.attach(id, template.id(), em.find(User.class, OWNER));
        return id;
    }

    @Test
    @TestSecurity(user = "packingOwner", roles = "Frischling")
    void plainTextPackingNamesStillMatchEventTitles() {
        Long event = event("Topf & Deckel");
        Number template = given().contentType(ContentType.JSON)
                .body(Map.of("name", " Topf & <b>Deckel</b> ", "category", "<i>A & B</i>", "items",
                        List.of(Map.of("name", "<script>x</script>a", "quantity", 1, "shared", true))))
                .post("/packing/templates").then().statusCode(200)
                .body("name", is("Topf & Deckel")).body("category", is("A & B"))
                .body("items[0].name", is("a")).extract().path("id");
        given().get("/packing/events/" + event).then().statusCode(200)
                .body("standardName", is("Topf & Deckel")).body("standardItems.size()", is(1));
        given().delete("/packing/templates/" + template).then().statusCode(204);
        given().delete("/event/" + event).then().statusCode(200);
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
                .post(path).then().statusCode(200).body("lists[0].items.size()", is(2))
                .body("lists[0].items.find { it.shared }.storageLocation", is("Halle")).extract();
        Number shared = created.path("lists[0].items.find { it.shared }.id");
        Number personal = created.path("lists[0].items.find { !it.shared }.id");

        User teammate = teammate();
        packing.saveCheck(event, shared.longValue(), teammate, new CheckInput(1, 0, true));
        packing.saveCheck(event, personal.longValue(), teammate, new CheckInput(1, 1, false));
        given().get(path).then().statusCode(200)
                .body("lists[0].items.find { !it.shared }.checked", is(false))
                .body("lists[0].items.find { !it.shared }.contributions.size()", is(0))
                .body("lists[0].items.find { it.shared }.contributions[0].member", is("packingTeammate"));
        given().contentType(ContentType.JSON).body(Map.of("quantity", 2, "packedQuantity", 1))
                .put(path + "/items/" + shared).then().statusCode(409);
        given().contentType(ContentType.JSON).body(Map.of("quantity", 1, "packedQuantity", 1))
                .put(path + "/items/" + shared).then().statusCode(200)
                .body("lists[0].items.find { it.shared }.contributions.size()", is(2));
        given().contentType(ContentType.JSON).body(Map.of("quantity", 1, "packedQuantity", 1))
                .put(path + "/items/" + personal).then().statusCode(200)
                .body("lists[0].items.find { !it.shared }.checked", is(true));
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .header("Cache-Control", is("private, no-store"))
                .body("find { it.id == " + event + " }.packingProgress.sharedRequired", is(2))
                .body("find { it.id == " + event + " }.packingProgress.sharedPacked", is(1));
        given().get("/event/for-post/620").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress.name", is("Lager"));

        Long nextEvent = event();
        given().contentType(ContentType.JSON).body(Map.of("templateId", template))
                .post("/packing/events/" + nextEvent).then().statusCode(200)
                .body("lists[0].items.find { it.shared }.contributions.size()", is(0))
                .body("lists[0].items.find { !it.shared }.checked", is(false));
        given().delete("/packing/templates/" + template).then().statusCode(204);
        given().delete("/packing/inventory/" + inventory).then().statusCode(204);
        given().get(path).then().statusCode(200).body("lists[0].name", is("Lager"))
                .body("lists[0].items.find { it.shared }.name", is("Generator"))
                .body("lists[0].items.find { it.shared }.storageLocation", nullValue());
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
    void catalogKeepsPricesInInventoryAndAssembliesSeparateFromEventTemplates() {
        Number inventory = given().contentType(ContentType.JSON)
                .body(Map.of("name", "Topf", "category", "Kochen", "quantity", 4,
                        "storageLocation", "Halle", "unitPrice", 8.75))
                .post("/packing/inventory").then().statusCode(200)
                .body("category", is("Kochen")).body("totalPrice", is(35.0f)).extract().path("id");
        var items = List.of(
                Map.of("name", "Topf", "quantity", 2, "shared", true, "inventoryId", inventory),
                Map.of("name", "Verlängerungskabel", "category", "Strom", "quantity", 1, "shared", true,
                        "unitPrice", 12.5));
        var input = Map.of("name", "Kochset", "category", "Verpflegung", "items", items);
        Number assembly = given().contentType(ContentType.JSON).body(input)
                .post("/packing/assemblies").then().statusCode(200)
                .body("category", is("Verpflegung")).body("items[1].category", is("Strom"))
                .body("items[1]", not(hasKey("unitPrice"))).extract().path("id");
        given().get("/packing/assemblies").then().statusCode(200)
                .body("find { it.id == " + assembly + " }.items[0].inventoryId", is(inventory.intValue()));
        given().contentType(ContentType.JSON).body(input)
                .put("/packing/templates/" + assembly).then().statusCode(404);

        Long event = event("Kochset");
        String path = "/packing/events/" + event;
        given().get(path).then().statusCode(200).body("standardItems.size()", is(0));
        // A material set can be attached to any event as well; it keeps its kind.
        Number setCopy = given().contentType(ContentType.JSON).body(Map.of("templateId", assembly))
                .post(path).then().statusCode(200)
                .body("lists.size()", is(1)).body("lists[0].name", is("Kochset"))
                .body("lists[0].assembly", is(true)).body("lists[0].items.size()", is(2))
                .extract().path("lists[0].id");
        given().delete(path + "/lists/" + setCopy).then().statusCode(200).body("lists.size()", is(0));
        Number template = given().contentType(ContentType.JSON).body(input)
                .post("/packing/templates").then().statusCode(200)
                .body("items[1]", not(hasKey("unitPrice"))).extract().path("id");
        given().delete("/packing/assemblies/" + assembly).then().statusCode(204);
        given().get(path).then().statusCode(200)
                .body("standardItems.size()", is(2))
                .body("standardItems[0].inventoryCategory", is("Kochen"))
                .body("standardItems[0]", not(hasKey("inventoryUnitPrice")))
                .body("standardItems[1].category", is("Strom"))
                .body("standardItems[1]", not(hasKey("unitPrice")));
        given().get("/packing/inventory").then().statusCode(200)
                .body("find { it.id == " + inventory + " }.unitPrice", is(8.75f));
        given().contentType(ContentType.JSON).body(Map.of("name", "Brot", "category", "Verpflegung"))
                .post(path + "/offers").then().statusCode(200).body("offers[0].category", is("Verpflegung"));
        given().delete("/event/" + event).then().statusCode(200);
        given().delete("/packing/templates/" + template).then().statusCode(204);
        given().delete("/packing/inventory/" + inventory).then().statusCode(204);
    }

    @Test
    @TestSecurity(user = "packingOwner", roles = "Frischling")
    void namedEventsShareStandardItemsButKeepTheirChecksAndOffersSeparate() {
        Long first = event("Dark Emergency");
        Long second = event("dark emergency");
        Long different = event("Veckring");
        String firstPath = "/packing/events/" + first;
        String secondPath = "/packing/events/" + second;
        String otherPath = "/packing/events/" + different;
        TemplateData template = packing.saveTemplate(null, new TemplateData(null, " Dark Emergency ", List.of(
                new EntryData(null, "Pavillon", 2, true, null, null, null),
                new EntryData(null, "Schlafsack", 1, false, null, null, null)), null, null, null));
        Long pavilion = template.items().getFirst().id();
        Long sleepingBag = template.items().get(1).id();
        User teammate = teammate();

        given().get(firstPath).then().statusCode(200).body("standardItems.size()", is(2));
        given().get(secondPath).then().statusCode(200).body("standardItems.size()", is(2));
        given().get(otherPath).then().statusCode(200).body("standardItems.size()", is(0));
        given().contentType(ContentType.JSON).body(Map.of("templateId", template.id()))
                .post(firstPath).then().statusCode(409);
        packing.saveCheck(first, pavilion, teammate, new CheckInput(2, 1, false));
        packing.saveCheck(second, pavilion, teammate, new CheckInput(2, 0, false));
        packing.saveCheck(first, sleepingBag, teammate, new CheckInput(1, 1, false));
        given().contentType(ContentType.JSON).body(Map.of("quantity", 1, "packedQuantity", 1))
                .put(otherPath + "/items/" + pavilion).then().statusCode(404);

        packing.saveTemplate(template.id(), new TemplateData(template.id(), template.name(), List.of(
                new EntryData(pavilion, "Team-Pavillon", 2, true, null, null, null), template.items().get(1)), null, null, null));
        given().get(firstPath).then().statusCode(200)
                .body("standardItems[0].name", is("Team-Pavillon"))
                .body("standardItems[0].contributions[0].packedQuantity", is(1))
                .body("standardItems[1].checked", is(false));
        given().get(secondPath).then().statusCode(200)
                .body("standardItems[0].name", is("Team-Pavillon"))
                .body("standardItems[0].contributions[0].packedQuantity", is(0));
        assertEquals(true, packing.eventList(first, teammate).standardItems().get(1).checked());
        assertEquals(false, packing.eventList(second, teammate).standardItems().get(1).checked());
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .body("find { it.id == " + first + " }.packingProgress.sharedPacked", is(1))
                .body("find { it.id == " + second + " }.packingProgress.sharedPacked", is(0));

        Number beer = given().contentType(ContentType.JSON).body(Map.of("name", "Bier", "details", "2 Kisten"))
                .post(firstPath + "/offers").then().statusCode(200)
                .body("offers[0].mine", is(true)).extract().path("offers[0].id");
        var offers = packing.eventList(first, teammate).offers();
        assertEquals(1, offers.size());
        assertEquals("packingOwner", offers.getFirst().member());
        assertEquals(false, offers.getFirst().mine());
        assertEquals(404, assertThrows(jakarta.ws.rs.WebApplicationException.class,
                () -> packing.deleteOffer(first, beer.longValue(), teammate)).getResponse().getStatus());
        given().delete(secondPath + "/offers/" + beer).then().statusCode(404);
        given().get(secondPath).then().statusCode(200).body("offers.size()", is(0));
        given().contentType(ContentType.JSON).body(Map.of("name", "Bier und Essen"))
                .put(firstPath + "/offers/" + beer).then().statusCode(200).body("offers[0].name", is("Bier und Essen"));
        given().delete(firstPath + "/offers/" + beer).then().statusCode(200).body("offers.size()", is(0));

        given().contentType(ContentType.JSON).body(Map.of("name", "Brot"))
                .post(otherPath + "/offers").then().statusCode(200)
                .body("standardItems.size()", is(0)).body("offers.size()", is(1));
        given().delete("/event/" + first).then().statusCode(200);
        given().delete("/event/" + second).then().statusCode(200);
        given().delete("/event/" + different).then().statusCode(200);
        packing.deleteTemplate(template.id());
    }

    @Test
    @TestSecurity(user = "packingOwner", roles = "Frischling")
    void insertedSetsKeepTheirOwnGroupsWhenCopiedToAnEventAndEdited() {
        Map<String, Object> firstSet = Map.of("id", 1, "name", "Küche");
        Map<String, Object> secondSet = Map.of("id", 2, "name", "Küche");
        List<Map<String, Object>> items = List.of(Map.of("name", "Plane", "quantity", 1, "shared", true),
                Map.of("name", "Topf", "quantity", 1, "shared", true, "materialSet", firstSet),
                Map.of("name", "Messer", "quantity", 1, "shared", true, "materialSet", firstSet),
                Map.of("name", "Topf", "quantity", 1, "shared", true, "materialSet", secondSet));
        Number template = given().contentType(ContentType.JSON)
                .body(Map.of("name", "Packliste mit Materialsets", "items", items))
                .post("/packing/templates").then().statusCode(200).extract().path("id");
        given().get("/packing/templates").then().statusCode(200)
                .body("find { it.id == " + template + " }.items[0].materialSet", nullValue())
                .body("find { it.id == " + template + " }.items[1].materialSet.id", is(1))
                .body("find { it.id == " + template + " }.items[2].materialSet.id", is(1))
                .body("find { it.id == " + template + " }.items[3].materialSet.id", is(2));

        Long event = event();
        String path = "/packing/events/" + event;
        given().contentType(ContentType.JSON).body(Map.of("templateId", template)).post(path).then().statusCode(200);
        var attached = given().get(path).then().statusCode(200)
                .body("lists[0].items[1].materialSet.name", is("Küche"))
                .body("lists[0].items[2].materialSet.id", is(1))
                .body("lists[0].items[3].materialSet.id", is(2)).extract();
        List<Map<String, Object>> remaining = List.of(
                Map.of("id", attached.path("lists[0].items[0].id"), "name", "Plane", "quantity", 1, "shared", true),
                Map.of("id", attached.path("lists[0].items[3].id"), "name", "Topf", "quantity", 1, "shared", true,
                        "materialSet", secondSet));
        given().contentType(ContentType.JSON).body(Map.of("name", "Packliste mit Materialsets", "items", remaining))
                .put(path + "/lists/" + attached.path("lists[0].id")).then().statusCode(200);
        given().get(path).then().statusCode(200).body("lists[0].items.name", is(List.of("Plane", "Topf")))
                .body("lists[0].items[0].materialSet", nullValue()).body("lists[0].items[1].materialSet.id", is(2));
        given().delete("/event/" + event).then().statusCode(200);
        given().delete("/packing/templates/" + template).then().statusCode(204);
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
        long list = ((Number) attached.path("lists[0].id")).longValue();
        String listPath = path + "/lists/" + list;
        long pot = ((Number) attached.path("lists[0].items.find { it.name == 'Topf' }.id")).longValue();
        long bag = ((Number) attached.path("lists[0].items.find { it.name == 'Schlafsack' }.id")).longValue();
        long tarp = ((Number) attached.path("lists[0].items.find { it.name == 'Plane' }.id")).longValue();

        User teammate = teammate();
        packing.saveCheck(event, pot, teammate, new CheckInput(2, 1, false));
        packing.saveCheck(event, bag, teammate, new CheckInput(1, 1, false));
        packing.saveCheck(event, tarp, teammate, new CheckInput(1, 1, false));

        // Members other than the creator or a moderator may not change the list.
        TemplateData unchanged = new TemplateData(null, "Wochenende",
                List.of(new EntryData(pot, "Topf", 3, true, null, null, null)), null, null, null);
        assertEquals(403, assertThrows(jakarta.ws.rs.WebApplicationException.class,
                () -> packing.updateEventList(event, list, unchanged, teammate)).getResponse().getStatus());
        assertEquals(403, assertThrows(jakarta.ws.rs.WebApplicationException.class,
                () -> packing.detach(event, list, teammate)).getResponse().getStatus());

        // Shared items cannot drop below the pledges, and items with pledges keep their kind.
        given().contentType(ContentType.JSON).body(Map.of("name", "Wochenende", "items", List.of(
                        Map.of("id", pot, "name", "Topf", "quantity", 1, "shared", true))))
                .put(listPath).then().statusCode(409);
        given().contentType(ContentType.JSON).body(Map.of("name", "Wochenende", "items", List.of(
                        Map.of("id", bag, "name", "Schlafsack", "quantity", 1, "shared", true))))
                .put(listPath).then().statusCode(409);
        given().contentType(ContentType.JSON).body(Map.of("name", "Wochenende", "items", List.of(
                        Map.of("id", 999999, "name", "Fremd", "quantity", 1, "shared", true))))
                .put(listPath).then().statusCode(400);

        // Dropping an item with pledges needs a confirmation: the pledge may be new to the editor.
        given().contentType(ContentType.JSON).body(Map.of("name", "Wochenende", "items", List.of(
                        Map.of("id", pot, "name", "Topf", "quantity", 3, "shared", true),
                        Map.of("id", bag, "name", "Schlafsack", "quantity", 1, "shared", false))))
                .put(listPath).then().statusCode(409).body("code", is("PLEDGES_LOST"))
                .body("message", org.hamcrest.Matchers.containsString("Plane"));

        // Rename the list, lower the pot to what is pledged, need two sleeping bags each,
        // drop the tarp and add a stove.
        given().contentType(ContentType.JSON).body(Map.of("name", "Sommerwochenende", "discardPledges", true, "items", List.of(
                        Map.of("id", pot, "name", "Kochtopf", "quantity", 2, "shared", true),
                        Map.of("id", bag, "name", "Schlafsack", "quantity", 2, "shared", false),
                        Map.of("name", "Kocher", "quantity", 1, "shared", true))))
                .put(listPath).then().statusCode(200)
                .body("lists[0].name", is("Sommerwochenende"))
                .body("lists[0].items.size()", is(3))
                .body("lists[0].items.find { it.id == " + pot + " }.name", is("Kochtopf"))
                .body("lists[0].items.find { it.id == " + pot + " }.contributions[0].quantity", is(2))
                .body("lists[0].items.find { it.name == 'Kocher' }.contributions.size()", is(0))
                .body("lists[0].items.find { it.id == " + tarp + " }", nullValue());
        // The teammate's tick on the sleeping bag now covers both.
        var forTeammate = packing.eventList(event, teammate);
        var sleepingBag = forTeammate.lists().getFirst().items().stream().filter(item -> item.id() == bag).findFirst().orElseThrow();
        assertEquals(true, sleepingBag.checked());
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress.name", is("Sommerwochenende"))
                .body("find { it.id == " + event + " }.packingProgress.sharedRequired", is(3))
                .body("find { it.id == " + event + " }.packingProgress.sharedPacked", is(1));

        // Detaching removes the list and its pledges; another template can be attached afterwards.
        given().delete(listPath).then().statusCode(200)
                .body("lists.size()", is(0)).body("canAttach", is(true));
        given().delete(listPath).then().statusCode(404);
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress", nullValue());
        given().contentType(ContentType.JSON).body(Map.of("templateId", template))
                .post(path).then().statusCode(200)
                .body("lists[0].items.find { it.name == 'Topf' }.contributions.size()", is(0));
        given().delete("/event/" + event).then().statusCode(200);
        given().delete("/packing/templates/" + template).then().statusCode(204);
    }

    /** Two members edit the same list: the older form must not drop what the first one added. */
    @Test
    @TestSecurity(user = "packingOwner", roles = "Frischling")
    void staleListsAreRefused() {
        var template = given().contentType(ContentType.JSON).body(Map.of("name", "Veraltet", "items",
                        List.of(Map.of("name", "Topf", "quantity", 1, "shared", true))))
                .post("/packing/templates").then().statusCode(200).extract();
        Number id = template.path("id");
        Number pot = template.path("items[0].id");
        String revision = template.path("revision");
        List<Map<String, Object>> first = List.of(Map.of("id", pot, "name", "Topf", "quantity", 1, "shared", true),
                Map.of("name", "Zelt", "quantity", 1, "shared", true));
        given().get("/packing/templates").then().body("find { it.id == " + id + " }.revision", is(revision));
        given().contentType(ContentType.JSON).body(Map.of("name", "Veraltet", "revision", revision, "items", first))
                .put("/packing/templates/" + id).then().statusCode(200).body("items.size()", is(2));
        given().contentType(ContentType.JSON).body(Map.of("name", "Veraltet", "revision", revision, "items", first.subList(0, 1)))
                .put("/packing/templates/" + id).then().statusCode(409);

        Long event = event();
        String path = "/packing/events/" + event;
        var list = given().contentType(ContentType.JSON).body(Map.of("templateId", id)).post(path)
                .then().statusCode(200).body("lists[0].items.size()", is(2)).extract();
        String listPath = path + "/lists/" + list.path("lists[0].id");
        String listRevision = list.path("lists[0].revision");
        List<Map<String, Object>> items = List.of(Map.of("name", "Neu", "quantity", 1, "shared", true));
        // Pledges alone do not make a form outdated.
        packing.saveCheck(event, ((Number) list.path("lists[0].items[0].id")).longValue(), teammate(), new CheckInput(1, 0, false));
        given().contentType(ContentType.JSON).body(Map.of("name", "A", "revision", listRevision, "discardPledges", true, "items", items))
                .put(listPath).then().statusCode(200);
        given().contentType(ContentType.JSON).body(Map.of("name", "B", "revision", listRevision, "items", items))
                .put(listPath).then().statusCode(409).body("code", is("CONFLICT"));
        given().delete("/event/" + event).then().statusCode(200);
        given().delete("/packing/templates/" + id).then().statusCode(204);
    }

    @Transactional
    void moveToThePast(Long event) {
        em.find(Event.class, event).setEventDate(LocalDateTime.now().minusDays(3));
    }

    /** Pledges of events that are over must not block changes to the template they used. */
    @Test
    @TestSecurity(user = "packingOwner", roles = "Frischling")
    void pastEventsDoNotBlockTemplateChanges() {
        TemplateData template = packing.saveTemplate(null, new TemplateData(null, "Altes Lager", List.of(
                new EntryData(null, "Topf", 5, true, null, null, null),
                new EntryData(null, "Plane", 1, true, null, null, null)), null, null, null));
        long pot = template.items().get(0).id();
        long tarp = template.items().get(1).id();
        Long event = event("Altes Lager");
        packing.saveCheck(event, pot, teammate(), new CheckInput(5, 5, false));
        packing.saveCheck(event, tarp, teammate(), new CheckInput(1, 1, false));
        var fewer = Map.of("name", "Altes Lager", "items",
                List.of(Map.of("id", pot, "name", "Topf", "quantity", 2, "shared", true),
                        Map.of("id", tarp, "name", "Plane", "quantity", 1, "shared", false)));
        given().contentType(ContentType.JSON).body(fewer).put("/packing/templates/" + template.id()).then().statusCode(409);
        moveToThePast(event);
        given().contentType(ContentType.JSON).body(fewer).put("/packing/templates/" + template.id()).then().statusCode(200)
                .body("items.find { it.id == " + pot + " }.quantity", is(2));
        // The old event still opens; a team pledge does not turn into a personal tick.
        given().get("/packing/events/" + event).then().statusCode(200)
                .body("standardItems.find { it.id == " + pot + " }.contributions[0].quantity", is(5));
        assertEquals(false, packing.eventList(event, teammate()).standardItems().stream()
                .filter(item -> item.id() == tarp).findFirst().orElseThrow().checked());
        given().contentType(ContentType.JSON).body(Map.of("name", "Altes Lager", "items",
                        List.of(Map.of("name", "Neu", "quantity", 1, "shared", true))))
                .put("/packing/templates/" + template.id()).then().statusCode(200);
        given().delete("/event/" + event).then().statusCode(200);
        packing.deleteTemplate(template.id());
    }

    @Test
    @TestSecurity(user = "packingOwner", roles = "Frischling")
    void anyTemplateOrSetCanBeAddedToAnyEventNextToTheStandardList() {
        Number standard = given().contentType(ContentType.JSON).body(Map.of("name", "Pfingstlager", "items",
                        List.of(Map.of("name", "Zelt", "quantity", 1, "shared", true))))
                .post("/packing/templates").then().statusCode(200).extract().path("id");
        Number winter = given().contentType(ContentType.JSON).body(Map.of("name", "Winterausrüstung", "items",
                        List.of(Map.of("name", "Ofen", "quantity", 1, "shared", true),
                                Map.of("name", "Mütze", "quantity", 1, "shared", false))))
                .post("/packing/templates").then().statusCode(200).extract().path("id");
        Number kitchen = given().contentType(ContentType.JSON).body(Map.of("name", "Küchenkiste", "items",
                        List.of(Map.of("name", "Topf", "quantity", 2, "shared", true))))
                .post("/packing/assemblies").then().statusCode(200).extract().path("id");

        Long event = event("Pfingstlager");
        String path = "/packing/events/" + event;
        given().contentType(ContentType.JSON).body(Map.of("templateId", winter)).post(path).then().statusCode(200);
        var both = given().contentType(ContentType.JSON).body(Map.of("templateId", kitchen)).post(path)
                .then().statusCode(200)
                .body("standardName", is("Pfingstlager")).body("standardItems.size()", is(1))
                .body("lists.name", is(List.of("Winterausrüstung", "Küchenkiste")))
                .body("lists.assembly", is(List.of(false, true)))
                .body("canAttach", is(true)).extract();
        // Neither the standard list nor a list already attached can be added again.
        given().contentType(ContentType.JSON).body(Map.of("templateId", standard)).post(path).then().statusCode(409);
        given().contentType(ContentType.JSON).body(Map.of("templateId", winter)).post(path).then().statusCode(409);
        given().contentType(ContentType.JSON).body(Map.of("templateId", 999999)).post(path).then().statusCode(404);

        // Pledges and ticks work on every attached list.
        long stove = ((Number) both.path("lists[0].items.find { it.name == 'Ofen' }.id")).longValue();
        long pot = ((Number) both.path("lists[1].items[0].id")).longValue();
        given().contentType(ContentType.JSON).body(Map.of("quantity", 1, "packedQuantity", 1))
                .put(path + "/items/" + stove).then().statusCode(200);
        given().contentType(ContentType.JSON).body(Map.of("quantity", 2, "packedQuantity", 1))
                .put(path + "/items/" + pot).then().statusCode(200)
                .body("lists[1].items[0].contributions[0].packedQuantity", is(1));
        given().queryParam("year", EVENT_YEAR).get("/event").then().statusCode(200)
                .body("find { it.id == " + event + " }.packingProgress.sharedRequired", is(4))
                .body("find { it.id == " + event + " }.packingProgress.sharedPacked", is(2));

        // A list belongs to one event: another event cannot edit, remove or tick it.
        Long other = event("Herbstfahrt");
        long winterCopy = ((Number) both.path("lists[0].id")).longValue();
        given().delete("/packing/events/" + other + "/lists/" + winterCopy).then().statusCode(404);
        given().contentType(ContentType.JSON).body(Map.of("quantity", 1, "packedQuantity", 1))
                .put("/packing/events/" + other + "/items/" + stove).then().statusCode(404);
        // Renaming one copy to the name of another is refused.
        given().contentType(ContentType.JSON).body(Map.of("name", "küchenkiste", "items",
                        List.of(Map.of("name", "Ofen", "quantity", 1, "shared", true))))
                .put(path + "/lists/" + winterCopy).then().statusCode(409);

        // Removing one list keeps the other with its pledges.
        given().delete(path + "/lists/" + winterCopy).then().statusCode(200)
                .body("lists.name", is(List.of("Küchenkiste")))
                .body("lists[0].items[0].contributions.size()", is(1));
        given().delete("/event/" + event).then().statusCode(200);
        given().delete("/event/" + other).then().statusCode(200);
        given().delete("/packing/templates/" + standard).then().statusCode(204);
        given().delete("/packing/templates/" + winter).then().statusCode(204);
        given().delete("/packing/assemblies/" + kitchen).then().statusCode(204);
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
                .put("/packing/events/" + event + "/lists/1").then().statusCode(403);
        given().delete("/packing/events/" + event + "/lists/1").then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("name", "Bier"))
                .post("/packing/events/" + event + "/offers").then().statusCode(403);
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

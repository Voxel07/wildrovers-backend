package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.elytron.security.common.BcryptUtil;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Collective orders (Sammelbestellungen) in forum posts. */
@QuarkusTest
class ForumOrderResourceTest {

    /** Post of orderOwner in a category for Besucher. */
    private static final long POST_ID = 720;
    /** Post in a category only Vorstand can read. */
    private static final long HIDDEN_POST_ID = 721;
    private static final long OTHER_ID = 721;

    @Inject EntityManager em;

    @BeforeEach @Transactional
    void setup() {
        Number freshman = (Number) em.createNativeQuery("SELECT COUNT(*) FROM \"USER\" WHERE id = 724").getSingleResult();
        if (freshman.intValue() == 0) insertUser(724, "orderFreshman", "Frischling");
        Number existing = (Number) em.createNativeQuery("SELECT COUNT(*) FROM \"USER\" WHERE id = 720").getSingleResult();
        if (existing.intValue() > 0) return;
        insertUser(720, "orderOwner", "Mitglied");
        insertUser(721, "orderOther", "Mitglied");
        insertUser(722, "orderVisitor", "Besucher");
        insertUser(723, "orderMod", "Vorstand");
        em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (720,'OrderCat',0,1,72,'Besucher',720)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_TOPIC\" (id,topic,creationDate,postCount,views,user_id,category_id) VALUES (720,'OrderTopic',0,1,0,720,720)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_POSTS\" (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES (720,'Hoodies','<p>C</p>',0,0,0,0,720,720)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (721,'OrderBoard',0,1,73,'Vorstand',723)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_TOPIC\" (id,topic,creationDate,postCount,views,user_id,category_id) VALUES (721,'BoardTopic',0,1,0,723,721)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_POSTS\" (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES (721,'Intern','<p>C</p>',0,0,0,0,723,721)").execute();
    }

    private void insertUser(long id, String name, String role) {
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES ("
                + id + ",'" + name + "@t.l','" + name + "','test1234','Order','Test','" + role + "',true,0,false,false)").execute();
        em.createNativeStatement("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,user_id) VALUES ("
                + id + ",:pw,true,'v-" + name + "'," + id + ")").setParameter("pw", BcryptUtil.bcryptHash("test1234")).execute();
    }

    private static final String HOODIE_ORDER = "{\"title\":\"Hoodies\",\"description\":\"Bis Freitag\",\"items\":["
            + "{\"name\":\"Hoodie M\",\"price\":\"35.5\"},{\"name\":\"Hoodie L\",\"price\":35.50},{\"name\":\"Aufnäher\"}]}";

    private static io.restassured.path.json.JsonPath createOrder() {
        return owner().queryParam("post", POST_ID).body(HOODIE_ORDER)
                .post("/forum/order/create").then().statusCode(201).extract().jsonPath();
    }

    private static String entry(Object itemId, int quantity) {
        return "{\"itemId\":" + itemId + ",\"quantity\":" + quantity + "}";
    }

    private static String entryFor(Object itemId, int quantity, long userId) {
        return "{\"itemId\":" + itemId + ",\"quantity\":" + quantity + ",\"userId\":" + userId + "}";
    }

    @Transactional
    long entryCount(long orderId) {
        return em.createQuery("SELECT COUNT(e) FROM OrderEntry e WHERE e.collectiveOrder.id = :id", Long.class)
                .setParameter("id", orderId).getSingleResult();
    }

    @Test
    void ownerCreatesOrderWithItemsInGivenOrder() {
        var created = createOrder();
        assertEquals("Hoodies", created.getString("title"));
        assertEquals("Hoodie M", created.getString("items[0].name"));
        assertEquals(35.5f, created.getFloat("items[0].price"));
        assertEquals("Aufnäher", created.getString("items[2].name"));
        assertNull(created.get("items[2].price"));
        assertEquals(true, created.getBoolean("canManage"));
        assertEquals(false, created.getBoolean("closed"));
        assertEquals("orderOwner", created.getString("creatorName"));
        assertEquals(POST_ID, created.getLong("postId"));
    }

    @Test
    void othersCannotCreateOrdersInSomeoneElsesPost() {
        other().queryParam("post", POST_ID).body(HOODIE_ORDER).post("/forum/order/create").then().statusCode(403);
        as("orderMod").queryParam("post", POST_ID).body(HOODIE_ORDER).post("/forum/order/create").then().statusCode(201);
    }

    @Test
    void invalidOrdersAreRejected() {
        for (String body : new String[] {
                "{\"title\":\" \",\"items\":[{\"name\":\"A\"}]}",
                "{\"title\":\"T\",\"items\":[]}",
                "{\"title\":\"T\",\"items\":[{\"name\":\" \"}]}",
                "{\"title\":\"T\",\"items\":[{\"name\":\"A\",\"price\":1.005}]}",
                "{\"title\":\"T\",\"items\":[{\"name\":\"A\",\"price\":-1}]}",
                "{\"title\":\"T\",\"link\":\"javascript:alert(1)\",\"items\":[{\"name\":\"A\"}]}",
                "{\"title\":\"T\",\"closingDate\":\"2020-01-01\",\"items\":[{\"name\":\"A\"}]}" }) {
            owner().queryParam("post", POST_ID).body(body).post("/forum/order/create").then().statusCode(400);
        }
    }

    @Test
    void membersSignUpAndOrganizerMarksPayment() {
        var created = createOrder();
        long orderId = created.getLong("id");
        long hoodieM = created.getLong("items[0].id");
        long patch = created.getLong("items[2].id");

        // A member signs up for 2, then changes to 3.
        other().queryParam("order", orderId).body(entry(hoodieM, 2)).put("/forum/order/entry").then().statusCode(200);
        other().queryParam("order", orderId).body(entry(hoodieM, 3)).put("/forum/order/entry").then().statusCode(200)
                .body("items[0].quantity", is(3))
                .body("items[0].entries", hasSize(1))
                .body("items[0].entries[0].userName", is("orderOther"))
                .body("items[0].entries[0].quantity", is(3))
                .body("items[0].entries[0].paid", is(false))
                .body("canManage", is(false));
        other().queryParam("order", orderId).body(entry(hoodieM, 100)).put("/forum/order/entry").then().statusCode(400);

        // Members cannot mark payments; the organizer can.
        String paid = "{\"userId\":" + OTHER_ID + ",\"paid\":true}";
        other().queryParam("order", orderId).body(paid).put("/forum/order/paid").then().statusCode(403);
        owner().queryParam("order", orderId).body(paid).put("/forum/order/paid").then().statusCode(200)
                .body("items[0].entries[0].paid", is(true));

        // A paid entry is locked for the member, but another item can still be added (unpaid).
        other().queryParam("order", orderId).body(entry(hoodieM, 1)).put("/forum/order/entry").then().statusCode(409);
        other().queryParam("order", orderId).body(entry(patch, 1)).put("/forum/order/entry").then().statusCode(200)
                .body("items[2].entries[0].paid", is(false));

        // The organizer changes the paid entry and orders for someone else.
        owner().queryParam("order", orderId).body(entryFor(hoodieM, 1, OTHER_ID)).put("/forum/order/entry")
                .then().statusCode(200).body("items[0].quantity", is(1));
        owner().queryParam("order", orderId).body(entryFor(hoodieM, 2, 722)).put("/forum/order/entry")
                .then().statusCode(200).body("items[0].quantity", is(3)).body("items[0].entries", hasSize(2));
        // Members cannot order for others.
        other().queryParam("order", orderId).body(entryFor(hoodieM, 2, 720)).put("/forum/order/entry").then().statusCode(403);

        // Quantity 0 removes the entry; everyone who can read the post sees the list.
        other().queryParam("order", orderId).body(entry(patch, 0)).put("/forum/order/entry").then().statusCode(200)
                .body("items[2].entries", hasSize(0));
        as("orderVisitor").queryParam("post", POST_ID).get("/forum/order").then().statusCode(200)
                .body("find { it.id == " + orderId + " }.items[0].quantity", is(3));
    }

    private static long createOrderAllowingMemberItems() {
        return owner().queryParam("post", POST_ID)
                .body("{\"title\":\"Hosen\",\"allowMemberItems\":true,\"items\":[{\"name\":\"Hose M\",\"price\":40}]}")
                .post("/forum/order/create").then().statusCode(201)
                .body("allowMemberItems", is(true)).body("canAddItems", is(true))
                .extract().jsonPath().getLong("id");
    }

    @Test
    void membersFromFrischlingAddItemsWhenAllowed() {
        long orderId = createOrderAllowingMemberItems();
        String items = "{\"items\":[{\"name\":\"Hose S\",\"price\":40},{\"name\":\"Hose L\",\"price\":\"40.00\"}]}";

        // A Besucher can read the order but not add items.
        as("orderVisitor").queryParam("post", POST_ID).get("/forum/order").then().statusCode(200)
                .body("find { it.id == " + orderId + " }.canAddItems", is(false));
        as("orderVisitor").queryParam("order", orderId).body(items).post("/forum/order/items").then().statusCode(403);

        // A Frischling appends items at the end; they record who added them.
        as("orderFreshman").queryParam("order", orderId).body(items).post("/forum/order/items").then().statusCode(200)
                .body("items.name", contains("Hose M", "Hose S", "Hose L"))
                .body("items[1].addedByName", is("orderFreshman"))
                .body("items[0].addedById", is((Object) null))
                .body("canManage", is(false)).body("canAddItems", is(true));

        // Names already in the order (any case) are rejected; so are invalid prices.
        other().queryParam("order", orderId).body("{\"items\":[{\"name\":\"hose s\"}]}").post("/forum/order/items")
                .then().statusCode(409);
        other().queryParam("order", orderId).body("{\"items\":[{\"name\":\"Gürtel\",\"price\":-1}]}").post("/forum/order/items")
                .then().statusCode(400);
    }

    @Test
    void membersCannotAddItemsWhenNotAllowedOrClosed() {
        long orderId = createOrder().getLong("id");
        String item = "{\"items\":[{\"name\":\"Mütze\"}]}";
        other().queryParam("order", orderId).body(item).post("/forum/order/items").then().statusCode(403);
        // The organizer always can.
        owner().queryParam("order", orderId).body(item).post("/forum/order/items").then().statusCode(200)
                .body("items", hasSize(4));

        long allowing = createOrderAllowingMemberItems();
        owner().queryParam("order", allowing).post("/forum/order/close").then().statusCode(200).body("canAddItems", is(true));
        other().queryParam("order", allowing).body(item).post("/forum/order/items").then().statusCode(409);
        other().queryParam("post", POST_ID).get("/forum/order").then().statusCode(200)
                .body("find { it.id == " + allowing + " }.canAddItems", is(false));
    }

    @Test
    void membersRemoveOwnItemsUntilOthersOrderThem() {
        long orderId = createOrderAllowingMemberItems();
        var added = as("orderFreshman").queryParam("order", orderId)
                .body("{\"items\":[{\"name\":\"Hose S\"},{\"name\":\"Hose XL\"}]}")
                .post("/forum/order/items").then().statusCode(200).extract().jsonPath();
        long small = added.getLong("items[1].id");
        long xl = added.getLong("items[2].id");

        // Own entry does not block removal; somebody else's does.
        as("orderFreshman").queryParam("order", orderId).body(entry(small, 1)).put("/forum/order/entry").then().statusCode(200);
        other().queryParam("order", orderId).body(entry(xl, 1)).put("/forum/order/entry").then().statusCode(200);
        other().queryParam("order", orderId).queryParam("item", small).delete("/forum/order/item").then().statusCode(403);
        as("orderFreshman").queryParam("order", orderId).queryParam("item", xl).delete("/forum/order/item").then().statusCode(409);
        as("orderFreshman").queryParam("order", orderId).queryParam("item", small).delete("/forum/order/item").then().statusCode(200)
                .body("items.name", contains("Hose M", "Hose XL"));

        // Editing the order keeps who added an item; the organizer removes any item.
        owner().queryParam("order", orderId)
                .body("{\"title\":\"Hosen\",\"removedItemIds\":[" + added.getLong("items[0].id") + "],\"items\":[{\"id\":" + xl
                        + ",\"name\":\"Hose XL\"},{\"name\":\"Hose M\"}]}")
                .post("/forum/order/update").then().statusCode(200)
                .body("allowMemberItems", is(true))
                .body("items[0].addedByName", is("orderFreshman"));
        owner().queryParam("order", orderId).queryParam("item", xl).delete("/forum/order/item").then().statusCode(200)
                .body("items.name", contains("Hose M"));
        assertEquals(0, entryCount(orderId));
    }

    @Test
    void itemsKeepAnOptionalLink() {
        long orderId = owner().queryParam("post", POST_ID)
                .body("{\"title\":\"Shirts\",\"allowMemberItems\":true,\"items\":["
                        + "{\"name\":\"Shirt S\",\"link\":\" https://shop.example/shirt \"},{\"name\":\"Shirt M\",\"link\":\"\"}]}")
                .post("/forum/order/create").then().statusCode(201)
                .body("items[0].link", is("https://shop.example/shirt"))
                .body("items[1].link", is((Object) null))
                .extract().jsonPath().getLong("id");
        other().queryParam("order", orderId).body("{\"items\":[{\"name\":\"Shirt L\",\"link\":\"javascript:alert(1)\"}]}")
                .post("/forum/order/items").then().statusCode(400);
        other().queryParam("order", orderId).body("{\"items\":[{\"name\":\"Shirt L\",\"link\":\"https://shop.example/shirt\"}]}")
                .post("/forum/order/items").then().statusCode(200).body("items[2].link", is("https://shop.example/shirt"));
    }

    @Test
    void closedOrdersOnlyAcceptChangesFromTheOrganizer() {
        var created = createOrder();
        long orderId = created.getLong("id");
        long item = created.getLong("items[0].id");
        owner().queryParam("order", orderId).post("/forum/order/close").then().statusCode(200).body("closed", is(true));
        other().queryParam("order", orderId).body(entry(item, 1)).put("/forum/order/entry").then().statusCode(409);
        other().queryParam("order", orderId).post("/forum/order/close").then().statusCode(403);
        owner().queryParam("order", orderId).body(entryFor(item, 1, OTHER_ID)).put("/forum/order/entry").then().statusCode(200);
        owner().queryParam("order", orderId).post("/forum/order/reopen").then().statusCode(200).body("closed", is(false));
        other().queryParam("order", orderId).body(entry(item, 2)).put("/forum/order/entry").then().statusCode(200)
                .body("items[0].quantity", is(2));
    }

    @Test
    void updateKeepsEntriesOfKeptItemsAndDeletesRemovedOnes() {
        var created = createOrder();
        long orderId = created.getLong("id");
        long keep = created.getLong("items[0].id");
        long drop = created.getLong("items[1].id");
        other().queryParam("order", orderId).body(entry(keep, 1)).put("/forum/order/entry").then().statusCode(200);
        other().queryParam("order", orderId).body(entry(drop, 1)).put("/forum/order/entry").then().statusCode(200);
        assertEquals(2, entryCount(orderId));

        String update = "{\"title\":\"Hoodies 2027\",\"removedItemIds\":[" + drop + "," + created.getLong("items[2].id")
                + "],\"items\":[{\"name\":\"Mütze\",\"price\":12},"
                + "{\"id\":" + keep + ",\"name\":\"Hoodie M (blau)\",\"price\":36}]}";
        other().queryParam("order", orderId).body(update).post("/forum/order/update").then().statusCode(403);
        owner().queryParam("order", orderId).body(update).post("/forum/order/update").then().statusCode(200)
                .body("title", is("Hoodies 2027"))
                .body("items", hasSize(2))
                .body("items[0].name", is("Mütze"))
                .body("items[1].name", is("Hoodie M (blau)"))
                .body("items[1].quantity", is(1));
        assertEquals(1, entryCount(orderId));

        // Items of another order cannot be taken over.
        long foreign = createOrder().getLong("items[0].id");
        owner().queryParam("order", orderId).body("{\"title\":\"X\",\"items\":[{\"id\":" + foreign + ",\"name\":\"X\"}]}")
                .post("/forum/order/update").then().statusCode(400);
    }

    @Test
    void updateKeepsItemsTheOrganizerDidNotKnowAbout() {
        long orderId = createOrderAllowingMemberItems();
        long known = owner().queryParam("post", POST_ID).get("/forum/order").jsonPath()
                .getLong("find { it.id == " + orderId + " }.items[0].id");
        // While the organizer has the dialog open, a member adds an item and signs up for it.
        long added = other().queryParam("order", orderId).body("{\"items\":[{\"name\":\"Hose XXL\"}]}")
                .post("/forum/order/items").then().statusCode(200).extract().jsonPath().getLong("items[1].id");
        other().queryParam("order", orderId).body(entry(added, 2)).put("/forum/order/entry").then().statusCode(200);

        String stale = "{\"title\":\"Hosen neu\",\"items\":[{\"name\":\"Gürtel\"},{\"id\":" + known + ",\"name\":\"Hose M\",\"price\":40}]}";
        owner().queryParam("order", orderId).body(stale).post("/forum/order/update").then().statusCode(200)
                .body("title", is("Hosen neu"))
                .body("items.name", contains("Gürtel", "Hose M", "Hose XXL"))
                .body("items[2].quantity", is(2));
        assertEquals(1, entryCount(orderId));

        // Removing needs the id. An id that is gone already is ignored; one that is also sent is an error.
        String both = "{\"title\":\"Hosen\",\"removedItemIds\":[" + known + "],\"items\":[{\"id\":" + known + ",\"name\":\"Hose M\"}]}";
        owner().queryParam("order", orderId).body(both).post("/forum/order/update").then().statusCode(400);
        String remove = "{\"title\":\"Hosen\",\"removedItemIds\":[" + added + ",999999],\"items\":[{\"id\":" + known + ",\"name\":\"Hose M\",\"price\":40}]}";
        owner().queryParam("order", orderId).body(remove).post("/forum/order/update").then().statusCode(200)
                .body("items.name", contains("Hose M", "Gürtel"));
        assertEquals(0, entryCount(orderId));
    }

    @Test
    void newQuantityOrPriceResetsThePayment() {
        var created = createOrder();
        long orderId = created.getLong("id");
        long hoodieM = created.getLong("items[0].id");
        long patch = created.getLong("items[2].id");
        String paid = "{\"userId\":" + OTHER_ID + ",\"paid\":true}";
        other().queryParam("order", orderId).body(entry(hoodieM, 1)).put("/forum/order/entry").then().statusCode(200);
        other().queryParam("order", orderId).body(entry(patch, 1)).put("/forum/order/entry").then().statusCode(200);
        owner().queryParam("order", orderId).body(paid).put("/forum/order/paid").then().statusCode(200);

        // Same quantity: nothing changes. A new one: only this item is open again.
        owner().queryParam("order", orderId).body(entryFor(hoodieM, 1, OTHER_ID)).put("/forum/order/entry").then()
                .statusCode(200).body("items[0].entries[0].paid", is(true));
        owner().queryParam("order", orderId).body(entryFor(hoodieM, 3, OTHER_ID)).put("/forum/order/entry").then()
                .statusCode(200).body("items[0].entries[0].paid", is(false)).body("items[2].entries[0].paid", is(true));

        owner().queryParam("order", orderId).body(paid).put("/forum/order/paid").then().statusCode(200);
        String items = "\"items\":[{\"id\":" + hoodieM + ",\"name\":\"Hoodie M\",\"price\":%s},{\"id\":" + patch + ",\"name\":\"Aufnäher\"}]}";
        owner().queryParam("order", orderId).body("{\"title\":\"Neuer Titel\"," + items.formatted("35.50"))
                .post("/forum/order/update").then().statusCode(200).body("items[0].entries[0].paid", is(true));
        owner().queryParam("order", orderId).body("{\"title\":\"Neuer Titel\"," + items.formatted("38"))
                .post("/forum/order/update").then().statusCode(200)
                .body("items[0].entries[0].paid", is(false)).body("items[1].entries[0].paid", is(true));
    }

    @Test
    void paymentIsRefusedWhenTheOrderChangedSinceTheOrganizerLooked() {
        var created = createOrder();
        long orderId = created.getLong("id");
        long hoodieM = created.getLong("items[0].id");
        long patch = created.getLong("items[2].id");
        String seen = "{\"userId\":" + OTHER_ID + ",\"paid\":%s,\"seen\":[{\"itemId\":" + hoodieM + ",\"quantity\":1,\"price\":%s}]}";
        other().queryParam("order", orderId).body(entry(hoodieM, 1)).put("/forum/order/entry").then().statusCode(200);

        owner().queryParam("order", orderId).body(seen.formatted("true", "30")).put("/forum/order/paid").then().statusCode(409);
        other().queryParam("order", orderId).body(entry(patch, 1)).put("/forum/order/entry").then().statusCode(200);
        owner().queryParam("order", orderId).body(seen.formatted("true", "35.5")).put("/forum/order/paid").then().statusCode(409);
        other().queryParam("order", orderId).body(entry(patch, 0)).put("/forum/order/entry").then().statusCode(200)
                .body("items[0].entries[0].paid", is(false));
        owner().queryParam("order", orderId).body(seen.formatted("true", "35.5")).put("/forum/order/paid").then().statusCode(200)
                .body("items[0].entries[0].paid", is(true));
    }

    @Test
    void updateReordersItemsAndKeepsTheirEntries() {
        var created = createOrder();
        long orderId = created.getLong("id");
        long hoodieM = created.getLong("items[0].id");
        long hoodieL = created.getLong("items[1].id");
        long patch = created.getLong("items[2].id");
        other().queryParam("order", orderId).body(entry(hoodieM, 2)).put("/forum/order/entry").then().statusCode(200);

        String reordered = "{\"title\":\"Hoodies\",\"items\":[{\"id\":" + patch + ",\"name\":\"Aufnäher\"},"
                + "{\"id\":" + hoodieM + ",\"name\":\"Hoodie M\",\"price\":35.5},"
                + "{\"id\":" + hoodieL + ",\"name\":\"Hoodie L\",\"price\":35.5}]}";
        owner().queryParam("order", orderId).body(reordered).post("/forum/order/update").then().statusCode(200)
                .body("items.id", contains((int) patch, (int) hoodieM, (int) hoodieL));
        // The new order is stored, not only returned, and entries stay with their item.
        other().queryParam("post", POST_ID).get("/forum/order").then().statusCode(200)
                .body("find { it.id == " + orderId + " }.items.name", contains("Aufnäher", "Hoodie M", "Hoodie L"))
                .body("find { it.id == " + orderId + " }.items[1].quantity", is(2));
        assertEquals(1, entryCount(orderId));
    }

    @Test
    void organizerMarksItemsAsOrderedWithDateAndTrackingLink() {
        var created = createOrder();
        long orderId = created.getLong("id");
        long hoodieM = created.getLong("items[0].id");
        long hoodieL = created.getLong("items[1].id");
        other().queryParam("order", orderId).body(entry(hoodieM, 1)).put("/forum/order/entry").then().statusCode(200);

        String ordered = "{\"itemIds\":[" + hoodieM + "," + hoodieL + "],\"ordered\":true,"
                + "\"orderedOn\":\"2026-12-01\",\"trackingLink\":\" https://track.example/123 \"}";
        other().queryParam("order", orderId).body(ordered).put("/forum/order/ordered").then().statusCode(403);
        owner().queryParam("order", orderId).body(ordered).put("/forum/order/ordered").then().statusCode(200)
                .body("items[0].orderedOn", is("2026-12-01"))
                .body("items[0].trackingLink", is("https://track.example/123"))
                .body("items[1].orderedOn", is("2026-12-01"))
                .body("items[2].orderedOn", org.hamcrest.Matchers.nullValue());

        // Members can no longer change entries of ordered items; the organizer still can.
        other().queryParam("order", orderId).body(entry(hoodieM, 2)).put("/forum/order/entry").then().statusCode(409);
        owner().queryParam("order", orderId).body(entryFor(hoodieM, 2, OTHER_ID)).put("/forum/order/entry").then().statusCode(200);

        // Without a date the day is today; editing the order keeps the mark.
        long patch = created.getLong("items[2].id");
        owner().queryParam("order", orderId).body("{\"itemIds\":[" + patch + "],\"ordered\":true}")
                .put("/forum/order/ordered").then().statusCode(200)
                .body("items[2].orderedOn", is(model.Forum.Orders.CollectiveOrder.today().toString()))
                .body("items[2].trackingLink", org.hamcrest.Matchers.nullValue());

        // Invalid requests.
        for (String body : new String[] {
                "{\"itemIds\":[" + hoodieM + "],\"ordered\":true,\"trackingLink\":\"javascript:alert(1)\"}",
                "{\"itemIds\":[" + hoodieM + "],\"ordered\":true,\"orderedOn\":\"2999-01-01\"}",
                "{\"itemIds\":[999999],\"ordered\":true}",
                "{\"itemIds\":[],\"ordered\":true}",
                "{\"itemIds\":[" + hoodieM + "]}" }) {
            owner().queryParam("order", orderId).body(body).put("/forum/order/ordered").then().statusCode(400);
        }

        // Taking the mark back clears day and link.
        owner().queryParam("order", orderId).body("{\"itemIds\":[" + hoodieM + "],\"ordered\":false}")
                .put("/forum/order/ordered").then().statusCode(200)
                .body("items[0].orderedOn", org.hamcrest.Matchers.nullValue())
                .body("items[0].trackingLink", org.hamcrest.Matchers.nullValue())
                .body("items[1].trackingLink", is("https://track.example/123"));
        other().queryParam("order", orderId).body(entry(hoodieM, 1)).put("/forum/order/entry").then().statusCode(200);
    }

    /** An order where orderOther has one hoodie in M and one in L, both ordered on 2026-12-01. */
    private static io.restassured.path.json.JsonPath createOrderedHoodies() {
        var created = createOrder();
        long orderId = created.getLong("id");
        long hoodieM = created.getLong("items[0].id");
        long hoodieL = created.getLong("items[1].id");
        for (long item : new long[] { hoodieM, hoodieL }) {
            other().queryParam("order", orderId).body(entry(item, 1)).put("/forum/order/entry").then().statusCode(200);
        }
        owner().queryParam("order", orderId)
                .body("{\"itemIds\":[" + hoodieM + "," + hoodieL + "],\"ordered\":true,\"orderedOn\":\"2026-12-01\"}")
                .put("/forum/order/ordered").then().statusCode(200);
        return created;
    }

    private static io.restassured.response.ValidatableResponse put(RequestSpecification user, long orderId, String action, String body) {
        return user.queryParam("order", orderId).body(body).put("/forum/order/" + action).then();
    }

    private static String delivered(long itemId, String day) {
        return "{\"itemIds\":[" + itemId + "],\"delivered\":true,\"deliveredOn\":\"" + day + "\"}";
    }

    private static final String HAND_OUT = "{\"userId\":" + OTHER_ID + ",\"handedOut\":true}";
    private static final String RECEIVED = "{\"received\":true}";

    @Test
    void organizerMarksOrderedItemsAsDeliveredWithDate() {
        var created = createOrderedHoodies();
        long orderId = created.getLong("id");
        long hoodieM = created.getLong("items[0].id");
        long patch = created.getLong("items[2].id");

        put(other(), orderId, "delivered", delivered(hoodieM, "2026-12-10")).statusCode(403);
        put(owner(), orderId, "delivered", delivered(patch, "2026-12-10")).statusCode(409);
        put(owner(), orderId, "delivered", delivered(hoodieM, "2026-11-30")).statusCode(400);
        put(owner(), orderId, "delivered", delivered(hoodieM, "2999-01-01")).statusCode(400);
        put(owner(), orderId, "delivered", delivered(999999, "2026-12-10")).statusCode(400);
        put(owner(), orderId, "delivered", "{\"itemIds\":[],\"delivered\":true}").statusCode(400);

        put(owner(), orderId, "delivered", delivered(hoodieM, "2026-12-10")).statusCode(200)
                .body("items[0].deliveredOn", is("2026-12-10"))
                .body("items[1].deliveredOn", org.hamcrest.Matchers.nullValue());
        // The order day cannot move behind the delivery.
        put(owner(), orderId, "ordered", "{\"itemIds\":[" + hoodieM + "],\"ordered\":true,\"orderedOn\":\"2026-12-11\"}").statusCode(400);
        // Without a date the day is today.
        put(owner(), orderId, "delivered", "{\"itemIds\":[" + hoodieM + "],\"delivered\":true}").statusCode(200)
                .body("items[0].deliveredOn", is(model.Forum.Orders.CollectiveOrder.today().toString()));
    }

    @Test
    void membersConfirmDeliveredItemsWithoutTheHandout() {
        var created = createOrderedHoodies();
        long orderId = created.getLong("id");
        put(other(), orderId, "received", RECEIVED).statusCode(409);

        put(owner(), orderId, "delivered", delivered(created.getLong("items[0].id"), "2026-12-10")).statusCode(200);
        put(as("orderVisitor"), orderId, "received", RECEIVED).statusCode(409); // ordered nothing
        put(other(), orderId, "received", "{}").statusCode(400);
        put(other(), orderId, "received", RECEIVED).statusCode(200)
                .body("items[0].entries[0].received", is(true))
                .body("items[0].entries[0].handedOut", is(false))
                .body("items[1].entries[0].received", is(false));
        put(other(), orderId, "received", "{\"received\":false}").statusCode(200)
                .body("items[0].entries[0].received", is(false));
    }

    @Test
    void organizerHandsOutDeliveredItemsPerMember() {
        var created = createOrderedHoodies();
        long orderId = created.getLong("id");
        put(owner(), orderId, "handout", HAND_OUT).statusCode(409); // nothing delivered
        put(owner(), orderId, "delivered", delivered(created.getLong("items[0].id"), "2026-12-10")).statusCode(200);
        put(other(), orderId, "handout", HAND_OUT).statusCode(403);
        put(owner(), orderId, "handout", "{\"userId\":722,\"handedOut\":true}").statusCode(404);
        put(owner(), orderId, "handout", HAND_OUT).statusCode(200)
                .body("items[0].entries[0].handedOut", is(true))
                .body("items[1].entries[0].handedOut", is(false));

        // Taking the handout back keeps the member's own confirmation.
        put(other(), orderId, "received", RECEIVED).statusCode(200);
        put(owner(), orderId, "handout", HAND_OUT.replace("true", "false")).statusCode(200)
                .body("items[0].entries[0].handedOut", is(false))
                .body("items[0].entries[0].received", is(true));
    }

    @Test
    void newQuantityOrTakingBackTheDeliveryResetsWhoGotTheItem() {
        var created = createOrderedHoodies();
        long orderId = created.getLong("id");
        long hoodieM = created.getLong("items[0].id");
        String[] resets = {
                "entry", entryFor(hoodieM, 3, OTHER_ID),
                "delivered", "{\"itemIds\":[" + hoodieM + "],\"delivered\":false}",
                "ordered", "{\"itemIds\":[" + hoodieM + "],\"ordered\":false}" };
        for (int i = 0; i < resets.length; i += 2) {
            put(owner(), orderId, "delivered", delivered(hoodieM, "2026-12-10")).statusCode(200);
            put(owner(), orderId, "handout", HAND_OUT).statusCode(200);
            put(other(), orderId, "received", RECEIVED).statusCode(200)
                    .body("items[0].entries[0].received", is(true));
            put(owner(), orderId, resets[i], resets[i + 1]).statusCode(200)
                    .body("items[0].entries[0].handedOut", is(false))
                    .body("items[0].entries[0].received", is(false));
        }
        owner().queryParam("post", POST_ID).get("/forum/order").then().statusCode(200)
                .body("find { it.id == " + orderId + " }.items[0].deliveredOn", org.hamcrest.Matchers.nullValue());
    }

    @Test
    void deleteRemovesOrderWithEntries() {
        var created = createOrder();
        long orderId = created.getLong("id");
        other().queryParam("order", orderId).body(entry(created.getLong("items[0].id"), 1))
                .put("/forum/order/entry").then().statusCode(200);
        other().queryParam("order", orderId).delete("/forum/order/delete").then().statusCode(403);
        owner().queryParam("order", orderId).delete("/forum/order/delete").then().statusCode(204);
        assertEquals(0, entryCount(orderId));
        owner().queryParam("order", orderId).delete("/forum/order/delete").then().statusCode(404);
    }

    @Test
    void hiddenPostsLookMissing() {
        other().queryParam("post", HIDDEN_POST_ID).get("/forum/order").then().statusCode(404);
        other().queryParam("post", HIDDEN_POST_ID).body(HOODIE_ORDER).post("/forum/order/create").then().statusCode(404);
    }

    @Transactional
    void insertPost(long id) {
        em.createNativeStatement("INSERT INTO \"FORUM_POSTS\" (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES ("
                + id + ",'Weg','<p>C</p>',0,0,0,0,720,720)").execute();
    }

    @Test
    void deletingThePostDeletesItsOrders() {
        insertPost(722);
        var created = owner().queryParam("post", 722).body(HOODIE_ORDER)
                .post("/forum/order/create").then().statusCode(201).extract().jsonPath();
        long orderId = created.getLong("id");
        other().queryParam("order", orderId).body(entry(created.getLong("items[0].id"), 1))
                .put("/forum/order/entry").then().statusCode(200);
        owner().body("{\"id\":722}").delete("/forum/post").then().statusCode(200);
        assertEquals(0, entryCount(orderId));
        owner().queryParam("order", orderId).post("/forum/order/close").then().statusCode(404);
    }

    @Test
    void anonymousUsersSeeNothing() {
        given().queryParam("post", POST_ID).get("/forum/order").then().statusCode(401);
    }

    // ── Requests as a signed-in user ──

    private static final java.util.Map<String, String> TOKENS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Request of a signed-in user (one login per user and run). */
    private static RequestSpecification as(String user) {
        String token = TOKENS.computeIfAbsent(user, u -> given().contentType(ContentType.JSON)
                .header("X-Requested-With", "test")
                .body("{\"userName\":\"" + u + "\",\"password\":\"test1234\"}")
                .post("/auth/login").then().statusCode(200).extract().cookie("wr_at"));
        return given().cookie("wr_at", token).header("X-Requested-With", "test").contentType(ContentType.JSON);
    }

    private static RequestSpecification owner() { return as("orderOwner"); }
    private static RequestSpecification other() { return as("orderOther"); }
}

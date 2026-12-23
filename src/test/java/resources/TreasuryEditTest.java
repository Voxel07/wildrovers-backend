package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class TreasuryEditTest {
    @Inject EntityManager em;

    static final int YEAR = LocalDate.now().getYear();

    @BeforeEach
    @Transactional
    void setup() {
        if (em.find(model.User.class, 760L) != null) return;
        addUser(760, "editBoard", "Vorstand");
        addUser(761, "editMemberA", "Mitglied");
        addUser(762, "editMemberB", "Mitglied");
        addUser(763, "editFreshman", "Frischling");
    }

    private void addUser(long id, String name, String role) {
        em.createNativeStatement("""
                INSERT INTO "USER"
                (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked)
                VALUES (:id,:email,:name,'test1234','Edit','Test',:role,true,0,false,false)
                """).setParameter("id", id).setParameter("email", name + "@t.l")
                .setParameter("name", name).setParameter("role", role).execute();
    }

    @Transactional
    boolean feePaid(long userId, int year) {
        return em.createQuery("SELECT COUNT(yf) FROM YearlyFee yf WHERE yf.user.id = :uid AND yf.feeYear = :year",
                Long.class).setParameter("uid", userId).setParameter("year", year).getSingleResult() > 0;
    }

    /** Other tests delete all users; fee rows of ours would block that. */
    @org.junit.jupiter.api.AfterEach
    void cleanup() {
        clearFees();
    }

    @Transactional
    void clearFees() {
        em.createStatement("DELETE FROM YearlyFee yf WHERE yf.user.id IN (761, 762)").execute();
        em.createStatement("DELETE FROM TreasuryEntry t WHERE t.partyUserId IN (761, 762)").execute();
    }

    private static Map<String, Object> fee(long memberId, int year) {
        Map<String, Object> body = new HashMap<>();
        body.put("direction", "IN");
        body.put("account", "BANK");
        body.put("amount", 30);
        body.put("date", LocalDate.now().toString());
        body.put("category", "MEMBER_FEE");
        body.put("description", "Mitgliedsbeitrag " + year);
        body.put("partyUserId", memberId);
        body.put("feeYear", year);
        return body;
    }

    private static Number post(Map<String, Object> body) {
        return given().contentType(ContentType.JSON).body(body)
                .post("/treasury").then().statusCode(201).extract().path("id");
    }

    @Test
    @TestSecurity(user = "editBoard", roles = "Vorstand")
    void boardEditsABookingAndKeepsWhoEnteredIt() {
        Number id = post(Map.of("direction", "OUT", "account", "BANK", "amount", 42.5,
                "date", LocalDate.now().toString(), "category", "EXPENSE",
                "description", "Gaskartuschen", "partyName", "Baumarkt"));

        given().contentType(ContentType.JSON)
                .body(Map.of("direction", "OUT", "account", "PAYPAL", "amount", 40,
                        "date", LocalDate.now().toString(), "category", "INVESTMENT",
                        "description", "Zelt", "partyName", "Outdoorladen"))
                .put("/treasury/" + id).then().statusCode(200)
                .body("account", is("PAYPAL")).body("amount", is(40.0f))
                .body("category", is("INVESTMENT")).body("description", is("Zelt"))
                .body("partyName", is("Outdoorladen"))
                .body("recordedByName", is("editBoard"))
                .body("updatedByName", is("editBoard")).body("updatedAt", notNullValue());
    }

    @Test
    @TestSecurity(user = "editBoard", roles = "Vorstand")
    void spendingPaidDirectlyToAShop() {
        Map<String, Object> body = new HashMap<>(Map.of("direction", "OUT", "account", "BANK", "amount", 89.9,
                "date", LocalDate.now().toString(), "category", "INVESTMENT",
                "description", "Kochset", "partyName", "Globetrotter", "directPayment", true));
        Number id = post(body);
        given().get("/treasury").then().statusCode(200)
                .body("entries.find { it.id == " + id + " }.directPayment", is(true))
                .body("entries.find { it.id == " + id + " }.partyName", is("Globetrotter"))
                .body("entries.find { it.id == " + id + " }.partyUserId", is((Object) null));

        // Back to money a person received: the flag goes with the edit.
        body.put("directPayment", false);
        body.put("partyName", "Kassenwart privat");
        given().contentType(ContentType.JSON).body(body).put("/treasury/" + id).then().statusCode(200)
                .body("directPayment", is(false)).body("partyName", is("Kassenwart privat"));

        // A direct payment names the shop, never a member, and is only for spending.
        body.put("directPayment", true);
        body.put("partyUserId", 761);
        given().contentType(ContentType.JSON).body(body).put("/treasury/" + id).then().statusCode(400);
        body.remove("partyUserId");
        body.put("partyName", " ");
        given().contentType(ContentType.JSON).body(body).put("/treasury/" + id).then().statusCode(400);
        body.put("partyName", "Globetrotter");
        body.put("direction", "IN");
        body.put("category", "DONATION");
        given().contentType(ContentType.JSON).body(body).put("/treasury/" + id).then().statusCode(400);
        given().delete("/treasury/" + id).then().statusCode(204);
    }

    @Test
    @TestSecurity(user = "editBoard", roles = "Vorstand")
    void changingTheMemberMovesThePaidMark() {
        clearFees();
        Number id = post(fee(761, YEAR));
        assertTrue(feePaid(761, YEAR));

        given().contentType(ContentType.JSON).body(fee(762, YEAR))
                .put("/treasury/" + id).then().statusCode(200)
                .body("partyName", is("editMemberB")).body("feeMarked", is(true));
        assertFalse(feePaid(761, YEAR));
        assertTrue(feePaid(762, YEAR));

        // Another year for the same member moves the mark between the years.
        given().contentType(ContentType.JSON).body(fee(762, YEAR + 1))
                .put("/treasury/" + id).then().statusCode(200).body("feeMarked", is(true));
        assertFalse(feePaid(762, YEAR));
        assertTrue(feePaid(762, YEAR + 1));

        // No longer a member fee: the mark is removed.
        Map<String, Object> donation = fee(762, YEAR + 1);
        donation.put("category", "DONATION");
        donation.put("description", "Spende");
        given().contentType(ContentType.JSON).body(donation)
                .put("/treasury/" + id).then().statusCode(200)
                .body("feeMarked", is(false)).body("feeYear", is((Object) null));
        assertFalse(feePaid(762, YEAR + 1));
    }

    @Test
    @TestSecurity(user = "editBoard", roles = "Vorstand")
    void theMarkPassesToAnotherBookingOfTheSameFee() {
        clearFees();
        Number first = post(fee(761, YEAR));
        Number second = post(fee(761, YEAR));
        assertTrue(feePaid(761, YEAR));

        // The first booking set the mark; moving it to another member leaves the second one holding A's fee.
        given().contentType(ContentType.JSON).body(fee(762, YEAR))
                .put("/treasury/" + first).then().statusCode(200).body("feeMarked", is(true));
        assertTrue(feePaid(761, YEAR));
        assertTrue(feePaid(762, YEAR));
        given().delete("/treasury/" + second).then().statusCode(204);
        assertFalse(feePaid(761, YEAR));
    }

    @Test
    @TestSecurity(user = "editBoard", roles = "Vorstand")
    void keepingTheSameFeeKeepsTheMark() {
        clearFees();
        Number id = post(fee(761, YEAR));
        Map<String, Object> changed = fee(761, YEAR);
        changed.put("amount", 25);
        changed.put("account", "PAYPAL");
        given().contentType(ContentType.JSON).body(changed)
                .put("/treasury/" + id).then().statusCode(200).body("feeMarked", is(true));
        assertTrue(feePaid(761, YEAR));
    }

    @Test
    @TestSecurity(user = "editBoard", roles = "Vorstand")
    void invalidOrMissingBookings() {
        Number id = post(Map.of("direction", "IN", "account", "BANK", "amount", 10,
                "date", LocalDate.now().toString(), "category", "DONATION",
                "description", "Spende", "partyName", "Oma"));
        given().contentType(ContentType.JSON)
                .body(Map.of("direction", "IN", "account", "BANK", "amount", -5,
                        "date", LocalDate.now().toString(), "category", "DONATION",
                        "description", "Spende", "partyName", "Oma"))
                .put("/treasury/" + id).then().statusCode(400);
        given().contentType(ContentType.JSON)
                .body(Map.of("direction", "IN", "account", "BANK", "amount", 5,
                        "date", LocalDate.now().toString(), "category", "DONATION",
                        "description", "Spende", "partyName", "Oma"))
                .put("/treasury/999999").then().statusCode(404);
    }

    /** The account behind a booking may be gone (hard delete) or renamed (soft delete). */
    @Test
    @TestSecurity(user = "editBoard", roles = "Vorstand")
    void bookingsOfDeletedMembersKeepTheirNameWhenEdited() {
        createLeaver();
        Number id = post(fee(764, 2012));
        try {
            Map<String, Object> changed = fee(764, 2012);
            changed.put("amount", 35);
            given().queryParam("deleteEvents", false).delete("/user/764").then().statusCode(200);
            given().contentType(ContentType.JSON).body(changed).put("/treasury/" + id).then().statusCode(200)
                    .body("partyName", is("editLeaver")).body("amount", is(35.0f));

            given().queryParam("hardDelete", true).delete("/user/764").then().statusCode(200);
            changed.put("amount", 40);
            given().contentType(ContentType.JSON).body(changed).put("/treasury/" + id).then().statusCode(200)
                    .body("partyName", is("editLeaver")).body("partyUserId", is(764)).body("amount", is(40.0f));

            // Another booking cannot be moved to an account that does not exist.
            Number other = post(fee(761, 2012));
            given().contentType(ContentType.JSON).body(changed).put("/treasury/" + other).then().statusCode(400);
        } finally {
            given().delete("/treasury/" + id);
        }
    }

    @Transactional
    void createLeaver() {
        addUser(764, "editLeaver", "Mitglied");
    }

    @Test
    @TestSecurity(user = "editFreshman", roles = "Frischling")
    void teamMembersCannotEdit() {
        given().contentType(ContentType.JSON)
                .body(Map.of("direction", "IN", "account", "BANK", "amount", 5,
                        "date", LocalDate.now().toString(), "category", "DONATION",
                        "description", "Spende", "partyName", "Oma"))
                .put("/treasury/1").then().statusCode(403);
    }

    @Test
    @TestSecurity(user = "editBoard", roles = "Vorstand")
    void editedBookingsChangeTheBalance() {
        clearFees();
        float before = given().get("/treasury").then().statusCode(200).extract().path("balance");
        Number id = post(fee(761, YEAR));
        Map<String, Object> changed = fee(761, YEAR);
        changed.put("amount", 50);
        given().contentType(ContentType.JSON).body(changed).put("/treasury/" + id).then().statusCode(200);
        float after = given().get("/treasury").then().statusCode(200).extract().path("balance");
        assertEquals(50f, after - before, 0.001f);
    }
}

package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.FeeRound;
import model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import orm.FeeOrm;
import orm.TreasuryOrm;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class FeeResourceTest {
    private static final long BOARD = 650;
    private static final long MEMBER = 651;
    private static final long FRESHMAN = 652;
    private static final long VISITOR = 653;
    private static final long FORMER = 654;
    private static final long SECOND = 655;
    /** Promoted from Frischling to Mitglied on 2010-06-01: 2010 is free, 2011 is due. */
    private static final long NEWBIE = 656;

    @Inject EntityManager em;
    @Inject FeeOrm fees;
    @Inject TreasuryOrm treasury;

    @BeforeEach
    @Transactional
    void setup() {
        if (em.find(User.class, BOARD) != null) return;
        addUser(BOARD, "feeBoard", "Vorstand", true);
        addUser(MEMBER, "feeMember", "Mitglied", true);
        addUser(FRESHMAN, "feeFreshman", "Frischling", true);
        addUser(VISITOR, "feeVisitor", "Besucher", true);
        addUser(FORMER, "feeFormer", "Mitglied", false);
        addUser(SECOND, "feeSecond", "Mitglied", true);
        addUser(NEWBIE, "feeNewbie", "Mitglied", true);
        em.createNativeQuery("UPDATE \"USER\" SET memberSince = DATE '2010-06-01' WHERE id = " + NEWBIE).executeUpdate();
        em.createNativeQuery("""
                INSERT INTO "FORUM_CATEGORY" (id,category,creationDate,topicCount,position,visibility,user_id)
                VALUES (650,'Verein',0,1,65,'Besucher',650)
                """).executeUpdate();
        em.createNativeQuery("""
                INSERT INTO "FORUM_TOPIC" (id,topic,creationDate,postCount,views,user_id,category_id,special_type)
                VALUES (650,'Mitgliedsbeiträge',0,0,0,650,650,'FEES')
                """).executeUpdate();
    }

    /** Other tests delete all accounts; fee marks and reports would block that. */
    @org.junit.jupiter.api.AfterEach
    @Transactional
    void cleanup() {
        em.createNativeQuery("DELETE FROM YEARLY_FEE WHERE user_id BETWEEN 650 AND 656").executeUpdate();
        em.createNativeQuery("DELETE FROM FEE_CLAIM WHERE user_id BETWEEN 650 AND 656").executeUpdate();
    }

    private void addUser(long id, String name, String role, boolean active) {
        em.createNativeQuery("""
                INSERT INTO "USER"
                (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked)
                VALUES (:id,:email,:name,'test1234','Fee','Test',:role,:active,0,false,false)
                """).setParameter("id", id).setParameter("email", name + "@t.l").setParameter("name", name)
                .setParameter("role", role).setParameter("active", active).executeUpdate();
    }

    @Transactional
    User user(long id) {
        return em.find(User.class, id);
    }

    /** A round for a year no other test uses, created directly (the resource only allows near years). */
    @Transactional
    FeeRound round(int year) {
        return fees.createRound(year, new BigDecimal("30.00"), null, em.find(User.class, BOARD));
    }

    @Test
    @TestSecurity(user = "feeBoard", roles = "Vorstand")
    void boardStartsAYearApprovesReportsAndTheFeeIsBookedAndMarked() {
        int year = LocalDate.now().getYear();
        Number postId = given().contentType(ContentType.JSON)
                .body(Map.of("year", year, "amount", 30, "text", "IBAN DE00 1234\n<b>Danke</b>"))
                .post("/fees/rounds").then().statusCode(201).body("year", is(year))
                .extract().path("postId");
        given().contentType(ContentType.JSON).body(Map.of("year", year, "amount", 30))
                .post("/fees/rounds").then().statusCode(409);
        given().queryParam("post", postId).get("/forum/post").then().statusCode(200)
                .body("[0].title", is("Mitgliedsbeitrag " + year))
                .body("[0].content", containsString("IBAN DE00 1234"))
                .body("[0].content", not(containsString("<b>")));
        given().get("/fees/topic").then().statusCode(200).body("exists", is(true)).body("topicId", is(650))
                .body("rounds.year", hasItems(year));

        String view = "/fees/for-post/" + postId;
        Number roundId = given().get(view).then().statusCode(200)
                .header("Cache-Control", is("private, no-store"))
                .body("canManage", is(true)).body("amount", is(30.0f))
                .body("members.userName", hasItems("feeBoard", "feeMember", "feeSecond"))
                .body("members.find { it.userName == 'feeFreshman' }", nullValue())
                .body("members.find { it.userName == 'feeVisitor' }", nullValue())
                .body("members.find { it.userName == 'feeFormer' }", nullValue())
                .body("members.find { it.userName == 'feeMember' }.status", is("OPEN"))
                .extract().path("id");
        long round = roundId.longValue();

        // The member reports; the board sees the details and approves with the report's account and date.
        LocalDate paidOn = LocalDate.now().minusDays(3);
        fees.claim(round, user(MEMBER), "PAYPAL", paidOn, "per Freunde");
        given().get(view).then().statusCode(200).body("pending", is(1))
                .body("members[0].userName", is("feeMember"))
                .body("members[0].status", is("PENDING"))
                .body("members[0].account", is("PAYPAL"))
                .body("members[0].note", is("per Freunde"));
        given().contentType(ContentType.JSON).body("{}")
                .post("/fees/rounds/" + round + "/members/" + MEMBER + "/approve").then().statusCode(200)
                .body("members.find { it.userName == 'feeMember' }.status", is("PAID"))
                .body("members.find { it.userName == 'feeMember' }.paidAt", notNullValue())
                .body("members.find { it.userName == 'feeMember' }.markedByName", is("feeBoard"))
                .body("pending", is(0));
        assertTrue(treasury.feePaid(MEMBER, year));
        given().get("/treasury").then().statusCode(200)
                .body("entries.find { it.partyUserId == " + MEMBER + " && it.feeYear == " + year + " }.category", is("MEMBER_FEE"))
                .body("entries.find { it.partyUserId == " + MEMBER + " && it.feeYear == " + year + " }.account", is("PAYPAL"))
                .body("entries.find { it.partyUserId == " + MEMBER + " && it.feeYear == " + year + " }.date", is(paidOn.toString()))
                .body("entries.find { it.partyUserId == " + MEMBER + " && it.feeYear == " + year + " }.amount", is(30.0f))
                .body("entries.find { it.partyUserId == " + MEMBER + " && it.feeYear == " + year + " }.feeMarked", is(true));
        // Paid twice is refused, for the board and for the member.
        given().contentType(ContentType.JSON).body("{}")
                .post("/fees/rounds/" + round + "/members/" + MEMBER + "/approve").then().statusCode(409);
        assertEquals(409, assertThrows(jakarta.ws.rs.WebApplicationException.class,
                () -> fees.claim(round, user(MEMBER), "BANK", paidOn, null)).getResponse().getStatus());

        // Rejecting keeps the report with the reason; the member can report again.
        fees.claim(round, user(SECOND), "BANK", LocalDate.now(), null);
        given().contentType(ContentType.JSON).body(Map.of("reason", ""))
                .post("/fees/rounds/" + round + "/members/" + SECOND + "/reject").then().statusCode(400);
        given().contentType(ContentType.JSON).body(Map.of("reason", "Nicht auf dem Konto"))
                .post("/fees/rounds/" + round + "/members/" + SECOND + "/reject").then().statusCode(200)
                .body("members.find { it.userName == 'feeSecond' }.status", is("REJECTED"))
                .body("members.find { it.userName == 'feeSecond' }.rejectReason", is("Nicht auf dem Konto"));
        assertFalse(treasury.feePaid(SECOND, year));

        // The board marks a payment directly, without a report, with its own amount.
        given().contentType(ContentType.JSON).body(Map.of("amount", 15, "account", "BANK", "date", LocalDate.now().toString()))
                .post("/fees/rounds/" + round + "/members/" + SECOND + "/approve").then().statusCode(200)
                .body("members.find { it.userName == 'feeSecond' }.status", is("PAID"))
                .body("paid", is(2));
        given().contentType(ContentType.JSON).body(Map.of("amount", 25))
                .put("/fees/rounds/" + round).then().statusCode(200).body("amount", is(25.0f));

        // Deleting the booking in the Teamkasse takes the mark away again.
        Number booking = given().get("/treasury").then().statusCode(200)
                .extract().path("entries.find { it.partyUserId == " + SECOND + " && it.feeYear == " + year + " }.id");
        given().delete("/treasury/" + booking).then().statusCode(204);
        given().get(view).then().statusCode(200)
                .body("members.find { it.userName == 'feeSecond' }.status", is("OPEN"));

        // A deleted post leaves the year and its payments; the year can get a new post.
        given().contentType(ContentType.JSON).body(Map.of("id", postId)).delete("/forum/post").then()
                .statusCode(org.hamcrest.Matchers.anyOf(is(200), is(204)));
        assertNull(fees.findRound(round).getForumPostId());
        Number newPost = given().contentType(ContentType.JSON).body(Map.of("year", year, "amount", 30))
                .post("/fees/rounds").then().statusCode(201).body("id", is(roundId.intValue())).extract().path("postId");
        given().get("/fees/for-post/" + newPost).then().statusCode(200)
                .body("members.find { it.userName == 'feeMember' }.status", is("PAID"));
    }

    @Test
    @TestSecurity(user = "feeMember", roles = "Mitglied")
    void membersReportTheirOwnPaymentButCannotApprove() {
        FeeRound round = round(2001);
        String base = "/fees/rounds/" + round.getId();
        fees.claim(round.getId(), user(SECOND), "BANK", LocalDate.of(2001, 2, 1), "bar beim Treffen");

        given().contentType(ContentType.JSON).body(Map.of("account", "BANK", "paidOn", LocalDate.now().plusDays(1).toString()))
                .post(base + "/claim").then().statusCode(400);
        given().contentType(ContentType.JSON).body(Map.of("account", "CASH", "paidOn", "2001-03-01"))
                .post(base + "/claim").then().statusCode(400);
        given().contentType(ContentType.JSON).body(Map.of("account", "BANK", "paidOn", "2001-03-01", "note", "Überweisung"))
                .post(base + "/claim").then().statusCode(200)
                .body("canManage", is(false))
                .body("mine.status", is("PENDING")).body("mine.note", is("Überweisung"))
                // Other members' report details stay with the board.
                .body("members.find { it.userName == 'feeSecond' }.status", is("PENDING"))
                .body("members.find { it.userName == 'feeSecond' }.note", nullValue())
                .body("members.find { it.userName == 'feeSecond' }.account", nullValue());
        assertFalse(treasury.feePaid(MEMBER, 2001));

        given().contentType(ContentType.JSON).body("{}")
                .post(base + "/members/" + MEMBER + "/approve").then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("reason", "x"))
                .post(base + "/members/" + SECOND + "/reject").then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("year", 2026, "amount", 30))
                .post("/fees/rounds").then().statusCode(403);
        given().get("/fees/topic").then().statusCode(403);

        given().delete(base + "/claim").then().statusCode(200).body("mine.status", is("OPEN"));
        given().delete(base + "/claim").then().statusCode(404);
        given().get("/fees/for-post/999999").then().statusCode(204);
    }

    @Test
    @TestSecurity(user = "feeFreshman", roles = "Frischling")
    void freshmenAndNewMembersDoNotOweTheFee() {
        // 2010: the year feeNewbie became a member is free; Frischlinge never pay.
        FeeRound joined = round(2010);
        given().get("/fees/for-post/" + joined.getForumPostId()).then().statusCode(200)
                .body("members.userName", hasItems("feeBoard", "feeMember", "feeSecond"))
                .body("members.find { it.userName == 'feeFreshman' }", nullValue())
                .body("members.find { it.userName == 'feeNewbie' }", nullValue())
                .body("mine", nullValue())
                .body("exempt", containsString("Frischling"));
        given().contentType(ContentType.JSON).body(Map.of("account", "BANK", "paidOn", "2010-03-01"))
                .post("/fees/rounds/" + joined.getId() + "/claim").then().statusCode(409)
                .body(containsString("Frischling"));
        assertEquals(409, assertThrows(jakarta.ws.rs.WebApplicationException.class,
                () -> fees.claim(joined.getId(), user(NEWBIE), "BANK", LocalDate.of(2010, 7, 1), null))
                .getResponse().getStatus());
        FeeOrm.RoundView newbieView = fees.view(joined, user(NEWBIE));
        assertNull(newbieView.mine());
        assertTrue(newbieView.exempt().contains("2011"), newbieView.exempt());

        // 2011: the first year feeNewbie pays.
        FeeRound next = round(2011);
        given().get("/fees/for-post/" + next.getForumPostId()).then().statusCode(200)
                .body("members.find { it.userName == 'feeNewbie' }.status", is("OPEN"))
                .body("members.find { it.userName == 'feeFreshman' }", nullValue());
        fees.claim(next.getId(), user(NEWBIE), "BANK", LocalDate.of(2011, 2, 1), null);
        assertNull(fees.view(next, user(NEWBIE)).exempt());
    }

    @Test
    void promotionToMemberMakesTheRunningYearFree() {
        int year = LocalDate.now().getYear();
        User u = new User();
        u.setRole("Frischling");
        assertNull(u.getMemberSince());
        assertFalse(u.owesFee(year));
        u.setRole("Mitglied");
        assertEquals(LocalDate.now(), u.getMemberSince());
        assertFalse(u.owesFee(year));
        assertTrue(u.owesFee(year + 1));
        // Moving on to Vorstand keeps the date.
        u.setMemberSince(LocalDate.of(2020, 1, 1));
        u.setRole("Vorstand");
        assertEquals(LocalDate.of(2020, 1, 1), u.getMemberSince());
        assertTrue(u.owesFee(year));

        // Accounts created as members (or members from before the date was kept) owe every year.
        User old = new User();
        old.setRole("Mitglied");
        assertNull(old.getMemberSince());
        assertTrue(old.owesFee(year));
        old.setRole("Besucher");
        assertFalse(old.owesFee(year));
    }

    @Test
    @TestSecurity(user = "feeVisitor", roles = "Besucher")
    void guestsCannotSeeTheFeeList() {
        FeeRound round = round(2002);
        given().get("/fees/for-post/" + round.getForumPostId()).then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("account", "BANK", "paidOn", "2002-01-01"))
                .post("/fees/rounds/" + round.getId() + "/claim").then().statusCode(403);
    }

    @Test
    void signedOutUsersCannotSeeTheFeeList() {
        given().get("/fees/for-post/1").then().statusCode(401);
    }

    @Test
    void postContentEscapesTheBoardsText() {
        String html = FeeOrm.postContent(2026, new BigDecimal("30.00"), "<script>x</script>\n\nZeile 2");
        assertTrue(html.startsWith("<p>&lt;script&gt;x&lt;/script&gt;</p><p>Zeile 2</p>"), html);
        assertTrue(html.contains("30,00"), html);
    }
}

package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.quarkus.mailer.MockMailbox;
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
class UserResourceTest {
    @Inject EntityManager em;
    @Inject MockMailbox mailbox;

    @BeforeEach @Transactional
    void setup() {
        mailbox.clear();
        ForumTestData.clear(em);
        em.createNativeStatement("DELETE FROM \"EMAIL_SEND_LOG\"").execute();
        em.createNativeStatement("DELETE FROM \"GALLERY\"").execute();
        em.createNativeStatement("DELETE FROM \"SECRET\"").execute();
        em.createNativeStatement("DELETE FROM \"USER\"").execute();
        em.flush();

        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES (100,'besucher@test.local','testBesucher','Besucher','Test','Besucher',true,0,false,false),(101,'frischling@test.local','testFrischling','Frischling','Test','Frischling',true,0,true,false),(102,'mitglied@test.local','testMitglied','Mitglied','Test','Mitglied',true,0,true,false),(103,'vorstand@test.local','testVorstand','Vorstand','Test','Vorstand',true,0,true,false),(104,'admin@test.local','testAdmin','Admin','Test','Admin',true,0,true,false)").execute();
        String hash = tools.TestPasswords.hash("test1234");
        em.createNativeStatement("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,user_id) VALUES (100,'" + hash + "',true,'v-b',100),(101,'" + hash + "',true,'v-f',101),(102,'" + hash + "',true,'v-m',102),(103,'" + hash + "',true,'v-v',103),(104,'" + hash + "',true,'v-a',104)").execute();
        String unverifiedHash = tools.TestPasswords.hash("correct-password");
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES (105,'unverified@test.local','unverifiedUser','Unverified','Test','Besucher',true,0,false,false)").execute();
        em.createNativeStatement("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,verificationTimestamp,user_id) VALUES (105,:password,false,'old-code',0,105)")
                .setParameter("password", unverifiedHash).execute();
        em.createNativeStatement("INSERT INTO \"FORUM_CATEGORY\" (id,category,creationDate,topicCount,position,visibility,user_id) VALUES (100,'Testkategorie',0,0,0,'Besucher',104)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_TOPIC\" (id,topic,creationDate,postCount,views,user_id,category_id) VALUES (100,'Testthema',0,0,0,104,100)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_POSTS\" (id,title,content,creationDate,likes,dislikes,answerCount,user_id,topic_id) VALUES (100,'Testbeitrag','<p>Inhalt</p>',0,0,0,0,104,100)").execute();
        em.createNativeStatement("INSERT INTO \"FORUM_ANSWERS\" (id,content,creationDate,likes,dislikes,user_id,post_id) VALUES (100,'<p>Antwort</p>',0,0,0,104,100)").execute();
        em.flush();
    }

    /** One column of an account as committed; null when there is no such account. */
    private Object column(long id, String column) {
        return io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().call(() -> em
                .createNativeQuery("SELECT " + column + " FROM \"USER\" WHERE id = " + id)
                .getResultStream().findFirst().orElse(null));
    }

    // Role-based access for GET /user/me
    @Test @TestSecurity(user="testBesucher",roles={"Besucher"}) void getMe_visitor() { given().get("/user/me").then().statusCode(200); }
    @Test @TestSecurity(user="testFrischling",roles={"Frischling"}) void getMe_frischling() { given().get("/user/me").then().statusCode(200); }
    @Test @TestSecurity(user="testMitglied",roles={"Mitglied"}) void getMe_member() { given().get("/user/me").then().statusCode(200); }
    @Test @TestSecurity(user="testVorstand",roles={"Vorstand"}) void getMe_vorstand() { given().get("/user/me").then().statusCode(200); }
    @Test @TestSecurity(user="testAdmin",roles={"Admin"}) void getMe_admin() { given().get("/user/me").then().statusCode(200); }
    @Test void getMe_unauth() { given().get("/user/me").then().statusCode(401); }

    // Role-based access for the user list
    @Test @TestSecurity(user="testAdmin",roles={"Admin"}) void getUserPage_admin() { given().get("/user/page").then().statusCode(200); }
    @Test @TestSecurity(user="testVorstand",roles={"Vorstand"}) void getUserPage_vorstand() { given().get("/user/page").then().statusCode(200); }
    @Test @TestSecurity(user="testBesucher",roles={"Besucher"}) void getUserPage_visitor() { given().get("/user/page").then().statusCode(403); }
    @Test @TestSecurity(user="testFrischling",roles={"Frischling"}) void getUserPage_frischling() { given().get("/user/page").then().statusCode(403); }
    @Test @TestSecurity(user="testMitglied",roles={"Mitglied"}) void getUserPage_member() { given().get("/user/page").then().statusCode(403); }

    @Test @TestSecurity(user = "testAdmin", roles = "Admin")
    void adminUsersArePagedAndForumActivityRemainsAvailableSeparately() {
        given().queryParam("page", 1).queryParam("size", 2).get("/user/page").then().statusCode(200)
                .body("total", is(6)).body("items.size()", is(2)).body("items[0].id", is(102));
        given().queryParam("page", 5).queryParam("size", 2).get("/user/page").then().statusCode(200)
                .body("page", is(2)).body("items[0].id", is(104));
        given().get("/user/forum-activity").then().statusCode(200)
                .body("find { it.id == 104 }.forumPostCount", is(1))
                .body("find { it.id == 104 }.email", nullValue());
    }

    @Test @TestSecurity(user = "testAdmin", roles = "Admin")
    void adminUserPageSearchesUserNameAndName() {
        given().queryParam("q", "TESTvorst").get("/user/page").then().statusCode(200)
                .body("total", is(1)).body("items[0].id", is(103));
        given().queryParam("q", " mitglied test ").get("/user/page").then().statusCode(200)
                .body("total", is(1)).body("items[0].id", is(102));
        given().queryParam("q", "unverif").get("/user/page").then().statusCode(200)
                .body("items[0].id", is(105));
        // LIKE wildcards are matched literally.
        given().queryParam("q", "%").get("/user/page").then().statusCode(200).body("total", is(0));
        given().queryParam("q", "x".repeat(101)).get("/user/page").then().statusCode(400);
    }

    @Test @TestSecurity(user = "testBesucher", roles = "Besucher")
    void everyoneSetsTheirJoinDateAndCanResetIt() {
        given().contentType("application/json").body("{\"joinedOn\":\"2015-04-01\"}").post("/user/me/profile")
                .then().statusCode(200).body("joinedOn", is("2015-04-01"));
        given().get("/user/me").then().statusCode(200).body("joinedOn", is("2015-04-01"));
        given().contentType("application/json").body("{\"joinedOn\":\"2999-01-01\"}").post("/user/me/profile")
                .then().statusCode(400);
        given().contentType("application/json").body("{\"joinedOn\":\"1850-01-01\"}").post("/user/me/profile")
                .then().statusCode(400);
        // Left out (null): the registration date is shown again.
        given().contentType("application/json").body("{}").post("/user/me/profile")
                .then().statusCode(200).body("joinedOn", nullValue());
    }

    @Test @TestSecurity(user = "testFrischling", roles = "Frischling")
    void everyoneSetsTheirBannerTextAndColor() {
        given().contentType("application/json").body("{\"ribbon\":\" <b>Sani</b> \",\"ribbonColor\":\"#2E7D32\"}")
                .post("/user/me/profile").then().statusCode(200)
                .body("ribbon", is("Sani")).body("ribbonColor", is("#2e7d32"));
        given().get("/user/members").then().statusCode(200)
                .body("find { it.id == 101 }.ribbon", is("Sani"))
                .body("find { it.id == 101 }.ribbonColor", is("#2e7d32"));
        given().contentType("application/json").body("{\"ribbon\":\"1234567890123456\"}").post("/user/me/profile")
                .then().statusCode(400);
        given().contentType("application/json").body("{\"ribbon\":\"Sani\",\"ribbonColor\":\"red;x:url(y)\"}")
                .post("/user/me/profile").then().statusCode(400);
        // Left out: no banner and the default color.
        given().contentType("application/json").body("{}").post("/user/me/profile").then().statusCode(200)
                .body("ribbon", nullValue()).body("ribbonColor", nullValue());
    }

    @Test @TestSecurity(user = "testMitglied", roles = "Mitglied")
    void teamMembersSeeTheJoinDate() {
        given().contentType("application/json").body("{\"joinedOn\":\"2018-06-15\"}").post("/user/me/profile")
                .then().statusCode(200);
        given().get("/user/members").then().statusCode(200)
                .body("find { it.id == 102 }.joinedOn", is("2018-06-15"));
    }

    @Test @TestSecurity(user = "testMitglied", roles = "Mitglied")
    void adminPagesRequireAnAdministrativeRole() {
        given().get("/user/page").then().statusCode(403);
        given().get("/user/forum-activity").then().statusCode(403);
    }

    // Update user (POST /user)
    @Test @TestSecurity(user="testAdmin",roles={"Admin"}) void updateUser_admin() {
        given().contentType(ContentType.JSON).body("{\"id\":100,\"userName\":\"testBesucher\",\"email\":\"besucher@test.local\",\"firstName\":\"U\",\"lastName\":\"V\",\"role\":\"Besucher\",\"isActive\":true,\"password\":\"test1234\"}").post("/user").then().statusCode(200);
        assertEquals("U", column(100, "firstName"));
    }
    @Test @TestSecurity(user="testBesucher",roles={"Besucher"}) void updateUser_visitor() { given().contentType(ContentType.JSON).body("{}").post("/user").then().statusCode(403); }

    @Test @TestSecurity(user="testAdmin",roles={"Admin"})
    void aPasswordThatLooksLikeAHashIsSetLikeAnyOther() {
        String password = "$2-is-how-it-starts";
        given().contentType(ContentType.JSON).body(java.util.Map.of("id", 100, "password", password))
                .post("/user").then().statusCode(200);
        given().contentType(ContentType.JSON).body(java.util.Map.of("userName", "testBesucher", "password", password))
                .header("X-Requested-With", "test").post("/auth/login").then().statusCode(200);
    }

    @Test @TestSecurity(user="testAdmin",roles={"Admin"})
    void aChangedEmailIsTrimmedAndValidated() {
        for (String bad : new String[] { "not-an-address", "a b@test.local" }) {
            given().contentType(ContentType.JSON).body(java.util.Map.of("id", 100, "email", bad)).post("/user")
                    .then().statusCode(400).body("message", is("Bitte gib eine gültige E-Mail-Adresse ein."));
        }
        assertEquals("besucher@test.local", column(100, "email"));
        given().contentType(ContentType.JSON).body(java.util.Map.of("id", 100, "email", "  new@test.local "))
                .post("/user").then().statusCode(200);
        assertEquals("new@test.local", column(100, "email"));
    }

    /** The fee fields are computed by the server; the entity's own spellings of them stay internal. */
    @Test @TestSecurity(user="testMitglied",roles={"Mitglied"})
    void theOwnAccountNamesEachStateOnce() {
        given().get("/user/me").then().statusCode(200).body("isActive", is(true)).body("hasPaidCurrentYear", is(false))
                .body("$", org.hamcrest.Matchers.not(org.hamcrest.Matchers.anyOf(org.hamcrest.Matchers.hasKey("active"),
                        org.hamcrest.Matchers.hasKey("yearlyFeePaid"), org.hamcrest.Matchers.hasKey("yearlyFees"),
                        org.hamcrest.Matchers.hasKey("password"))));
    }

    // Register (PUT /user)
    @Test void register_valid() {
        given().contentType(ContentType.JSON).body("{\"userName\":\"nu1\",\"email\":\"nu1@t.l\",\"password\":\"test1234\",\"firstName\":\"N\",\"lastName\":\"U\"}").put("/user").then().statusCode(201);
    }
    @Test void register_duplicate() {
        given().contentType(ContentType.JSON).body("{\"userName\":\"nu2\",\"email\":\"besucher@test.local\",\"password\":\"test1234\",\"firstName\":\"N\",\"lastName\":\"U\"}").put("/user").then().statusCode(201);
        assertEquals(6L, io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().call(() ->
                em.createQuery("SELECT COUNT(u) FROM User u", Long.class).getSingleResult()));
    }

    // Delete user
    @Test @TestSecurity(user="testAdmin",roles={"Admin"}) void deleteUser_admin() {
        given().delete("/user/101").then().statusCode(200);
        assertEquals("geloescht-101", column(101, "userName"));
    }
    @Test @TestSecurity(user="testVorstand",roles={"Vorstand"}) void deleteUser_vorstand() {
        given().delete("/user/102").then().statusCode(200);
        assertEquals("geloescht-102", column(102, "userName"));
    }
    @Test @TestSecurity(user="testBesucher",roles={"Besucher"}) void deleteUser_visitor() {
        given().delete("/user/104").then().statusCode(403);
        assertEquals("testAdmin", column(104, "userName"));
    }
    @Test @TestSecurity(user="testMitglied",roles={"Mitglied"}) void deleteUser_member() {
        given().delete("/user/104").then().statusCode(403);
        assertEquals("testAdmin", column(104, "userName"));
    }
    @Test @TestSecurity(user="testAdmin",roles={"Admin"}) void deleteUser_onlyPosts() {
        given().queryParam("deleteAccount", false).queryParam("deletePosts", true).delete("/user/104").then().statusCode(200);
        assertEquals("testAdmin", column(104, "userName"));
    }
    @Test @TestSecurity(user="testAdmin",roles={"Admin"}) void deleteUser_allData() {
        given().queryParam("deleteAccount", true).queryParam("deleteEvents", true).queryParam("deletePosts", true).queryParam("deleteGallery", true).delete("/user/101").then().statusCode(200);
        assertEquals("geloescht-101", column(101, "userName"));
    }

    // Profile update
    @Test @TestSecurity(user="testBesucher",roles={"Besucher"}) void updateProfile() { given().contentType(ContentType.JSON).body("{\"phrase\":\"Hi\"}").post("/user/me/profile").then().statusCode(200); }
    /** The response used to carry the profile as it was before the update. */
    @Test @TestSecurity(user="testBesucher",roles={"Besucher"}) void updateProfileReturnsChangedProfile() {
        given().contentType(ContentType.JSON).body("{\"phrase\":\"Neu hier\",\"firstName\":\"Bea\",\"lastName\":\"Sucher\"}")
                .post("/user/me/profile").then().statusCode(200)
                .body("phrase", is("Neu hier")).body("firstName", is("Bea")).body("lastName", is("Sucher"));
    }
    @Test void updateProfile_unauth() { given().contentType(ContentType.JSON).body("{}").post("/user/me/profile").then().statusCode(401); }

    @Test void testUsernameChangeAndLogin() {
        // 1. Login to get cookie
        io.restassured.response.Response loginResp = given().contentType(ContentType.JSON)
                .body("{\"userName\":\"testBesucher\",\"password\":\"test1234\"}")
                .header("X-Requested-With", "test").post("/auth/login");
        loginResp.then().statusCode(200);
        String token = loginResp.getCookie("wr_at");

        // 2. Change username to an existing one (should fail)
        given().contentType(ContentType.JSON).header("Authorization", "Bearer " + token)
                .body("{\"userName\":\"testAdmin\",\"firstName\":\"Besucher\",\"lastName\":\"Test\"}")
                .post("/user/me/profile").then().statusCode(400);

        // 3. Change username to a new unique one
        given().contentType(ContentType.JSON).header("Authorization", "Bearer " + token)
                .body("{\"userName\":\"newBesucher\",\"firstName\":\"Besucher\",\"lastName\":\"Test\"}")
                .post("/user/me/profile").then().statusCode(200);

        // 4. Try to login with old username (should fail)
        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"testBesucher\",\"password\":\"test1234\"}")
                .header("X-Requested-With", "test").post("/auth/login").then().statusCode(401);

        // 5. Try to login with new username (should succeed)
        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"newBesucher\",\"password\":\"test1234\"}")
                .header("X-Requested-With", "test").post("/auth/login").then().statusCode(200);
    }

    // Misc
    @Test void teamMembers() { given().get("/user/members").then().statusCode(200); }
    @Test void photo404() { given().get("/user/photo/99999").then().statusCode(404); }
    @Test void bg404() { given().get("/user/background/99999").then().statusCode(404); }
    @Test void loginMissing() { given().contentType(ContentType.JSON).body("{\"userName\":\"x\"}").header("X-Requested-With", "test").post("/auth/login").then().statusCode(400); }

    @Test
    void unverifiedAccountCanOnlyResendAfterValidCredentials() {
        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"unverifiedUser\",\"password\":\"wrong-password\"}")
                .header("X-Requested-With", "test").post("/auth/login")
                .then().statusCode(401).body("message", equalTo("Benutzername oder Passwort falsch"));

        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"unverifiedUser\",\"password\":\"correct-password\"}")
                .header("X-Requested-With", "test").post("/auth/login")
                .then().statusCode(401)
                .body("code", equalTo("ACCOUNT_NOT_VERIFIED"))
                .body("message", equalTo("Bitte verifiziere dein Konto"));

        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"unverifiedUser\",\"password\":\"wrong-password\"}")
                .post("/user/resend-verification")
                .then().statusCode(401).body("message", equalTo("Benutzername oder Passwort falsch"));
        assertEquals(0, mailbox.getMailsSentTo("unverified@test.local").size());

        given().contentType(ContentType.JSON)
                .body("{\"userName\":\"unverifiedUser\",\"password\":\"correct-password\"}")
                .post("/user/resend-verification")
                .then().statusCode(200)
                .body("message", equalTo("Ein neuer Verifizierungscode wurde gesendet."));
        // Sent after commit on a worker thread.
        for (int i = 0; i < 50 && mailbox.getMailsSentTo("unverified@test.local").isEmpty(); i++) {
            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        assertEquals(1, mailbox.getMailsSentTo("unverified@test.local").size());
    }

    @Test void logout() { given().header("X-Requested-With", "test").post("/auth/logout").then().statusCode(204); }

    // ── Vorstand cannot modify Admin users ─────────────────────────────────

    @Test @TestSecurity(user="testVorstand",roles={"Vorstand"})
    void vorstand_cannot_update_admin_role() {
        given().contentType(ContentType.JSON)
            .body("{\"id\":104,\"userName\":\"testAdmin\",\"email\":\"admin@test.local\",\"firstName\":\"Admin\",\"lastName\":\"Test\",\"role\":\"Besucher\",\"isActive\":true,\"isBlocked\":false}")
            .post("/user").then().statusCode(403);
        assertEquals("Admin", column(104, "role"));
    }

    @Test @TestSecurity(user="testVorstand",roles={"Vorstand"})
    void vorstand_cannot_block_admin() {
        given().contentType(ContentType.JSON)
            .body("{\"id\":104,\"userName\":\"testAdmin\",\"email\":\"admin@test.local\",\"firstName\":\"Admin\",\"lastName\":\"Test\",\"role\":\"Admin\",\"isActive\":true,\"isBlocked\":true}")
            .post("/user").then().statusCode(403);
        assertEquals(false, column(104, "isBlocked"));
    }

    @Test @TestSecurity(user="testVorstand",roles={"Vorstand"})
    void vorstand_cannot_delete_admin() {
        given().delete("/user/104").then().statusCode(403);
        assertEquals("testAdmin", column(104, "userName"));
    }

    @Test @TestSecurity(user="testVorstand",roles={"Vorstand"})
    void vorstand_can_update_non_admin() {
        given().contentType(ContentType.JSON)
            .body("{\"id\":100,\"userName\":\"testBesucher\",\"email\":\"besucher@test.local\",\"firstName\":\"Besucher\",\"lastName\":\"Test\",\"role\":\"Frischling\",\"isActive\":true,\"isBlocked\":false}")
            .post("/user").then().statusCode(200);
        assertEquals("Frischling", column(100, "role"));
    }

    @Test @TestSecurity(user="testVorstand",roles={"Vorstand"})
    void vorstand_can_delete_non_admin() {
        given().delete("/user/101").then().statusCode(200);
        assertEquals("geloescht-101", column(101, "userName"));
    }

    // ── Only Admin can modify Admin users ──────────────────────────────────

    @Test @TestSecurity(user="testAdmin",roles={"Admin"})
    void admin_can_block_another_admin() {
        // Committed before the request: the old version swallowed the failing insert and only
        // passed because updating an unknown user used to answer 200.
        io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().run(() -> {
            em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES (200,'admin2@test.local','testAdmin2','Admin2','Test','Admin',true,0,true,false)").execute();
            em.createNativeStatement("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,user_id) VALUES (200,'test1234',true,'v-a2',200)").execute();
        });

        given().contentType(ContentType.JSON)
            .body("{\"id\":200,\"userName\":\"testAdmin2\",\"email\":\"admin2@test.local\",\"firstName\":\"Admin2\",\"lastName\":\"Test\",\"role\":\"Admin\",\"isActive\":true,\"isBlocked\":true}")
            .post("/user").then().statusCode(200);
        assertEquals(true, column(200, "isBlocked"));
    }

    // ── Lower ranks cannot access user management endpoints ────────────────

    @Test @TestSecurity(user="testBesucher",roles={"Besucher"})
    void visitor_cannot_post_user() {
        given().contentType(ContentType.JSON)
            .body("{\"id\":100,\"role\":\"Admin\"}")
            .post("/user").then().statusCode(403);
        assertEquals("Besucher", column(100, "role"));
    }

    @Test @TestSecurity(user="testFrischling",roles={"Frischling"})
    void frischling_cannot_post_user() {
        given().contentType(ContentType.JSON)
            .body("{\"id\":100,\"role\":\"Admin\"}")
            .post("/user").then().statusCode(403);
        assertEquals("Besucher", column(100, "role"));
    }

    @Test @TestSecurity(user="testMitglied",roles={"Mitglied"})
    void member_cannot_post_user() {
        given().contentType(ContentType.JSON)
            .body("{\"id\":100,\"role\":\"Admin\"}")
            .post("/user").then().statusCode(403);
        assertEquals("Besucher", column(100, "role"));
    }

    @Test @TestSecurity(user="testFrischling",roles={"Frischling"})
    void frischling_cannot_delete_user() {
        given().delete("/user/101").then().statusCode(403);
        assertEquals("testFrischling", column(101, "userName"));
    }

    // ── Signup toggle ─────────────────────────────────────────────────────

    @Test @TestSecurity(user="testAdmin",roles={"Admin"})
    void admin_can_toggle_signup() {
        given().contentType(ContentType.JSON).queryParam("enabled", false)
            .post("/user/signup-enabled").then().statusCode(200).body("signupEnabled", is(false));
        given().contentType(ContentType.JSON).queryParam("enabled", true)
            .post("/user/signup-enabled").then().statusCode(200).body("signupEnabled", is(true));
    }

    @Test @TestSecurity(user="testAdmin",roles={"Admin"})
    void theSignupToggleNeedsNoContentType() {
        given().noContentType().queryParam("enabled", true)
            .post("/user/signup-enabled").then().statusCode(200);
    }

    @Test @TestSecurity(user="testBesucher",roles={"Besucher"})
    void visitor_cannot_toggle_signup() {
        given().contentType(ContentType.JSON).queryParam("enabled", false)
            .post("/user/signup-enabled").then().statusCode(403);
        given().get("/user/signup-status").then().body("signupEnabled", is(true));
    }

    // ── Team members endpoint: names stripped for visitors ─────────────────

    @Test
    void team_members_public_has_no_real_names() {
        given().get("/user/members").then().statusCode(200)
            .body("[0].firstName", nullValue())
            .body("[0].lastName", nullValue());
    }

    @Test @TestSecurity(user="testFrischling",roles={"Frischling"})
    void team_members_team_sees_real_names() {
        given().get("/user/members").then().statusCode(200)
            .body("find { it.id == 101 }.firstName", is("Frischling"));
    }

    // ── Photo endpoint ────────────────────────────────────────────────────

    @Test @TestSecurity(user="testBesucher",roles={"Besucher"})
    void delete_photo_when_none_exists() {
        given().delete("/user/me/photo").then().statusCode(200);
    }
}

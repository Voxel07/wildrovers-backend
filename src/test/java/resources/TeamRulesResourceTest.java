package resources;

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

/** Versioned team rules: reading for team members, publishing and editing for the board. */
@QuarkusTest
class TeamRulesResourceTest {
    @Inject EntityManager em;

    static final String V1 = "{\"label\":\"Erste Fassung\",\"effectiveFrom\":\"2014-01-01\",\"content\":{"
            + "\"general\":[{\"title\":\"Mindestalter\",\"text\":\"18 Jahre.\"}],"
            + "\"bylaws\":[{\"section\":\"§1 Name\",\"paragraphs\":[\"Das Team heißt Wild Rovers.\"]}]}}";

    @BeforeEach @Transactional
    void reset() {
        em.createNativeStatement("DELETE FROM TEAM_RULES_VERSION").execute();
        em.createNativeStatement("DELETE FROM \"USER\" WHERE id IN (7800,7801,7802)").execute();
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES "
                + "(7800,'rules-board@t.l','rulesBoard','x','R','B','Vorstand',true,0,false,false),"
                + "(7801,'rules-member@t.l','rulesMember','x','R','M','Mitglied',true,0,false,false),"
                + "(7802,'rules-guest@t.l','rulesGuest','x','R','G','Besucher',true,0,false,false)").execute();
    }

    @Test @TestSecurity(user = "rulesBoard", roles = "Vorstand")
    void boardPublishesVersionsThatStayUnchanged() {
        given().get("/rules/current").then().statusCode(404);
        given().contentType(ContentType.JSON).body(V1).post("/rules/versions").then().statusCode(201)
                .body("versionNumber", is(1)).body("current", is(true)).body("createdByName", is("rulesBoard"));
        given().contentType(ContentType.JSON)
                .body("{\"label\":\" <b>Neu</b> \",\"changeNote\":\"Alter angepasst\",\"content\":{"
                        + "\"general\":[{\"title\":\"Mindestalter\",\"text\":\"16 Jahre mit Erlaubnis.\"},{\"title\":\"\",\"text\":\"\"}],"
                        + "\"bylaws\":[{\"section\":\"§1 Name\",\"paragraphs\":[\"Das Team heißt Wild Rovers.\",\"  \"]}]}}")
                .post("/rules/versions").then().statusCode(201)
                .body("versionNumber", is(2)).body("label", is("Neu"))
                .body("content.general.size()", is(1)).body("content.bylaws[0].paragraphs.size()", is(1));

        given().get("/rules/versions").then().statusCode(200)
                .body("versionNumber", is(java.util.List.of(2, 1)))
                .body("current", is(java.util.List.of(true, false)))
                .body("[0].changeNote", is("Alter angepasst"));
        given().get("/rules/current").then().statusCode(200).body("versionNumber", is(2))
                .body("content.general[0].text", is("16 Jahre mit Erlaubnis."));
        // The first version keeps its text.
        given().get("/rules/versions/1").then().statusCode(200).body("current", is(false))
                .body("content.general[0].text", is("18 Jahre.")).body("effectiveFrom", is("2014-01-01"));
        given().get("/rules/versions/9").then().statusCode(404);
    }

    @Test @TestSecurity(user = "rulesBoard", roles = "Vorstand")
    void boardEditsAPublishedVersionInPlace() {
        given().contentType(ContentType.JSON).body(V1).post("/rules/versions").then().statusCode(201);
        given().contentType(ContentType.JSON).body(V1.replace("Erste Fassung", "Zweite")).post("/rules/versions")
                .then().statusCode(201).body("versionNumber", is(2));

        given().contentType(ContentType.JSON)
                .body("{\"label\":\"Erste Fassung (korrigiert)\",\"changeNote\":\"Tippfehler\",\"content\":{"
                        + "\"general\":[{\"title\":\"Mindestalter\",\"text\":\"18 Jahre, ohne Ausnahme.\"}],"
                        + "\"bylaws\":[{\"section\":\"§1 Name\",\"paragraphs\":[\"Das Team heißt Wild Rovers.\"]}]}}")
                .put("/rules/versions/1").then().statusCode(200)
                .body("versionNumber", is(1)).body("current", is(false))
                .body("label", is("Erste Fassung (korrigiert)")).body("effectiveFrom", nullValue())
                .body("createdByName", is("rulesBoard")).body("updatedByName", is("rulesBoard"))
                .body("updatedAt", notNullValue());

        given().get("/rules/versions/1").then().statusCode(200)
                .body("content.general[0].text", is("18 Jahre, ohne Ausnahme.")).body("changeNote", is("Tippfehler"));
        // No new version, and the other version is untouched.
        given().get("/rules/versions").then().statusCode(200)
                .body("versionNumber", is(java.util.List.of(2, 1)))
                .body("[0].updatedAt", nullValue()).body("[1].updatedByName", is("rulesBoard"));
        given().get("/rules/current").then().statusCode(200).body("content.general[0].text", is("18 Jahre."));

        given().contentType(ContentType.JSON).body(V1).put("/rules/versions/9").then().statusCode(404);
        given().contentType(ContentType.JSON).body("{\"label\":\"x\",\"content\":{\"general\":[],\"bylaws\":[]}}")
                .put("/rules/versions/1").then().statusCode(400);
    }

    /** Two editors open the same version: the second save must not overwrite the first. */
    @Test @TestSecurity(user = "rulesBoard", roles = "Vorstand")
    void staleEditsAreRefused() {
        given().contentType(ContentType.JSON).body(V1).post("/rules/versions").then().statusCode(201);
        String never = "\"basedOn\":{\"versionNumber\":1},";
        Long updated = given().contentType(ContentType.JSON).body(V1.replaceFirst("\\{", "{" + never))
                .put("/rules/versions/1").then().statusCode(200).extract().jsonPath().getLong("updatedAt");
        given().contentType(ContentType.JSON).body(V1.replace("18 Jahre", "21 Jahre").replaceFirst("\\{", "{" + never))
                .put("/rules/versions/1").then().statusCode(409).body("message", org.hamcrest.Matchers.containsString("rulesBoard"));
        given().contentType(ContentType.JSON).body(V1.replaceFirst("\\{", "{" + never))
                .post("/rules/versions").then().statusCode(409);
        given().get("/rules/current").then().body("content.general[0].text", is("18 Jahre."));

        String current = "\"basedOn\":{\"versionNumber\":1,\"updatedAt\":" + updated + "},";
        given().contentType(ContentType.JSON).body(V1.replaceFirst("\\{", "{" + current))
                .post("/rules/versions").then().statusCode(201).body("versionNumber", is(2));
        // The second publisher still saw version 1 as the newest.
        given().contentType(ContentType.JSON).body(V1.replaceFirst("\\{", "{" + current))
                .post("/rules/versions").then().statusCode(409);
    }

    @Test @TestSecurity(user = "rulesBoard", roles = "Vorstand")
    void sectionIdsAndSubParagraphLevelsAreKept() {
        given().contentType(ContentType.JSON)
                .body("{\"label\":\"Unterparagraphen\",\"content\":{\"bylaws\":["
                        + "{\"id\":\"sub-a\",\"section\":\"Einer\",\"level\":1,\"paragraphs\":[\"a\"]},"   // first: main section
                        + "{\"id\":\"sub-b\",\"section\":\"Zwei\",\"level\":2,\"paragraphs\":[\"b\"]},"   // skips a level: 1
                        + "{\"id\":\"sub-a\",\"section\":\"Drei\",\"level\":1,\"paragraphs\":[\"c\"]},"   // duplicate id: dropped
                        + "{\"id\":\"<x>\",\"section\":\"Vier\",\"level\":9,\"paragraphs\":[\"d\"]},"     // invalid id, level at most 2
                        + "{\"section\":\"Fünf\",\"paragraphs\":[\"e\"]}]}}")
                .post("/rules/versions").then().statusCode(201);
        given().get("/rules/current").then().statusCode(200)
                .body("content.bylaws.level", is(java.util.List.of(0, 1, 1, 2, 0)))
                .body("content.bylaws[0].id", is("sub-a")).body("content.bylaws[1].id", is("sub-b"))
                .body("content.bylaws[2].id", nullValue()).body("content.bylaws[3].id", nullValue())
                .body("content.bylaws[4].section", is("Fünf"));
    }

    @Test @TestSecurity(user = "rulesBoard", roles = "Vorstand")
    void invalidVersionsAreRejected() {
        given().contentType(ContentType.JSON).body("{\"label\":\"x\"}").post("/rules/versions").then().statusCode(400);
        given().contentType(ContentType.JSON).body("{\"label\":\"\",\"content\":{\"general\":[{\"title\":\"a\",\"text\":\"b\"}]}}")
                .post("/rules/versions").then().statusCode(400);
        given().contentType(ContentType.JSON).body("{\"label\":\"x\",\"content\":{\"general\":[],\"bylaws\":[]}}")
                .post("/rules/versions").then().statusCode(400);
        given().contentType(ContentType.JSON).body("{\"label\":\"x\",\"content\":{\"bylaws\":[{\"section\":\"\",\"paragraphs\":[\"Text ohne Überschrift\"]}]}}")
                .post("/rules/versions").then().statusCode(400);
    }

    @Test @TestSecurity(user = "rulesMember", roles = "Mitglied")
    void membersReadButCannotPublish() {
        given().contentType(ContentType.JSON).body(V1).post("/rules/versions").then().statusCode(403);
        given().contentType(ContentType.JSON).body(V1).put("/rules/versions/1").then().statusCode(403);
        given().get("/rules/versions").then().statusCode(200).body("size()", is(0));
    }

    @Test @TestSecurity(user = "rulesGuest", roles = "Besucher")
    void visitorsCannotReadTheTeamRules() {
        given().get("/rules/current").then().statusCode(403);
        given().get("/rules/versions").then().statusCode(403);
    }
}

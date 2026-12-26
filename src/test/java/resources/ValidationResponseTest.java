package resources;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;

import java.util.HashMap;
import java.util.Map;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;

/** A rejected request body answers like every other error: status, code and a German message. */
@QuarkusTest
class ValidationResponseTest {

    private static ValidatableResponse signup(String field, String value) {
        Map<String, String> body = new HashMap<>(Map.of("userName", "validation-user", "email", "validation@test.local",
                "password", "test1234", "firstName", "Vera", "lastName", "Valid"));
        body.put(field, value);
        return given().contentType(ContentType.JSON).body(body).put("/user").then().statusCode(400)
                .body("status", is("error")).body("code", is("BAD_REQUEST")).body("violations", nullValue());
    }

    @Test
    void theMessageOfTheViolatedConstraintIsReturned() {
        signup("firstName", " ").body("message", is("Der Vorname muss gesetzt sein."));
        signup("password", "short").body("message", is("Das Passwort muss mindestens 8 Zeichen lang sein."));
        signup("email", "no-address").body("message", is("Die E-Mail ist ungültig."));
    }

    @Test
    void aTooLongAddressIsNotAnsweredWithTheEnglishDefaultText() {
        signup("email", "a".repeat(64) + "@" + ("b".repeat(60) + ".").repeat(4) + "test")
                .body("message", org.hamcrest.Matchers.startsWith("Die E-Mail"));
    }

    @Test
    void errorsBuiltByTheResourcesHaveTheSameShape() {
        given().contentType(ContentType.JSON).body("{}").post("/secrets/reset-password").then().statusCode(400)
                .body("status", is("error")).body("code", is("BAD_REQUEST"))
                .body("message", is("Token und neues Passwort müssen ausgefüllt sein"));
    }
}

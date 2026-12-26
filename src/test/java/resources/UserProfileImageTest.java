package resources;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.startsWith;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;

import javax.imageio.ImageIO;

import helper.AccountSnapshotCache;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@QuarkusTest
@TestProfile(UserProfileImageTest.LocalUploads.class)
class UserProfileImageTest {

    public static class LocalUploads implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("user.photos.upload-dir", "target/test-uploads/photos",
                    "user.backgrounds.upload-dir", "target/test-uploads/backgrounds");
        }
    }

    @Inject EntityManager em;
    @Inject AccountSnapshotCache accountSnapshots;

    @BeforeEach
    @Transactional
    void setup() {
        cleanup();
        em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES "
                + "(9460,'image@test.local','imageUser','I','U','Besucher',true,0,false,false)").execute();
        accountSnapshots.invalidateAll();
    }

    @AfterEach
    @Transactional
    void cleanup() {
        em.createNativeStatement("DELETE FROM \"USER\" WHERE id = 9460").execute();
    }

    private static byte[] png(int width, int height) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", out);
        return out.toByteArray();
    }

    private void roundTrip(String kind, String urlField, int maxEdge, String deleted) throws IOException {
        given().multiPart("file", "a.png", png(2000, 1000), "image/png").post("/user/me/" + kind)
                .then().statusCode(200).body(urlField, startsWith("/user/" + kind + "/9460?v="));
        byte[] stored = given().get("/user/" + kind + "/9460").then().statusCode(200).contentType("image/jpeg")
                .extract().asByteArray();
        Assertions.assertEquals(maxEdge, ImageIO.read(new ByteArrayInputStream(stored)).getWidth());
        given().delete("/user/me/" + kind).then().statusCode(200).body("message", is(deleted));
        given().get("/user/" + kind + "/9460").then().statusCode(404);
    }

    @Test
    @TestSecurity(user = "imageUser", roles = "Besucher")
    void uploadScalesServesAndDeletes() throws IOException {
        roundTrip("photo", "photoUrl", 400, "Profilbild gelöscht");
        roundTrip("background", "backgroundUrl", 1200, "Hintergrundbild gelöscht");
        given().multiPart("file", "a.png", "no image".getBytes(), "image/png").post("/user/me/photo")
                .then().statusCode(400).body("message", is("Ungültiges Bildformat"));
    }

    @Test
    @TestSecurity(user = "imageUser", roles = "Besucher")
    void imagesOfABlockedAccountAreNotServed() throws IOException {
        given().multiPart("file", "a.png", png(10, 10), "image/png").post("/user/me/photo").then().statusCode(200);
        io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().run(() ->
                em.createNativeStatement("UPDATE \"USER\" SET isBlocked = true WHERE id = 9460").executeUpdate());
        accountSnapshots.invalidateAll();
        given().get("/user/photo/9460").then().statusCode(404);
    }
}

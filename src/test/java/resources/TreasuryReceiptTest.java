package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.TreasuryReceipt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.TreasuryReceiptStore;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import javax.imageio.ImageIO;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class TreasuryReceiptTest {
    @Inject EntityManager em;
    @Inject TreasuryReceiptStore store;

    @BeforeEach
    @Transactional
    void setup() {
        if (em.find(model.User.class, 640L) != null) return;
        addUser(640, "receiptBoard", "Vorstand");
        addUser(641, "receiptMember", "Frischling");
    }

    private void addUser(long id, String name, String role) {
        em.createNativeQuery("""
                INSERT INTO "USER"
                (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked)
                VALUES (:id,:email,:name,'test1234','Receipt','Test',:role,true,0,false,false)
                """).setParameter("id", id).setParameter("email", name + "@t.l")
                .setParameter("name", name).setParameter("role", role).executeUpdate();
    }

    private static byte[] image(String format, int width, int height) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, out);
        return out.toByteArray();
    }

    private static Number expense() {
        return given().contentType(ContentType.JSON)
                .body(Map.of("direction", "OUT", "account", "BANK", "amount", 42.5,
                        "date", LocalDate.now().toString(), "category", "EXPENSE",
                        "description", "Gaskartuschen", "partyName", "Baumarkt"))
                .post("/treasury").then().statusCode(201).extract().path("id");
    }

    @Transactional
    Path fileOf(long receiptId) {
        return store.path(em.find(TreasuryReceipt.class, receiptId).getFileName());
    }

    @Test
    @TestSecurity(user = "receiptBoard", roles = "Vorstand")
    void boardAttachesShowsAndRemovesReceipts() throws Exception {
        Number entry = expense();

        Number receipt = given().multiPart("file", "kassenbon.jpg", image("jpg", 300, 600), "image/jpeg")
                .post("/treasury/" + entry + "/receipts").then().statusCode(201)
                .body("width", is(300)).body("height", is(600)).body("uploadedByName", is("receiptBoard"))
                .extract().path("id");
        Path file = fileOf(receipt.longValue());
        assertTrue(Files.isRegularFile(file));
        assertTrue(file.getFileName().toString().endsWith(".jpg"));

        given().get("/treasury").then().statusCode(200)
                .body("entries.find { it.id == " + entry + " }.receipts.size()", is(1))
                .body("entries.find { it.id == " + entry + " }.receipts[0].id", is(receipt.intValue()));
        byte[] served = given().get("/treasury/receipts/" + receipt).then().statusCode(200)
                .contentType("image/jpeg")
                .header("X-Content-Type-Options", is("nosniff"))
                .extract().asByteArray();
        assertArrayEquals(Files.readAllBytes(file), served);

        // PNGs stay PNG; anything that is not an image is refused and leaves nothing behind.
        Number png = given().multiPart("file", "scan.png", image("png", 20, 10), "image/png")
                .post("/treasury/" + entry + "/receipts").then().statusCode(201).extract().path("id");
        given().get("/treasury/receipts/" + png).then().statusCode(200).contentType("image/png");
        given().multiPart("file", "rechnung.jpg", "%PDF-1.7 not an image".getBytes(), "image/jpeg")
                .post("/treasury/" + entry + "/receipts").then().statusCode(400);
        given().multiPart("file", "beleg.jpg", image("jpg", 4, 4), "image/jpeg")
                .post("/treasury/999999/receipts").then().statusCode(404);

        given().delete("/treasury/receipts/" + receipt).then().statusCode(204);
        assertFalse(Files.exists(file));
        given().get("/treasury/receipts/" + receipt).then().statusCode(404);
        given().delete("/treasury/receipts/" + receipt).then().statusCode(404);

        // Deleting the booking deletes its receipts and their files.
        Path pngFile = fileOf(png.longValue());
        given().delete("/treasury/" + entry).then().statusCode(204);
        assertFalse(Files.exists(pngFile));
        given().get("/treasury/receipts/" + png).then().statusCode(404);
    }

    @Test
    @TestSecurity(user = "receiptBoard", roles = "Vorstand")
    void aBookingHasAtMostTenReceipts() throws Exception {
        Number entry = expense();
        byte[] image = image("png", 2, 2);
        for (int i = 0; i < 10; i++) {
            given().multiPart("file", "beleg.png", image, "image/png")
                    .post("/treasury/" + entry + "/receipts").then().statusCode(201);
        }
        given().multiPart("file", "beleg.png", image, "image/png")
                .post("/treasury/" + entry + "/receipts").then().statusCode(409);
        given().delete("/treasury/" + entry).then().statusCode(204);
    }

    @Test
    @TestSecurity(user = "receiptMember", roles = "Frischling")
    void teamMembersSeeReceiptsButCannotChangeThem() throws Exception {
        long entry = bookingWithReceipt();
        long receipt = receiptOf(entry);
        given().get("/treasury/receipts/" + receipt).then().statusCode(200).contentType("image/png");
        given().multiPart("file", "beleg.png", image("png", 2, 2), "image/png")
                .post("/treasury/" + entry + "/receipts").then().statusCode(403);
        given().delete("/treasury/receipts/" + receipt).then().statusCode(403);
        assertEquals(1L, receiptCount(entry));
    }

    @Test
    @TestSecurity(user = "visitor", roles = "Besucher")
    void guestsCannotSeeReceipts() throws Exception {
        long receipt = receiptOf(bookingWithReceipt());
        given().get("/treasury/receipts/" + receipt).then().statusCode(403);
    }

    @Test
    void signedOutUsersCannotSeeReceipts() throws Exception {
        long receipt = receiptOf(bookingWithReceipt());
        given().get("/treasury/receipts/" + receipt).then().statusCode(401);
    }

    /** A booking with one PNG receipt, written directly (no request user needed). */
    @Transactional
    long bookingWithReceipt() throws Exception {
        model.TreasuryEntry entry = new model.TreasuryEntry();
        entry.setDirection("OUT");
        entry.setAccount("BANK");
        entry.setAmount(new java.math.BigDecimal("9.99"));
        entry.setDate(LocalDate.now());
        entry.setCategory("EXPENSE");
        entry.setDescription("Klebeband");
        entry.setPartyName("Baumarkt");
        entry.setRecordedByName("receiptBoard");
        entry.setCreatedAt(System.currentTimeMillis());
        em.persist(entry);
        Path upload = Files.createTempFile("receipt", ".png");
        Files.write(upload, image("png", 3, 3));
        TreasuryReceiptStore.Stored stored = store.save(upload.toFile(), "png");
        Files.delete(upload);
        TreasuryReceipt receipt = new TreasuryReceipt();
        receipt.setEntry(entry);
        receipt.setFileName(stored.fileName());
        receipt.setWidth(stored.width());
        receipt.setHeight(stored.height());
        receipt.setUploadedByName("receiptBoard");
        receipt.setCreatedAt(System.currentTimeMillis());
        em.persist(receipt);
        return entry.getId();
    }

    @Transactional
    long receiptOf(long entryId) {
        return em.createQuery("SELECT r.id FROM TreasuryReceipt r WHERE r.entry.id = :id", Long.class)
                .setParameter("id", entryId).getSingleResult();
    }

    @Transactional
    long receiptCount(long entryId) {
        return em.createQuery("SELECT COUNT(r) FROM TreasuryReceipt r WHERE r.entry.id = :id", Long.class)
                .setParameter("id", entryId).getSingleResult();
    }
}

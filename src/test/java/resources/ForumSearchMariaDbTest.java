package resources;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

/**
 * The full-text search that production uses. H2 has no such index, so this only runs with
 * {@code -Dquarkus.test.profile=test,mariadb} (see README).
 */
@QuarkusTest
class ForumSearchMariaDbTest {

    @Inject
    EntityManager em;

    @ConfigProperty(name = "quarkus.datasource.db-kind")
    String dbKind;

    @BeforeEach
    void setUp() {
        assumeTrue("mariadb".equals(dbKind), "needs MariaDB");
        // Committed: InnoDB's full-text index only sees committed rows.
        QuarkusTransaction.requiringNew().run(() -> {
            ForumTestData.clear(em);
            em.createNativeStatement("INSERT INTO FORUM_POSTS (id,title,content,search_text,creationDate,last_activity_at,likes,dislikes,answerCount,views,pinned,locked) "
                    + "VALUES (9901,'Grillabend','<p>x</p>','Grillabend mit Überraschung',1,1,0,0,0,0,false,false)").execute();
        });
    }

    @AfterEach
    void cleanUp() {
        if ("mariadb".equals(dbKind)) QuarkusTransaction.requiringNew().run(() -> ForumTestData.clear(em));
    }

    private void expectHits(String query, int hits) {
        given().queryParam("q", query).get("/forum/search").then().statusCode(200).body("size()", is(hits));
    }

    @Test
    void indexedWordsMatchFromTheirStart() {
        expectHits("grill", 1);
        expectHits("überr grillabend", 1);
        // Only the LIKE scan would find this; no hit proves that the full-text index is used.
        expectHits("abend", 0);
    }

    @Test
    void wordsTheIndexSkipsStillMatch() {
        expectHits("mi", 1);   // shorter than InnoDB's 3 characters
        expectHits("grill mi", 1);
        expectHits("grill zelt", 0);
    }
}

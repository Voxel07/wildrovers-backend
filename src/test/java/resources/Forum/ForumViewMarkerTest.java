package resources.Forum;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;

@QuarkusTest
class ForumViewMarkerTest {

    @Inject EntityManager em;

    @Test
    void onlyASecondReadMarkerCountsAsDuplicate() {
        assertTrue(ForumPostResource.isDuplicateReadMarker(failureOf(() -> {
            marker(7790);
            marker(7791);
        })));
        assertFalse(ForumPostResource.isDuplicateReadMarker(failureOf(() -> {
            marker(7792);
            run("INSERT INTO FORUM_POST_VIEWS (id,user_id,post_id,viewed_at) VALUES (7792,7790,null,0)");
        })));
    }

    /** Runs the statements for a throwaway user and post; the failure rolls everything back. */
    private RuntimeException failureOf(Runnable statements) {
        return assertThrows(RuntimeException.class, () -> QuarkusTransaction.requiringNew().run(() -> {
            run("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) "
                    + "VALUES (7790,'vm@t.l','vmUser','V','M','Mitglied',true,0,false,false)");
            run("INSERT INTO \"FORUM_POSTS\" (id,title,content,creationDate,likes,dislikes,answerCount,views,pinned,locked) "
                    + "VALUES (7790,'vm','vm',0,0,0,0,0,false,false)");
            statements.run();
        }));
    }

    private void marker(long id) {
        run("INSERT INTO FORUM_POST_VIEWS (id,user_id,post_id,viewed_at) VALUES (" + id + ",7790,7790,0)");
    }

    private void run(String sql) {
        em.createNativeStatement(sql).execute();
    }
}

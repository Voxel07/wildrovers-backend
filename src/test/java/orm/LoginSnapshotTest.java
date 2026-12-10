package orm;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import model.User;
import model.Users.Secret;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class LoginSnapshotTest {
    @Inject EntityManager em;
    @Inject UserOrm users;

    @Test void finalTransactionRejectsEveryChangedCredentialSnapshot() {
        try {
            QuarkusTransaction.requiringNew().run(() -> {
                User user = new User();
                user.setUserName("snapshot-race"); user.setEmail("snapshot-race@example.test");
                user.setPassword("verified-hash"); user.setFirstName("F"); user.setLastName("L");
                user.setRole("Besucher"); user.setIsActive(true); user.setIsBlocked(false);
                em.persist(user);
                Secret secret = new Secret(); secret.setUser(user); secret.setPassword("verified-hash");
                secret.setIsVerifyed(true); em.persist(secret); user.setSecret(secret);
            });
            UserOrm.LoginCandidate original = users.loadLoginCandidate("snapshot-race");
            String[] changes = {
                "UPDATE Secret s SET s.password = 'changed' WHERE s.user.id = :id",
                "UPDATE User u SET u.tokenVersion = u.tokenVersion + 1 WHERE u.id = :id",
                "UPDATE User u SET u.isActive = false WHERE u.id = :id",
                "UPDATE User u SET u.isBlocked = true WHERE u.id = :id",
                "UPDATE Secret s SET s.isVerifyed = false WHERE s.user.id = :id",
                "UPDATE User u SET u.oidcIssuer = 'changed' WHERE u.id = :id",
                "UPDATE User u SET u.oidcSubject = 'changed' WHERE u.id = :id"
            };
            for (String change : changes) {
                QuarkusTransaction.requiringNew().run(() ->
                    em.createQuery(change).setParameter("id", original.user().getId()).executeUpdate());
                UserOrm.LoginResult result = users.completeLoginSession(original, "upgraded-hash", null);
                assertNull(result.user(), change); assertTrue(result.credentialsRejected());
                assertEquals(401, result.error().getStatus()); assertNull(result.session());
                QuarkusTransaction.requiringNew().run(() -> {
                    em.createQuery("UPDATE User u SET u.tokenVersion = :v, u.isActive = true, u.isBlocked = false, u.oidcIssuer = null, u.oidcSubject = null WHERE u.id = :id")
                        .setParameter("v", original.tokenVersion()).setParameter("id", original.user().getId()).executeUpdate();
                    em.createQuery("UPDATE Secret s SET s.password = 'verified-hash', s.isVerifyed = true WHERE s.user.id = :id")
                        .setParameter("id", original.user().getId()).executeUpdate();
                });
            }
            assertNotNull(users.completeLoginSession(original, null, null).session());
        } finally {
            QuarkusTransaction.requiringNew().run(() -> {
                em.createQuery("DELETE FROM AuthSession s WHERE s.userId IN (SELECT u.id FROM User u WHERE u.userName = 'snapshot-race')").executeUpdate();
                em.createQuery("DELETE FROM Secret s WHERE s.user.userName = 'snapshot-race'").executeUpdate();
                em.createQuery("DELETE FROM User u WHERE u.userName = 'snapshot-race'").executeUpdate();
            });
        }
    }
}

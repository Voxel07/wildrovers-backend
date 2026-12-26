package resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import orm.OidcAccounts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The user name of an account created at the first Authentik login follows the rules of every user name. */
@QuarkusTest
class OidcAutoUserNameTest {

    @Inject EntityManager em;
    @Inject OidcAccounts oidcAccounts;

    private final List<Long> created = new ArrayList<>();

    private String userNameFor(String subject, String preferred) {
        var user = oidcAccounts.resolveOidcUser(new OidcAccounts.OidcProfile("https://names.test/", subject, preferred,
                subject + "@names.test", true, "A", "B"), "Besucher").user();
        created.add(user.getId());
        return user.getUserName();
    }

    @AfterEach
    @Transactional
    void cleanup() {
        for (Long id : created) {
            em.createNativeStatement("DELETE FROM \"SECRET\" WHERE user_id = :id").setParameter("id", id).execute();
            em.createNativeStatement("DELETE FROM \"USER\" WHERE id = :id").setParameter("id", id).execute();
        }
        created.clear();
    }

    @Test
    void anAddressAsPreferredNameDoesNotBecomeThePublicName() {
        assertEquals("maxi.name", userNameFor("names-1", "maxi.name@example.org"));
        String second = userNameFor("names-2", "maxi.name@example.org");
        assertTrue(second.matches("maxi\\.name-\\d{4}"), second);
        assertTrue(userNameFor("names-3", "ab@example.org").startsWith("oidc-"));
        assertTrue(userNameFor("names-4", "  ").startsWith("oidc-"));
    }
}

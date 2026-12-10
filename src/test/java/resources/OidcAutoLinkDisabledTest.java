package resources;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import orm.UserOrm;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** APP_OIDC_AUTO_LINK_BY_EMAIL=false: a first Authentik login never takes over a local account. */
@QuarkusTest
@TestProfile(OidcAutoLinkDisabledTest.Profile.class)
class OidcAutoLinkDisabledTest {

    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("app.oidc.auto-link-by-email", "false");
        }
    }

    @Inject EntityManager em;
    @Inject UserOrm userOrm;

    @BeforeEach
    @Transactional
    void setup() {
        cleanup();
        em.createNativeQuery("INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES "
                + "(9450,'oidc-link@test.local','oidcLinkLocal','test1234','Oidc','Link','Besucher',true,0,false,false)").executeUpdate();
        em.createNativeQuery("INSERT INTO \"SECRET\" (id,password,isVerifyed,verificationId,user_id) VALUES (9450,'x',true,'o1',9450)").executeUpdate();
    }

    @AfterEach
    @Transactional
    void cleanup() {
        em.createNativeQuery("DELETE FROM AUTH_SESSION WHERE user_id = 9450").executeUpdate();
        em.createNativeQuery("DELETE FROM \"SECRET\" WHERE user_id = 9450").executeUpdate();
        em.createNativeQuery("DELETE FROM \"USER\" WHERE id = 9450").executeUpdate();
    }

    @Test
    void aMatchingLocalAccountIsNotLinkedAndTheLoginIsRefusedWith409() {
        UserOrm.OidcResolution resolution = userOrm.resolveOidcUser(new UserOrm.OidcProfile("https://idp.test/", "sub-9450",
                "someone", "oidc-link@test.local", true, "A", "B"), "Besucher");
        assertNull(resolution.user());
        assertEquals(409, resolution.problemStatus());
        assertEquals("Für diese E-Mail-Adresse existiert bereits ein lokales Konto. Bitte melde dich mit deinem Passwort an und wende dich an den Vorstand.",
                resolution.problem());
        assertNull(userOrm.findByOidcIdentity("https://idp.test/", "sub-9450"));
    }

    @Test
    void anAlreadyLinkedIdentityStillLogsIn() {
        userOrm.resolveOidcUser(new UserOrm.OidcProfile("https://idp.test/", "sub-9451", "other", "oidc-new@test.local", true, "A", "B"), "Besucher");
        UserOrm.OidcResolution again = userOrm.resolveOidcUser(new UserOrm.OidcProfile("https://idp.test/", "sub-9451",
                "other", "oidc-new@test.local", true, "A", "B"), "Besucher");
        assertEquals("oidc-new@test.local", again.user().getEmail());
        cleanupCreated(again.user().getId());
    }

    @Transactional
    void cleanupCreated(Long id) {
        em.createNativeQuery("DELETE FROM \"SECRET\" WHERE user_id = :id").setParameter("id", id).executeUpdate();
        em.createNativeQuery("DELETE FROM \"USER\" WHERE id = :id").setParameter("id", id).executeUpdate();
    }
}

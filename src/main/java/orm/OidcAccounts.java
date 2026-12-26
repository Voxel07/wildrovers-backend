package orm;

import helper.AccountSnapshotCache;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.quarkus.cache.Cache;
import io.quarkus.cache.CacheName;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.User;
import orm.Secrets.SecretOrm;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import tools.Telemetry;
import tools.Time;

import java.util.List;

/** Binds Authentik identities to accounts, creating or linking them on the first login. */
@ApplicationScoped
public class OidcAccounts {

    @Inject
    EntityManager em;

    @Inject
    UserOrm userOrm;

    @Inject
    SecretOrm secretOrm;

    @Inject
    AuthSessionOrm authSessions;

    @Inject
    AccountSnapshotCache accountSnapshots;

    @Inject
    @CacheName("team-members")
    Cache teamMembersCache;

    @WithSpan
    public User findByOidcIdentity(String issuer, String subject) {
        List<User> users = em.createQuery(
                "SELECT u FROM User u WHERE u.oidcIssuer = :issuer AND u.oidcSubject = :subject", User.class)
                .setParameter("issuer", issuer)
                .setParameter("subject", subject)
                .getResultList();
        return users.isEmpty() ? null : users.getFirst();
    }

    /** Claims of an OIDC access token relevant for account binding. */
    public record OidcProfile(String issuer, String subject, String preferredUsername, String email,
            boolean emailVerified, String firstName, String lastName) { }

    /** Either the bound account or the reason why no account may be used. */
    public record OidcResolution(User user, String problem, int problemStatus) {
        public OidcResolution(User user, String problem) {
            this(user, problem, 403);
        }
    }

    public static final String OIDC_LOCAL_ACCOUNT_EXISTS =
            "Für diese E-Mail-Adresse existiert bereits ein lokales Konto. Bitte melde dich mit deinem Passwort an und wende dich an den Vorstand.";

    /**
     * Whether a first Authentik login may take over an unlinked local account with the same e-mail
     * address. Only safe while Authentik verifies e-mail addresses (no self-service address change,
     * no unverified enrollment); see the README.
     */
    @ConfigProperty(name = "app.oidc.auto-link-by-email", defaultValue = "true")
    boolean autoLinkByEmail;

    /**
     * Resolves the account bound to an OIDC identity (issuer + subject).
     * <ul>
     *   <li>A bound account is selected only by issuer + subject, never by mutable claims.</li>
     *   <li>An unbound account with the same e-mail is linked only if the identity provider
     *       asserts {@code email_verified} and the account is not bound to another subject.</li>
     *   <li>Otherwise a new account is provisioned with a unique username; an existing
     *       username is never taken over.</li>
     * </ul>
     * The application role is synchronised from the identity provider's group mapping.
     */
    @Transactional(Transactional.TxType.NOT_SUPPORTED)
    @WithSpan
    public OidcResolution resolveOidcUser(OidcProfile profile, String mappedRole) {
        boolean unbound = io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().call(
                () -> findByOidcIdentity(profile.issuer(), profile.subject()) == null);
        String secretHash = unbound ? tools.PasswordHasher.hash(java.util.UUID.randomUUID().toString()) : null;
        return resolveOidcUserTransactional(profile, mappedRole, secretHash);
    }

    @Transactional
    OidcResolution resolveOidcUserTransactional(OidcProfile profile, String mappedRole,
            String secretHash) {
        String role = mappedRole != null ? mappedRole : model.Users.Roles.VSISITOR;
        boolean changed = false;
        User user = findByOidcIdentity(profile.issuer(), profile.subject());

        if (user == null) {
            String email = profile.email() != null ? profile.email().trim() : null;
            if (email == null || email.isBlank()) {
                return new OidcResolution(null,
                        "Dein Anmeldekonto liefert keine E-Mail-Adresse. Bitte wende dich an den Vorstand.");
            }
            User existing = userOrm.findByEmail(email);
            if (existing != null && existing.getOidcSubject() == null && !autoLinkByEmail) {
                Telemetry.warn("OIDC auto-link by e-mail is disabled; refusing to link", "user.id", existing.getId(),
                        "oidc.issuer", profile.issuer(), "security.event", "oidc_auto_link_refused");
                return new OidcResolution(null, OIDC_LOCAL_ACCOUNT_EXISTS, 409);
            }
            if (existing != null) {
                if (existing.getOidcSubject() != null || !profile.emailVerified()) {
                    String reason = existing.getOidcSubject() != null
                            ? "account with this e-mail is already bound to another identity-provider subject"
                            : "identity provider did not assert email_verified=true";
                    Telemetry.warn("OIDC identity cannot be linked to account",
                            "user.id", existing.getId(), "oidc.issuer", profile.issuer(), "oidc.email_verified", profile.emailVerified(),
                            "oidc.account_already_bound", existing.getOidcSubject() != null, "reason", reason);
                    io.quarkus.logging.Log.warnf("OIDC link refused for userId=%s (issuer=%s): %s",
                            existing.getId(), profile.issuer(), reason);
                    return new OidcResolution(null,
                            "Dieses Anmeldekonto kann keinem Benutzer zugeordnet werden. Bitte wende dich an den Vorstand.");
                }
                existing.setOidcIssuer(profile.issuer());
                existing.setOidcSubject(profile.subject());
                // Whoever registered the local account (or last changed its address) knows its password.
                // From now on Authentik vouches for this account, so that password and every session
                // opened with it must stop working.
                if (existing.getSecret() != null) {
                    existing.getSecret().setPassword(secretHash);
                    existing.getSecret().clearPendingEmail();
                    existing.getSecret().setResetToken(null);
                    existing.getSecret().setResetTokenTimestamp(null);
                }
                existing.revokeTokens();
                authSessions.revokeAllForUser(existing.getId());
                user = existing;
                changed = true;
                Telemetry.event("oidc.account_linked", "user.id", existing.getId(), "oidc.issuer", profile.issuer());
            } else {
                user = createOidcUser(profile, email, role, secretHash);
                changed = true;
            }
        }

        if (!role.equals(user.getRole())) {
            Telemetry.event("oidc.role_synced", "user.id", user.getId(), "user.role.previous", user.getRole(), "user.role", role);
            user.setRole(role);
            changed = true;
        }
        if (changed) {
            teamMembersCache.invalidateAll().await().indefinitely();
            accountSnapshots.invalidate(user.getId());
        }
        return new OidcResolution(user, null);
    }

    private User createOidcUser(OidcProfile profile, String email, String role, String secretHash) {
        String username = uniqueUsername(profile.preferredUsername(), profile.subject());
        Telemetry.event("oidc.account_created", "oidc.issuer", profile.issuer(), "user.role", role);
        User usr = new User();
        usr.setUserName(username);
        usr.setEmail(email);
        usr.setFirstName(profile.firstName() != null && !profile.firstName().isBlank() ? profile.firstName() : "OIDC");
        usr.setLastName(profile.lastName() != null && !profile.lastName().isBlank() ? profile.lastName() : "User");
        usr.setRole(role);
        usr.setActive(true);
        usr.setOidcIssuer(profile.issuer());
        usr.setOidcSubject(profile.subject());
        // Local password login stays impossible until the user explicitly resets a password.
        usr.setRegDate(Time.currentTimeInMillis());
        em.persist(usr);

        // Verified already: they authenticated via OIDC, so there is no code.
        secretOrm.addSecret(usr, true, null, secretHash);

        userOrm.recordSignupNotification(usr);
        return usr;
    }

    private String uniqueUsername(String preferred, String subject) {
        String base = preferred != null ? preferred.trim() : "";
        // User names are public and have no @: of an e-mail address only the part before it is used.
        if (base.indexOf('@') >= 0) {
            base = base.substring(0, base.indexOf('@')).trim();
        }
        if (base.length() > 40) {
            base = base.substring(0, 40);
        }
        base = UserOrm.normalizeUserName(base);
        if (base == null) {
            base = "oidc-" + Integer.toHexString(subject.hashCode());
        }
        String candidate = base;
        java.security.SecureRandom random = new java.security.SecureRandom();
        for (int attempt = 0; attempt < 20 && userOrm.findByUsername(candidate) != null; attempt++) {
            candidate = base + "-" + (1000 + random.nextInt(9000));
        }
        if (userOrm.findByUsername(candidate) != null) {
            candidate = base + "-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        }
        return candidate;
    }
}

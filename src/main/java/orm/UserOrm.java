package orm;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;

import io.quarkus.cache.CacheResult;
import io.quarkus.cache.CacheInvalidateAll;

//Eigene
import model.User;
import model.YearlyFee;
import model.Users.UserUpdate;
import model.Users.Credentials;
import orm.Secrets.SecretOrm;
import tools.GeoIPService;
import tools.NotificationService;
import helper.AccountSnapshotCache;
import helper.RequestIpCapture;
import tools.Time;
import org.eclipse.microprofile.config.inject.ConfigProperty;

//Logging

//Coockie
import jakarta.ws.rs.core.Response;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import tools.Telemetry;

@ApplicationScoped
public class UserOrm {

    @Inject
    EntityManager em;

    @Inject
    tools.PasswordRules passwordRules;

    @Inject
    SecretOrm secretOrm;

    @Inject
    RequestIpCapture ipCapture;

    @Inject
    GeoIPService geoIPService;

    @Inject
    NotificationService notificationService;

    @Inject
    TreasuryOrm treasuryOrm;

    @Inject
    AccountSnapshotCache accountSnapshots;

    @Inject
    tools.AsyncMail asyncMail;

    @Inject
    AuthSessionOrm authSessions;

    @Inject
    UserStatistics statistics;

    /** A confirmation code for a new e-mail address is valid this long. */
    static final long EMAIL_CHANGE_TTL_MS = 30 * 60 * 1000L;

    private static final java.util.regex.Pattern EMAIL_PATTERN =
            java.util.regex.Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** Same answer for a new sign-up and for an address that already has an account. */
    static final String SIGNUP_ACCEPTED = "Nutzer erfolgreich erstellt";

    public static final String USERNAME_INVALID = "Der Benutzername muss 3–50 Zeichen lang sein und darf kein @ enthalten.";
    public static final String NAME_TOO_LONG = "Vor- und Nachname dürfen höchstens 100 Zeichen lang sein.";
    public static final String EMAIL_INVALID = "Bitte gib eine gültige E-Mail-Adresse ein.";
    public static final String LAST_ADMIN = "Das ist der letzte aktive Admin. Ernenne zuerst einen anderen Admin.";
    public static final String PHRASE_TOO_LONG = "Das Motto darf höchstens 255 Zeichen lang sein.";
    static final int USERNAME_MIN = 3;
    static final int USERNAME_MAX = 50;
    static final int PERSON_NAME_MAX = 100;
    /** Longest banner text on the team card, in characters (code points). */
    public static final int RIBBON_MAX = 15;
    private static final java.util.regex.Pattern RIBBON_COLOR = java.util.regex.Pattern.compile("#[0-9a-fA-F]{6}");

    /**
     * Banner text as stored: HTML stripped (see {@link tools.HtmlSanitizer#plainText}); control and
     * invisible formatting characters (zero-width, bidi overrides) and the {@code < >} that decoded
     * entities can leave behind removed; spaces collapsed.
     * Null for an empty banner; throws when it is longer than {@link #RIBBON_MAX} characters.
     */
    public static String cleanRibbon(String raw) {
        if (raw == null) return null;
        String text = tools.HtmlSanitizer.plainText(raw);
        if (text == null) return null;
        text = text.replaceAll("[\\p{Cc}\\p{Cf}<>]", " ").replaceAll("[\\s\\u00a0]+", " ").trim();
        if (text.isEmpty()) return null;
        if (text.codePointCount(0, text.length()) > RIBBON_MAX) {
            throw new IllegalArgumentException("Das Banner darf höchstens " + RIBBON_MAX + " Zeichen lang sein.");
        }
        return text;
    }

    /** #rrggbb in lower case, or null for the default color; throws for anything else. */
    public static String cleanRibbonColor(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String color = raw.trim();
        if (!RIBBON_COLOR.matcher(color).matches()) {
            throw new IllegalArgumentException("Ungültige Bannerfarbe (erwartet #rrggbb).");
        }
        return color.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * The trimmed user name, or null when it is not allowed: 3 to 50 characters, no {@code @}
     * (that is how a login tells an e-mail address from a user name) and no control characters.
     */
    public static String normalizeUserName(String raw) {
        if (raw == null) return null;
        String name = raw.trim();
        int length = name.codePointCount(0, name.length());
        if (length < USERNAME_MIN || length > USERNAME_MAX || name.indexOf('@') >= 0) return null;
        if (name.codePoints().anyMatch(Character::isISOControl)) return null;
        return name;
    }

    /** First or last name: HTML stripped, entities decoded (plain text) and trimmed. */
    public static String cleanPersonName(String raw) {
        return tools.HtmlSanitizer.plainText(raw);
    }

    /** Verified when the account does not exist, so a miss costs as much time as a wrong password. */
    private static final String DUMMY_PASSWORD_HASH = tools.PasswordHasher.hash(java.util.UUID.randomUUID().toString());

    @ConfigProperty(name = "app.frontend-url", defaultValue = "http://localhost:5173")
    String frontendUrl;

    @WithSpan
    public User findByUsername(String username) {
        return findBy("userName", username);
    }

    @WithSpan
    public User findByEmail(String email) {
        return findBy("email", email);
    }

    /** The account with this value in a unique column, or null. */
    private User findBy(String column, String value) {
        try {
            return em.createQuery("SELECT u FROM User u WHERE u." + column + " = :val", User.class)
                    .setParameter("val", value)
                    .getSingleResult();
        } catch (jakarta.persistence.NoResultException _) {
            return null;
        }
    }

    @WithSpan
    public User findById(Long id) {
        return em.find(User.class, id);
    }

    /**
     * Forgets a user this request read before another transaction changed it. Reads outside a
     * transaction share the request's session, which returns the instance it holds with the old values.
     */
    public void detach(User user) {
        em.detach(user);
    }

    /** Stored e-mail address, read from the database (not from an entity this request already holds). */
    @WithSpan
    public String findEmail(Long userId) {
        List<String> emails = em.createQuery("SELECT u.email FROM User u WHERE u.id = :id", String.class)
                .setParameter("id", userId).getResultList();
        return emails.isEmpty() ? null : emails.getFirst();
    }

    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    @Transactional(Transactional.TxType.NOT_SUPPORTED)
    public Response addUser(model.Users.SignupRequest signup) {
        String userName = normalizeUserName(signup.userName);
        if (userName == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(USERNAME_INVALID).build();
        }
        String mail = signup.email.trim();
        String firstName = cleanPersonName(signup.firstName);
        String lastName = cleanPersonName(signup.lastName);
        if (firstName == null || firstName.isEmpty()) {
            return Response.status(Response.Status.BAD_REQUEST).entity("Der Vorname muss gesetzt sein.").build();
        }
        if (lastName == null || lastName.isEmpty()) {
            return Response.status(Response.Status.BAD_REQUEST).entity("Der Nachname muss gesetzt sein.").build();
        }
        if (firstName.length() > PERSON_NAME_MAX || lastName.length() > PERSON_NAME_MAX) {
            return Response.status(Response.Status.BAD_REQUEST).entity(NAME_TOO_LONG).build();
        }

        // Hash first so every branch below costs about the same time. It runs before the
        // transaction is opened: bcrypt must never hold a database connection.
        String passwordHash = tools.PasswordHasher.hash(signup.password);
        return addUserTransactional(signup, userName, mail, firstName, lastName, passwordHash);
    }

    @Transactional
    Response addUserTransactional(model.Users.SignupRequest signup, String userName, String mail, String firstName,
            String lastName, String passwordHash) {
        // User names are public (forum, team page), so a taken one may be reported. It is checked
        // before the e-mail so the answer never depends on whether the address is registered.
        if (findByUsername(userName) != null) {
            return Response.status(Response.Status.CONFLICT)
                    .entity("Dieser Benutzername ist bereits vergeben.").build();
        }
        if (findByEmail(mail) != null) {
            // Same answer as a real sign-up; the owner of the address gets a notice instead of a code.
            Telemetry.event("signup.existing_email");
            asyncMail.accountExists(mail);
            return Response.status(201).entity(SIGNUP_ACCEPTED).build();
        }

        // Build the entity from the allowlisted signup fields only. Role,
        // permissions and status are never taken from the request.
        User usr = new User();
        usr.setUserName(userName);
        usr.setEmail(mail);
        usr.setFirstName(firstName);
        usr.setLastName(lastName);
        usr.setRegDate(Time.currentTimeInMillis());
        usr.setActive(true);
        usr.setIsBlocked(false);
        usr.setCanCreateCategory(false);
        usr.setRole(model.Users.Roles.VSISITOR);

        em.persist(usr);

        String verificationId = secretOrm.generateVerificationId();
        secretOrm.addSecret(usr, false, verificationId, passwordHash);
        recordSignupNotification(usr);

        // Sent after commit on a worker thread: a slow mail server no longer holds the
        // transaction and its connection. A lost mail can be re-requested via resend-verification.
        asyncMail.verification(usr.getEmail(), verificationId);
        return Response.status(201).entity(SIGNUP_ACCEPTED).build();
    }

    void recordSignupNotification(User user) {
        try {
            notificationService.recordSignup(user, frontendUrl);
        } catch (Exception e) {
            Telemetry.warn("Could not record signup notification", e, "user.id", user.getId());
        }
    }

    @Transactional(Transactional.TxType.NOT_SUPPORTED)
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public Response updateUser(UserUpdate u) {
        String incoming = u.password;
        boolean newPassword = incoming != null && !incoming.isBlank();
        if (newPassword) {
            String invalid = passwordRules.violation(incoming);
            if (invalid != null) {
                return Response.status(Response.Status.BAD_REQUEST).entity(invalid).build();
            }
        }
        String passwordHash = newPassword ? tools.PasswordHasher.hash(incoming) : null;
        return updateUserTransactional(u, passwordHash);
    }

    /**
     * Whether nobody else could manage the site without this account. Locks the Admin rows, so that
     * two Admins cannot remove each other at the same time.
     */
    boolean isLastAdmin(User user) {
        if (!model.Users.Roles.ADMIN.equals(user.getRole()) || !helper.AccountStatus.isUsable(user)) return false;
        return em.createQuery("SELECT u FROM User u WHERE u.role = :role ORDER BY u.id", User.class)
                .setParameter("role", model.Users.Roles.ADMIN)
                .setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
                .getResultList().stream()
                .noneMatch(other -> !other.getId().equals(user.getId()) && helper.AccountStatus.isUsable(other));
    }

    /** Changes the given fields; null fields keep their value (see {@link UserUpdate}). */
    @Transactional
    Response updateUserTransactional(UserUpdate u, String passwordHash) {
        // Row lock like in fee approval, so the fee of one member is never marked twice.
        User dbUser = em.find(User.class, u.id, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (dbUser == null) {
            return Response.status(Response.Status.NOT_FOUND).entity("Keinen Nutzer mit diesen Daten gefunden").build();
        }
        String newUserName = u.userName != null ? u.userName.trim() : dbUser.getUserName();
        String newEmail = u.email != null ? u.email.trim() : dbUser.getEmail();
        if (newUserName.isBlank() || newEmail.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity("Benutzername und E-Mail müssen gesetzt sein").build();
        }
        // The rules apply when a name is set or changed; an old name that predates them stays editable around.
        if (!newUserName.equals(dbUser.getUserName())) {
            newUserName = normalizeUserName(newUserName);
            if (newUserName == null) {
                return Response.status(Response.Status.BAD_REQUEST).entity(USERNAME_INVALID).build();
            }
        }
        if (!newEmail.equals(dbUser.getEmail()) && !isValidEmail(newEmail)) {
            return Response.status(Response.Status.BAD_REQUEST).entity(EMAIL_INVALID).build();
        }
        String newFirstName = u.firstName != null && !u.firstName.isBlank() ? cleanPersonName(u.firstName) : null;
        String newLastName = u.lastName != null && !u.lastName.isBlank() ? cleanPersonName(u.lastName) : null;
        if ((newFirstName != null && newFirstName.length() > PERSON_NAME_MAX)
                || (newLastName != null && newLastName.length() > PERSON_NAME_MAX)) {
            return Response.status(Response.Status.BAD_REQUEST).entity(NAME_TOO_LONG).build();
        }

        List<User> conflicts = em.createQuery(
                "SELECT u FROM User u WHERE (u.userName = :userName OR u.email = :email) AND u.id <> :id", User.class)
                .setParameter("userName", newUserName)
                .setParameter("email", newEmail)
                .setParameter("id", u.id)
                .getResultList();
        for (User other : conflicts) {
            String message = newUserName.equals(other.getUserName())
                    ? "Username bereits vergeben" : "Email bereits vergeben";
            return Response.status(Response.Status.CONFLICT).entity(message).build();
        }

        // Authentik owns the role of linked accounts and would overwrite a change made here at the next login.
        if (dbUser.isOidcLinked() && u.role != null && !u.role.isBlank()
                && !u.role.equals(dbUser.getRole())) {
            return Response.status(Response.Status.CONFLICT)
                    .entity("Die Rolle dieses Benutzers wird über Authentik-Gruppen verwaltet und kann hier nicht geändert werden.")
                    .build();
        }
        if (u.role != null && !u.role.isBlank() && !model.Users.Roles.getRoles().contains(u.role)) {
            return Response.status(Response.Status.BAD_REQUEST).entity("Unbekannte Rolle").build();
        }
        boolean losesAdmin = (u.role != null && !u.role.isBlank() && !model.Users.Roles.ADMIN.equals(u.role))
                || Boolean.FALSE.equals(u.isActive) || Boolean.TRUE.equals(u.isBlocked);
        if (losesAdmin && isLastAdmin(dbUser)) {
            return Response.status(Response.Status.CONFLICT).entity(LAST_ADMIN).build();
        }
        int currentYear = Time.today().getYear();
        boolean currentlyPaid = dbUser.getYearlyFees().stream().anyMatch(yf -> yf.getFeeYear() == currentYear);
        // The money is booked, so without the mark the same fee would be asked for and booked again.
        if (Boolean.FALSE.equals(u.hasPaidCurrentYear) && currentlyPaid
                && treasuryOrm.feeBooked(dbUser.getId(), currentYear)) {
            return Response.status(Response.Status.CONFLICT)
                    .entity("Der Beitrag " + currentYear + " ist in der Teamkasse gebucht. Lösche oder ändere dort die Buchung.")
                    .build();
        }

        // Update fields safely on dbUser
        dbUser.setUserName(newUserName);
        dbUser.setEmail(newEmail);
        if (newFirstName != null && !newFirstName.isEmpty()) {
            dbUser.setFirstName(newFirstName);
        }
        if (newLastName != null && !newLastName.isEmpty()) {
            dbUser.setLastName(newLastName);
        }
        if (u.role != null && !u.role.isBlank()) {
            dbUser.setRole(u.role);
        }
        if (u.isActive != null) {
            dbUser.setActive(u.isActive);
        }
        if (u.isBlocked != null) {
            dbUser.setIsBlocked(u.isBlocked);
        }
        if (u.hasPaidCurrentYear != null && u.hasPaidCurrentYear != currentlyPaid) {
            markFeePaid(dbUser, currentYear, u.hasPaidCurrentYear);
        }
        if (u.canCreateCategory != null) {
            dbUser.setCanCreateCategory(u.canCreateCategory);
        }
        if (passwordHash != null && dbUser.getSecret() != null) {
            dbUser.getSecret().setPassword(passwordHash);
            dbUser.revokeTokens();
        }
        accountSnapshots.invalidate(dbUser.getId());
        return Response.ok(JsonNodeFactory.instance.objectNode()
                .put("status", "success")
                .put("message", "User erfolgreich aktualisiert")).build();
    }

    private void markFeePaid(User user, int year, boolean paid) {
        if (paid) {
            YearlyFee fee = new YearlyFee(year, user);
            fee.setMarkedAt(System.currentTimeMillis());
            em.persist(fee);
            user.getYearlyFees().add(fee);
        } else {
            user.getYearlyFees().removeIf(fee -> fee.getFeeYear() == year);
            em.createStatement("DELETE FROM YearlyFee yf WHERE yf.user.id = :uid AND yf.feeYear = :year")
                    .setParameter("uid", user.getId())
                    .setParameter("year", year)
                    .execute();
        }
        // The fee list of the year changed: its Mitgliedsbeiträge post is unread again.
        em.createStatement("UPDATE ForumPost p SET p.contentChangedAt = :now WHERE p.id IN "
                + "(SELECT r.forumPostId FROM FeeRound r WHERE r.feeYear = :year)")
                .setParameter("now", System.currentTimeMillis())
                .setParameter("year", year)
                .execute();
    }

    /** Outcome of a password login: either the account or the error response to return. */
    public record LoginResult(User user, Response error, boolean credentialsRejected, AuthSessionOrm.Created session) {
        public LoginResult(User user, Response error, boolean credentialsRejected) {
            this(user, error, credentialsRejected, null);
        }
        public LoginResult(User user, Response error) {
            this(user, error, false);
        }
    }

    /** What the first, short login transaction read; the entity is detached once it ends. */
    record LoginCandidate(User user, String passwordHash, boolean verified, int tokenVersion,
            String oidcIssuer, String oidcSubject) { }

    /**
     * Local password login. bcrypt (verify and rehash) never runs while a transaction or database
     * connection is held: the account is read in a short transaction, the password is checked
     * outside of any transaction, and login time and a possible rehash are stored in a second short
     * transaction.
     */
    @WithSpan
    @Transactional(Transactional.TxType.NOT_SUPPORTED)
    public LoginResult authenticateLocal(Credentials credentials, String userAgent) {
        if (credentials == null || credentials.identifier() == null || credentials.password() == null) {
            return new LoginResult(null, Response.status(Response.Status.BAD_REQUEST)
                    .entity("Bitte Benutzername/E-Mail und Passwort eingeben.").build());
        }

        String identifier = credentials.identifier().trim();
        LoginCandidate candidate = loadLoginCandidate(identifier);
        User user = candidate.user();

        // Account state is only disclosed to callers who know the password.
        String storedPasswordHash = candidate.passwordHash();
        if (!passwordMatches(candidate, credentials.password())) {
            return new LoginResult(null, invalidCredentialsResponse(), true);
        }

        // Authentik owns linked accounts: a local password would bypass a block or group change there.
        if (user.isOidcLinked()) {
            ObjectNode response = JsonNodeFactory.instance.objectNode()
                    .put("status", "error")
                    .put("code", "OIDC_ACCOUNT")
                    .put("message", "Dieses Konto wird über Authentik verwaltet. Bitte melde dich über Authentik an.");
            return new LoginResult(null, Response.status(401).entity(response).build());
        }

        if (!candidate.verified()) {
            ObjectNode response = JsonNodeFactory.instance.objectNode()
                    .put("status", "error")
                    .put("code", "ACCOUNT_NOT_VERIFIED")
                    .put("message", "Bitte verifiziere dein Konto");
            return new LoginResult(null, Response.status(401).entity(response).build());
        }

        if (!helper.AccountStatus.isUsable(user)) {
            return new LoginResult(null, Response.status(403)
                    .header(helper.AccountStatus.STATUS_HEADER, helper.AccountStatus.STATUS_DENIED)
                    .entity(helper.AccountStatus.BLOCKED_MESSAGE).build());
        }

        // Passwords hashed with an older, cheaper cost are upgraded now that the plain password is at hand.
        String upgraded = tools.PasswordHasher.needsRehash(storedPasswordHash)
                ? tools.PasswordHasher.hash(credentials.password()) : null;

        return completeLoginSession(candidate, upgraded, userAgent);
    }

    /**
     * Unknown accounts are checked against a dummy hash, so the response time does not reveal them.
     */
    private static boolean passwordMatches(LoginCandidate candidate, String password) {
        String stored = candidate.passwordHash();
        try {
            return tools.PasswordHasher.matches(password, stored != null ? stored : DUMMY_PASSWORD_HASH) && stored != null;
        } catch (Exception e) {
            Telemetry.error("Password verification failed", e);
            return false;
        }
    }

    @Transactional
    LoginCandidate loadLoginCandidate(String identifier) {
        User user = findForLogin(identifier);
        String hash = user != null && user.getSecret() != null ? user.getSecret().getPassword() : null;
        boolean verified = user != null && user.getSecret() != null
                && Boolean.TRUE.equals(user.getSecret().getIsVerifyed());
        return new LoginCandidate(user, hash, verified, user != null ? user.getTokenVersion() : 0,
                user != null ? user.getOidcIssuer() : null, user != null ? user.getOidcSubject() : null);
    }

    @Transactional
    LoginResult completeLoginSession(LoginCandidate candidate, String upgradedHash, String userAgent) {
        User completed = completeLogin(candidate, upgradedHash);
        if (completed == null) return new LoginResult(null, invalidCredentialsResponse(), true);
        AuthSessionOrm.Created session = authSessions.createSession(completed.getId(), completed.getTokenVersion(),
                model.Users.AuthSession.METHOD_LOCAL, null, null, userAgent);
        return new LoginResult(completed, null, false, session);
    }

    /**
     * Second login transaction: stores login time/IP/country and, when the password was hashed
     * with a lower cost, the upgraded hash (only if the stored hash is still the one that was
     * verified, so a password change in between is never overwritten).
     */
    @Transactional
    User completeLogin(LoginCandidate candidate, String upgradedHash) {
        // Match password reset's SECRET -> USER lock order, then refresh both entities so a
        // persistence-context snapshot cannot hide a concurrent reset or account change.
        List<model.Users.Secret> secrets = em.createQuery(
                "SELECT s FROM Secret s WHERE s.user.id = :id", model.Users.Secret.class)
                .setParameter("id", candidate.user().getId())
                .setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList();
        if (secrets.isEmpty()) return null;
        model.Users.Secret secret = secrets.getFirst();
        em.refresh(secret, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        User user = em.find(User.class, candidate.user().getId(), jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (user == null) return null;
        em.refresh(user, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (!java.util.Objects.equals(candidate.passwordHash(), secret.getPassword())
                || candidate.tokenVersion() != user.getTokenVersion()
                || !helper.AccountStatus.isUsable(user) || !Boolean.TRUE.equals(secret.getIsVerifyed())
                || !java.util.Objects.equals(candidate.oidcIssuer(), user.getOidcIssuer())
                || !java.util.Objects.equals(candidate.oidcSubject(), user.getOidcSubject())) return null;
        if (upgradedHash != null) {
            secret.setPassword(upgradedHash);
            Telemetry.event("auth.password_rehashed", "user.id", user.getId());
        }
        recordLogin(user);
        return user;
    }

    /**
     * The account for a login identifier: an identifier with an {@code @} is an e-mail address and
     * only matches the e-mail column, anything else only matches the user name. One column per
     * lookup keeps the result independent of row order (no {@code OR ... LIMIT 1}).
     */
    private User findForLogin(String identifier) {
        if (identifier == null || identifier.isEmpty()) return null;
        String column = identifier.indexOf('@') >= 0 ? "email" : "userName";
        List<User> found = em.createQuery("SELECT u FROM User u WHERE u." + column + " = :val", User.class)
                .setParameter("val", identifier)
                .setMaxResults(1)
                .getResultList();
        return found.isEmpty() ? null : found.getFirst();
    }

    /**
     * Records activity for "zuletzt online" (see helper.LastSeenFilter). Runs outside a request,
     * hence its own request context; never moves the time backwards.
     */
    @Transactional
    @jakarta.enterprise.context.control.ActivateRequestContext
    public void touchLastSeen(Long userId, long now) {
        em.createStatement("UPDATE User u SET u.lastSeen = :now WHERE u.id = :id "
                + "AND (u.lastSeen IS NULL OR u.lastSeen < :now)")
                .setParameter("now", now)
                .setParameter("id", userId)
                .execute();
    }

    /** Stores login time, IP and (when a local GeoIP database is configured) country. */
    @Transactional
    @WithSpan
    public void recordLogin(User user) {
        User managed = em.contains(user) ? user : em.find(User.class, user.getId());
        if (managed == null) return;
        long now = Time.currentTimeInMillis();
        managed.setLastLogin(now);
        managed.setLastSeen(now);
        String clientIp = ipCapture.getClientIp();
        managed.setLastLoginIp(clientIp);
        if (clientIp != null && !"unknown".equals(clientIp)) {
            managed.setLastLoginCountry(geoIPService.getCountry(clientIp));
        }
    }

    @WithSpan
    @Transactional(Transactional.TxType.NOT_SUPPORTED)
    public Response resendVerification(Credentials credentials) {
        if (credentials == null || credentials.identifier() == null || credentials.password() == null) {
            return invalidCredentialsResponse();
        }

        String identifier = credentials.identifier().trim();
        if (identifier.isBlank() || credentials.password().isBlank()) {
            return invalidCredentialsResponse();
        }

        // Short transaction for the lookup; bcrypt below runs without a transaction or connection.
        LoginCandidate candidate = loadLoginCandidate(identifier);
        if (!passwordMatches(candidate, credentials.password())) {
            return invalidCredentialsResponse();
        }

        return issueVerificationCode(candidate.user().getId());
    }

    /** Second, short transaction of {@link #resendVerification}: new code, attempts reset, mail after commit. */
    @Transactional
    Response issueVerificationCode(Long userId) {
        User user = em.find(User.class, userId);
        if (user == null || user.getSecret() == null) return invalidCredentialsResponse();
        if (Boolean.TRUE.equals(user.getSecret().getIsVerifyed())) {
            return Response.status(Response.Status.CONFLICT)
                    .entity("Dieses Konto ist bereits verifiziert").build();
        }

        String verificationId = secretOrm.generateVerificationId();
        user.getSecret().setVerificationId(SecretOrm.hashVerificationCode(verificationId));
        user.getSecret().setVerificationTimestamp(Time.currentTimeInMillis());
        user.getSecret().setVerificationAttempts(0);
        em.merge(user.getSecret());

        // The recipient always comes from the authenticated account record, never
        // from a caller-controlled email address. Sent after commit, off the request thread.
        asyncMail.verification(user.getEmail(), verificationId);
        return Response.ok(JsonNodeFactory.instance.objectNode()
                .put("message", "Ein neuer Verifizierungscode wurde gesendet.")).build();
    }

    private Response invalidCredentialsResponse() {
        return Response.status(Response.Status.UNAUTHORIZED)
                .entity("Benutzername oder Passwort falsch").build();
    }

    /**
     * Ends every session of the account on every device: access tokens carry the
     * token version, refresh sessions are checked against it.
     */
    @Transactional
    @WithSpan
    public void revokeAllSessions(Long userId) {
        User user = userId != null ? em.find(User.class, userId) : null;
        if (user != null) {
            user.revokeTokens();
            accountSnapshots.invalidate(userId);
        }
    }

    @CacheResult(cacheName = "team-members")
    @WithSpan
    public List<User> getTeamMembers() {
        TypedQuery<User> query = em.createQuery(
                "SELECT u FROM User u WHERE u.role IN ('Admin', 'Vorstand', 'Mitglied', 'Frischling') AND u.isActive = true "
                        + "AND (u.isBlocked IS NULL OR u.isBlocked = false)",
                User.class);
        List<User> users = query.getResultList();
        statistics.populateYearlyFees(users);
        return users;
    }

    /**
     * Result of a profile update. When the e-mail address was changed, {@code pendingEmail} and
     * {@code code} are set: the address is stored only after that code, sent to the new address,
     * has been confirmed.
     */
    public record ProfileUpdate(User user, String pendingEmail, String code) { }

    public static boolean isValidEmail(String email) {
        return email != null && email.length() <= 254 && EMAIL_PATTERN.matcher(email).matches();
    }

    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public ProfileUpdate updateUserProfile(Long userId, String phrase, java.time.LocalDate birthday, String firstName,
            String lastName, String email, String userName, java.time.LocalDate joinedOn,
            String ribbon, String ribbonColor) {
        if (phrase != null && phrase.length() > 255) throw new IllegalArgumentException(PHRASE_TOO_LONG);
        String cleanRibbon = cleanRibbon(ribbon);
        String cleanRibbonColor = cleanRibbonColor(ribbonColor);
        if (joinedOn != null && (joinedOn.isAfter(Time.today())
                || joinedOn.getYear() < 1900)) {
            throw new IllegalArgumentException("Bitte gib für „Mitglied seit“ ein Datum in der Vergangenheit an.");
        }
        User user = em.find(User.class, userId);
        if (user == null) {
            return new ProfileUpdate(null, null, null);
        }
        String pendingEmail = null;
        String code = null;
        if (email != null && !email.isBlank() && !email.trim().equalsIgnoreCase(user.getEmail())) {
            String newEmail = email.trim();
            if (!isValidEmail(newEmail)) {
                throw new IllegalArgumentException(EMAIL_INVALID);
            }
            User existing = findByEmail(newEmail);
            if (existing != null && !existing.getId().equals(userId)) {
                throw new IllegalArgumentException(
                        "Diese E-Mail-Adresse wird bereits von einem anderen Benutzer verwendet.");
            }
            model.Users.Secret secret = user.getSecret();
            if (secret == null) {
                throw new IllegalArgumentException("Die E-Mail-Adresse dieses Kontos kann nicht geändert werden.");
            }
            code = secretOrm.generateVerificationId();
            secret.setPendingEmail(newEmail);
            secret.setPendingEmailCode(SecretOrm.hashResetToken(code));
            secret.setPendingEmailTimestamp(Time.currentTimeInMillis());
            secret.setPendingEmailAttempts(0);
            pendingEmail = newEmail;
            Telemetry.event("profile.email_change_requested", "user.id", userId);
        }
        if (userName != null && !userName.isBlank()) {
            // The rules apply to a new name; resending the current one (also an old one that predates them) is fine.
            if (!userName.trim().equals(user.getUserName())) {
                userName = normalizeUserName(userName);
                if (userName == null) {
                    throw new IllegalArgumentException(USERNAME_INVALID);
                }
            } else {
                userName = userName.trim();
            }
            User existing = findByUsername(userName);
            if (existing != null && !existing.getId().equals(userId)) {
                throw new IllegalArgumentException(
                        "Dieser Benutzername wird bereits verwendet.");
            }
            user.setUserName(userName);
        }
        if (firstName != null && !firstName.isBlank()) {
            String cleaned = cleanPersonName(firstName);
            if (cleaned.length() > PERSON_NAME_MAX) throw new IllegalArgumentException(NAME_TOO_LONG);
            if (!cleaned.isEmpty()) user.setFirstName(cleaned);
        }
        if (lastName != null && !lastName.isBlank()) {
            String cleaned = cleanPersonName(lastName);
            if (cleaned.length() > PERSON_NAME_MAX) throw new IllegalArgumentException(NAME_TOO_LONG);
            if (!cleaned.isEmpty()) user.setLastName(cleaned);
        }
        user.setPhrase(phrase);
        user.setBirthday(birthday);
        user.setJoinedOn(joinedOn);
        user.setRibbon(cleanRibbon);
        user.setRibbonColor(cleanRibbonColor);
        em.merge(user);
        return new ProfileUpdate(user, pendingEmail, code);
    }

    /** Address awaiting confirmation for this account, or null. */
    @WithSpan
    public String findPendingEmail(Long userId) {
        List<String> pending = em.createQuery(
                "SELECT s.pendingEmail FROM Secret s WHERE s.user.id = :uid AND s.pendingEmail IS NOT NULL", String.class)
                .setParameter("uid", userId)
                .setMaxResults(1)
                .getResultList();
        return pending.isEmpty() ? null : pending.getFirst();
    }

    /**
     * Stores the pending e-mail address once the code sent there is confirmed.
     *
     * @return null on success, otherwise the message for the user
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public String confirmEmailChange(Long userId, String code) {
        // SELECT ... FOR UPDATE as the first read of the transaction: parallel guesses are counted one
        // after the other, so at most five get through.
        model.Users.Secret secret = em.createQuery("SELECT s FROM Secret s WHERE s.user.id = :id", model.Users.Secret.class)
                .setParameter("id", userId)
                .setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
                .setMaxResults(1)
                .getResultStream().findFirst().orElse(null);
        User user = secret != null ? secret.getUser() : null;
        if (secret == null || secret.getPendingEmail() == null || secret.getPendingEmailCode() == null) {
            return "Es gibt keine offene Änderung der E-Mail-Adresse.";
        }
        Long requestedAt = secret.getPendingEmailTimestamp();
        if (requestedAt == null || Time.currentTimeInMillis() - requestedAt > EMAIL_CHANGE_TTL_MS
                || secret.getPendingEmailAttempts() >= model.Users.Secret.MAX_CODE_ATTEMPTS) {
            secret.clearPendingEmail();
            return "Der Code ist abgelaufen. Bitte ändere die E-Mail-Adresse erneut.";
        }
        boolean matches = code != null && java.security.MessageDigest.isEqual(
                SecretOrm.hashResetToken(code.trim()).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                secret.getPendingEmailCode().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (!matches) {
            int attempts = secret.getPendingEmailAttempts() + 1;
            secret.setPendingEmailAttempts(attempts);
            if (attempts >= model.Users.Secret.MAX_CODE_ATTEMPTS) {
                secret.clearPendingEmail();
                Telemetry.warn("E-mail change code entered wrongly too often", "user.id", userId,
                        "security.event", "email_change_code_exhausted");
                return "Der Code wurde zu oft falsch eingegeben. Bitte ändere die E-Mail-Adresse erneut.";
            }
            return "Der Code ist ungültig.";
        }
        String newEmail = secret.getPendingEmail();
        User existing = findByEmail(newEmail);
        if (existing != null && !existing.getId().equals(userId)) {
            secret.clearPendingEmail();
            return "Diese E-Mail-Adresse wird bereits von einem anderen Benutzer verwendet.";
        }
        user.setEmail(newEmail);
        secret.clearPendingEmail();
        accountSnapshots.invalidate(userId);
        Telemetry.event("profile.email_changed", "user.id", userId);
        return null;
    }

    @Transactional
    @WithSpan
    public void cancelEmailChange(Long userId) {
        User user = em.find(User.class, userId);
        if (user != null && user.getSecret() != null) {
            user.getSecret().clearPendingEmail();
        }
    }

    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public void updateUserPhotoUrl(Long userId, String photoUrl) {
        User user = em.find(User.class, userId);
        if (user != null) {
            user.setPhotoUrl(photoUrl);
            em.merge(user);
        }
    }

    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public void updateUserBackgroundUrl(Long userId, String backgroundUrl) {
        User user = em.find(User.class, userId);
        if (user != null) {
            user.setBackgroundUrl(backgroundUrl);
            em.merge(user);
        }
    }
}

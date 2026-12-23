package orm;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.ArrayList;
import java.time.LocalDate;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;

import io.quarkus.cache.CacheResult;
import io.quarkus.cache.CacheInvalidateAll;
import org.wildfly.security.password.Password;
import org.wildfly.security.password.PasswordFactory;
import org.wildfly.security.password.WildFlyElytronPasswordProvider;
import org.wildfly.security.password.interfaces.BCryptPassword;
import org.wildfly.security.password.util.ModularCrypt;


//Eigene
import model.User;
import model.Event;
import model.Gallery;
import model.YearlyFee;
import model.Users.UserUpdate;
import orm.Secrets.SecretOrm;
import tools.Email;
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
    Email email;

    @Inject
    RequestIpCapture ipCapture;

    @Inject
    GeoIPService geoIPService;

    @Inject
    NotificationService notificationService;

    @Inject
    EventOrm eventOrm;

    @Inject
    TreasuryOrm treasuryOrm;

    @Inject
    orm.Forum.ForumPostOrm forumPostOrm;

    @Inject
    jakarta.transaction.TransactionSynchronizationRegistry txRegistry;

    @Inject
    AccountSnapshotCache accountSnapshots;

    @Inject
    tools.AsyncMail asyncMail;

    @Inject
    AuthSessionOrm authSessions;

    /** Topic that takes the announcements of new events; events cannot be created without it. */
    @ConfigProperty(name = "app.events.forum-topic-id", defaultValue = "1")
    Long eventTopicId;

    @ConfigProperty(name = "user.photos.upload-dir", defaultValue = "${user.home}/wildrovers-uploads/user-photos")
    String photoUploadDir;

    @ConfigProperty(name = "user.backgrounds.upload-dir", defaultValue = "${user.home}/wildrovers-uploads/profile-backgrounds")
    String backgroundUploadDir;

    /** A confirmation code for a new e-mail address is valid this long. */
    static final long EMAIL_CHANGE_TTL_MS = 30 * 60 * 1000L;

    private static final java.util.regex.Pattern EMAIL_PATTERN =
            java.util.regex.Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** Same answer for a new sign-up and for an address that already has an account. */
    static final String SIGNUP_ACCEPTED = "Nutzer erfolgreich erstellt";

    public static final String USERNAME_INVALID = "Der Benutzername muss 3–50 Zeichen lang sein und darf kein @ enthalten.";
    public static final String NAME_TOO_LONG = "Vor- und Nachname dürfen höchstens 100 Zeichen lang sein.";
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

    @Inject
    @io.quarkus.cache.CacheName("team-members")
    io.quarkus.cache.Cache teamMembersCache;

    @WithSpan
    public Long getEventsAttendedCount(Long userId) {
        try {
            return em
                    .createQuery(
                            "SELECT COUNT(ea) FROM EventAttendance ea WHERE ea.user.id = :userId AND ea.status = 'YES'",
                            Long.class)
                    .setParameter("userId", userId)
                    .getSingleResult();
        } catch (Exception e) {
            Telemetry.warn("Failed to load events attended count", e, "user.id", userId);
            return 0L;
        }
    }

    /**
     * Events the user said YES to, per calendar year of the event (ascending). Replaces loading
     * every event with every attendance just to count one user's in the browser.
     */
    @WithSpan
    public java.util.Map<Integer, Long> getEventsAttendedByYear(Long userId) {
        java.util.Map<Integer, Long> byYear = new java.util.TreeMap<>();
        try {
            List<Object[]> rows = em.createQuery(
                    "SELECT EXTRACT(YEAR FROM e.eventDate), COUNT(ea) FROM EventAttendance ea JOIN ea.event e "
                            + "WHERE ea.user.id = :userId AND ea.status = 'YES' AND e.eventDate IS NOT NULL "
                            + "GROUP BY EXTRACT(YEAR FROM e.eventDate)", Object[].class)
                    .setParameter("userId", userId)
                    .getResultList();
            for (Object[] row : rows) byYear.put(((Number) row[0]).intValue(), ((Number) row[1]).longValue());
        } catch (Exception e) {
            Telemetry.warn("Failed to load events attended per year", e, "user.id", userId);
        }
        return byYear;
    }

    /** The events the user attended (YES), newest first. */
    @WithSpan
    public List<User.AttendedEvent> getAttendedEvents(Long userId) {
        try {
            return em.createQuery(
                    "SELECT DISTINCT e.id, e.title, e.eventDate FROM EventAttendance ea JOIN ea.event e "
                            + "WHERE ea.user.id = :userId AND ea.status = 'YES' AND e.eventDate IS NOT NULL "
                            + "ORDER BY e.eventDate DESC, e.id DESC", Object[].class)
                    .setParameter("userId", userId)
                    .getResultList().stream()
                    .map(row -> new User.AttendedEvent((Long) row[0], (String) row[1],
                            ((java.time.LocalDateTime) row[2]).toLocalDate().toString()))
                    .toList();
        } catch (Exception e) {
            Telemetry.warn("Failed to load attended events", e, "user.id", userId);
            return List.of();
        }
    }

    @WithSpan
    public Long getForumPostCount(Long userId) {
        try {
            return em.createQuery("SELECT COUNT(fp) FROM ForumPost fp WHERE fp.creator.id = :userId", Long.class)
                    .setParameter("userId", userId).getSingleResult();
        } catch (Exception e) {
            Telemetry.warn("Failed to load forum post count", e, "user.id", userId);
            return 0L;
        }
    }

    @WithSpan
    public Long getForumAnswerCount(Long userId) {
        try {
            return em.createQuery("SELECT COUNT(fa) FROM ForumAnswer fa WHERE fa.creator.id = :userId", Long.class)
                    .setParameter("userId", userId).getSingleResult();
        } catch (Exception e) {
            Telemetry.warn("Failed to load forum answer count", e, "user.id", userId);
            return 0L;
        }
    }

    @WithSpan
    public Long getForumTopicCount(Long userId) {
        try {
            return em.createQuery("SELECT COUNT(ft) FROM ForumTopic ft WHERE ft.creator.id = :userId", Long.class)
                    .setParameter("userId", userId).getSingleResult();
        } catch (Exception e) {
            Telemetry.warn("Failed to load forum topic count", e, "user.id", userId);
            return 0L;
        }
    }

    @WithSpan
    public Long getForumCategoryCount(Long userId) {
        try {
            return em.createQuery("SELECT COUNT(fc) FROM ForumCategory fc WHERE fc.creator.id = :userId", Long.class)
                    .setParameter("userId", userId).getSingleResult();
        } catch (Exception e) {
            Telemetry.warn("Failed to load forum category count", e, "user.id", userId);
            return 0L;
        }
    }

    private void populateForumActivity(List<User> users) {
        if (users == null || users.isEmpty()) return;
        List<Long> userIds = users.stream().map(User::getId).toList();

        Map<Long, Long> lastActivity = new HashMap<>();

        try {
            List<Object[]> rows = em.createQuery(
                    "SELECT fp.creator.id, COUNT(fp), MAX(fp.creationDate) FROM ForumPost fp "
                            + "WHERE fp.creator.id IN :userIds GROUP BY fp.creator.id", Object[].class)
                    .setParameter("userIds", userIds).getResultList();
            Map<Long, Long> counts = new HashMap<>();
            for (Object[] row : rows) {
                Long id = (Long) row[0];
                counts.put(id, (Long) row[1]);
                if (row[2] != null) lastActivity.put(id, (Long) row[2]);
            }
            for (User u : users) u.setForumPostCount(counts.getOrDefault(u.getId(), 0L));
        } catch (Exception e) {
            Telemetry.warn("Failed to populate forum post activity", e);
        }

        try {
            List<Object[]> rows = em.createQuery(
                    "SELECT fa.creator.id, COUNT(fa), MAX(fa.creationDate) FROM ForumAnswer fa "
                            + "WHERE fa.creator.id IN :userIds GROUP BY fa.creator.id", Object[].class)
                    .setParameter("userIds", userIds).getResultList();
            Map<Long, Long> counts = new HashMap<>();
            for (Object[] row : rows) {
                Long id = (Long) row[0];
                counts.put(id, (Long) row[1]);
                if (row[2] != null) lastActivity.merge(id, (Long) row[2], Math::max);
            }
            for (User u : users) u.setForumAnswerCount(counts.getOrDefault(u.getId(), 0L));
        } catch (Exception e) {
            Telemetry.warn("Failed to populate forum answer activity", e);
        }
        for (User u : users) u.setLastForumActivity(lastActivity.get(u.getId()));

        // Forum topics (not deleted)
        try {
            List<Object[]> counts = em.createQuery(
                    "SELECT ft.creator.id, COUNT(ft) FROM ForumTopic ft WHERE ft.creator.id IN :userIds GROUP BY ft.creator.id",
                    Object[].class)
                    .setParameter("userIds", userIds)
                    .getResultList();
            java.util.Map<Long, Long> map = new java.util.HashMap<>();
            for (Object[] row : counts) map.put((Long) row[0], (Long) row[1]);
            for (User u : users) u.setForumTopicCount(map.getOrDefault(u.getId(), 0L));
        } catch (Exception e) {
            Telemetry.warn("Failed to populate forum topic counts", e);
        }

        // Forum categories (not deleted)
        try {
            List<Object[]> counts = em.createQuery(
                    "SELECT fc.creator.id, COUNT(fc) FROM ForumCategory fc WHERE fc.creator.id IN :userIds GROUP BY fc.creator.id",
                    Object[].class)
                    .setParameter("userIds", userIds)
                    .getResultList();
            java.util.Map<Long, Long> map = new java.util.HashMap<>();
            for (Object[] row : counts) map.put((Long) row[0], (Long) row[1]);
            for (User u : users) u.setForumCategoryCount(map.getOrDefault(u.getId(), 0L));
        } catch (Exception e) {
            Telemetry.warn("Failed to populate forum category counts", e);
        }
    }

    private void populateEventsAttended(List<User> users) {
        if (users == null || users.isEmpty()) {
            return;
        }
        List<Long> userIds = users.stream().map(User::getId).toList();
        try {
            List<Object[]> counts = em.createQuery(
                    "SELECT ea.user.id, COUNT(ea) FROM EventAttendance ea WHERE ea.user.id IN :userIds AND ea.status = 'YES' GROUP BY ea.user.id",
                    Object[].class)
                    .setParameter("userIds", userIds)
                    .getResultList();

            java.util.Map<Long, Long> countsMap = new java.util.HashMap<>();
            for (Object[] row : counts) {
                countsMap.put((Long) row[0], (Long) row[1]);
            }

            for (User u : users) {
                u.setEventsAttended(countsMap.getOrDefault(u.getId(), 0L));
            }
        } catch (Exception e) {
            Telemetry.warn("Failed to populate events attended count", e);
        }
    }

    /** Fills hasPaidCurrentYear, feeDueCurrentYear and paidYears for an account loaded without them (e.g. via findById). */
    @WithSpan
    public void populateYearlyFees(User user) {
        if (user != null) populateYearlyFees(List.of(user));
    }

    /**
     * Populates transient fields hasPaidCurrentYear, feeDueCurrentYear and paidYears on each user.
     */
    private void populateYearlyFees(List<User> users) {
        if (users == null || users.isEmpty()) {
            return;
        }
        int currentYear = Time.today().getYear();
        List<Long> userIds = users.stream().map(User::getId).toList();
        try {
            List<YearlyFee> allFees = em.createQuery(
                    "SELECT yf FROM YearlyFee yf WHERE yf.user.id IN :userIds ORDER BY yf.feeYear",
                    YearlyFee.class)
                    .setParameter("userIds", userIds)
                    .getResultList();

            java.util.Map<Long, java.util.List<Integer>> feesByUser = new java.util.HashMap<>();
            for (YearlyFee yf : allFees) {
                feesByUser.computeIfAbsent(yf.getUser().getId(), _ -> new java.util.ArrayList<>())
                        .add(yf.getFeeYear());
            }

            for (User u : users) {
                java.util.List<Integer> years = feesByUser.getOrDefault(u.getId(), java.util.Collections.emptyList());
                u.setPaidYears(years);
                u.setHasPaidCurrentYear(years.contains(currentYear));
                u.setFeeDueCurrentYear(u.owesFee(currentYear));
            }
        } catch (Exception e) {
            Telemetry.warn("Failed to populate yearly fees", e);
        }
    }

    @WithSpan
    public List<User> getUsers() {
        TypedQuery<User> query = em.createQuery("SELECT u FROM User u", User.class);
        List<User> users = query.getResultList();
        populateEventsAttended(users);
        populateYearlyFees(users);
        populateForumActivity(users);
        return users;
    }

    @io.quarkus.runtime.annotations.RegisterForReflection
    public record AdminUserPage(List<User> items, long total, int page, Map<Long, List<String>> attendedEventTitles) {}

    /**
     * One page of users for the user management. A non-blank query keeps the users whose user
     * name, first name, last name or "first last" contains it (any case). '!' escapes the LIKE
     * wildcards: a backslash would itself be an escape in MariaDB string literals.
     */
    @Transactional
    public AdminUserPage getAdminUserPage(int requestedPage, int size, int year, String query) {
        String search = query == null || query.isBlank() ? null : query.trim().toLowerCase(java.util.Locale.ROOT);
        String where = search == null ? "" : " WHERE LOWER(u.userName) LIKE :q ESCAPE '!' OR LOWER(u.firstName) LIKE :q ESCAPE '!'"
                + " OR LOWER(u.lastName) LIKE :q ESCAPE '!'"
                + " OR LOWER(CONCAT(COALESCE(u.firstName, ''), ' ', COALESCE(u.lastName, ''))) LIKE :q ESCAPE '!'";
        String pattern = search == null ? null
                : "%" + search.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        var countQuery = em.createQuery("SELECT COUNT(u) FROM User u" + where, Long.class);
        var pageQuery = em.createQuery("SELECT u FROM User u" + where + " ORDER BY u.id", User.class);
        if (pattern != null) {
            countQuery.setParameter("q", pattern);
            pageQuery.setParameter("q", pattern);
        }
        long total = countQuery.getSingleResult();
        int page = (int) Math.min(requestedPage, Math.max(0, total - 1) / size);
        List<User> users = pageQuery.setFirstResult(page * size).setMaxResults(size).getResultList();
        if (users.isEmpty()) return new AdminUserPage(users, total, page, Map.of());

        populateYearlyFees(users);
        Map<Long, List<String>> eventTitles = new HashMap<>();
        var start = LocalDate.of(year, 1, 1).atStartOfDay();
        for (Object[] row : em.createQuery(
                "SELECT a.user.id, e.title FROM EventAttendance a JOIN a.event e "
                        + "WHERE a.user.id IN :users AND a.status = 'YES' AND e.eventDate >= :from AND e.eventDate < :to "
                        + "GROUP BY a.user.id, e.id, e.eventDate, e.title ORDER BY e.eventDate, e.id", Object[].class)
                .setParameter("users", users.stream().map(User::getId).toList())
                .setParameter("from", start).setParameter("to", start.plusYears(1)).getResultList()) {
            eventTitles.computeIfAbsent((Long) row[0], _ -> new ArrayList<>()).add((String) row[1]);
        }
        return new AdminUserPage(users, total, page, eventTitles);
    }

    @io.quarkus.runtime.annotations.RegisterForReflection
    public record UserForumActivity(Long id, String userName, Long forumPostCount, Long forumAnswerCount,
            Long forumTopicCount, Long forumCategoryCount, Long lastForumActivity) {}

    public List<UserForumActivity> getAdminForumActivity() {
        List<User> users = em.createQuery("SELECT u.id, u.userName FROM User u ORDER BY u.id", Object[].class)
                .getResultList().stream().map(row -> {
                    User user = new User();
                    user.setId((Long) row[0]);
                    user.setUserName((String) row[1]);
                    return user;
                }).toList();
        populateForumActivity(users);
        return users.stream().map(u -> new UserForumActivity(u.getId(), u.getUserName(), u.getForumPostCount(),
                u.getForumAnswerCount(), u.getForumTopicCount(), u.getForumCategoryCount(),
                u.getLastForumActivity())).toList();
    }

    @WithSpan
    public List<User> getUserById(Long userId) {
        TypedQuery<User> query = em.createQuery("SELECT u FROM User u WHERE id =: val", User.class);
        query.setParameter("val", userId);
        List<User> users = query.getResultList();
        populateEventsAttended(users);
        populateYearlyFees(users);
        populateForumActivity(users);
        return users;
    }

    @WithSpan
    public List<User> getUserByUsername(String userName) {
        TypedQuery<User> query = em.createQuery("SELECT u FROM User u WHERE userName =: val", User.class);
        query.setParameter("val", userName);
        List<User> users = query.getResultList();
        populateYearlyFees(users);
        return users;
    }

    @WithSpan
    public User findByUsername(String username) {
        try {
            return em.createQuery("SELECT u FROM User u WHERE u.userName = :val", User.class)
                    .setParameter("val", username)
                    .getSingleResult();
        } catch (jakarta.persistence.NoResultException _) {
            return null;
        } catch (RuntimeException e) {
            Telemetry.warn("User lookup by username failed", e);
            throw e;
        }
    }

    @WithSpan
    public User findByEmail(String email) {
        try {
            return em.createQuery("SELECT u FROM User u WHERE u.email = :val", User.class)
                    .setParameter("val", email)
                    .getSingleResult();
        } catch (jakarta.persistence.NoResultException _) {
            return null;
        } catch (Exception e) {
            Telemetry.warn("User lookup by email failed", e);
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

    /** True for an existing account that is neither blocked nor deactivated (its profile images may be shown). */
    @WithSpan
    public boolean isListed(Long id) {
        if (id == null) return false;
        Boolean cached = LISTED.getIfPresent(id);
        if (cached != null) return cached;
        boolean listed = loadListed(id);
        LISTED.put(id, listed);
        return listed;
    }

    /**
     * Photos and backgrounds are served very often; whether an account is listed (active and not
     * blocked) is remembered per user id for 60 s. {@link #forgetListed} drops an entry as soon as
     * the account changes in this process.
     */
    private static final com.github.benmanes.caffeine.cache.Cache<Long, Boolean> LISTED =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .expireAfterWrite(60, java.util.concurrent.TimeUnit.SECONDS)
                    .maximumSize(10_000)
                    .build();

    public static void forgetListed(Long id) {
        if (id != null) LISTED.invalidate(id);
    }

    public static void forgetAllListed() {
        LISTED.invalidateAll();
    }

    private boolean loadListed(Long id) {
        return em.createQuery("SELECT COUNT(u) FROM User u WHERE u.id = :id AND u.isActive = true "
                + "AND (u.isBlocked IS NULL OR u.isBlocked = false)", Long.class)
                .setParameter("id", id).getSingleResult() > 0;
    }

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
        String passwordHash = unbound ? tools.PasswordHasher.hash(java.util.UUID.randomUUID().toString()) : null;
        String secretHash = unbound ? tools.PasswordHasher.hash(java.util.UUID.randomUUID().toString()) : null;
        return resolveOidcUserTransactional(profile, mappedRole, passwordHash, secretHash);
    }

    @Transactional
    OidcResolution resolveOidcUserTransactional(OidcProfile profile, String mappedRole,
            String passwordHash, String secretHash) {
        String role = mappedRole != null ? mappedRole : model.Users.Roles.VSISITOR;
        boolean changed = false;
        User user = findByOidcIdentity(profile.issuer(), profile.subject());

        if (user == null) {
            String email = profile.email() != null ? profile.email().trim() : null;
            if (email == null || email.isBlank()) {
                return new OidcResolution(null,
                        "Dein Anmeldekonto liefert keine E-Mail-Adresse. Bitte wende dich an den Vorstand.");
            }
            User existing = findByEmail(email);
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
                user = createOidcUser(profile, email, role, passwordHash, secretHash);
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

    private User createOidcUser(OidcProfile profile, String email, String role, String passwordHash, String secretHash) {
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
        usr.setPassword(passwordHash);
        usr.setRegDate(Time.currentTimeInMillis());
        em.persist(usr);

        // Register secret for user, marked verified since they authenticated via OIDC
        String verificationId = secretOrm.generateVerificationId();
        String dummyHash = secretHash;
        secretOrm.addSecret(usr.getId(), true, verificationId, dummyHash);

        recordSignupNotification(usr);
        return usr;
    }

    private String uniqueUsername(String preferred, String subject) {
        String base = preferred != null ? preferred.trim() : "";
        if (base.isBlank()) {
            base = "oidc-" + Integer.toHexString(subject.hashCode());
        }
        if (base.length() > 40) {
            base = base.substring(0, 40);
        }
        String candidate = base;
        java.security.SecureRandom random = new java.security.SecureRandom();
        for (int attempt = 0; attempt < 20 && findByUsername(candidate) != null; attempt++) {
            candidate = base + "-" + (1000 + random.nextInt(9000));
        }
        if (findByUsername(candidate) != null) {
            candidate = base + "-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        }
        return candidate;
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
        usr.setPassword(passwordHash);
        usr.setRegDate(Time.currentTimeInMillis());
        usr.setActive(true);
        usr.setIsBlocked(false);
        usr.setCanCreateCategory(false);
        usr.setRole(model.Users.Roles.VSISITOR);

        try {
            em.persist(usr);
        } catch (Exception e) {
            Telemetry.error("Inserting user failed", e);
            return Response.status(500).entity("Fehler beim Nutzer einfügen").build();
        }

        // The secret needs the generated user id, so it is created after the user is persisted.
        String verificationId = secretOrm.generateVerificationId();
        secretOrm.addSecret(usr.getId(), false, verificationId, passwordHash);
        recordSignupNotification(usr);

        // Sent after commit on a worker thread: a slow mail server no longer holds the
        // transaction and its connection. A lost mail can be re-requested via resend-verification.
        asyncMail.verification(usr.getEmail(), verificationId);
        return Response.status(201).entity(SIGNUP_ACCEPTED).build();
    }

    private void recordSignupNotification(User user) {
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
        boolean newPassword = incoming != null && !incoming.isBlank() && !incoming.startsWith("$2");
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
    private boolean isLastAdmin(User user) {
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
        String newEmail = u.email != null ? u.email : dbUser.getEmail();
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
        Boolean active = u.isActive != null ? u.isActive : u.active;
        boolean losesAdmin = (u.role != null && !u.role.isBlank() && !model.Users.Roles.ADMIN.equals(u.role))
                || Boolean.FALSE.equals(active) || Boolean.TRUE.equals(u.isBlocked);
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
        if (active != null) {
            dbUser.setActive(active);
        }
        if (u.isBlocked != null) {
            dbUser.setIsBlocked(u.isBlocked);
        }
        if (u.hasPaidCurrentYear != null && u.hasPaidCurrentYear != currentlyPaid) {
            if (u.hasPaidCurrentYear) {
                YearlyFee yf = new YearlyFee(currentYear, dbUser);
                yf.setMarkedAt(System.currentTimeMillis());
                em.persist(yf);
                dbUser.getYearlyFees().add(yf);
            } else {
                dbUser.getYearlyFees().removeIf(yf -> yf.getFeeYear() == currentYear);
                em.createStatement("DELETE FROM YearlyFee yf WHERE yf.user.id = :uid AND yf.feeYear = :year")
                        .setParameter("uid", dbUser.getId())
                        .setParameter("year", currentYear)
                        .execute();
            }
            // The fee list of the year changed: its Mitgliedsbeiträge post is unread again.
            em.createStatement("UPDATE ForumPost p SET p.contentChangedAt = :now WHERE p.id IN "
                    + "(SELECT r.forumPostId FROM FeeRound r WHERE r.feeYear = :year)")
                    .setParameter("now", System.currentTimeMillis())
                    .setParameter("year", currentYear)
                    .execute();
        }
        if (u.canCreateCategory != null) {
            dbUser.setCanCreateCategory(u.canCreateCategory);
        }
        if (u.password != null && !u.password.isBlank()) {
            // Only re-hash if the value is a plain-text password, not already a BCrypt hash.
            // BCrypt hashes always start with '$2' — re-hashing them would corrupt the stored password.
            String incoming = u.password;
            if (!incoming.startsWith("$2")) {
                if (dbUser.getSecret() != null) {
                    dbUser.getSecret().setPassword(passwordHash);
                    dbUser.revokeTokens();
                }
            }
        }
        accountSnapshots.invalidate(dbUser.getId());
        return Response.ok(JsonNodeFactory.instance.objectNode()
                .put("status", "success")
                .put("message", "User erfolgreich aktualisiert")).build();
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
    public LoginResult authenticateLocal(User usr, String userAgent) {
        if (usr == null || (usr.getUserName() == null && usr.getEmail() == null) || usr.getPassword() == null) {
            return new LoginResult(null, Response.status(Response.Status.BAD_REQUEST)
                    .entity("Bitte Benutzername/E-Mail und Passwort eingeben.").build());
        }

        String identifier = (usr.getUserName() != null ? usr.getUserName() : usr.getEmail()).trim();
        LoginCandidate candidate = loadLoginCandidate(identifier);
        User user = candidate.user();

        // Always verify a password hash before revealing anything: unknown accounts are
        // checked against a dummy hash so the response time does not reveal them, and
        // account state is only disclosed to callers who know the password.
        String storedPasswordHash = candidate.passwordHash();
        boolean passwordMatches;
        try {
            passwordMatches = verifyBCryptPassword(
                    storedPasswordHash != null ? storedPasswordHash : DUMMY_PASSWORD_HASH, usr.getPassword())
                    && storedPasswordHash != null;
        } catch (Exception e) {
            Telemetry.error("Password verification failed", e);
            passwordMatches = false;
        }
        if (!passwordMatches) {
            return new LoginResult(null, invalidCredentialsResponse(), true);
        }

        // Authentik owns linked accounts: a local password would bypass a block or group change there.
        if (user.isOidcLinked()) {
            ObjectNode response = JsonNodeFactory.instance.objectNode()
                    .put("code", "OIDC_ACCOUNT")
                    .put("message", "Dieses Konto wird über Authentik verwaltet. Bitte melde dich über Authentik an.");
            return new LoginResult(null, Response.status(401).entity(response).build());
        }

        if (!candidate.verified()) {
            ObjectNode response = JsonNodeFactory.instance.objectNode()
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
                ? tools.PasswordHasher.hash(usr.getPassword()) : null;

        return completeLoginSession(candidate, upgraded, userAgent);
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

    @Inject AuthSessionOrm loginSessions;

    @Transactional
    LoginResult completeLoginSession(LoginCandidate candidate, String upgradedHash, String userAgent) {
        User completed = completeLogin(candidate, upgradedHash);
        if (completed == null) return new LoginResult(null, invalidCredentialsResponse(), true);
        AuthSessionOrm.Created session = loginSessions.createSession(completed.getId(), completed.getTokenVersion(),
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
            user.setPassword(upgradedHash);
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
    public Response resendVerification(User credentials) {
        if (credentials == null || credentials.getPassword() == null
                || (credentials.getUserName() == null && credentials.getEmail() == null)) {
            return invalidCredentialsResponse();
        }

        String identifier = credentials.getUserName() != null
                ? credentials.getUserName().trim()
                : credentials.getEmail().trim();
        if (identifier.isBlank() || credentials.getPassword().isBlank()) {
            return invalidCredentialsResponse();
        }

        // Short transaction for the lookup; bcrypt below runs without a transaction or connection.
        LoginCandidate candidate = null;
        try {
            candidate = loadLoginCandidate(identifier);
        } catch (Exception e) {
            Telemetry.warn("Login lookup failed", e);
        }
        User user = candidate != null ? candidate.user() : null;

        // Unknown accounts are checked against a dummy hash, so the response time does not reveal them.
        String storedPasswordHash = candidate != null ? candidate.passwordHash() : null;
        boolean passwordMatches;
        try {
            passwordMatches = verifyBCryptPassword(
                    storedPasswordHash != null ? storedPasswordHash : DUMMY_PASSWORD_HASH, credentials.getPassword())
                    && storedPasswordHash != null;
        } catch (Exception _) {
            Telemetry.event("verification.resend_rejected");
            passwordMatches = false;
        }
        if (!passwordMatches) {
            return invalidCredentialsResponse();
        }

        return issueVerificationCode(user.getId());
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

    public static boolean verifyBCryptPassword(String bCryptPasswordHash, String passwordToVerify)
            throws Exception {

        WildFlyElytronPasswordProvider provider = new WildFlyElytronPasswordProvider();

        // 1. Create a BCrypt Password Factory
        PasswordFactory passwordFactory = PasswordFactory.getInstance(BCryptPassword.ALGORITHM_BCRYPT, provider);

        // 2. Decode the hashed user password
        Password userPasswordDecoded = ModularCrypt.decode(bCryptPasswordHash);

        // 3. Translate the decoded user password object to one which is consumable by
        // this factory.
        Password userPasswordRestored = passwordFactory.translate(userPasswordDecoded);

        // Verify existing user password you want to verify
        return passwordFactory.verify(userPasswordRestored, passwordToVerify.toCharArray());
    }

    @CacheResult(cacheName = "team-members")
    @WithSpan
    public List<User> getTeamMembers() {
        TypedQuery<User> query = em.createQuery(
                "SELECT u FROM User u WHERE u.role IN ('Admin', 'Vorstand', 'Mitglied', 'Frischling') AND u.isActive = true "
                        + "AND (u.isBlocked IS NULL OR u.isBlocked = false)",
                User.class);
        List<User> users = query.getResultList();
        populateYearlyFees(users);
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
                throw new IllegalArgumentException("Bitte gib eine gültige E-Mail-Adresse ein.");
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

    /**
     * Deletes the chosen data of an account. Content others take part in stays without its author:
     * see {@link #deleteForumContent}. Events go the same way as when deleted one by one
     * (calendar entry, announcement, poll link, cancellation for coming events).
     *
     * @param actorId who deletes, so that they are not notified about it; may be null
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @CacheInvalidateAll(cacheName = "event-years")
    @WithSpan
    public Response deleteUserWithOptions(Long userId, boolean deleteAccount, boolean deleteEvents, boolean deletePosts, boolean deleteGallery, boolean hardDelete, Long actorId) {
        accountSnapshots.invalidate(userId);
        Telemetry.attrs("user.id", userId, "user.delete.account", deleteAccount, "user.delete.events", deleteEvents,
                "user.delete.posts", deletePosts, "user.delete.gallery", deleteGallery, "user.delete.hard", hardDelete);
        User user = em.find(User.class, userId);
        if (user == null) {
            return Response.status(404).entity("Benutzer nicht gefunden").build();
        }
        if (deleteAccount && isLastAdmin(user)) {
            return Response.status(Response.Status.CONFLICT).entity(LAST_ADMIN).build();
        }
        try {
            if (deleteEvents) {
                em.createStatement("DELETE FROM EventAttendance ea WHERE ea.user.id = :uid")
                        .setParameter("uid", userId).execute();
                deleteEventsOf(userId, actorId);
            }

            if (deleteGallery) {
                em.createStatement("DELETE FROM Gallery g WHERE g.creator.id = :uid")
                        .setParameter("uid", userId).execute();
            }

            if (deletePosts) {
                deleteForumContent(userId);
            }

            if (deleteAccount) {
                // Delete EventAttendance records to prevent FK violations
                em.createStatement("DELETE FROM EventAttendance ea WHERE ea.user.id = :uid")
                        .setParameter("uid", userId).execute();

                if (!deleteEvents) {
                    em.createStatement("UPDATE Event e SET e.creator = null WHERE e.creator.id = :uid")
                            .setParameter("uid", userId).execute();
                }
                if (!deleteGallery) {
                    em.createStatement("UPDATE Gallery g SET g.creator = null WHERE g.creator.id = :uid")
                            .setParameter("uid", userId).execute();
                }

                // Nullify mentor relationship
                em.createStatement("UPDATE User u SET u.mentor = null WHERE u.mentor.id = :uid")
                        .setParameter("uid", userId).execute();

                // Delete Secret and every browser session
                em.createStatement("DELETE FROM Secret s WHERE s.user.id = :uid")
                        .setParameter("uid", userId).execute();
                em.createStatement("DELETE FROM AuthSession s WHERE s.userId = :uid")
                        .setParameter("uid", userId).execute();
                // Entries in collective orders
                em.createStatement("DELETE FROM OrderEntry e WHERE e.user.id = :uid")
                        .setParameter("uid", userId).execute();
                // Unapproved yearly-fee reports (approved ones live on as Teamkasse bookings)
                em.createStatement("DELETE FROM FeeClaim c WHERE c.user.id = :uid")
                        .setParameter("uid", userId).execute();
                // Notification settings, pending news and the webhook with its secret
                em.createStatement("DELETE FROM NotificationReceipt r WHERE r.user.id = :uid")
                        .setParameter("uid", userId).execute();
                em.createStatement("DELETE FROM NotificationPreference p WHERE p.user.id = :uid")
                        .setParameter("uid", userId).execute();
                em.createStatement("DELETE FROM UserWebhook w WHERE w.user.id = :uid")
                        .setParameter("uid", userId).execute();
                // Contact data
                em.createStatement("DELETE FROM Phone p WHERE p.user.id = :uid")
                        .setParameter("uid", userId).execute();
                em.createStatement("DELETE FROM Address a WHERE a.userAddress.id = :uid")
                        .setParameter("uid", userId).execute();

                deletePollVotes(userId);
                deleteLikes(userId);
                em.createStatement("DELETE FROM ForumPostView v WHERE v.user.id = :uid")
                        .setParameter("uid", userId).execute();
                em.createStatement("DELETE FROM ForumTopicView v WHERE v.userId = :uid")
                        .setParameter("uid", userId).execute();

                // Nullify creator/editor on remaining forum entities
                if (!deletePosts) {
                    em.createStatement("UPDATE ForumCategory c SET c.creator = null WHERE c.creator.id = :uid")
                            .setParameter("uid", userId).execute();
                    em.createStatement("UPDATE ForumTopic t SET t.creator = null WHERE t.creator.id = :uid")
                            .setParameter("uid", userId).execute();
                    em.createStatement("UPDATE ForumPost p SET p.creator = null WHERE p.creator.id = :uid")
                            .setParameter("uid", userId).execute();
                    em.createStatement("UPDATE ForumAnswer a SET a.creator = null WHERE a.creator.id = :uid")
                            .setParameter("uid", userId).execute();
                }
                em.createStatement("UPDATE ForumPost p SET p.editor = null WHERE p.editor.id = :uid")
                        .setParameter("uid", userId).execute();
                em.createStatement("UPDATE ForumAnswer a SET a.editor = null WHERE a.editor.id = :uid")
                        .setParameter("uid", userId).execute();

                em.flush();
                em.clear();

                // Soft delete blocks the record instead of removing it so OIDC JIT provisioning
                // cannot recreate it: the OIDC lookup goes by issuer + subject, which stay, and the
                // isBlocked check in UserPrincipalResolver returns 403. Personal data is removed.
                user = em.find(User.class, userId);
                if (user != null) {
                    if (hardDelete) {
                        em.remove(user);
                    } else {
                        user.setActive(false);
                        user.setIsBlocked(true);
                        user.setFirstName("Gelöscht");
                        user.setLastName("Gelöscht");
                        user.setUserName("geloescht-" + userId);
                        // Unique and required: a placeholder on a reserved domain that never receives mail.
                        user.setEmail("geloescht-" + userId + "@deleted.invalid");
                        user.setPhrase(null);
                        user.setPhotoUrl(null);
                        user.setBackgroundUrl(null);
                        user.setBirthday(null);
                        user.setLastLoginIp(null);
                        user.setLastLoginCountry(null);
                        user.setRibbon(null);
                        user.setRibbonColor(null);
                        user.setJoinedOn(null);
                        user.setRegDate(null);
                        user.setMemberSince(null);
                        user.setLastLogin(null);
                        user.setLastSeen(null);
                        user.setVisitedOps(null);
                        // Required, but not a hash, so no password matches it. Logins use Secret, deleted above.
                        user.setPassword("geloescht-" + userId);
                        user.revokeTokens();
                        em.merge(user);
                    }
                }
                // Only once the account is really gone: a rolled back deletion keeps its pictures.
                afterCommit(() -> deleteProfileImages(userId));
            }
            em.flush();

            return Response.ok("Benutzer erfolgreich gelöscht").build();
        } catch (Exception e) {
            Telemetry.error("Deleting user failed", e, "user.id", userId);
            // All or nothing: without this, the steps before the error would be committed.
            io.quarkus.narayana.jta.QuarkusTransaction.setRollbackOnly();
            return Response.status(500).entity("Fehler beim Löschen des Benutzers.").build();
        }
    }

    /**
     * Deletes the member's events like {@link EventOrm#deleteEvent} does for a single one. Coming
     * events are reported as cancelled. The calendar entries are removed by the next retry run of
     * {@link tools.EventCalendarSync}. Clears the persistence context.
     */
    private void deleteEventsOf(Long userId, Long actorId) {
        List<Event> events = em.createQuery("SELECT e FROM Event e WHERE e.creator.id = :uid ORDER BY e.id", Event.class)
                .setParameter("uid", userId).getResultList();
        for (Event event : events) {
            if (!eventOrm.hasPassed(event)) {
                notificationService.recordEvent(event, "DELETED", actorId, frontendUrl);
            }
        }
        for (Long eventId : events.stream().map(Event::getId).toList()) {
            eventOrm.deleteEvent(eventId);
        }
        em.flush();
        em.clear();
    }

    /**
     * Deletes the member's answers, posts and topics, except what the club still needs. A post stays,
     * without its author, when it holds answers, poll votes, order items or order entries of others,
     * a fee list, or belongs to an event. Topics stay when they hold posts or are special topics
     * (Teamkasse, Mitgliedsbeiträge, event announcements). Categories always stay. Clears the persistence context.
     */
    private void deleteForumContent(Long userId) {
        List<Long> answeredPosts = em.createQuery(
                "SELECT DISTINCT a.post.id FROM ForumAnswer a WHERE a.creator.id = :uid AND a.post IS NOT NULL", Long.class)
                .setParameter("uid", userId).getResultList();
        em.createStatement("DELETE FROM ForumAnswer a WHERE a.creator.id = :uid")
                .setParameter("uid", userId).execute();
        if (!answeredPosts.isEmpty()) {
            em.createNativeStatement("UPDATE FORUM_POSTS SET answerCount = "
                    + "(SELECT COUNT(*) FROM FORUM_ANSWERS a WHERE a.post_id = FORUM_POSTS.id) WHERE id IN (:pids)")
                    .setParameter("pids", answeredPosts).execute();
            orm.Forum.ForumAnswerOrm.resetLastActivity(em, answeredPosts);
        }

        List<Long> postIds = em.createQuery("SELECT p.id FROM ForumPost p WHERE p.creator.id = :uid", Long.class)
                .setParameter("uid", userId).getResultList();
        if (!postIds.isEmpty()) {
            java.util.Set<Long> shared = new java.util.HashSet<>();
            for (String sql : new String[] {
                    "SELECT a.post_id FROM FORUM_ANSWERS a WHERE a.post_id IN (:pids)",
                    "SELECT p.post_id FROM FORUM_POLLS p JOIN FORUM_POLL_VOTES v ON v.poll_id = p.id "
                            + "WHERE p.post_id IN (:pids) AND v.user_id <> :uid",
                    "SELECT p.post_id FROM FORUM_POLLS p JOIN FORUM_POLL_OPTIONS o ON o.poll_id = p.id "
                            + "JOIN FORUM_POLL_OPTION_VOTES v ON v.option_id = o.id "
                            + "WHERE p.post_id IN (:pids) AND v.user_id <> :uid" }) {
                var query = em.createNativeQuery(sql, Long.class).setParameter("pids", postIds);
                if (sql.contains(":uid")) query.setParameter("uid", userId);
                shared.addAll(query.getResultList());
            }
            shared.addAll(em.createQuery("SELECT e.collectiveOrder.post.id FROM OrderEntry e "
                    + "WHERE e.collectiveOrder.post.id IN :pids AND e.user.id <> :uid", Long.class)
                    .setParameter("pids", postIds).setParameter("uid", userId).getResultList());
            shared.addAll(em.createQuery("SELECT i.collectiveOrder.post.id FROM OrderItem i "
                    + "WHERE i.collectiveOrder.post.id IN :pids AND i.addedBy <> :uid", Long.class)
                    .setParameter("pids", postIds).setParameter("uid", userId).getResultList());
            shared.addAll(em.createQuery("SELECT r.forumPostId FROM FeeRound r WHERE r.forumPostId IN :pids", Long.class)
                    .setParameter("pids", postIds).getResultList());
            shared.addAll(em.createQuery("SELECT e.forumPostId FROM Event e WHERE e.forumPostId IN :pids", Long.class)
                    .setParameter("pids", postIds).getResultList());
            for (Long postId : postIds) {
                if (!shared.contains(postId)) forumPostOrm.deletePostById(postId);
            }
            em.createStatement("UPDATE ForumPost p SET p.creator = null WHERE p.creator.id = :uid")
                    .setParameter("uid", userId).execute();
        }

        deletePollVotes(userId);
        deleteLikes(userId);
        em.createStatement("DELETE FROM ForumPostView v WHERE v.user.id = :uid")
                .setParameter("uid", userId).execute();
        em.createStatement("DELETE FROM ForumTopicView v WHERE v.userId = :uid")
                .setParameter("uid", userId).execute();

        List<Object[]> emptyTopics = em.createQuery("SELECT t.id, t.category.id FROM ForumTopic t LEFT JOIN t.category "
                + "WHERE t.creator.id = :uid AND t.specialType IS NULL AND t.id <> :eventTopic "
                + "AND NOT EXISTS (SELECT 1 FROM ForumPost p WHERE p.topic.id = t.id)", Object[].class)
                .setParameter("uid", userId).setParameter("eventTopic", eventTopicId).getResultList();
        for (Object[] topic : emptyTopics) {
            em.createStatement("DELETE FROM ForumTopicView v WHERE v.topicId = :id").setParameter("id", topic[0]).execute();
            em.createStatement("DELETE FROM ForumTopic t WHERE t.id = :id").setParameter("id", topic[0]).execute();
            if (topic[1] != null) {
                em.createStatement("UPDATE ForumCategory c SET c.topicCount = c.topicCount - 1 WHERE c.id = :id AND c.topicCount > 0")
                        .setParameter("id", topic[1]).execute();
            }
        }
        em.createStatement("UPDATE ForumTopic t SET t.creator = null WHERE t.creator.id = :uid")
                .setParameter("uid", userId).execute();
        em.createStatement("UPDATE ForumCategory c SET c.creator = null WHERE c.creator.id = :uid")
                .setParameter("uid", userId).execute();
        em.flush();
        em.clear();
    }

    /** Takes the member's votes out of all polls, including the stored count per option. */
    private void deletePollVotes(Long userId) {
        for (Long optionId : em.createNativeQuery("SELECT option_id FROM FORUM_POLL_OPTION_VOTES WHERE user_id = :uid", Long.class)
                .setParameter("uid", userId).getResultList()) {
            em.createStatement("UPDATE PollOptions o SET o.votes = o.votes - 1 WHERE o.id = :oid AND o.votes > 0")
                    .setParameter("oid", optionId).execute();
        }
        em.createNativeStatement("DELETE FROM FORUM_POLL_OPTION_VOTES WHERE user_id = :uid")
                .setParameter("uid", userId).execute();
        em.createNativeStatement("DELETE FROM FORUM_POLL_VOTES WHERE user_id = :uid")
                .setParameter("uid", userId).execute();
    }

    /** Takes the member's likes and dislikes off posts and answers, including the stored counts. */
    private void deleteLikes(Long userId) {
        for (String[] target : new String[][] { { "ForumPost", "post" }, { "ForumAnswer", "answer" } }) {
            for (String[] type : new String[][] { { "LIKE", "likes" }, { "DISLIKE", "dislikes" } }) {
                em.createStatement("UPDATE " + target[0] + " c SET c." + type[1] + " = c." + type[1] + " - 1 WHERE c." + type[1]
                        + " > 0 AND c.id IN (SELECT v." + target[1] + ".id FROM " + target[0]
                        + "Vote v WHERE v.user.id = :uid AND v.voteType = :type)")
                        .setParameter("uid", userId).setParameter("type", type[0]).execute();
            }
            em.createStatement("DELETE FROM " + target[0] + "Vote v WHERE v.user.id = :uid")
                    .setParameter("uid", userId).execute();
        }
    }

    private void afterCommit(Runnable task) {
        txRegistry.registerInterposedSynchronization(new jakarta.transaction.Synchronization() {
            @Override
            public void beforeCompletion() { }

            @Override
            public void afterCompletion(int status) {
                if (status == jakarta.transaction.Status.STATUS_COMMITTED) task.run();
            }
        });
    }

    /** Removes the profile photo and background; {@code /user/photo/{id}} would serve them to anyone. */
    private void deleteProfileImages(Long userId) {
        String home = System.getProperty("user.home");
        java.nio.file.Path[] files = {
                java.nio.file.Paths.get(photoUploadDir.replace("${user.home}", home), userId + ".jpg"),
                java.nio.file.Paths.get(backgroundUploadDir.replace("${user.home}", home), userId + "_background.jpg")
        };
        for (java.nio.file.Path file : files) {
            try {
                java.nio.file.Files.deleteIfExists(file);
            } catch (Exception e) {
                Telemetry.warn("Could not delete profile image of deleted user", e, "user.id", userId);
            }
        }
    }


    /**
     * Targeted role-only update — avoids going through the full updateUser() path
     * which could inadvertently trigger password re-hashing.
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public void updateUserRole(Long userId, String role) {
        Telemetry.attrs("user.id", userId, "user.role", role);
        User user = em.find(User.class, userId);
        if (user != null) {
            user.setRole(role);
            em.merge(user);
            accountSnapshots.invalidate(userId);
        }
    }

}


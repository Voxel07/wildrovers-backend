package orm;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import model.FeeClaim;
import model.FeeRound;
import model.TreasuryEntry;
import model.User;
import model.YearlyFee;
import model.Forum.ForumPost;
import model.Forum.ForumTopic;
import model.Users.Roles;

/**
 * Yearly fee collection: one {@link FeeRound} per year with its forum post, members' reports
 * ({@link FeeClaim}) and their approval. Approving books the fee in the Teamkasse; the booking
 * marks the member's {@link YearlyFee} as paid, which the profile shows (see TreasuryOrm#create).
 */
@ApplicationScoped
public class FeeOrm {

    /**
     * Roles that owe the fee and appear on the list: Mitglied and up. Frischlinge and Besucher do
     * not pay, and neither does a new member in the year they became one (see User#owesFee).
     */
    static final List<String> MEMBER_ROLES = User.FEE_ROLES;

    public static final String PAID = "PAID";
    public static final String OPEN = "OPEN";

    @Inject
    EntityManager em;

    @Inject
    TreasuryOrm treasuryOrm;

    @Inject
    orm.Forum.ForumPostOrm forumPostOrm;

    @Inject
    orm.Forum.ForumTopicOrm forumTopicOrm;

    /** One member on the list. Claim details (account, note) are only filled for the board and the member. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record MemberFee(Long userId, String userName, String role, String photoUrl, boolean me, String status,
            Long paidAt, String markedByName, Long claimedAt, LocalDate paidOn, String account, String note,
            String rejectReason, String decidedByName) { }

    /**
     * Answer of GET /fees/for-post/{postId}. {@code exempt} tells a viewer who is not on the list
     * why they do not pay this year (null when they are on it).
     */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record RoundView(Long id, int year, BigDecimal amount, Long postId, boolean canManage,
            int paid, int pending, int total, MemberFee mine, String exempt, List<MemberFee> members) { }

    @WithSpan
    public FeeRound findRound(Long id) {
        return id == null ? null : em.find(FeeRound.class, id);
    }

    @WithSpan
    public FeeRound findRoundByPost(Long postId) {
        return em.createQuery("SELECT r FROM FeeRound r WHERE r.forumPostId = :post", FeeRound.class)
                .setParameter("post", postId).getResultStream().findFirst().orElse(null);
    }

    @WithSpan
    public FeeRound findRoundByYear(int year) {
        return em.createQuery("SELECT r FROM FeeRound r WHERE r.feeYear = :year", FeeRound.class)
                .setParameter("year", year).getResultStream().findFirst().orElse(null);
    }

    /** All rounds, newest year first. */
    @WithSpan
    public List<FeeRound> rounds() {
        return em.createQuery("SELECT r FROM FeeRound r ORDER BY r.feeYear DESC", FeeRound.class).getResultList();
    }

    /**
     * Starts the collection of a year: a post in the Mitgliedsbeiträge topic that shows the list.
     * A round whose post was deleted gets a new post.
     */
    @Transactional
    @WithSpan
    public FeeRound createRound(int year, BigDecimal amount, String text, User creator) {
        ForumTopic topic = forumTopicOrm.findSpecialTopic(ForumTopic.FEES);
        if (topic == null) {
            throw error(409, "Es gibt noch kein Mitgliedsbeiträge-Thema. Lege zuerst ein Thema als „Mitgliedsbeiträge“ an.");
        }
        FeeRound round = findRoundByYear(year);
        // A post removed together with its topic leaves a stale id; the year then gets a new post.
        if (round != null && round.getForumPostId() != null && em.find(ForumPost.class, round.getForumPostId()) != null) {
            throw error(409, "Für " + year + " gibt es schon einen Beitrag.");
        }
        ForumPost post = new ForumPost();
        post.setTitle("Mitgliedsbeitrag " + year);
        post.setContent(postContent(year, amount, text));
        Response created = forumPostOrm.addPost(post, topic.getId(), creator.getId(), true);
        if (created.getStatus() != 201 || !(created.getEntity() instanceof Long postId)) {
            throw error(created.getStatus() == 201 ? 500 : created.getStatus(), String.valueOf(created.getEntity()));
        }
        if (round == null) {
            round = new FeeRound();
            round.setFeeYear(year);
            round.setCreatedByName(creator.getUserName());
            round.setCreatedAt(System.currentTimeMillis());
        }
        round.setAmount(amount.setScale(2));
        round.setForumPostId(postId);
        if (round.getId() == null) em.persist(round);
        return round;
    }

    /** The post text: the board's own text (e.g. bank details) and how the list works. */
    public static String postContent(int year, BigDecimal amount, String text) {
        StringBuilder html = new StringBuilder();
        if (text != null && !text.isBlank()) {
            for (String paragraph : text.strip().split("\\R\\s*\\R")) {
                html.append("<p>").append(escape(paragraph.strip()).replaceAll("\\R", "<br>")).append("</p>");
            }
        }
        html.append("<p>Der Mitgliedsbeitrag ").append(year).append(" beträgt <strong>")
                .append(euro(amount)).append("</strong>. Wenn du bezahlt hast, melde es unten in der Liste mit")
                .append(" „Ich habe bezahlt“. Sobald der Vorstand die Zahlung bestätigt, wird sie in der Teamkasse")
                .append(" gebucht und in deinem Profil als bezahlt angezeigt.</p>");
        return html.toString();
    }

    static String euro(BigDecimal amount) {
        java.text.NumberFormat format = java.text.NumberFormat.getCurrencyInstance(java.util.Locale.GERMANY);
        return format.format(amount);
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    @Transactional
    @WithSpan
    public FeeRound updateAmount(Long roundId, BigDecimal amount) {
        FeeRound round = lockRound(roundId);
        round.setAmount(amount.setScale(2));
        return round;
    }

    /** The list of the round as {@code viewer} may see it. */
    @WithSpan
    public RoundView view(FeeRound round, User viewer) {
        int year = round.getFeeYear();
        boolean board = Roles.isModerator(viewer.getRole());

        Map<Long, YearlyFee> fees = new HashMap<>();
        em.createQuery("SELECT yf FROM YearlyFee yf JOIN FETCH yf.user WHERE yf.feeYear = :year", YearlyFee.class)
                .setParameter("year", year).getResultList()
                .forEach(yf -> fees.putIfAbsent(yf.getUser().getId(), yf));
        Map<Long, FeeClaim> claims = new HashMap<>();
        em.createQuery("SELECT c FROM FeeClaim c JOIN FETCH c.user WHERE c.feeYear = :year", FeeClaim.class)
                .setParameter("year", year).getResultList()
                .forEach(c -> claims.put(c.getUser().getId(), c));

        // Current members who owe this year's fee, plus anyone who paid or reported for it
        // (former members stay listed).
        Map<Long, User> people = new LinkedHashMap<>();
        em.createQuery("SELECT u FROM User u WHERE u.isActive = true AND u.role IN :roles", User.class)
                .setParameter("roles", MEMBER_ROLES).getResultList().stream()
                .filter(u -> u.owesFee(year))
                .forEach(u -> people.put(u.getId(), u));
        fees.values().forEach(yf -> people.putIfAbsent(yf.getUser().getId(), yf.getUser()));
        claims.values().forEach(c -> people.putIfAbsent(c.getUser().getId(), c.getUser()));

        List<MemberFee> members = new ArrayList<>();
        for (User u : people.values()) {
            boolean me = u.getId().equals(viewer.getId());
            boolean details = board || me;
            YearlyFee fee = fees.get(u.getId());
            FeeClaim claim = fee == null ? claims.get(u.getId()) : null;
            String status = fee != null ? PAID : claim != null ? claim.getStatus() : OPEN;
            members.add(new MemberFee(u.getId(), u.getUserName(), u.getRole(), u.getPhotoUrl(), me, status,
                    fee == null ? null : fee.getMarkedAt(),
                    fee == null ? null : fee.getMarkedByName(),
                    claim == null ? null : claim.getClaimedAt(),
                    claim == null || !details ? null : claim.getPaidOn(),
                    claim == null || !details ? null : claim.getAccount(),
                    claim == null || !details ? null : claim.getNote(),
                    claim == null || !details ? null : claim.getRejectReason(),
                    claim == null ? null : claim.getDecidedByName()));
        }
        // Waiting for approval first (the board's to-do list), then open, rejected, paid; by name.
        Map<String, Integer> order = Map.of(FeeClaim.PENDING, 0, OPEN, 1, FeeClaim.REJECTED, 2, PAID, 3);
        members.sort(Comparator.<MemberFee>comparingInt(m -> order.getOrDefault(m.status(), 4))
                .thenComparing(m -> m.userName() == null ? "" : m.userName().toLowerCase(java.util.Locale.ROOT)));

        int paid = (int) members.stream().filter(m -> PAID.equals(m.status())).count();
        int pending = (int) members.stream().filter(m -> FeeClaim.PENDING.equals(m.status())).count();
        MemberFee mine = members.stream().filter(MemberFee::me).findFirst().orElse(null);
        return new RoundView(round.getId(), year, round.getAmount(), round.getForumPostId(), board,
                paid, pending, members.size(), mine, mine == null ? exemptReason(viewer, year) : null, members);
    }

    /** Why {@code user} does not owe the fee of {@code year}, or null when they do. */
    static String exemptReason(User user, int year) {
        if (user.owesFee(year)) return null;
        if (!User.paysFee(user.getRole())) {
            return Roles.FRESHMAN.equals(user.getRole())
                    ? "Als Frischling zahlst du keinen Mitgliedsbeitrag. Er wird erst im Jahr nach deiner Aufnahme als Mitglied fällig."
                    : "Den Mitgliedsbeitrag zahlen nur Mitglieder.";
        }
        int first = user.getMemberSince().getYear() + 1;
        return "Du bist seit " + user.getMemberSince().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"))
                + " Mitglied. Das Jahr deiner Aufnahme ist beitragsfrei, dein erster Beitrag ist " + first + " fällig.";
    }

    /** The member reports that they paid. Replaces an earlier (e.g. rejected) report. */
    @Transactional
    @WithSpan
    public void claim(Long roundId, User member, String account, LocalDate paidOn, String note) {
        FeeRound round = lockRound(roundId);
        User user = em.find(User.class, member.getId(), LockModeType.PESSIMISTIC_WRITE);
        if (treasuryOrm.feePaid(user.getId(), round.getFeeYear())) {
            throw error(409, "Dein Beitrag für " + round.getFeeYear() + " ist schon als bezahlt markiert.");
        }
        String exempt = exemptReason(user, round.getFeeYear());
        if (exempt != null) throw error(409, exempt);
        FeeClaim claim = claimOf(round.getFeeYear(), user.getId());
        if (claim == null) {
            claim = new FeeClaim();
            claim.setFeeYear(round.getFeeYear());
            claim.setUser(user);
        }
        claim.setStatus(FeeClaim.PENDING);
        claim.setAccount(account);
        claim.setPaidOn(paidOn);
        claim.setNote(note);
        claim.setClaimedAt(System.currentTimeMillis());
        claim.setDecidedAt(null);
        claim.setDecidedByName(null);
        claim.setRejectReason(null);
        if (claim.getId() == null) em.persist(claim);
    }

    /** The member takes back a report that has not been approved yet. */
    @Transactional
    @WithSpan
    public void withdraw(Long roundId, User member) {
        FeeRound round = lockRound(roundId);
        FeeClaim claim = claimOf(round.getFeeYear(), member.getId());
        if (claim == null) throw error(404, "Du hast für " + round.getFeeYear() + " nichts gemeldet.");
        em.remove(claim);
    }

    /**
     * Marks the member's fee as paid: books it in the Teamkasse as a member fee, which sets the
     * yearly fee in the profile, and removes the member's report. Works with or without a report,
     * so the board can also mark a payment they saw on the account directly.
     *
     * @return the booking
     */
    @Transactional
    @WithSpan
    public TreasuryEntry approve(Long roundId, Long memberId, User approver, BigDecimal amount, String account,
            LocalDate date) {
        FeeRound round = lockRound(roundId);
        // Serialises approvals of the same member, so a fee is never booked twice by accident.
        User member = em.find(User.class, memberId, LockModeType.PESSIMISTIC_WRITE);
        if (member == null) throw error(404, "Mitglied nicht gefunden.");
        int year = round.getFeeYear();
        if (treasuryOrm.feePaid(member.getId(), year)) {
            throw error(409, member.getUserName() + " hat den Beitrag " + year + " schon bezahlt.");
        }
        if (treasuryOrm.feeBooked(member.getId(), year)) {
            throw error(409, "In der Teamkasse gibt es schon eine Buchung über den Beitrag " + year + " von "
                    + member.getUserName() + ". Setze „Beitrag bezahlt“ in der Benutzerverwaltung oder lösche die Buchung.");
        }
        TreasuryEntry entry = new TreasuryEntry();
        entry.setDirection(TreasuryEntry.IN);
        entry.setAccount(account);
        entry.setAmount(amount.setScale(2));
        entry.setDate(date);
        entry.setCategory("MEMBER_FEE");
        entry.setFeeYear(year);
        entry.setDescription("Mitgliedsbeitrag " + year);
        entry.setPartyUserId(member.getId());
        entry.setPartyName(member.getUserName());
        entry.setRecordedById(approver.getId());
        entry.setRecordedByName(approver.getUserName());
        entry.setCreatedAt(System.currentTimeMillis());
        TreasuryEntry created = treasuryOrm.create(entry);
        FeeClaim claim = claimOf(year, member.getId());
        if (claim != null) em.remove(claim);
        return created;
    }

    /** The board does not find the payment: the report stays, marked as rejected with the reason. */
    @Transactional
    @WithSpan
    public FeeClaim reject(Long roundId, Long memberId, User approver, String reason) {
        FeeRound round = lockRound(roundId);
        FeeClaim claim = claimOf(round.getFeeYear(), memberId);
        if (claim == null || !FeeClaim.PENDING.equals(claim.getStatus())) {
            throw error(404, "Es gibt keine offene Meldung dieses Mitglieds.");
        }
        claim.setStatus(FeeClaim.REJECTED);
        claim.setRejectReason(reason);
        claim.setDecidedByName(approver.getUserName());
        claim.setDecidedAt(System.currentTimeMillis());
        return claim;
    }

    private FeeClaim claimOf(int year, Long userId) {
        return em.createQuery("SELECT c FROM FeeClaim c WHERE c.feeYear = :year AND c.user.id = :user", FeeClaim.class)
                .setParameter("year", year).setParameter("user", userId)
                .getResultStream().findFirst().orElse(null);
    }

    private FeeRound lockRound(Long id) {
        FeeRound round = id == null ? null : em.find(FeeRound.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (round == null) throw error(404, "Beitragsjahr nicht gefunden.");
        return round;
    }

    private static WebApplicationException error(int status, String message) {
        return new WebApplicationException(Response.status(status).entity(message).build());
    }
}

package orm;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.User;
import model.YearlyFee;
import tools.Time;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Figures shown next to accounts: events, forum activity and yearly fees, and the lists of the user management. */
@ApplicationScoped
public class UserStatistics {

    @Inject
    EntityManager em;

    /**
     * Events the user said YES to, per calendar year of the event (ascending). Replaces loading
     * every event with every attendance just to count one user's in the browser.
     */
    @WithSpan
    public java.util.Map<Integer, Long> getEventsAttendedByYear(Long userId) {
        java.util.Map<Integer, Long> byYear = new java.util.TreeMap<>();
        List<Object[]> rows = em.createQuery(
                "SELECT EXTRACT(YEAR FROM e.eventDate), COUNT(ea) FROM EventAttendance ea JOIN ea.event e "
                        + "WHERE ea.user.id = :userId AND ea.status = 'YES' AND e.eventDate IS NOT NULL "
                        + "GROUP BY EXTRACT(YEAR FROM e.eventDate)", Object[].class)
                .setParameter("userId", userId)
                .getResultList();
        for (Object[] row : rows) byYear.put(((Number) row[0]).intValue(), ((Number) row[1]).longValue());
        return byYear;
    }

    /** The events the user attended (YES), newest first. */
    @WithSpan
    public List<User.AttendedEvent> getAttendedEvents(Long userId) {
        return em.createQuery(
                "SELECT DISTINCT e.id, e.title, e.eventDate FROM EventAttendance ea JOIN ea.event e "
                        + "WHERE ea.user.id = :userId AND ea.status = 'YES' AND e.eventDate IS NOT NULL "
                        + "ORDER BY e.eventDate DESC, e.id DESC", Object[].class)
                .setParameter("userId", userId)
                .getResultList().stream()
                .map(row -> new User.AttendedEvent((Long) row[0], (String) row[1],
                        ((java.time.LocalDateTime) row[2]).toLocalDate().toString()))
                .toList();
    }

    private void populateForumActivity(List<User> users) {
        if (users == null || users.isEmpty()) return;
        List<Long> userIds = users.stream().map(User::getId).toList();

        Map<Long, Long> lastActivity = new HashMap<>();
        Map<Long, Long> posts = countByCreator("ForumPost", userIds, lastActivity);
        Map<Long, Long> answers = countByCreator("ForumAnswer", userIds, lastActivity);
        // Topics and categories do not count as activity.
        Map<Long, Long> topics = countByCreator("ForumTopic", userIds, null);
        Map<Long, Long> categories = countByCreator("ForumCategory", userIds, null);
        for (User u : users) {
            u.setForumPostCount(posts.getOrDefault(u.getId(), 0L));
            u.setForumAnswerCount(answers.getOrDefault(u.getId(), 0L));
            u.setForumTopicCount(topics.getOrDefault(u.getId(), 0L));
            u.setForumCategoryCount(categories.getOrDefault(u.getId(), 0L));
            u.setLastForumActivity(lastActivity.get(u.getId()));
        }
    }

    /** Entries of each account, and into {@code lastActivity} (unless null) when the newest one was written. */
    private Map<Long, Long> countByCreator(String entity, List<Long> userIds, Map<Long, Long> lastActivity) {
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : em.createQuery("SELECT e.creator.id, COUNT(e), MAX(e.creationDate) FROM " + entity
                + " e WHERE e.creator.id IN :userIds GROUP BY e.creator.id", Object[].class)
                .setParameter("userIds", userIds).getResultList()) {
            Long id = (Long) row[0];
            counts.put(id, (Long) row[1]);
            if (lastActivity != null && row[2] != null) lastActivity.merge(id, (Long) row[2], Math::max);
        }
        return counts;
    }

    private void populateEventsAttended(List<User> users) {
        if (users == null || users.isEmpty()) {
            return;
        }
        List<Long> userIds = users.stream().map(User::getId).toList();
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
    }

    /** Fills the event and forum counters of an account. */
    @WithSpan
    public void populateActivity(User user) {
        populateEventsAttended(List.of(user));
        populateForumActivity(List.of(user));
    }

    /** Fills hasPaidCurrentYear, feeDueCurrentYear and paidYears for an account loaded without them (e.g. via findById). */
    @WithSpan
    public void populateYearlyFees(User user) {
        if (user != null) populateYearlyFees(List.of(user));
    }

    /**
     * Populates transient fields hasPaidCurrentYear, feeDueCurrentYear and paidYears on each user.
     */
    public void populateYearlyFees(List<User> users) {
        if (users == null || users.isEmpty()) {
            return;
        }
        int currentYear = Time.today().getYear();
        List<Long> userIds = users.stream().map(User::getId).toList();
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
}

package orm.Forum;

import java.util.HashMap;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import model.Users.Roles;
import tools.Telemetry;

/**
 * Forum search over post titles, post texts and answers. Uses MariaDB FULLTEXT indexes when
 * they exist and falls back to a LIKE scan (H2 in tests, databases without the indexes).
 */
@ApplicationScoped
public class ForumSearchOrm {

    @Inject
    EntityManager em;

    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "quarkus.datasource.db-kind")
    String dbKind;

    /**
     * One page of search results. {@code capped}: the match limit was reached, so older matches
     * are missing and {@code total} is a lower bound.
     */
    public record SearchPage(List<SearchHit> items, long total, boolean capped) { }

    /** A name suggestion for an {@code @mention}. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record MentionCandidate(Long id, String userName) { }

    /**
     * Up to 8 team members (Frischling and up, active, not blocked) whose user name starts with
     * {@code query}.
     */
    @WithSpan
    public List<MentionCandidate> mentionCandidates(String query) {
        String prefix = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
        if (prefix.length() > 60) prefix = prefix.substring(0, 60);
        return em.createQuery(
                "SELECT u.id, u.userName FROM User u WHERE LOWER(u.userName) LIKE :pattern ESCAPE '!' "
                        + "AND u.role IN :roles AND u.isActive = true AND (u.isBlocked IS NULL OR u.isBlocked = false) "
                        + "ORDER BY u.userName", Object[].class)
                .setParameter("pattern", escapeLike(prefix) + "%")
                .setParameter("roles", List.of(Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN))
                .setMaxResults(8)
                .getResultList().stream()
                .map(row -> new MentionCandidate((Long) row[0], (String) row[1]))
                .toList();
    }

    // ── Search ──────────────────────────────────────────────────────────────────────────────

    /** Longest accepted search text. */
    public static final int SEARCH_MAX_LENGTH = 100;
    /** Shortest search word; shorter words are ignored. */
    public static final int SEARCH_MIN_TERM = 2;
    /** At most this many posts and answers are matched per search, newest first. */
    static final int SEARCH_MAX_MATCHES = 500;
    private static final int SNIPPET_RADIUS = 80;

    /**
     * One search result: a post that matches in its title or text, or in one of its answers.
     * {@code answerId} is the newest matching answer when the post itself does not match.
     */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record SearchHit(Long postId, String title, String creator, Long creationDate, Long topicId,
            String topicName, Long categoryId, String categoryName, boolean postMatches, Long answerId,
            String answerCreator, long matchingAnswers, Long matchedAt, String snippet) { }

    /** The words of a search: at most 5, each at least {@link #SEARCH_MIN_TERM} characters, lower case. */
    public static List<String> searchTerms(String query) {
        if (query == null) return List.of();
        String trimmed = query.trim();
        if (trimmed.length() > SEARCH_MAX_LENGTH) trimmed = trimmed.substring(0, SEARCH_MAX_LENGTH);
        return java.util.Arrays.stream(trimmed.toLowerCase(java.util.Locale.ROOT).split("\\s+"))
                .filter(t -> t.length() >= SEARCH_MIN_TERM)
                .distinct()
                .limit(5)
                .toList();
    }

    private static String likePattern(String term) {
        return "%" + escapeLike(term) + "%";
    }

    private static String escapeLike(String text) {
        // '!' as escape character: a backslash would itself be an escape in MariaDB string literals.
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static void bindTerms(jakarta.persistence.Query query, List<String> terms) {
        for (int i = 0; i < terms.size(); i++) query.setParameter("t" + i, likePattern(terms.get(i)));
    }

    /** InnoDB's default full-text stopwords: a required stopword would match nothing. */
    private static final java.util.Set<String> FULLTEXT_STOPWORDS = java.util.Set.of("about", "are", "com", "for",
            "from", "how", "that", "the", "this", "was", "what", "when", "where", "who", "will", "with", "und", "www");
    private static final java.util.regex.Pattern FULLTEXT_WORD = java.util.regex.Pattern.compile("[\\p{L}\\p{N}]{3,84}");

    /**
     * Boolean-mode full-text expression that every match must satisfy: each search word that
     * InnoDB indexes (letters and digits only, 3 to 84 characters, no stopword) as a required
     * prefix ({@code +word*}). Null if no word qualifies; then only the LIKE scan can answer.
     */
    static String fulltextExpression(List<String> terms) {
        String expression = terms.stream()
                .filter(t -> FULLTEXT_WORD.matcher(t).matches() && !FULLTEXT_STOPWORDS.contains(t))
                .map(t -> "+" + t + "*")
                .collect(java.util.stream.Collectors.joining(" "));
        return expression.isEmpty() ? null : expression;
    }

    /** Whether FULLTEXT indexes exist on both search columns; checked once (MariaDB only). */
    private volatile Boolean fulltextAvailable;

    private boolean fulltextAvailable() {
        Boolean available = fulltextAvailable;
        if (available != null) return available;
        if (!"mariadb".equals(dbKind) && !"mysql".equals(dbKind)) {
            fulltextAvailable = false; // tests run on H2
            return false;
        }
        try {
            Long count = em.createNativeQuery(
                    "SELECT COUNT(DISTINCT TABLE_NAME) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND INDEX_TYPE = 'FULLTEXT' AND COLUMN_NAME = 'search_text' "
                            + "AND TABLE_NAME IN ('FORUM_POSTS', 'FORUM_ANSWERS')", Long.class).getSingleResult();
            available = count.intValue() == 2;
        } catch (RuntimeException e) {
            Telemetry.error("Checking the forum search indexes failed", e);
            available = false;
        }
        fulltextAvailable = available;
        return available;
    }

    /** Native SQL twin of {@link ForumPage#visibilityClause} for the category alias {@code c}. */
    private static String visibilitySql(List<String> visibleRoles) {
        if (visibleRoles.isEmpty()) return "(c.id IS NULL)";
        return "(c.id IS NULL OR c.visibility IN (:visibleRoles))";
    }

    private static String termsSql(String column, int count) {
        StringBuilder clause = new StringBuilder();
        for (int i = 0; i < count; i++) {
            clause.append(" AND LOWER(").append(column).append(") LIKE :t").append(i).append(" ESCAPE '!'");
        }
        return clause.toString();
    }

    /**
     * Matching post ids (id, creationDate) and answer ids (postId, answerId, creationDate), newest
     * first, at most {@link #SEARCH_MAX_MATCHES} each. With FULLTEXT indexes the index narrows the
     * rows and the LIKE check keeps the exact rule (every word as a substring); a word then has to
     * start a word in the text. Without them every post and answer is scanned.
     */
    @SuppressWarnings("unchecked")
    private List<Object[]>[] searchMatches(List<String> terms, List<String> visibleRoles) {
        String fulltext = fulltextAvailable() ? fulltextExpression(terms) : null;
        if (fulltext != null) {
            String visible = visibilitySql(visibleRoles);
            TypedQuery<Object[]> postQuery = em.createNativeQuery(
                    "SELECT fp.id, fp.creationDate FROM FORUM_POSTS fp LEFT JOIN FORUM_TOPIC t ON t.id = fp.topic_id "
                            + "LEFT JOIN FORUM_CATEGORY c ON c.id = t.category_id WHERE " + visible
                            + " AND MATCH(fp.search_text) AGAINST(:ft IN BOOLEAN MODE)" + termsSql("fp.search_text", terms.size())
                            + " ORDER BY fp.creationDate DESC", Object[].class);
            TypedQuery<Object[]> answerQuery = em.createNativeQuery(
                    "SELECT a.post_id, a.id, a.creationDate FROM FORUM_ANSWERS a JOIN FORUM_POSTS p ON p.id = a.post_id "
                            + "LEFT JOIN FORUM_TOPIC t ON t.id = p.topic_id LEFT JOIN FORUM_CATEGORY c ON c.id = t.category_id "
                            + "WHERE " + visible + " AND MATCH(a.search_text) AGAINST(:ft IN BOOLEAN MODE)"
                            + termsSql("a.search_text", terms.size()) + " ORDER BY a.creationDate DESC, a.id DESC", Object[].class);
            for (TypedQuery<Object[]> q : List.of(postQuery, answerQuery)) {
                ForumPage.bindVisibility(q, visibleRoles);
                bindTerms(q, terms);
                q.setParameter("ft", fulltext);
                q.setMaxResults(SEARCH_MAX_MATCHES);
            }
            return new List[] { toLongRows(postQuery.getResultList()), toLongRows(answerQuery.getResultList()) };
        }
        String visible = ForumPage.visibilityClause("c", visibleRoles);
        TypedQuery<Object[]> postQuery = em.createQuery(
                "SELECT fp.id, fp.creationDate FROM ForumPost fp LEFT JOIN fp.topic t LEFT JOIN t.category c WHERE "
                        + visible + termsSql("fp.searchText", terms.size())
                        + " ORDER BY fp.creationDate DESC", Object[].class);
        TypedQuery<Object[]> answerQuery = em.createQuery(
                "SELECT p.id, a.id, a.creationDate FROM ForumAnswer a JOIN a.post p LEFT JOIN p.topic t "
                        + "LEFT JOIN t.category c WHERE " + visible + termsSql("a.searchText", terms.size())
                        + " ORDER BY a.creationDate DESC, a.id DESC", Object[].class);
        for (TypedQuery<Object[]> q : List.of(postQuery, answerQuery)) {
            ForumPage.bindVisibility(q, visibleRoles);
            bindTerms(q, terms);
            q.setMaxResults(SEARCH_MAX_MATCHES);
        }
        return new List[] { postQuery.getResultList(), answerQuery.getResultList() };
    }

    /** Native rows as Object[] of Long (the driver may return other numeric types). */
    private static List<Object[]> toLongRows(List<?> rows) {
        List<Object[]> out = new java.util.ArrayList<>(rows.size());
        for (Object row : rows) {
            Object[] cells = (Object[]) row;
            Object[] converted = new Object[cells.length];
            for (int i = 0; i < cells.length; i++) {
                converted[i] = cells[i] == null ? null : ((Number) cells[i]).longValue();
            }
            out.add(converted);
        }
        return out;
    }

    /**
     * Full-text search over post titles, post texts and answers the reader may see. Every word
     * must occur (in any order) in the same post or answer. Results are grouped per post and
     * sorted by the newest match.
     */
    @WithSpan
    public SearchPage search(String query, List<String> visibleRoles, Integer page, Integer size) {
        List<String> terms = searchTerms(query);
        if (terms.isEmpty()) return new SearchPage(List.of(), 0, false);
        List<Object[]>[] rows = searchMatches(terms, visibleRoles);
        List<Object[]> postRows = rows[0];
        List<Object[]> answerRows = rows[1];
        // At the match limit, older matches were not read: the total is a lower bound.
        boolean capped = postRows.size() >= SEARCH_MAX_MATCHES || answerRows.size() >= SEARCH_MAX_MATCHES;

        // Group per post: whether the post matches, its newest matching answer and the newest match date.
        record Match(boolean post, Long answerId, long answers, long at) { }
        java.util.Map<Long, Match> matches = new java.util.LinkedHashMap<>();
        for (Object[] row : postRows) {
            Long at = (Long) row[1];
            matches.put((Long) row[0], new Match(true, null, 0, at != null ? at : 0));
        }
        for (Object[] row : answerRows) {
            Long postId = (Long) row[0];
            long at = row[2] != null ? (Long) row[2] : 0;
            Match current = matches.get(postId);
            if (current == null) {
                matches.put(postId, new Match(false, (Long) row[1], 1, at));
            } else {
                matches.put(postId, new Match(current.post(), current.answerId() != null ? current.answerId() : (Long) row[1],
                        current.answers() + 1, Math.max(current.at(), at)));
            }
        }
        List<Long> ordered = matches.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue().at(), a.getValue().at()))
                .map(java.util.Map.Entry::getKey).toList();
        int from = Math.min(ordered.size(), ForumPage.firstResult(page, size));
        int to = Math.min(ordered.size(), from + ForumPage.pageSize(size));
        List<Long> pageIds = ordered.subList(from, to);
        if (pageIds.isEmpty()) return new SearchPage(List.of(), ordered.size(), capped);

        java.util.Map<Long, Object[]> posts = new HashMap<>();
        for (Object[] row : em.createQuery(
                "SELECT fp.id, fp.title, cr.userName, fp.creationDate, t.id, t.topic, c.id, c.category, fp.searchText "
                        + "FROM ForumPost fp LEFT JOIN fp.creator cr LEFT JOIN fp.topic t LEFT JOIN t.category c "
                        + "WHERE fp.id IN :ids", Object[].class)
                .setParameter("ids", pageIds).getResultList()) {
            posts.put((Long) row[0], row);
        }
        List<Long> answerIds = pageIds.stream().map(id -> matches.get(id).answerId())
                .filter(java.util.Objects::nonNull).toList();
        java.util.Map<Long, Object[]> answers = new HashMap<>();
        if (!answerIds.isEmpty()) {
            for (Object[] row : em.createQuery(
                    "SELECT a.id, cr.userName, a.searchText FROM ForumAnswer a LEFT JOIN a.creator cr WHERE a.id IN :ids",
                    Object[].class).setParameter("ids", answerIds).getResultList()) {
                answers.put((Long) row[0], row);
            }
        }

        List<SearchHit> hits = new java.util.ArrayList<>();
        for (Long postId : pageIds) {
            Object[] post = posts.get(postId);
            if (post == null) continue;
            Match match = matches.get(postId);
            Object[] answer = match.answerId() != null ? answers.get(match.answerId()) : null;
            String text = match.post() || answer == null ? (String) post[8] : (String) answer[2];
            hits.add(new SearchHit(postId, (String) post[1], post[2] != null ? (String) post[2] : "deleted",
                    (Long) post[3], (Long) post[4], (String) post[5], (Long) post[6], (String) post[7],
                    match.post(), match.answerId(),
                    answer == null ? null : answer[1] != null ? (String) answer[1] : "deleted",
                    match.answers(), match.at(), snippet(text, terms)));
        }
        return new SearchPage(hits, ordered.size(), capped);
    }

    /** A short excerpt of {@code text} around the first search word, with ellipses where cut. */
    static String snippet(String text, List<String> terms) {
        if (text == null || text.isEmpty()) return "";
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        int at = -1;
        for (String term : terms) {
            int index = lower.indexOf(term);
            if (index >= 0 && (at < 0 || index < at)) at = index;
        }
        if (at < 0) at = 0;
        int start = Math.max(0, at - SNIPPET_RADIUS);
        int end = Math.min(text.length(), at + SNIPPET_RADIUS * 2);
        // Do not cut inside a word.
        if (start > 0) {
            int space = text.indexOf(' ', start);
            if (space >= 0 && space < at) start = space + 1;
        }
        if (end < text.length()) {
            int space = text.lastIndexOf(' ', end);
            if (space > at) end = space;
        }
        return (start > 0 ? "… " : "") + text.substring(start, end).trim() + (end < text.length() ? " …" : "");
    }
}

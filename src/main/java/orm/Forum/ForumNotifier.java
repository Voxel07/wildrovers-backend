package orm.Forum;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import tools.NotificationService;
import tools.Telemetry;

/**
 * Personal forum notifications ({@code FORUM_REPLY}): a new answer tells the post's author and
 * everyone who answered before; an {@code @name} in a post or answer tells that member. Each
 * cause notifies each member at most once, so editing a text only notifies members mentioned
 * anew. Delivery follows the members' choices for "Antworten & Erwähnungen" and re-checks that
 * they may read the category.
 */
@ApplicationScoped
public class ForumNotifier {
    public static final String RESOURCE = "FORUM_REPLY";
    /** At most this many members are notified for the mentions of one text. */
    static final int MAX_MENTIONS = 20;
    private static final int TITLE_MAX = 480;

    /** An {@code @} that does not follow a letter, digit or address character (e-mail addresses). */
    private static final Pattern MENTION_START = Pattern.compile("(?<![\\p{L}\\p{N}_.@-])@(?=\\S)");
    /** The name goes on: "@Max" is not written in "@Maxi" or "@Max.M", but it is in "@Max." and "@Max, ...". */
    private static final Pattern NAME_GOES_ON = Pattern.compile("[.\\-]*[\\p{L}\\p{N}_]");

    @Inject
    EntityManager em;

    @Inject
    NotificationService notificationService;

    @Inject
    ForumAnswerOrm forumAnswerOrm;

    @Inject
    ForumPostOrm forumPostOrm;

    @Inject
    @ConfigProperty(name = "app.frontend-url", defaultValue = "http://localhost:5173")
    String frontendUrl;

    /** An account name that a text may mention; {@code usable} is false for blocked or inactive accounts. */
    record Account(Long id, String userName, boolean usable) {
    }

    /**
     * Ids of the accounts written as {@code @name} in a plain text (case-insensitive), in the order
     * of the text, at most {@link #MAX_MENTIONS}. Names may contain spaces, so each {@code @} is
     * compared with the known names and the longest one wins: "@Max Mustermann" is never "Max", not
     * even when Max Mustermann's account is blocked (then nobody is mentioned).
     */
    static Set<Long> mentionedAccounts(String text, List<Account> accounts) {
        Set<Long> ids = new LinkedHashSet<>();
        Matcher start = MENTION_START.matcher(text);
        while (start.find() && ids.size() < MAX_MENTIONS) {
            Account best = null;
            for (Account account : accounts) {
                String name = account.userName();
                if (name != null && !name.isBlank() && (best == null || name.length() > best.userName().length())
                        && text.regionMatches(true, start.end(), name, 0, name.length())
                        && !NAME_GOES_ON.matcher(text).region(start.end() + name.length(), text.length()).lookingAt()) {
                    best = account;
                }
            }
            if (best != null && best.usable()) ids.add(best.id());
        }
        return ids;
    }

    /** Called after an answer was created: notifies participants and mentioned members. */
    public void answerCreated(Long answerId, Long actorId) {
        try {
            List<Object[]> rows = em.createQuery(
                    "SELECT a.post.id, a.searchText FROM ForumAnswer a WHERE a.id = :id", Object[].class)
                    .setParameter("id", answerId).getResultList();
            if (rows.isEmpty()) return;
            Long postId = (Long) rows.getFirst()[0];
            ForumPostOrm.NotificationInfo info = forumPostOrm.notificationInfo(postId);
            if (info == null) return;
            String actor = userName(actorId);
            String url = frontendUrl + "/Forum/Post/" + postId + "#answer-" + answerId;
            List<Long> mentioned = mentionedUserIds((String) rows.getFirst()[1]);
            List<Long> participants = forumAnswerOrm.participantIds(postId);
            // One transaction for all recipients: each commit waits for the disk.
            QuarkusTransaction.requiringNew().run(() -> {
                for (Long userId : mentioned) {
                    notificationService.recordForUser(userId, "answer:" + answerId, RESOURCE, "MENTIONED", postId,
                            title(actor + " hat dich in „", info.title(), "“ erwähnt"), url, actorId, info.requiredRole());
                }
                for (Long userId : participants) {
                    if (mentioned.contains(userId)) continue;
                    notificationService.recordForUser(userId, "answer:" + answerId, RESOURCE, "ANSWERED", postId,
                            title(actor + " hat auf „", info.title(), "“ geantwortet"), url, actorId, info.requiredRole());
                }
            });
        } catch (RuntimeException e) {
            // The answer is saved; a failed notification must not turn the request into an error.
            Telemetry.warn("Recording answer notifications failed", e, "forum.answer.id", answerId);
        }
    }

    /** Called after an answer was edited: notifies members mentioned for the first time. */
    public void answerUpdated(Long answerId, Long actorId) {
        try {
            List<Object[]> rows = em.createQuery(
                    "SELECT a.post.id, a.searchText FROM ForumAnswer a WHERE a.id = :id", Object[].class)
                    .setParameter("id", answerId).getResultList();
            if (rows.isEmpty()) return;
            Long postId = (Long) rows.getFirst()[0];
            notifyMentions((String) rows.getFirst()[1], postId, "answer:" + answerId,
                    frontendUrl + "/Forum/Post/" + postId + "#answer-" + answerId, actorId);
        } catch (RuntimeException e) {
            Telemetry.warn("Recording mention notifications failed", e, "forum.answer.id", answerId);
        }
    }

    /** Called after a post was created or edited: notifies members mentioned for the first time. */
    public void postWritten(Long postId, Long actorId) {
        try {
            List<String> rows = em.createQuery("SELECT p.searchText FROM ForumPost p WHERE p.id = :id", String.class)
                    .setParameter("id", postId).getResultList();
            if (rows.isEmpty()) return;
            notifyMentions(rows.getFirst(), postId, "post:" + postId, frontendUrl + "/Forum/Post/" + postId, actorId);
        } catch (RuntimeException e) {
            Telemetry.warn("Recording mention notifications failed", e, "forum.post.id", postId);
        }
    }

    private void notifyMentions(String text, Long postId, String key, String url, Long actorId) {
        List<Long> mentioned = mentionedUserIds(text);
        if (mentioned.isEmpty()) return;
        ForumPostOrm.NotificationInfo info = forumPostOrm.notificationInfo(postId);
        if (info == null) return;
        String actor = userName(actorId);
        QuarkusTransaction.requiringNew().run(() -> {
            for (Long userId : mentioned) {
                notificationService.recordForUser(userId, key, RESOURCE, "MENTIONED", postId,
                        title(actor + " hat dich in „", info.title(), "“ erwähnt"), url, actorId, info.requiredRole());
            }
        });
    }

    /** Ids of active, unblocked accounts mentioned in the text, at most {@link #MAX_MENTIONS}. */
    List<Long> mentionedUserIds(String text) {
        if (text == null || !MENTION_START.matcher(text).find()) return List.of();
        List<Account> accounts = em.createQuery("SELECT u.id, u.userName, u.isActive, u.isBlocked FROM User u", Object[].class)
                .getResultStream()
                // Whitespace as in the plain text of posts and answers.
                .map(u -> new Account((Long) u[0], u[1] == null ? null : tools.HtmlSanitizer.collapseWhitespace((String) u[1]),
                        Boolean.TRUE.equals(u[2]) && !Boolean.TRUE.equals(u[3])))
                .toList();
        return new ArrayList<>(mentionedAccounts(text, accounts));
    }

    private String userName(Long userId) {
        if (userId == null) return "Jemand";
        List<String> names = em.createQuery("SELECT u.userName FROM User u WHERE u.id = :id", String.class)
                .setParameter("id", userId).getResultList();
        return names.isEmpty() || names.getFirst() == null ? "Jemand" : names.getFirst();
    }

    private static String title(String prefix, String postTitle, String suffix) {
        String title = postTitle == null ? "" : postTitle;
        int room = TITLE_MAX - prefix.length() - suffix.length();
        if (title.length() > room) title = title.substring(0, Math.max(0, room - 1)) + "…";
        return prefix + title + suffix;
    }
}

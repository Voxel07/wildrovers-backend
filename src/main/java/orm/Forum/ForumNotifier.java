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

    /** {@code @name} that does not follow a letter, digit or address character (e-mail addresses). */
    private static final Pattern MENTION = Pattern.compile("(?<![\\p{L}\\p{N}_.@-])@([\\p{L}\\p{N}_.\\-]{2,60})");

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

    /** Names written as {@code @name} in a plain text, in order, without trailing punctuation. */
    public static Set<String> mentionedNames(String text) {
        Set<String> names = new LinkedHashSet<>();
        if (text == null || text.indexOf('@') < 0) return names;
        Matcher matcher = MENTION.matcher(text);
        while (matcher.find() && names.size() < MAX_MENTIONS * 2) {
            String name = matcher.group(1).replaceAll("[.\\-]+$", "");
            if (name.length() >= 2) names.add(name);
        }
        return names;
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

    /** Ids of active, unblocked accounts named in the text (case-insensitive), at most {@link #MAX_MENTIONS}. */
    List<Long> mentionedUserIds(String text) {
        Set<String> names = mentionedNames(text);
        if (names.isEmpty()) return List.of();
        List<String> lower = names.stream().map(n -> n.toLowerCase(java.util.Locale.ROOT)).toList();
        return new ArrayList<>(em.createQuery(
                "SELECT u.id FROM User u WHERE LOWER(u.userName) IN :names AND u.isActive = true "
                        + "AND (u.isBlocked IS NULL OR u.isBlocked = false) ORDER BY u.id", Long.class)
                .setParameter("names", lower)
                .setMaxResults(MAX_MENTIONS)
                .getResultList());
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

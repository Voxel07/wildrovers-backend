package orm;

import helper.AccountSnapshotCache;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.quarkus.cache.CacheInvalidateAll;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.core.Response;
import model.Event;
import model.User;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import tools.NotificationService;
import tools.ProfileImageStore;
import tools.Telemetry;

import java.util.List;

/** Deletes an account and the data chosen with it. */
@ApplicationScoped
public class AccountDeletion {

    @Inject
    EntityManager em;

    @Inject
    UserOrm userOrm;

    @Inject
    EventOrm eventOrm;

    @Inject
    orm.Forum.ForumPostOrm forumPostOrm;

    @Inject
    NotificationService notificationService;

    @Inject
    AccountSnapshotCache accountSnapshots;

    @Inject
    ProfileImageStore profileImages;

    @Inject
    jakarta.transaction.TransactionSynchronizationRegistry txRegistry;

    /** Topic that takes the announcements of new events; events cannot be created without it. */
    @ConfigProperty(name = "app.events.forum-topic-id", defaultValue = "1")
    Long eventTopicId;

    @ConfigProperty(name = "app.frontend-url", defaultValue = "http://localhost:5173")
    String frontendUrl;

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
        if (deleteAccount && userOrm.isLastAdmin(user)) {
            return Response.status(Response.Status.CONFLICT).entity(UserOrm.LAST_ADMIN).build();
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
                if (!deleteEvents) {
                    em.createStatement("DELETE FROM EventAttendance ea WHERE ea.user.id = :uid")
                            .setParameter("uid", userId).execute();
                    em.createStatement("UPDATE Event e SET e.creator = null WHERE e.creator.id = :uid")
                            .setParameter("uid", userId).execute();
                }
                if (!deleteGallery) {
                    em.createStatement("UPDATE Gallery g SET g.creator = null WHERE g.creator.id = :uid")
                            .setParameter("uid", userId).execute();
                }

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
                // With deletePosts, deleteForumContent has already done all of this.
                if (!deletePosts) {
                    deletePollVotes(userId);
                    deleteLikes(userId);
                    em.createStatement("DELETE FROM ForumPostView v WHERE v.user.id = :uid")
                            .setParameter("uid", userId).execute();
                    em.createStatement("DELETE FROM ForumTopicView v WHERE v.userId = :uid")
                            .setParameter("uid", userId).execute();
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
                        user.revokeTokens();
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
        for (ProfileImageStore.Kind kind : ProfileImageStore.Kind.values()) {
            try {
                profileImages.delete(kind, userId);
            } catch (Exception e) {
                Telemetry.warn("Could not delete profile image of deleted user", e, "user.id", userId);
            }
        }
    }
}

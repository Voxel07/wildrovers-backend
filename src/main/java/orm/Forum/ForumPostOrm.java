package orm.Forum;

//Datentypen
import java.util.List;
import java.util.HashMap;
//
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;

//Logging

import model.User;
import model.Forum.ForumPost;
import model.Forum.ForumTopic;
import model.Forum.ForumPostView;
import jakarta.ws.rs.core.Response;

//Time
import tools.Time;
import tools.HtmlSanitizer;
import tools.ForumImageStore;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import tools.Telemetry;



@ApplicationScoped
public class ForumPostOrm {
    @Inject
    EntityManager em;
    @Inject
    ForumTopicOrm forumTopicOrm;

    @Inject
    HtmlSanitizer htmlSanitizer;

    @Inject
    ForumImageStore imageStore;

    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "quarkus.datasource.db-kind")
    String dbKind;

    /**
     * Order of post lists. A topic page shows pinned posts first, then the posts with the most
     * recent activity (new post or answer); other lists (a user's posts) are newest first.
     */
    static String listOrder(boolean byTopic) {
        return byTopic ? " ORDER BY fp.pinned DESC, fp.lastActivityAt DESC, fp.id DESC"
                : " ORDER BY fp.creationDate DESC, fp.id DESC";
    }

    /**
     * Paged post list for one reader. Only one filter is applied, in the order post, topic,
     * user, editor, title. See {@link #listOrder} for the order.
     */
    @WithSpan
    public ForumPage<ForumPost> findPosts(Long postId, Long topicId, Long userId, Long editorId, String title,
            List<String> visibleRoles, Integer page, Integer size) {
        String filter = "";
        Object value = null;
        if (postId != null) { filter = " AND fp.id = :val"; value = postId; }
        else if (topicId != null) { filter = " AND t.id = :val"; value = topicId; }
        else if (userId != null) { filter = " AND fp.creator.id = :val"; value = userId; }
        else if (editorId != null) { filter = " AND fp.editor.id = :val"; value = editorId; }
        else if (title != null) { filter = " AND fp.title = :val"; value = title; }
        String where = " WHERE " + ForumPage.visibilityClause("c", visibleRoles) + filter;
        String order = listOrder(postId == null && topicId != null);

        TypedQuery<ForumPost> query = em.createQuery(
                "SELECT fp FROM ForumPost fp LEFT JOIN FETCH fp.topic t LEFT JOIN FETCH t.category c LEFT JOIN FETCH fp.creator"
                        + where + order,
                ForumPost.class);
        TypedQuery<Long> count = em.createQuery(
                "SELECT COUNT(fp) FROM ForumPost fp LEFT JOIN fp.topic t LEFT JOIN t.category c" + where, Long.class);
        ForumPage.bindVisibility(query, visibleRoles);
        ForumPage.bindVisibility(count, visibleRoles);
        if (value != null) {
            query.setParameter("val", value);
            count.setParameter("val", value);
        }
        query.setFirstResult(ForumPage.firstResult(page, size));
        query.setMaxResults(ForumPage.pageSize(size));
        List<ForumPost> posts = query.getResultList();
        if (postId != null) {
            for (ForumPost post : posts) {
                org.hibernate.Hibernate.initialize(post.getPolls());
                for (model.Forum.Polls.Polls poll : post.getPolls()) {
                    org.hibernate.Hibernate.initialize(poll.getOptions());
                }
            }
        }
        return ForumPage.of(posts, page, size, count::getSingleResult);
    }

    /**
     * Same filters, visibility and order as {@link #findPosts} for list views, but without the
     * post body: only the columns a post list shows are selected.
     */
    @WithSpan
    public ForumPage<PostSummary> findPostSummaries(Long topicId, Long userId, Long editorId, String title,
            List<String> visibleRoles, Integer page, Integer size) {
        String filter = "";
        Object value = null;
        if (topicId != null) { filter = " AND t.id = :val"; value = topicId; }
        else if (userId != null) { filter = " AND fp.creator.id = :val"; value = userId; }
        else if (editorId != null) { filter = " AND fp.editor.id = :val"; value = editorId; }
        else if (title != null) { filter = " AND fp.title = :val"; value = title; }
        String where = " WHERE " + ForumPage.visibilityClause("c", visibleRoles) + filter;
        String order = listOrder(topicId != null);

        TypedQuery<Object[]> query = em.createQuery(
                "SELECT fp.id, fp.title, cr.userName, cr.photoUrl, fp.creationDate, fp.editDate, fp.likes, fp.dislikes, "
                        + "fp.views, fp.answerCount, t.id, t.topic, c.id, c.category, fp.lastActivityAt, fp.pinned, fp.locked "
                        + "FROM ForumPost fp LEFT JOIN fp.topic t LEFT JOIN t.category c LEFT JOIN fp.creator cr"
                        + where + order,
                Object[].class);
        TypedQuery<Long> count = em.createQuery(
                "SELECT COUNT(fp) FROM ForumPost fp LEFT JOIN fp.topic t LEFT JOIN t.category c" + where, Long.class);
        ForumPage.bindVisibility(query, visibleRoles);
        ForumPage.bindVisibility(count, visibleRoles);
        if (value != null) {
            query.setParameter("val", value);
            count.setParameter("val", value);
        }
        query.setFirstResult(ForumPage.firstResult(page, size));
        query.setMaxResults(ForumPage.pageSize(size));
        ForumPage<PostSummary> result = ForumPage.of(query.getResultList().stream().map(PostSummary::of).toList(),
                page, size, count::getSingleResult);
        return new ForumPage<>(withLastAnswers(result.items()), result.total());
    }

    /** Fills author and date of the newest answer of each listed post, with one query for the page. */
    private List<PostSummary> withLastAnswers(List<PostSummary> rows) {
        List<Long> ids = rows.stream().filter(r -> r.answerCount() != null && r.answerCount() > 0)
                .map(PostSummary::id).toList();
        if (ids.isEmpty()) return rows;
        java.util.Map<Long, Object[]> latest = new HashMap<>();
        for (Object[] row : em.createQuery(
                "SELECT a.post.id, cr.userName, a.creationDate FROM ForumAnswer a LEFT JOIN a.creator cr "
                        + "WHERE (a.post.id, a.creationDate) IN (SELECT a2.post.id, MAX(a2.creationDate) "
                        + "FROM ForumAnswer a2 WHERE a2.post.id IN :ids GROUP BY a2.post.id) ORDER BY a.id DESC",
                Object[].class).setParameter("ids", ids).getResultList()) {
            latest.putIfAbsent((Long) row[0], row);
        }
        return rows.stream().map(r -> {
            Object[] answer = latest.get(r.id());
            return answer == null ? r
                    : r.withLastAnswer(answer[1] != null ? (String) answer[1] : "deleted", (Long) answer[2]);
        }).toList();
    }

    /** Whether the post exists and its category is visible to one of the given roles (one COUNT, no entity load). */
    @WithSpan
    public boolean isVisible(Long postId, List<String> visibleRoles) {
        if (postId == null) return false;
        TypedQuery<Long> query = em.createQuery(
                "SELECT COUNT(fp) FROM ForumPost fp LEFT JOIN fp.topic t LEFT JOIN t.category c WHERE fp.id = :id AND "
                        + ForumPage.visibilityClause("c", visibleRoles), Long.class)
                .setParameter("id", postId);
        ForumPage.bindVisibility(query, visibleRoles);
        return query.getSingleResult() > 0;
    }

    @WithSpan
    public ForumPost getLatestPost(Long topicId) {
        Telemetry.attr("forum.topic.id", topicId);
        TypedQuery<ForumPost> query = em.createQuery(
                "SELECT fp FROM ForumPost fp LEFT JOIN FETCH fp.topic t LEFT JOIN FETCH t.category c WHERE fp.topic.id = :val ORDER BY fp.creationDate DESC",
                ForumPost.class);
        query.setParameter("val", topicId);
        query.setMaxResults(1);
        ForumPost fp = new ForumPost();
        try {
            fp = query.getSingleResult();
        } catch (jakarta.persistence.NoResultException e) {
            return fp;
        } catch (Exception e) {
            Telemetry.warn("Loading latest post failed", e, "forum.topic.id", topicId);
            return fp;
        }

        fp.setCreator(fp.getCreatorObj());

        return fp;
    }

    /** Title and audience of a post, read from the database for notifications. */
    public record NotificationInfo(String title, String requiredRole) { }

    @WithSpan
    public NotificationInfo notificationInfo(Long postId) {
        if (postId == null) return null;
        List<Object[]> rows = em.createQuery(
                "SELECT p.title, c.visibility FROM ForumPost p JOIN p.topic t JOIN t.category c WHERE p.id = :id",
                Object[].class)
                .setParameter("id", postId)
                .getResultList();
        if (rows.isEmpty()) return null;
        String visibility = (String) rows.get(0)[1];
        return new NotificationInfo((String) rows.get(0)[0],
                visibility == null || visibility.isBlank() ? model.Users.Roles.VSISITOR : visibility);
    }

    // Crud operations for ForumPosts
    /**
     * NOTE: addPost
     * - Checks if Post titel already exists in the same topic
     * -
     * 
     * @param forumPost Conaines all Content of the Post aka text and picutres
     * @param topicId
     * @param userId
     * @return
     */
    @WithSpan
    public Response addPost(ForumPost forumPost, Long topicId, Long userId) {
        return addPost(forumPost, topicId, userId, false);
    }

    /**
     * @param generated the post is written by the system for an event or a fee year: the
     *                  category's post role does not apply (reading it still does)
     */
    @WithSpan
    public Response addPost(ForumPost forumPost, Long topicId, Long userId, boolean generated) {
        // Decoding, resizing and saving embedded images, and sanitising, happen before the
        // transaction is opened: a database connection must not be held during CPU-heavy work.
        ForumImageStore.PreparedContent prepared = imageStore.prepareDetached(forumPost.getContent(), userId);
        boolean created = false;
        try {
            Response response = addPostTransactional(forumPost, topicId, userId, prepared, generated);
            created = response.getStatus() == 201;
            return response;
        } finally {
            // Rejected or rolled back: the images written for this request would stay orphaned.
            if (!created) imageStore.discard(prepared);
        }
    }

    @Transactional
    Response addPostTransactional(ForumPost forumPost, Long topicId, Long userId,
            ForumImageStore.PreparedContent prepared, boolean generated) {
        if (topicId == null)
            return Response.status(400).entity("Es muss ein Tehma angegeben werden").build();
        if (userId == null)
            return Response.status(401).entity("Es muss ein User angegebene werden").build();

        ForumTopic topic = em.find(ForumTopic.class, topicId);
        if (topic == null) {
            Telemetry.warn("Topic not found", "forum.topic.id", topicId);
            return Response.status(404).entity("Das angegebene Tehma existiert nicht").build();
        }
        // The Teamkasse topic has no posts; the Mitgliedsbeiträge topic is a normal topic.
        if (ForumTopic.TREASURY.equals(topic.getSpecialType())) {
            return Response.status(400).entity("In diesem Thema können keine Beiträge erstellt werden.").build();
        }
        // The Mitgliedsbeiträge topic holds the board's fee posts only (FeeOrm creates them as a board member).
        if (ForumTopic.FEES.equals(topic.getSpecialType())) {
            User poster = em.find(User.class, userId);
            if (poster == null || !model.Users.Roles.isModerator(poster.getRole())) {
                return Response.status(400).entity("In diesem Thema können keine Beiträge erstellt werden.").build();
            }
        }
        String title = htmlSanitizer.sanitizeTitle(forumPost.getTitle());
        if (title == null || title.isBlank() || title.length() > 255) {
            return Response.status(400).entity("Der Titel muss 1 bis 255 Zeichen enthalten.").build();
        }
        // Compare exactly the sanitised title that will be stored.
        TypedQuery<ForumPost> query = em.createQuery(
                "SELECT fp FROM ForumPost fp WHERE fp.topic.id = :val AND fp.title = :val2", ForumPost.class);
        query.setParameter("val", topicId);
        query.setParameter("val2", title);
        if (!query.getResultList().isEmpty())
            return Response.status(409).entity("Ein Post mit diesem Titel exestiert bereit in diesem Thema").build();

        User user = em.find(User.class, userId);
        if (user == null)
            return Response.status(401).entity("Der angegebene Nutzer wurde nicht gefunden").build();

        if (!model.Users.Roles.hasRequiredRole(user.getRole(), topic.getCategory().getVisibility())) {
            return Response.status(403).entity("Du hast keine Berechtigung, in dieser Kategorie einen Beitrag zu erstellen.").build();
        }
        if (!generated && !model.Users.Roles.hasRequiredRole(user.getRole(), topic.getCategory().effectivePostRole())) {
            return Response.status(403).entity("In dieser Kategorie dürfen nur " + topic.getCategory().effectivePostRole()
                    + " und höher Beiträge erstellen.").build();
        }

        // Sanitize user-submitted content before persisting
        forumPost.setTitle(title);
        forumPost.setContent(prepared.html());

        forumPost.setCreationDate(Time.currentTimeInMillis());
        forumPost.setLastActivityAt(forumPost.getCreationDate());
        // Moderation state is never taken from the client.
        forumPost.setPinned(false);
        forumPost.setLocked(false);
        forumPost.setContentChangedAt(null);

        forumPost.setTopic(topic);
        forumPost.setCreator(user);
        // Polls are created through the poll endpoints, which validate them; never cascade a client-supplied list.
        forumPost.setPolls(new java.util.ArrayList<>());
        forumPost.setAnswerCount(0L);
        forumPost.setDislikes(0L);
        forumPost.setLikes(0L);
        forumPost.setViews(0L);

        try {
            em.persist(forumPost);
        } catch (Exception e) {
            Telemetry.error("Adding post failed", e, "forum.topic.id", topicId, "user.id", userId);
            return Response.status(500).entity("Fehler beim erstellen des Posts").build();
        }
        ForumCounters.adjust(em, "ForumTopic", "postCount", topicId, 1);

        // The images were extracted and the HTML sanitised before the transaction; now that the
        // post id exists, move them (and the author's editor uploads) into the post's directory.
        forumPost.setContent(imageStore.attachPrepared(prepared, forumPost.getId(), userId));
        try {
            em.merge(forumPost);
        } catch (Exception e) {
            Telemetry.error("Image content update failed", e, "forum.topic.id", topicId);
            // Non-fatal: post is saved, images may still be base64
        }

        return Response.status(201).entity(forumPost.getId()).build();
    }

    /**
     *
     * NOTE: updatePost
     * - Check permissions. Only creator/mods
     * - Check if new name exists already exists in the topic
     * 
     * @param forumPost
     * @param userId
     * @return
     */
    @WithSpan
    public Response updatePost(ForumPost forumPost, Long userId) {
        // Image work first, outside the transaction (see addPost).
        ForumImageStore.PreparedContent prepared = forumPost.getContent() == null ? null
                : imageStore.prepareDetached(forumPost.getContent(), userId);
        boolean updated = false;
        try {
            Response response = updatePostTransactional(forumPost, userId, prepared);
            updated = response.getStatus() == 200;
            return response;
        } finally {
            if (!updated) imageStore.discard(prepared);
        }
    }

    @Transactional
    Response updatePostTransactional(ForumPost forumPost, Long userId, ForumImageStore.PreparedContent prepared) {
        User user = em.find(User.class, userId);
        if (user == null)
            return Response.status(401).entity("User nicht gefunden").build();

        ForumPost forumPostAusDB = em.find(ForumPost.class, forumPost.getId());
        if (forumPostAusDB == null)
            return Response.status(404).entity("Post nicht gefunden").build();

        User creator = forumPostAusDB.getCreatorObj();
        if (creator == null && !model.Users.Roles.isModerator(user.getRole()))
            return Response.status(403).entity("Nur Moderatoren dürfen verwaiste Einträge bearbeiten").build();

        if (creator != null && !creator.getId().equals(userId) && !model.Users.Roles.isModerator(user.getRole()))
            return Response.status(403).entity("Nur der Ersteller oder Mods dürfen das").build();

        // Extract base64 images from ORIGINAL content first, then sanitize
        if (forumPost.getTitle() != null) {
            String title = htmlSanitizer.sanitizeTitle(forumPost.getTitle());
            if (title.isBlank() || title.length() > 255) {
                return Response.status(400).entity("Der Titel muss 1 bis 255 Zeichen enthalten.").build();
            }
            if (em.createQuery("SELECT COUNT(p) FROM ForumPost p WHERE p.topic.id = :topic AND p.title = :title AND p.id <> :id", Long.class)
                    .setParameter("topic", forumPostAusDB.getTopic().getId())
                    .setParameter("title", title).setParameter("id", forumPostAusDB.getId()).getSingleResult() > 0) {
                return Response.status(409).entity("Ein Post mit diesem Titel existiert bereits in diesem Thema.").build();
            }
            forumPostAusDB.setTitle(title);
        }
        if (prepared != null) {
            forumPostAusDB.setContent(imageStore.attachPrepared(prepared, forumPostAusDB.getId(), userId));
        }

        forumPostAusDB.setEditDate(Time.currentTimeInMillis());
        forumPostAusDB.setEditor(user);

        try {
            em.merge(forumPostAusDB);
        } catch (Exception e) {
            Telemetry.error("Updating post failed", e, "forum.post.id", forumPost.getId(), "user.id", userId);
            return Response.status(500).entity("Fehler beim Aktualisieren des Posts").build();
        }
        return Response.status(200).entity("Post erfolgreich aktualisiert").build();
    }

    /**
     *
     * @param forumPost
     * @param userId
     * @return
     */
    // Deleting a post clears the forum link of its event.
    @io.quarkus.cache.CacheInvalidateAll.List({
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events-in-range"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "upcoming-events"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events-by-id"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events-by-post-id")
    })
    @Transactional
    @WithSpan
    public Response deletePost(ForumPost forumPost, Long userId) {
        User user = em.find(User.class, userId);
        if (user == null)
            return Response.status(401).entity("User nicht gefunden").build();
        Long postId = forumPost.getId();
        ForumPost forumPostAusDB = em.find(ForumPost.class, postId);
        if (forumPostAusDB == null)
            return Response.status(404).entity("Post nicht gefunden").build();

        User creator = forumPostAusDB.getCreatorObj();
        if (creator == null && !model.Users.Roles.isModerator(user.getRole()))
            return Response.status(403).entity("Nur Moderatoren dürfen verwaiste Einträge bearbeiten").build();

        if (creator != null && !creator.getId().equals(userId) && !model.Users.Roles.isModerator(user.getRole()))
            return Response.status(403).entity("Nur der Ersteller oder Mods dürfen das").build();

        try {
            removePostCascade(forumPostAusDB);
        } catch (Exception e) {
            Telemetry.error("Deleting post failed", e, "forum.post.id", forumPost.getId(), "user.id", userId);
            return Response.status(500).entity("Fehler beim Löschen des Posts").build();
        }

        return Response.status(200).entity("Post erfolgreich gelöscht").build();
    }

    /**
     * Rewrites the generated announcement post of an event. No permission check: callers
     * (event updates) have checked them. Null values leave the field unchanged.
     */
    @Transactional
    @WithSpan
    public void updateGeneratedPost(Long postId, String title, String content, Long editorId) {
        ForumPost post = em.find(ForumPost.class, postId);
        if (post == null) return;
        if (title != null && !title.isBlank()) post.setTitle(htmlSanitizer.sanitizeTitle(title));
        if (content != null) post.setContent(imageStore.prepareContent(content, postId, editorId));
        User editor = editorId != null ? em.find(User.class, editorId) : null;
        if (editor != null) {
            post.setEditor(editor);
            post.setEditDate(Time.currentTimeInMillis());
        }
    }

    /**
     * Deletes a post with all dependent rows, without permission checks (event deletion).
     * Clears the persistence context, so callers must not use managed entities afterwards.
     */
    @Transactional
    @WithSpan
    public void deletePostById(Long postId) {
        ForumPost post = em.find(ForumPost.class, postId);
        if (post != null) {
            removePostCascade(post);
        }
    }

    /**
     * Deletes a post with everything that references it (answers, pictures, polls, votes, views)
     * and keeps the topic statistics in sync. Callers must have checked permissions.
     */
    private void removePostCascade(ForumPost post) {
        Long postId = post.getId();
        unlinkEvents(postId);
        // A fee year keeps its payments when its post is deleted; a new post can be created for it.
        em.createQuery("UPDATE FeeRound r SET r.forumPostId = NULL WHERE r.forumPostId = :postId")
                .setParameter("postId", postId).executeUpdate();
        // 1. Update stats (decrement post count on topic)
        if (post.getTopic() != null) {
            ForumCounters.adjust(em, "ForumTopic", "postCount", post.getTopic().getId(), -1);
        }

        // Flush stats updates to the DB before clearing the session!
        em.flush();

        // 2. Run manual native SQL delete queries to delete all linked resources
        // C. Delete answers (their votes go with them: ON DELETE CASCADE)
        em.createNativeQuery("DELETE FROM FORUM_ANSWERS WHERE post_id = :postId")
                .setParameter("postId", postId).executeUpdate();

        // D. Delete poll option votes
        em.createNativeQuery("DELETE FROM FORUM_POLL_OPTION_VOTES WHERE option_id IN (SELECT id FROM FORUM_POLL_OPTIONS WHERE poll_id IN (SELECT id FROM FORUM_POLLS WHERE post_id = :postId))")
                .setParameter("postId", postId).executeUpdate();

        // E. Delete poll votes
        em.createNativeQuery("DELETE FROM FORUM_POLL_VOTES WHERE poll_id IN (SELECT id FROM FORUM_POLLS WHERE post_id = :postId)")
                .setParameter("postId", postId).executeUpdate();

        // F. Delete poll options
        em.createNativeQuery("DELETE FROM FORUM_POLL_OPTIONS WHERE poll_id IN (SELECT id FROM FORUM_POLLS WHERE post_id = :postId)")
                .setParameter("postId", postId).executeUpdate();

        // G. Delete polls
        em.createNativeQuery("DELETE FROM FORUM_POLLS WHERE post_id = :postId")
                .setParameter("postId", postId).executeUpdate();

        // G2. Delete collective orders with their items and entries
        ForumOrderOrm.deleteForPosts(em, List.of(postId));

        // H. Delete post votes
        em.createNativeQuery("DELETE FROM FORUM_POST_VOTES WHERE post_id = :postId")
                .setParameter("postId", postId).executeUpdate();

        // I. Delete post views
        em.createNativeQuery("DELETE FROM FORUM_POST_VIEWS WHERE post_id = :postId")
                .setParameter("postId", postId).executeUpdate();

        // J. Delete the post itself
        em.createNativeQuery("DELETE FROM FORUM_POSTS WHERE id = :postId")
                .setParameter("postId", postId).executeUpdate();

        // 3. Clear the persistence context so Hibernate forgets about the deleted objects in memory
        em.clear();
    }

    /** An event keeps existing when its discussion post is deleted, just without the link. */
    private void unlinkEvents(Long postId) {
        em.createQuery("UPDATE Event e SET e.forumPostId = NULL WHERE e.forumPostId = :postId")
                .setParameter("postId", postId)
                .executeUpdate();
    }

    /**
     * Moderation: deletes every post of a user including dependent data. A bulk JPQL
     * delete would violate the foreign keys of answers, votes, views, polls and pictures.
     */
    // Deleting a post clears the forum link of its event.
    @io.quarkus.cache.CacheInvalidateAll.List({
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events-in-range"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "upcoming-events"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events-by-id"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events-by-post-id")
    })
    @Transactional
    @WithSpan
    public String deleteAllPostsFromUser(Long userId) {
        List<Long> postIds = em.createQuery("SELECT fp.id FROM ForumPost fp WHERE fp.creator.id = :val", Long.class)
                .setParameter("val", userId)
                .getResultList();
        for (Long postId : postIds) {
            ForumPost post = em.find(ForumPost.class, postId);
            if (post != null) {
                removePostCascade(post);
            }
        }
        return postIds.size() + " Posts erfolgreich gelöscht";
    }

    /**
     * Deletes every post of a topic with all dependent rows, without permission checks (topic and
     * category deletion). Clears the persistence context, so callers must not use managed
     * entities afterwards.
     */
    // Deleting a post clears the forum link of its event.
    @io.quarkus.cache.CacheInvalidateAll.List({
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events-in-range"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "upcoming-events"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events-by-id"),
        @io.quarkus.cache.CacheInvalidateAll(cacheName = "events-by-post-id")
    })
    @Transactional
    @WithSpan
    public String deleteAllPostsFromTopic(Long topicId) {
        // The same cascade as for a single post, so both paths delete and unlink the same rows.
        List<Long> postIds = em.createQuery("SELECT fp.id FROM ForumPost fp WHERE fp.topic.id = :val", Long.class)
                .setParameter("val", topicId)
                .getResultList();
        for (Long postId : postIds) {
            ForumPost post = em.find(ForumPost.class, postId);
            if (post != null) {
                removePostCascade(post);
            }
        }
        return postIds.size() + " Posts erfolgreich gelöscht";
    }

    /**
     * Likes or dislikes a post; one vote per user. Voting the same type again removes the vote,
     * the other type switches it. The response has the new counters and the user's vote after
     * the change ({@code myVote}: "LIKE", "DISLIKE" or null).
     */
    @Transactional
    @WithSpan
    public Response votePost(Long postId, String type, Long userId) {
        Telemetry.attrs("forum.post.id", postId, "forum.vote.type", type, "user.id", userId);
        // Row lock: concurrent votes on one post (e.g. a double click) run one after the other,
        // so the vote lookup and the counter changes below cannot interleave.
        ForumPost post = em.find(ForumPost.class, postId, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (post == null) {
            return Response.status(404).entity("Post nicht gefunden").build();
        }
        if (userId == null) {
            return Response.status(401).entity("Nutzer nicht gefunden").build();
        }

        String targetType = type.toUpperCase(); // "LIKE" or "DISLIKE"
        if (!"LIKE".equals(targetType) && !"DISLIKE".equals(targetType)) {
            return Response.status(400).entity("Unbekannter vote-Typ: " + type).build();
        }

        if (post.getLikes() == null)
            post.setLikes(0L);
        if (post.getDislikes() == null)
            post.setDislikes(0L);

        TypedQuery<model.Forum.ForumPostVote> query = em.createQuery(
                "SELECT v FROM ForumPostVote v WHERE v.user.id = :userId AND v.post.id = :postId",
                model.Forum.ForumPostVote.class);
        query.setParameter("userId", userId);
        query.setParameter("postId", postId);

        List<model.Forum.ForumPostVote> votes = query.getResultList();
        String myVote = targetType;
        if (votes.isEmpty()) {
            model.Forum.ForumPostVote newVote = new model.Forum.ForumPostVote();
            // The caller resolved the account for this request; only its id is needed here.
            newVote.setUser(em.getReference(User.class, userId));
            newVote.setPost(post);
            newVote.setVoteType(targetType);
            em.persist(newVote);

            if ("LIKE".equals(targetType)) {
                post.setLikes(post.getLikes() + 1);
            } else {
                post.setDislikes(post.getDislikes() + 1);
            }
        } else {
            model.Forum.ForumPostVote existingVote = votes.get(0);
            if (existingVote.getVoteType().equals(targetType)) {
                em.remove(existingVote);
                myVote = null;
                if ("LIKE".equals(targetType)) {
                    post.setLikes(Math.max(0, post.getLikes() - 1));
                } else {
                    post.setDislikes(Math.max(0, post.getDislikes() - 1));
                }
            } else {
                existingVote.setVoteType(targetType);
                em.merge(existingVote);

                if ("LIKE".equals(targetType)) {
                    post.setLikes(post.getLikes() + 1);
                    post.setDislikes(Math.max(0, post.getDislikes() - 1));
                } else {
                    post.setDislikes(post.getDislikes() + 1);
                    post.setLikes(Math.max(0, post.getLikes() - 1));
                }
            }
        }

        try {
            em.merge(post);
        } catch (Exception e) {
            Telemetry.error("Failed to save vote", e);
            return Response.status(500).entity("Fehler beim Speichern der Stimme").build();
        }

        jakarta.json.JsonObjectBuilder result = jakarta.json.Json.createObjectBuilder()
                .add("likes", post.getLikes())
                .add("dislikes", post.getDislikes());
        if (myVote != null) result.add("myVote", myVote);
        else result.addNull("myVote");
        return Response.ok(result.build()).build();
    }

    /** The user's vote on a post: "LIKE", "DISLIKE" or null. */
    @WithSpan
    public String getMyVote(Long postId, Long userId) {
        Telemetry.attrs("forum.post.id", postId, "user.id", userId);
        List<String> types = em.createQuery(
                        "SELECT v.voteType FROM ForumPostVote v WHERE v.user.id = :userId AND v.post.id = :postId",
                        String.class)
                .setParameter("userId", userId)
                .setParameter("postId", postId)
                .setMaxResults(1)
                .getResultList();
        return types.isEmpty() ? null : types.get(0);
    }

    /**
     * Outcome of {@link #recordPostView}: whether the post and user exist, and when the user had
     * last read the post before this call (epoch ms; null on the first read).
     */
    public record ViewResult(boolean found, Long previousViewedAt) { }

    /**
     * Marks the post as read by the user. The first read per user also counts one view on the
     * post and its topic, so reloads and refetches do not inflate the counters. A concurrent
     * duplicate fails on the unique (user_id, post_id) key and rolls back as a whole.
     * A marker is renewed only when it is older than the post's last activity or content change,
     * so the previous marker tells the reader which answers are new.
     */
    @Transactional
    @WithSpan
    public ViewResult recordPostView(Long postId, Long userId) {
        Telemetry.attrs("forum.post.id", postId, "user.id", userId);
        return markRead(postId, userId, Time.currentTimeInMillis());
    }

    /** See {@link #recordPostView}; also used when the user answers the post. Needs a transaction. */
    public ViewResult markRead(Long postId, Long userId, long now) {
        List<Long> markers = em.createQuery(
                "SELECT COALESCE(pv.viewedAt, 0) FROM ForumPostView pv WHERE pv.user.id = :userId AND pv.post.id = :postId",
                Long.class)
                .setParameter("userId", userId)
                .setParameter("postId", postId)
                .setMaxResults(1)
                .getResultList();
        // Most calls are re-reads: an existing marker implies user and post exist (foreign keys).
        if (!markers.isEmpty()) {
            em.createQuery("UPDATE ForumPostView pv SET pv.viewedAt = :now WHERE pv.user.id = :userId "
                    + "AND pv.post.id = :postId AND (pv.viewedAt IS NULL "
                    + "OR pv.viewedAt < (SELECT COALESCE(p.contentChangedAt, 0) FROM ForumPost p WHERE p.id = :postId) "
                    + "OR pv.viewedAt < (SELECT COALESCE(p.lastActivityAt, 0) FROM ForumPost p WHERE p.id = :postId))")
                    .setParameter("now", now)
                    .setParameter("userId", userId)
                    .setParameter("postId", postId)
                    .executeUpdate();
            return new ViewResult(true, markers.get(0));
        }
        // Only ids are needed: loading the post would read its whole text and its author.
        List<Object[]> found = em.createQuery(
                "SELECT p.id, p.topic.id, (SELECT u.id FROM User u WHERE u.id = :userId) FROM ForumPost p WHERE p.id = :postId",
                Object[].class)
                .setParameter("postId", postId)
                .setParameter("userId", userId)
                .getResultList();
        if (found.isEmpty() || found.get(0)[2] == null) return new ViewResult(false, null);
        Long topicId = (Long) found.get(0)[1];

        ForumPostView view = new ForumPostView();
        view.setUser(em.getReference(User.class, userId));
        view.setPost(em.getReference(ForumPost.class, postId));
        view.setViewedAt(now);
        em.persist(view);
        em.flush();
        ForumCounters.adjust(em, "ForumPost", "views", postId, 1);
        if (topicId != null) {
            ForumCounters.adjust(em, "ForumTopic", "views", topicId, 1);
        }
        return new ViewResult(true, null);
    }

    /**
     * JPQL condition: the read marker {@code view} is at least as new as the post's content change
     * and its last activity (a new answer), so the reader has seen everything.
     */
    static String readCondition(String view, String post) {
        return "(" + post + ".contentChangedAt IS NULL OR " + view + ".viewedAt >= " + post + ".contentChangedAt) "
                + "AND (" + post + ".lastActivityAt IS NULL OR " + view + ".viewedAt >= " + post + ".lastActivityAt)";
    }

    @WithSpan
    public java.util.Set<Long> getViewedPostIds(List<Long> postIds, Long userId) {
        if (postIds == null || postIds.isEmpty() || userId == null) {
            return java.util.Collections.emptySet();
        }
        TypedQuery<Long> query = em.createQuery(
            "SELECT pv.post.id FROM ForumPostView pv WHERE pv.user.id = :userId AND pv.post.id IN :postIds "
                + "AND " + readCondition("pv", "pv.post"),
            Long.class
        );
        query.setParameter("userId", userId);
        query.setParameter("postIds", postIds);
        return new java.util.HashSet<>(query.getResultList());
    }

    // ── Moderation: pin, lock, move ─────────────────────────────────────────────────────────

    /** Pins or unpins a post (moderators only; the caller checks the role). */
    @Transactional
    @WithSpan
    public Response setPinned(Long postId, boolean pinned) {
        ForumPost post = em.find(ForumPost.class, postId);
        if (post == null) return Response.status(404).entity("Post nicht gefunden").build();
        post.setPinned(pinned);
        return Response.ok(moderationState(post)).build();
    }

    /** Locks or unlocks a post for new answers (moderators only; the caller checks the role). */
    @Transactional
    @WithSpan
    public Response setLocked(Long postId, boolean locked) {
        ForumPost post = em.find(ForumPost.class, postId);
        if (post == null) return Response.status(404).entity("Post nicht gefunden").build();
        post.setLocked(locked);
        return Response.ok(moderationState(post)).build();
    }

    private static jakarta.json.JsonObject moderationState(ForumPost post) {
        return jakarta.json.Json.createObjectBuilder()
                .add("id", post.getId())
                .add("pinned", post.isPinned())
                .add("locked", post.isLocked())
                .build();
    }

    /**
     * Moves a post with its answers, polls and orders to another topic (moderators only; the
     * caller checks the role). The topics' post counts follow. Posts of the Teamkasse and
     * Mitgliedsbeiträge topics cannot be moved in or out: those topics are managed by the app.
     */
    @Transactional
    @WithSpan
    public Response movePost(Long postId, Long targetTopicId, String moverRole) {
        ForumPost post = em.find(ForumPost.class, postId);
        if (post == null) return Response.status(404).entity("Post nicht gefunden").build();
        ForumTopic target = targetTopicId != null ? em.find(ForumTopic.class, targetTopicId) : null;
        if (target == null) return Response.status(404).entity("Ziel-Thema nicht gefunden").build();
        ForumTopic source = post.getTopic();
        if (source != null && source.getId().equals(target.getId())) {
            return Response.status(400).entity("Der Beitrag ist bereits in diesem Thema.").build();
        }
        if ((source != null && source.getSpecialType() != null) || target.getSpecialType() != null) {
            return Response.status(400).entity("Beiträge der Teamkasse und der Mitgliedsbeiträge können nicht verschoben werden.").build();
        }
        if (target.getCategory() != null
                && !model.Users.Roles.hasRequiredRole(moverRole, target.getCategory().getVisibility())) {
            return Response.status(404).entity("Ziel-Thema nicht gefunden").build();
        }
        if (em.createQuery("SELECT COUNT(p) FROM ForumPost p WHERE p.topic.id = :topic AND p.title = :title", Long.class)
                .setParameter("topic", target.getId()).setParameter("title", post.getTitle()).getSingleResult() > 0) {
            return Response.status(409).entity("Im Ziel-Thema gibt es schon einen Beitrag mit diesem Titel.").build();
        }
        post.setTopic(target);
        if (source != null) ForumCounters.adjust(em, "ForumTopic", "postCount", source.getId(), -1);
        ForumCounters.adjust(em, "ForumTopic", "postCount", target.getId(), 1);
        return Response.ok(jakarta.json.Json.createObjectBuilder()
                .add("id", post.getId()).add("topicId", target.getId()).build()).build();
    }

    /** Whether the post takes no new answers from non-moderators. False for unknown posts. */
    public boolean isLocked(Long postId) {
        if (postId == null) return false;
        List<Boolean> rows = em.createQuery("SELECT p.locked FROM ForumPost p WHERE p.id = :id", Boolean.class)
                .setParameter("id", postId).getResultList();
        return !rows.isEmpty() && Boolean.TRUE.equals(rows.get(0));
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
        // '!' as escape character: a backslash would itself be an escape in MariaDB string literals.
        return "%" + term.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static String termsClause(String column, int count) {
        StringBuilder clause = new StringBuilder();
        for (int i = 0; i < count; i++) {
            clause.append(" AND LOWER(").append(column).append(") LIKE :t").append(i).append(" ESCAPE '!'");
        }
        return clause.toString();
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
            Number count = (Number) em.createNativeQuery(
                    "SELECT COUNT(DISTINCT TABLE_NAME) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND INDEX_TYPE = 'FULLTEXT' AND COLUMN_NAME = 'search_text' "
                            + "AND TABLE_NAME IN ('FORUM_POSTS', 'FORUM_ANSWERS')").getSingleResult();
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
        return "(c.id IS NULL OR c.visibility IS NULL OR c.visibility = '' OR c.visibility IN (:visibleRoles))";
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
            jakarta.persistence.Query postQuery = em.createNativeQuery(
                    "SELECT fp.id, fp.creationDate FROM FORUM_POSTS fp LEFT JOIN FORUM_TOPIC t ON t.id = fp.topic_id "
                            + "LEFT JOIN FORUM_CATEGORY c ON c.id = t.category_id WHERE " + visible
                            + " AND MATCH(fp.search_text) AGAINST(:ft IN BOOLEAN MODE)" + termsSql("fp.search_text", terms.size())
                            + " ORDER BY fp.creationDate DESC");
            jakarta.persistence.Query answerQuery = em.createNativeQuery(
                    "SELECT a.post_id, a.id, a.creationDate FROM FORUM_ANSWERS a JOIN FORUM_POSTS p ON p.id = a.post_id "
                            + "LEFT JOIN FORUM_TOPIC t ON t.id = p.topic_id LEFT JOIN FORUM_CATEGORY c ON c.id = t.category_id "
                            + "WHERE " + visible + " AND MATCH(a.search_text) AGAINST(:ft IN BOOLEAN MODE)"
                            + termsSql("a.search_text", terms.size()) + " ORDER BY a.creationDate DESC, a.id DESC");
            for (jakarta.persistence.Query q : List.of(postQuery, answerQuery)) {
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
                        + visible + termsClause("fp.searchText", terms.size())
                        + " ORDER BY fp.creationDate DESC", Object[].class);
        TypedQuery<Object[]> answerQuery = em.createQuery(
                "SELECT p.id, a.id, a.creationDate FROM ForumAnswer a JOIN a.post p LEFT JOIN p.topic t "
                        + "LEFT JOIN t.category c WHERE " + visible + termsClause("a.searchText", terms.size())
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
    public ForumPage<SearchHit> search(String query, List<String> visibleRoles, Integer page, Integer size) {
        List<String> terms = searchTerms(query);
        if (terms.isEmpty()) return new ForumPage<>(List.of(), 0);
        List<Object[]>[] rows = searchMatches(terms, visibleRoles);
        List<Object[]> postRows = rows[0];
        List<Object[]> answerRows = rows[1];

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
        if (pageIds.isEmpty()) return new ForumPage<>(List.of(), ordered.size());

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
        return new ForumPage<>(hits, ordered.size());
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

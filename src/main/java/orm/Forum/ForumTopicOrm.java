package orm.Forum;

import java.util.List;
import java.util.HashMap;

//
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.core.Response;

//Logging

//Time
import tools.Time;
import tools.HtmlSanitizer;

import model.User;
import model.Forum.ForumCategory;
import model.Forum.ForumTopic;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import tools.Telemetry;

@ApplicationScoped
public class ForumTopicOrm {

    @Inject
    EntityManager em;

    @Inject
    ForumCategoryOrm forumCategoryOrm;

    @Inject
    ForumPostOrm forumPostOrm;

    @Inject
    HtmlSanitizer htmlSanitizer;



    /**
     * Paged topic list for one reader. Only one filter is applied, in the order id, name, user,
     * category. Topics are listed in creation order.
     */
    @WithSpan
    public ForumPage<ForumTopic> findTopics(Long topicId, String topicName, Long userId, Long categoryId,
            List<String> visibleRoles, Integer page, Integer size) {
        String filter = "";
        Object value = null;
        if (topicId != null) { filter = " AND ft.id = :val"; value = topicId; }
        else if (topicName != null) { filter = " AND ft.topic = :val"; value = topicName; }
        else if (userId != null) { filter = " AND ft.creator.id = :val"; value = userId; }
        else if (categoryId != null) { filter = " AND c.id = :val"; value = categoryId; }
        String where = " WHERE " + ForumPage.visibilityClause("c", visibleRoles) + filter;

        TypedQuery<ForumTopic> query = em.createQuery(
                "SELECT ft FROM ForumTopic ft LEFT JOIN FETCH ft.category c LEFT JOIN FETCH ft.creator" + where
                        + " ORDER BY ft.creationDate ASC, ft.id ASC", ForumTopic.class);
        TypedQuery<Long> count = em.createQuery(
                "SELECT COUNT(ft) FROM ForumTopic ft LEFT JOIN ft.category c" + where, Long.class);
        ForumPage.bindVisibility(query, visibleRoles);
        ForumPage.bindVisibility(count, visibleRoles);
        if (value != null) {
            query.setParameter("val", value);
            count.setParameter("val", value);
        }
        query.setFirstResult(ForumPage.firstResult(page, size));
        query.setMaxResults(ForumPage.pageSize(size));
        return ForumPage.of(query.getResultList(), page, size, count::getSingleResult);
    }

    /** Topic names are unique per category; {@code excludeId} skips the topic being renamed. */
    private boolean topicNameTaken(String topic, Long categoryId, Long excludeId) {
        TypedQuery<Long> query = em.createQuery(
                "SELECT COUNT(ft) FROM ForumTopic ft WHERE ft.topic = :topic AND ft.category.id = :cat"
                        + (excludeId != null ? " AND ft.id <> :id" : ""), Long.class)
                .setParameter("topic", topic)
                .setParameter("cat", categoryId);
        if (excludeId != null) query.setParameter("id", excludeId);
        return query.getSingleResult() > 0;
    }

    /**
     * Fills the newest post and the read state of each topic with two queries for the whole
     * list. Anonymous readers have no read state: for them every topic counts as read, so the
     * unread highlight only ever means something to signed-in members.
     */
    @WithSpan
    public void attachSummaries(List<ForumTopic> topics, Long userId) {
        List<Long> ids = topics.stream().map(ForumTopic::getId).filter(java.util.Objects::nonNull).toList();
        if (ids.isEmpty()) return;

        java.util.Map<Long, ForumTopic.LatestPost> latest = new HashMap<>();
        // The most recently active post per topic (new post or answer). The index
        // IDX_FORUM_POSTS_TOPIC_ACTIVITY (topic_id, pinned, last_activity_at, id) gives the newest
        // post per topic and pin state with one backward seek each; the newer of the two wins.
        // Grouping or sorting by COALESCE(lastActivityAt, creationDate) cannot use an index and
        // read every post of the topics. Posts always carry an activity time (set on creation,
        // filled by the 2026-12-14 migration).
        List<Object[]> rows = em.createNativeQuery(newestPostSql(false) + " UNION ALL " + newestPostSql(true), Object[].class)
                .setParameter("ids", ids)
                .getResultList();
        for (Object[] row : rows) {
            Long topicId = ((Number) row[0]).longValue();
            ForumTopic.LatestPost candidate = new ForumTopic.LatestPost(((Number) row[1]).longValue(),
                    (String) row[2], row[3] != null ? (String) row[3] : "deleted",
                    row[4] != null ? ((Number) row[4]).longValue() : null,
                    row[5] != null ? ((Number) row[5]).longValue() : null);
            ForumTopic.LatestPost current = latest.get(topicId);
            if (current == null || newer(candidate, current)) {
                latest.put(topicId, candidate);
            }
        }

        java.util.Set<Long> unread = new java.util.HashSet<>();
        java.util.Map<Long, Long> topicViews = new HashMap<>();
        if (userId != null) {
            // Whether each topic has a post the reader has not seen: a scalar subquery per topic stops
            // at the first unread post. A read marker older than the post's content change (e.g. the
            // fee list) or its last activity (a new answer) is stale. Counting all unread posts, or
            // a WHERE EXISTS that MariaDB turns into a semi-join, checked every post.
            List<Object[]> firstUnread = em.createNativeQuery(
                    "SELECT ft.id, (SELECT p.id FROM FORUM_POSTS p WHERE p.topic_id = ft.id AND NOT EXISTS "
                            + "(SELECT 1 FROM FORUM_POST_VIEWS v WHERE v.post_id = p.id AND v.user_id = :userId "
                            + "AND (p.content_changed_at IS NULL OR v.viewed_at >= p.content_changed_at) "
                            + "AND (p.last_activity_at IS NULL OR v.viewed_at >= p.last_activity_at)) LIMIT 1) "
                            + "FROM FORUM_TOPIC ft WHERE ft.id IN (:ids)", Object[].class)
                    .setParameter("ids", ids)
                    .setParameter("userId", userId)
                    .getResultList();
            for (Object[] row : firstUnread) {
                if (row[1] != null) unread.add(((Number) row[0]).longValue());
            }
            List<Long> changed = topics.stream().filter(t -> t.getContentChangedAt() != null)
                    .map(ForumTopic::getId).toList();
            if (!changed.isEmpty()) {
                for (Object[] row : em.createQuery(
                        "SELECT v.topicId, v.viewedAt FROM ForumTopicView v WHERE v.userId = :userId AND v.topicId IN :ids",
                        Object[].class)
                        .setParameter("userId", userId)
                        .setParameter("ids", changed)
                        .getResultList()) {
                    topicViews.put((Long) row[0], (Long) row[1]);
                }
            }
        }

        for (ForumTopic topic : topics) {
            ForumTopic.LatestPost post = latest.get(topic.getId());
            topic.setLatestPost(post);
            if (ForumTopic.TREASURY.equals(topic.getSpecialType())) {
                // No posts: read when the reader opened it after its last change.
                Long changedAt = topic.getContentChangedAt();
                Long viewedAt = topicViews.get(topic.getId());
                topic.setAllViewed(userId == null || changedAt == null || (viewedAt != null && viewedAt >= changedAt));
            } else {
                topic.setAllViewed(userId == null || !unread.contains(topic.getId()));
            }
        }
    }

    /** Newest post of each topic in {@code :ids} with the given pin state (see attachSummaries). */
    private static String newestPostSql(boolean pinned) {
        return "SELECT p.topic_id, p.id, p.title, c.userName, p.creationDate, COALESCE(p.last_activity_at, p.creationDate) "
                + "FROM FORUM_TOPIC ft JOIN FORUM_POSTS p ON p.id = (SELECT p2.id FROM FORUM_POSTS p2 "
                + "WHERE p2.topic_id = ft.id AND p2.pinned = " + (pinned ? "TRUE" : "FALSE")
                + " ORDER BY p2.last_activity_at DESC, p2.id DESC LIMIT 1) "
                + "LEFT JOIN USER c ON c.id = p.user_id WHERE ft.id IN (:ids)";
    }

    /** Whether {@code a} is more recently active than {@code b} (activity time, then the higher id). */
    private static boolean newer(ForumTopic.LatestPost a, ForumTopic.LatestPost b) {
        long aAt = a.lastActivityAt() != null ? a.lastActivityAt() : Long.MIN_VALUE;
        long bAt = b.lastActivityAt() != null ? b.lastActivityAt() : Long.MIN_VALUE;
        return aAt != bAt ? aAt > bAt : a.id() > b.id();
    }

    /**
     * Records that the user has seen a topic without posts (the Teamkasse). This is only the read
     * marker; {@link #countTopicView} counts the views.
     */
    @Transactional
    @WithSpan
    public void recordTopicView(Long topicId, Long userId) {
        long now = Time.currentTimeInMillis();
        int updated = em.createStatement(
                "UPDATE ForumTopicView v SET v.viewedAt = :now WHERE v.userId = :userId AND v.topicId = :topicId")
                .setParameter("now", now)
                .setParameter("userId", userId)
                .setParameter("topicId", topicId)
                .execute();
        if (updated > 0) return;
        model.Forum.ForumTopicView view = new model.Forum.ForumTopicView();
        view.setUserId(userId);
        view.setTopicId(topicId);
        view.setViewedAt(now);
        em.persist(view);
        em.flush();
    }

    /** Counts one opening of a topic without posts (the Teamkasse), every time it is opened. */
    @Transactional
    @WithSpan
    public void countTopicView(Long topicId) {
        ForumCounters.adjust(em, "ForumTopic", "views", topicId, 1);
    }

    //CRUD operations for Forum Categories
    /*
        Brief addTopic
        - Checks if the Topic already exists
        - Check if passed Category exists
        - Create a formatted Time string from the local Server time
        - returns success or the error that accrued as a string
    */
    @Transactional
    @WithSpan
    public Response addTopic(ForumTopic topic, Long categoryId, Long userId){
        // Sanitize topic name (plain text — no HTML allowed in topic titles)
        topic.setTopic(htmlSanitizer.sanitizeTitle(topic.getTopic()));
        // Check if Category exists. Loaded uncached: the cached instances are detached and shared.
        ForumCategory forumCategory = categoryId != null ? em.find(ForumCategory.class, categoryId) : null;
        if(forumCategory == null) return Response.status(404).entity("Kategorie nicht gefunden").build();
        //Check if Topic exists in this category
        if(topicNameTaken(topic.getTopic(), categoryId, null)){
            Telemetry.event("forum.topic.duplicate", "forum.category.id", categoryId);
            return Response.status(409).entity("Thema exestiert bereits in dieser Kategorie").build();
        }

        topic.setCategory(forumCategory);
        //setCreationDate
        topic.setCreationDate(Time.currentTimeInMillis());
        //get corresponding user from db. Exit if not found
        User u = em.find(User.class, userId);
        if(u == null){
            Telemetry.warn("User not found", "user.id", userId);
            return Response.status(401).entity("User nicht gefunden").build();
        }

        if (!model.Users.Roles.hasRequiredRole(u.getRole(), forumCategory.getVisibility())) {
            return Response.status(403).entity("Du hast keine Berechtigung, in dieser Kategorie ein Thema zu erstellen.").build();
        }
        if (!model.Users.Roles.hasRequiredRole(u.getRole(), forumCategory.effectivePostRole())) {
            return Response.status(403).entity("In dieser Kategorie dürfen nur " + forumCategory.effectivePostRole()
                    + " und höher Themen erstellen.").build();
        }

        // The Teamkasse and the Mitgliedsbeiträge topic: Vorstand/Admin only, and only one of each
        // at a time. To recreate one (e.g. in another category), the existing one has to be deleted first.
        if (topic.getSpecialType() != null) {
            String name;
            if (ForumTopic.TREASURY.equals(topic.getSpecialType())) {
                name = "Teamkasse";
            } else if (ForumTopic.FEES.equals(topic.getSpecialType())) {
                name = "Mitgliedsbeiträge";
            } else {
                return Response.status(400).entity("Unbekannte Themenart").build();
            }
            if (!model.Users.Roles.isModerator(u.getRole())) {
                return Response.status(403).entity("Nur Vorstand und Admins dürfen das " + name + "-Thema anlegen.").build();
            }
            if (findSpecialTopic(topic.getSpecialType()) != null) {
                return Response.status(409).entity("Es gibt schon ein " + name + "-Thema. Lösche es zuerst, um es neu anzulegen.").build();
            }
        }

        topic.setCreator(u);
        topic.setPostCount(0L);
        topic.setViews(0L);

        try {
            em.persist(topic);
        } catch (Exception e) {
             Telemetry.error("Adding topic failed", e, "forum.category.id", categoryId, "user.id", userId);
            return Response.status(500).entity("Fehler beim erstellen des neuen Tehmas").build();
        }
        ForumCounters.adjust(em, "ForumCategory", "topicCount", categoryId, 1);
        return Response.status(201).entity(topic).build();
    }
    /** The topic of the given special type (e.g. the Teamkasse), or null when there is none. */
    @WithSpan
    public ForumTopic findSpecialTopic(String specialType) {
        List<ForumTopic> found = em.createQuery(
                "SELECT ft FROM ForumTopic ft LEFT JOIN FETCH ft.category WHERE ft.specialType = :type", ForumTopic.class)
                .setParameter("type", specialType)
                .setMaxResults(1)
                .getResultList();
        return found.isEmpty() ? null : found.getFirst();
    }

    /**
     * Updates the topic name. Only the creator or an Admin may update a topic.
     */
    @Transactional
    @WithSpan
    public Response updateTopic(ForumTopic forumTopic, Long userId){
        User user = em.find(User.class, userId);
        if(user == null) return Response.status(401).entity("User nicht gefunden").build();

        ForumTopic forumTopicAusDB = em.find(ForumTopic.class, forumTopic.getId());
        if(forumTopicAusDB == null || (forumTopicAusDB.getCategory() != null && !forumTopicAusDB.getCategory().isVisibleTo(user.getRole()))) return Response.status(404).entity("Thema nicht in der DB gefunden").build();

        User creator = forumTopicAusDB.getCreatorObj();
        if (creator == null && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur Moderatoren dürfen verwaiste Einträge bearbeiten").build();

        if (creator != null && !creator.getId().equals(userId) && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur der Ersteller oder Mods dürfen das").build();

        // Sanitize topic name before merging
        String newName = htmlSanitizer.sanitizeTitle(forumTopic.getTopic());
        if (newName == null || newName.isBlank()) return Response.status(400).entity("Der Name des Themas darf nicht leer sein").build();
        if (forumTopicAusDB.getCategory() != null
                && topicNameTaken(newName, forumTopicAusDB.getCategory().getId(), forumTopicAusDB.getId())) {
            return Response.status(409).entity("Thema exestiert bereits in dieser Kategorie").build();
        }
        forumTopicAusDB.setTopic(newName);

        try{
            em.merge(forumTopicAusDB);
        }catch(Exception e){
            Telemetry.error("Updating topic failed", e, "forum.topic.id", forumTopic.getId(), "user.id", userId);
            return Response.status(500).entity("Fehler beim updaten der Antwort").build();
        }
        return Response.status(200).entity("Thema erfolgreich aktualisert").build();
    }
    /**
     * Deletes a topic and all its nested posts/answers. Only the creator or an Admin may delete a topic.
     */
    @Transactional
    @WithSpan
    public Response deleteTopic(ForumTopic forumTopic, Long userId){
        User user = em.find(User.class, userId);
        if(user == null) return Response.status(401).entity("User nicht gefunden").build();
        Long topicId = forumTopic.getId();
        ForumTopic forumTopicAusDB = em.find(ForumTopic.class, topicId);
        if(forumTopicAusDB == null || (forumTopicAusDB.getCategory() != null && !forumTopicAusDB.getCategory().isVisibleTo(user.getRole()))) return Response.status(404).entity("Thema nicht in der DB gefunden").build();

        User creator = forumTopicAusDB.getCreatorObj();
        if (creator == null && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur Moderatoren dürfen verwaiste Einträge bearbeiten").build();

        if (creator != null && !creator.getId().equals(userId) && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur der Ersteller oder Mods dürfen das").build();

        // Creators who are not moderators may only remove their own topic while it holds no posts.
        if (!model.Users.Roles.isModerator(user.getRole())
                && em.createQuery("SELECT COUNT(p) FROM ForumPost p WHERE p.topic.id = :id", Long.class)
                        .setParameter("id", topicId).getSingleResult() > 0) {
            return Response.status(409).entity(ForumCategoryOrm.ONLY_EMPTY_CAN_BE_DELETED).build();
        }

        try {
            Long categoryId = forumTopicAusDB.getCategory() != null ? forumTopicAusDB.getCategory().getId() : null;
            // Clears the persistence context: the topic is deleted by id, not through the entity.
            forumPostOrm.deleteAllPostsFromTopic(topicId);
            em.createStatement("DELETE FROM ForumTopicView v WHERE v.topicId = :id").setParameter("id", topicId).execute();
            em.createStatement("DELETE FROM ForumTopic t WHERE t.id = :id").setParameter("id", topicId).execute();
            ForumCounters.adjust(em, "ForumCategory", "topicCount", categoryId, -1);
        } catch (Exception e) {
            Telemetry.error("Deleting topic failed", e, "forum.topic.id", forumTopic.getId(), "user.id", userId);
            return Response.status(500).entity("Fehler beim Löschen des Topics").build();
        }

        return Response.status(200).entity("Thema erfolgreich gelöscht").build();
    }
    /**
     * Deletes every topic of a category with its posts, without permission checks (category
     * deletion). Clears the persistence context, so callers must not use managed entities afterwards.
     */
    @Transactional
    @WithSpan
    public String deleteAllTopicsFromCategory(Long categoryId){
        List<Long> topicIds = em.createQuery("SELECT ft.id FROM ForumTopic ft WHERE ft.category.id = :val", Long.class)
                .setParameter("val", categoryId).getResultList();
        for (Long topicId : topicIds) {
            forumPostOrm.deleteAllPostsFromTopic(topicId);
            em.createStatement("DELETE FROM ForumTopicView v WHERE v.topicId = :id").setParameter("id", topicId).execute();
        }
        em.createStatement("DELETE FROM ForumTopic ft WHERE ft.category.id = :val").setParameter("val", categoryId).execute();
        return topicIds.size() + " Themen erfolgreich gelöscht";
    }
}

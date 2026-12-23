package orm.Forum;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.core.Response;

import model.Forum.ForumAnswer;
import model.Forum.ForumAnswerVote;
import model.Forum.ForumPost;
import model.User;
import tools.Time;
import tools.ForumImageStore;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import tools.Telemetry;

@ApplicationScoped
public class ForumAnswerOrm {
    /** Answer text for a locked post. */
    public static final String POST_LOCKED = "Dieser Beitrag ist gesperrt, es können keine Antworten mehr geschrieben werden.";

    @Inject
    EntityManager em;

    @Inject
    tools.ForumImageStore imageStore;

    @Inject
    ForumPostOrm forumPostOrm;

    /**
     * Paged answer list for one reader, oldest first. Only one filter is applied, in the order
     * answer, post, user, editor.
     */
    @WithSpan
    public ForumPage<ForumAnswer> findAnswers(Long answerId, Long postId, Long userId, Long editorId,
            List<String> visibleRoles, Integer page, Integer size) {
        String filter = "";
        Object value = null;
        if (answerId != null) { filter = " AND fa.id = :val"; value = answerId; }
        else if (postId != null) { filter = " AND p.id = :val"; value = postId; }
        else if (userId != null) { filter = " AND fa.creator.id = :val"; value = userId; }
        else if (editorId != null) { filter = " AND fa.editor.id = :val"; value = editorId; }
        String from = " FROM ForumAnswer fa LEFT JOIN fa.post p LEFT JOIN p.topic t LEFT JOIN t.category c";
        String where = " WHERE " + ForumPage.visibilityClause("c", visibleRoles) + filter;

        TypedQuery<ForumAnswer> query = em.createQuery(
                "SELECT fa" + from + " LEFT JOIN FETCH fa.creator" + where + " ORDER BY fa.creationDate ASC, fa.id ASC",
                ForumAnswer.class);
        TypedQuery<Long> count = em.createQuery("SELECT COUNT(fa)" + from + where, Long.class);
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

    /** Sets {@code myVote} on each answer for the given reader, with one query for the list. */
    @WithSpan
    public void attachMyVotes(List<ForumAnswer> answers, Long userId) {
        if (userId == null || answers.isEmpty()) return;
        List<Long> ids = answers.stream().map(ForumAnswer::getId).filter(java.util.Objects::nonNull).toList();
        if (ids.isEmpty()) return;
        java.util.Map<Long, String> votes = new java.util.HashMap<>();
        for (Object[] row : em.createQuery(
                "SELECT v.answer.id, v.voteType FROM ForumAnswerVote v WHERE v.user.id = :userId AND v.answer.id IN :ids",
                Object[].class).setParameter("userId", userId).setParameter("ids", ids).getResultList()) {
            votes.put((Long) row[0], (String) row[1]);
        }
        for (ForumAnswer answer : answers) answer.setMyVote(votes.get(answer.getId()));
    }

    /** Whether the answer exists and its category is visible to one of the given roles. */
    @WithSpan
    public boolean isVisible(Long answerId, List<String> visibleRoles) {
        if (answerId == null) return false;
        TypedQuery<Long> query = em.createQuery(
                "SELECT COUNT(fa) FROM ForumAnswer fa LEFT JOIN fa.post p LEFT JOIN p.topic t LEFT JOIN t.category c "
                        + "WHERE fa.id = :id AND " + ForumPage.visibilityClause("c", visibleRoles), Long.class)
                .setParameter("id", answerId);
        ForumPage.bindVisibility(query, visibleRoles);
        return query.getSingleResult() > 0;
    }

    /**
     * Where an answer is in its post's answer list (oldest first). With {@code answerId}: that
     * answer. Otherwise the first answer written after {@code since} (epoch ms), e.g. the first one
     * the reader has not seen yet.
     *
     * @return {@code index} (0-based) and {@code answerId}, or null if there is no such answer
     */
    @WithSpan
    public ObjectNode locate(Long postId, Long answerId, Long since) {
        ForumAnswer target;
        if (answerId != null) {
            target = em.find(ForumAnswer.class, answerId);
            if (target == null || target.getPost() == null || !target.getPost().getId().equals(postId)) return null;
        } else if (since != null) {
            List<ForumAnswer> found = em.createQuery(
                    "SELECT fa FROM ForumAnswer fa WHERE fa.post.id = :post AND fa.creationDate > :since "
                            + "ORDER BY fa.creationDate ASC, fa.id ASC", ForumAnswer.class)
                    .setParameter("post", postId).setParameter("since", since)
                    .setMaxResults(1).getResultList();
            if (found.isEmpty()) return null;
            target = found.getFirst();
        } else {
            return null;
        }
        long index = em.createQuery(
                "SELECT COUNT(fa) FROM ForumAnswer fa WHERE fa.post.id = :post AND (fa.creationDate < :created "
                        + "OR (fa.creationDate = :created AND fa.id < :id))", Long.class)
                .setParameter("post", postId)
                .setParameter("created", target.getCreationDate())
                .setParameter("id", target.getId())
                .getSingleResult();
        return JsonNodeFactory.instance.objectNode()
                .put("answerId", target.getId())
                .put("index", index);
    }

    /** Author ids of the post and of its earlier answers, without duplicates (deleted authors are skipped). */
    @WithSpan
    public List<Long> participantIds(Long postId) {
        List<Long> ids = new java.util.ArrayList<>(em.createQuery(
                "SELECT p.creator.id FROM ForumPost p WHERE p.id = :post AND p.creator IS NOT NULL", Long.class)
                .setParameter("post", postId).getResultList());
        for (Long id : em.createQuery(
                "SELECT DISTINCT a.creator.id FROM ForumAnswer a WHERE a.post.id = :post AND a.creator IS NOT NULL",
                Long.class).setParameter("post", postId).getResultList()) {
            if (!ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    /**
     * Creates an answer. The post's last activity moves to now, so other readers see it as
     * unread again; the author's own read marker moves along, so the post stays read for them.
     *
     * @return 201 with the new answer's id
     */
    @WithSpan
    public Response addAnswer(ForumAnswer forumAnswer, Long postId, Long userId){
        // Image work first, outside the transaction (see ForumPostOrm.addPost).
        ForumImageStore.PreparedContent prepared = imageStore.prepareDetached(forumAnswer.getContent(), userId);
        boolean created = false;
        try {
            Response response = addAnswerTransactional(forumAnswer, postId, userId, prepared);
            created = response.getStatus() == 201;
            return response;
        } finally {
            if (!created) imageStore.discard(prepared);
        }
    }

    @Transactional
    Response addAnswerTransactional(ForumAnswer forumAnswer, Long postId, Long userId,
            ForumImageStore.PreparedContent prepared){
        if (postId == null) return Response.status(400).entity("Es muss ein Post angegeben werden").build();
        // Lock the post before anything else is read: its answer count and last activity change
        // below. Without the lock, MariaDB >= 11.6 (innodb_snapshot_isolation) aborts those updates
        // with "Record has changed since last read" when a vote, view or answer got in between.
        ForumPost forumPost = em.find(ForumPost.class, postId, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if(forumPost == null) return Response.status(404).entity("Post nicht gefunden").build();
        User user = em.find(User.class, userId);
        if(user == null) return Response.status(401).entity("User nicht gefunden").build();

        if (!model.Users.Roles.hasRequiredRole(user.getRole(), forumPost.getTopic().getCategory().getVisibility())) {
            return Response.status(403).entity("Du hast keine Berechtigung, in dieser Kategorie eine Antwort zu erstellen.").build();
        }
        if (forumPost.isLocked() && !model.Users.Roles.isModerator(user.getRole())) {
            return Response.status(409).entity(POST_LOCKED).build();
        }

        // Sanitize content and attach the author's editor uploads to the parent post
        forumAnswer.setContent(imageStore.attachPrepared(prepared, forumPost.getId(), userId));

        long now = Time.currentTimeInMillis();
        forumAnswer.setCreationDate(now);
        forumAnswer.setEditDate(null);
        forumAnswer.setPost(forumPost);
        forumAnswer.setCreator(user);
        forumAnswer.setEditor(null);
        forumAnswer.setDislikes(0L);
        forumAnswer.setLikes(0L);
        try {
            em.persist(forumAnswer);
        } catch (Exception e) {
            Telemetry.error("Adding answer failed", e, "forum.post.id", postId, "user.id", userId);
            return Response.status(500).entity("Fehler beim erstellen der Antwort").build();
        }
        ForumCounters.adjust(em, "ForumPost", "answerCount", forumPost.getId(), 1);
        em.createStatement("UPDATE ForumPost p SET p.lastActivityAt = :now WHERE p.id = :id "
                + "AND (p.lastActivityAt IS NULL OR p.lastActivityAt < :now)")
                .setParameter("now", now).setParameter("id", forumPost.getId()).execute();
        forumPostOrm.markRead(forumPost.getId(), userId, now);

        return Response.status(201).entity(forumAnswer.getId()).build();
    }

    @WithSpan
    public Response updateAnswer(ForumAnswer forumAnswer, Long userId){
        ForumImageStore.PreparedContent prepared = forumAnswer.getContent() == null ? null
                : imageStore.prepareDetached(forumAnswer.getContent(), userId);
        boolean updated = false;
        try {
            Response response = updateAnswerTransactional(forumAnswer, userId, prepared);
            updated = response.getStatus() == 200;
            return response;
        } finally {
            if (!updated) imageStore.discard(prepared);
        }
    }

    @Transactional
    Response updateAnswerTransactional(ForumAnswer forumAnswer, Long userId, ForumImageStore.PreparedContent prepared){
        User user = em.find(User.class, userId);
        if(user == null) return Response.status(401).entity("User nicht gefunden").build();

        if (forumAnswer.getId() == null) return Response.status(400).entity("Es muss eine Antwort angegeben werden").build();
        ForumAnswer forumAnswerAusDB = em.find(ForumAnswer.class, forumAnswer.getId());
        if(forumAnswerAusDB == null || (forumAnswerAusDB.getPost() != null && !ForumPostOrm.isVisibleTo(forumAnswerAusDB.getPost(), user.getRole()))) return Response.status(404).entity("Antwort nicht in der DB gefunden").build();

        User creator = forumAnswerAusDB.getCreatorObj();
        if (creator == null && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur Moderatoren dürfen verwaiste Einträge bearbeiten").build();

        if (creator != null && !creator.getId().equals(userId) && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur der Ersteller oder Mods dürfen das").build();

        // Sanitize content and attach the editor's uploads to the parent post
        if (prepared != null) {
            Long postId = forumAnswerAusDB.getPost() != null ? forumAnswerAusDB.getPost().getId() : null;
            forumAnswerAusDB.setContent(imageStore.attachPrepared(prepared, postId, userId));
        }
        forumAnswerAusDB.setEditDate(Time.currentTimeInMillis());
        forumAnswerAusDB.setEditor(user);

        try{
            em.merge(forumAnswerAusDB);
        }catch(Exception e){
            Telemetry.error("Updating answer failed", e, "forum.answer.id", forumAnswer.getId(), "user.id", userId);
            return Response.status(500).entity("Fehler beim updaten der Antwort").build();
        }
        return Response.status(200).entity("Antwort erfolgreich aktualisert").build();

    }
    @Transactional
    @WithSpan
    public Response deleteAnswer(ForumAnswer forumAnswer, Long userId){
        User user = em.find(User.class, userId);
        if(user == null) return Response.status(401).entity("User nicht gefunden").build();

        if (forumAnswer.getId() == null) return Response.status(400).entity("Es muss eine Antwort angegeben werden").build();
        ForumAnswer forumAnswerAusDB = em.find(ForumAnswer.class, forumAnswer.getId());
        if(forumAnswerAusDB == null || (forumAnswerAusDB.getPost() != null && !ForumPostOrm.isVisibleTo(forumAnswerAusDB.getPost(), user.getRole()))) return Response.status(404).entity("Antwort nicht in der DB gefunden").build();

        User creator = forumAnswerAusDB.getCreatorObj();
        if (creator == null && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur Moderatoren dürfen verwaiste Einträge bearbeiten").build();

        if (creator != null && !creator.getId().equals(userId) && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur der Ersteller oder Mods dürfen das").build();

        try {
            // Votes go with the answer in the database (ON DELETE CASCADE); a bulk delete keeps
            // Hibernate from trying to cascade through entities it does not know.
            em.createStatement("DELETE FROM ForumAnswerVote v WHERE v.answer.id = :id")
                    .setParameter("id", forumAnswerAusDB.getId()).execute();
            em.remove(forumAnswerAusDB);
            em.flush();
            if (forumAnswerAusDB.getPost() != null) {
                ForumCounters.adjust(em, "ForumPost", "answerCount", forumAnswerAusDB.getPost().getId(), -1);
                resetLastActivity(em, List.of(forumAnswerAusDB.getPost().getId()));
            }
        } catch (Exception e) {
            Telemetry.error("Deleting answer failed", e, "forum.answer.id", forumAnswer.getId(), "user.id", userId);
            return Response.status(500).entity("Fehler beim Löschen der Antwort").build();
        }

        return Response.status(200).entity("Antwort erfolgreich gelöscht").build();
    }

    /** After answers were deleted: the last activity is the newest answer left, or the post itself. */
    public static void resetLastActivity(EntityManager em, List<Long> postIds) {
        em.createNativeStatement("UPDATE FORUM_POSTS SET last_activity_at = COALESCE("
                + "(SELECT MAX(a.creationDate) FROM FORUM_ANSWERS a WHERE a.post_id = FORUM_POSTS.id), creationDate) "
                + "WHERE id IN (:ids)").setParameter("ids", postIds).execute();
    }

    /**
     * Likes or dislikes an answer; one vote per user. Voting the same type again removes the vote,
     * the other type switches it. Same rules and response as votes on posts.
     */
    @Transactional
    @WithSpan
    public Response voteAnswer(Long answerId, String type, Long userId) {
        Telemetry.attrs("forum.answer.id", answerId, "forum.vote.type", type, "user.id", userId);
        String targetType = type == null ? "" : type.toUpperCase(java.util.Locale.ROOT);
        if (!"LIKE".equals(targetType) && !"DISLIKE".equals(targetType)) {
            return Response.status(400).entity("Unbekannter vote-Typ: " + type).build();
        }
        // Row lock: concurrent votes on one answer run one after the other.
        ForumAnswer answer = em.find(ForumAnswer.class, answerId, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (answer == null) return Response.status(404).entity("Antwort nicht gefunden").build();
        User user = em.find(User.class, userId);
        if (user == null) return Response.status(401).entity("Nutzer nicht gefunden").build();

        long likes = answer.getLikes() == null ? 0 : answer.getLikes();
        long dislikes = answer.getDislikes() == null ? 0 : answer.getDislikes();
        List<ForumAnswerVote> votes = em.createQuery(
                "SELECT v FROM ForumAnswerVote v WHERE v.user.id = :userId AND v.answer.id = :answerId",
                ForumAnswerVote.class)
                .setParameter("userId", userId).setParameter("answerId", answerId).getResultList();
        String myVote = targetType;
        if (votes.isEmpty()) {
            ForumAnswerVote vote = new ForumAnswerVote();
            vote.setUser(user);
            vote.setAnswer(answer);
            vote.setVoteType(targetType);
            em.persist(vote);
            if ("LIKE".equals(targetType)) likes++; else dislikes++;
        } else {
            ForumAnswerVote existing = votes.getFirst();
            if (existing.getVoteType().equals(targetType)) {
                em.remove(existing);
                myVote = null;
                if ("LIKE".equals(targetType)) likes = Math.max(0, likes - 1); else dislikes = Math.max(0, dislikes - 1);
            } else {
                existing.setVoteType(targetType);
                if ("LIKE".equals(targetType)) {
                    likes++;
                    dislikes = Math.max(0, dislikes - 1);
                } else {
                    dislikes++;
                    likes = Math.max(0, likes - 1);
                }
            }
        }
        answer.setLikes(likes);
        answer.setDislikes(dislikes);

        ObjectNode result = JsonNodeFactory.instance.objectNode()
                .put("likes", likes)
                .put("dislikes", dislikes);
        if (myVote != null) result.put("myVote", myVote);
        else result.putNull("myVote");
        return Response.ok(result).build();
    }
}

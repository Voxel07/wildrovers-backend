package orm;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.function.Function;
import model.Event;
import model.EventCalendarEntry;
import model.User;
import model.Forum.ForumPost;
import model.Users.Roles;
import orm.Forum.ForumPostOrm;
import io.quarkus.cache.CacheResult;
import io.quarkus.cache.CacheInvalidateAll;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import tools.Telemetry;
import tools.Time;

@ApplicationScoped
public class EventOrm {


    @Inject
    EntityManager em;

    @Inject
    ForumPostOrm forumPostOrm;

    /**
     * True once the event is over: the day it ends (or starts, without an end) lies before today
     * in the team's time zone. Members can no longer answer it themselves then; Vorstand and
     * Admin still correct the participants.
     */
    public boolean hasPassed(Event event) {
        java.time.LocalDateTime last = event.getEventEndDate() != null ? event.getEventEndDate() : event.getEventDate();
        return last != null && last.toLocalDate().isBefore(java.time.LocalDate.now(Time.ZONE));
    }

    /**
     * Single-event reads (detail, update, delete, attendance): loads creator, attendances and
     * their users in the same query (no select per event). Lists use {@link #loadEventList}.
     * No DISTINCT: Hibernate 6+ already returns each event once for a fetch join, while a SQL
     * DISTINCT made the database de-duplicate every wide event x attendance x user row (~6x slower).
     */
    private static final String WITH_ATTENDANCES =
            "SELECT e FROM Event e LEFT JOIN FETCH e.creator LEFT JOIN FETCH e.attendances a LEFT JOIN FETCH a.user";

    /** One event of a list: only the columns the summaries show. Attendance is counted separately. */
    public record EventRow(Long id, String title, String description, LocalDateTime eventDate,
            LocalDateTime eventEndDate, String location, String forumPostUrl, Long forumPostId, String creatorName,
            boolean reusesForumPost) {}

    /** @param condition JPQL condition on {@code e} starting with " WHERE" */
    private List<EventRow> loadEventList(String condition, Map<String, Object> params) {
        TypedQuery<Object[]> query = em.createQuery(
                "SELECT e.id, e.title, e.description, e.eventDate, e.eventEndDate, e.location, "
                        + "e.forumPostUrl, e.forumPostId, c.userName, e.reusesForumPost "
                        + "FROM Event e LEFT JOIN e.creator c" + condition + " ORDER BY e.eventDate ASC, e.id ASC",
                Object[].class);
        params.forEach(query::setParameter);
        return query.getResultList().stream()
                .map(row -> new EventRow((Long) row[0], (String) row[1], (String) row[2], (LocalDateTime) row[3],
                        (LocalDateTime) row[4], (String) row[5], (String) row[6], (Long) row[7], (String) row[8],
                        (Boolean) row[9]))
                .toList();
    }

    /** Events starting in [from, to). */
    @WithSpan
    public List<EventRow> getEventsBetween(LocalDateTime from, LocalDateTime to) {
        Telemetry.attrs("event.range.from", from, "event.range.to", to);
        return loadEventList(" WHERE e.eventDate >= :from AND e.eventDate < :to", Map.of("from", from, "to", to));
    }

    /** Years that have at least one event, ascending. */
    @CacheResult(cacheName = "event-years")
    @WithSpan
    public List<Integer> getEventYears() {
        return em.createQuery("SELECT DISTINCT EXTRACT(YEAR FROM e.eventDate) FROM Event e WHERE e.eventDate IS NOT NULL",
                        Integer.class)
                .getResultList()
                .stream()
                .sorted()
                .toList();
    }

    @WithSpan
    public List<EventRow> upcomingEvents(int limit) {
        List<Long> ids = upcomingIds(limit);
        return ids.isEmpty() ? List.of() : loadEventList(" WHERE e.id IN :ids", Map.of("ids", ids));
    }

    private List<Long> upcomingIds(int limit) {
        Telemetry.attr("event.limit", limit);
        // Same rule as hasPassed: today's and running events stay until the day they end is over.
        LocalDateTime today = java.time.LocalDate.now(Time.ZONE).atStartOfDay();
        // Limit on ids first: a row limit on a collection fetch would page in memory.
        return em.createQuery("SELECT e.id FROM Event e WHERE COALESCE(e.eventEndDate, e.eventDate) >= :today ORDER BY e.eventDate ASC, e.id ASC", Long.class)
                .setParameter("today", today)
                .setMaxResults(limit)
                .getResultList();
    }

    public Map<Long, Map<String, Long>> attendanceCounts(List<Long> eventIds) {
        Map<Long, Map<String, Long>> counts = new HashMap<>();
        for (Object[] row : em.createQuery(
                "SELECT a.event.id, a.status, COUNT(a) FROM EventAttendance a "
                        + "WHERE a.event.id IN :ids AND a.status IN ('YES', 'NO', 'MAYBE') GROUP BY a.event.id, a.status",
                Object[].class).setParameter("ids", eventIds).getResultList()) {
            counts.computeIfAbsent((Long) row[0], _ -> new HashMap<>()).put((String) row[1], (Long) row[2]);
        }
        return counts;
    }

    public Map<Long, String> attendanceForViewer(List<Long> eventIds, Long viewerId) {
        Map<Long, String> statuses = new HashMap<>();
        for (Object[] row : em.createQuery(
                "SELECT a.event.id, a.status FROM EventAttendance a WHERE a.event.id IN :ids AND a.user.id = :user "
                        + "ORDER BY a.id", Object[].class)
                .setParameter("ids", eventIds).setParameter("user", viewerId).getResultList()) {
            statuses.putIfAbsent((Long) row[0], (String) row[1]);
        }
        return statuses;
    }

    /**
     * Forgets an event this request read before another transaction changed it. Reads outside a
     * transaction share the request's session, which returns the instance it holds with the old values.
     */
    public void detach(Event event) {
        em.detach(event);
    }

    @WithSpan
    public Event getEventById(Long id) {
        Telemetry.attr("event.id", id);
        TypedQuery<Event> query = em.createQuery(WITH_ATTENDANCES + " WHERE e.id = :id", Event.class);
        query.setParameter("id", id);
        List<Event> results = query.getResultList();
        return results.isEmpty() ? null : results.getFirst();
    }

    /**
     * Creates an event and its announcement in one transaction. When created from an option,
     * the event uses the poll's discussion and the option links back to the event.
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "event-years")
    @WithSpan
    public Event addEvent(Event event, Long userId, ForumPost post, Long topicId, String frontendUrl,
                          Long pollOptionId) {
        Telemetry.attrs("user.id", userId, "forum.topic.id", topicId, "poll.option.id", pollOptionId);
        User user = em.find(User.class, userId);
        if (user == null) {
            Telemetry.warn("User not found", "user.id", userId);
            throw new IllegalArgumentException("Benutzer nicht gefunden.");
        }
        model.Forum.Polls.PollOptions pollOption = pollOptionId != null ? lockLinkableOption(pollOptionId, user) : null;
        Long postId;
        if (pollOption != null) {
            postId = pollOption.getPoll().getPost().getId();
            event.setReusesForumPost(true);
        } else {
            Response postResponse = forumPostOrm.addPost(post, topicId, userId, true);
            if (postResponse.getStatus() != 201 || !(postResponse.getEntity() instanceof Long createdPostId)) {
                Telemetry.warn("Event not created", "event.title", event.getTitle(), "forum.topic.id", topicId,
                        "http.response.status_code", postResponse.getStatus());
                if (postResponse.getStatus() == 404) {
                    throw error(500, "Das Forum-Thema für Events (app.events.forum-topic-id=" + topicId
                            + ") existiert nicht.");
                }
                throw error(postResponse.getStatus(),
                        "Der Forenbeitrag zum Event konnte nicht erstellt werden: " + postResponse.getEntity());
            }
            postId = createdPostId;
        }
        event.setForumPostId(postId);
        event.setForumPostUrl(frontendUrl + "/Forum/Post/" + postId);
        event.setCreator(user);
        event.setCalendarSyncRequested(System.currentTimeMillis());
        em.persist(event);
        if (pollOption != null) {
            pollOption.setEventId(event.getId());
        }
        return event;
    }

    /**
     * Loads and row-locks a poll option that the user may turn into an event. The lock makes a
     * second, parallel request wait and then see the link of the first one.
     */
    private model.Forum.Polls.PollOptions lockLinkableOption(Long pollOptionId, User user) {
        model.Forum.Polls.PollOptions option = em.find(model.Forum.Polls.PollOptions.class, pollOptionId,
                jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        ForumPost pollPost = option != null && option.getPoll() != null ? option.getPoll().getPost() : null;
        if (pollPost == null) {
            throw error(404, "Umfrage-Option nicht gefunden");
        }
        String visibility = pollPost.getTopic() != null && pollPost.getTopic().getCategory() != null
                ? pollPost.getTopic().getCategory().getVisibility() : null;
        if (visibility == null || visibility.isBlank()) {
            visibility = model.Users.Roles.VSISITOR;
        }
        if (!model.Users.Roles.hasRequiredRole(user.getRole(), visibility)) {
            // Hidden posts look missing, as on all other forum reads.
            throw error(404, "Umfrage-Option nicht gefunden");
        }
        boolean isPostCreator = pollPost.getCreatorObj() != null && pollPost.getCreatorObj().getId().equals(user.getId());
        if (!isPostCreator && !model.Users.Roles.isModerator(user.getRole())) {
            throw error(403,
                    "Nur der Ersteller der Umfrage oder ein Moderator darf daraus ein Event erstellen.");
        }
        if (option.getEventId() != null) {
            throw error(409, "Aus dieser Option wurde bereits ein Event erstellt.");
        }
        return option;
    }

    private static WebApplicationException error(int status, String message) {
        return new WebApplicationException(Response.status(status).entity(message).build());
    }

    /**
     * Applies already sanitised changes to an event and its discussion post in one transaction
     * and marks the calendar entry for re-sync.
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "event-years")
    @WithSpan
    public Event updateEvent(Long eventId, Event changes, String postTitle, String postContent, Long editorId) {
        Telemetry.attrs("event.id", eventId, "user.id", editorId);
        Event event = em.find(Event.class, eventId, LockModeType.PESSIMISTIC_WRITE);
        if (event == null) return null;
        event.setTitle(changes.getTitle());
        event.setLocation(changes.getLocation());
        event.setEventDate(changes.getEventDate());
        event.setEventEndDate(changes.getEventEndDate());
        event.setDescription(changes.getDescription());
        Long previousRequest = event.getCalendarSyncRequested();
        long now = System.currentTimeMillis();
        event.setCalendarSyncRequested(previousRequest == null ? now : Math.max(now, previousRequest + 1));
        if (event.getForumPostId() != null && !event.isReusesForumPost()) {
            forumPostOrm.updateGeneratedPost(event.getForumPostId(), postTitle, postContent, editorId);
        }
        em.flush();
        return event;
    }

    /**
     * Deletes the event and its announcement, and records any pending calendar deletion.
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "event-years")
    @WithSpan
    public void deleteEvent(Long eventId) {
        Telemetry.attr("event.id", eventId);
        Event event = em.find(Event.class, eventId, LockModeType.PESSIMISTIC_WRITE);
        if (event == null) return;
        EventCalendarEntry calendarEntry = em.find(EventCalendarEntry.class, eventId);
        if (calendarEntry != null) {
            calendarEntry.markDeleted();
        }
        Long postId = event.getForumPostId();
        // The poll option may become an event again.
        em.createStatement("UPDATE PollOptions o SET o.eventId = NULL WHERE o.eventId = :id")
                .setParameter("id", eventId).execute();
        em.remove(event);
        em.flush();
        if (postId != null && !event.isReusesForumPost()) {
            forumPostOrm.deletePostById(postId);
        }
    }

    @WithSpan
    public List<Event> getEventsByForumPostId(Long postId, String viewerRole) {
        Telemetry.attr("forum.post.id", postId);
        // Keep the visibility rules of the post for the lookup and support several events per discussion.
        List<Event> events = em.createQuery(WITH_ATTENDANCES
                        + " WHERE e.forumPostId = :postId ORDER BY e.eventDate, e.id", Event.class)
                .setParameter("postId", postId).getResultList();
        return events.isEmpty() || visibleForumPosts(List.of(postId), viewerRole).isEmpty() ? List.of() : events;
    }

    public java.util.Set<Long> visibleForumPosts(java.util.Collection<Long> postIds, String viewerRole) {
        if (postIds.isEmpty()) return java.util.Set.of();
        java.util.Set<Long> visible = new java.util.HashSet<>();
        for (Object[] row : em.createQuery("SELECT p.id, c.visibility FROM ForumPost p"
                + " LEFT JOIN p.topic t LEFT JOIN t.category c WHERE p.id IN :ids", Object[].class)
                .setParameter("ids", postIds).getResultList()) {
            String visibility = (String) row[1];
            if (Roles.hasRequiredRole(viewerRole, visibility == null || visibility.isBlank() ? Roles.VSISITOR : visibility)) {
                visible.add((Long) row[0]);
            }
        }
        return visible;
    }

    /** Pending edits and future events that have yet to be linked to the custom calendar. */
    @WithSpan
    public List<Long> getPendingCalendarSyncIds(long requestedBefore) {
        return em.createQuery("SELECT e.id FROM Event e WHERE e.calendarSyncRequested < :before "
                        + "OR (e.calendarSyncRequested IS NULL AND COALESCE(e.eventEndDate, e.eventDate) >= :now "
                        + "AND NOT EXISTS (SELECT c.eventId FROM EventCalendarEntry c WHERE c.eventId = e.id)) "
                        + "ORDER BY e.id", Long.class)
                .setParameter("before", requestedBefore)
                .setParameter("now", LocalDateTime.now(Time.ZONE))
                .getResultList();
    }

    /** Saves the exact create request before any network call, so it can be replayed after a failure. */
    @Transactional
    public CalendarSyncWork stageCalendarSync(Long eventId, String calendarId, Function<Event, String> payloadFor) {
        Event event = em.find(Event.class, eventId, LockModeType.PESSIMISTIC_WRITE);
        if (event == null) return null;
        EventCalendarEntry entry = em.find(EventCalendarEntry.class, eventId);
        if (entry != null && (entry.isDeleted() || event.getCalendarSyncRequested() == null)) {
            return null;
        }
        String payload = payloadFor.apply(event);
        if (entry == null) {
            if (event.getCalendarSyncRequested() == null) {
                event.setCalendarSyncRequested(System.currentTimeMillis());
            }
            entry = new EventCalendarEntry(eventId, calendarId, payload);
            em.persist(entry);
        }
        return new CalendarSyncWork(entry, payload, event.getCalendarSyncRequested());
    }

    public record CalendarSyncWork(EventCalendarEntry entry, String payload, Long requested) {}

    @Transactional
    public void markCalendarSynced(CalendarSyncWork work, String calendarId) {
        Long eventId = work.entry().getEventId();
        Event event = em.find(Event.class, eventId, LockModeType.PESSIMISTIC_WRITE);
        EventCalendarEntry entry = em.find(EventCalendarEntry.class, eventId, LockModeType.PESSIMISTIC_WRITE);
        if (entry == null || !entry.getRequestKey().equals(work.entry().getRequestKey())) return;
        entry.link(calendarId);
        if (event != null && Objects.equals(work.requested(), event.getCalendarSyncRequested())) {
            event.setCalendarSyncRequested(null);
        }
    }

    @Transactional
    public EventCalendarEntry findCalendarDeletion(Long eventId) {
        EventCalendarEntry entry = em.find(EventCalendarEntry.class, eventId);
        return entry != null && entry.isDeleted() ? entry : null;
    }

    public List<Long> getPendingCalendarDeletionIds() {
        return em.createQuery("SELECT c.eventId FROM EventCalendarEntry c WHERE c.deleted = true ORDER BY c.eventId",
                Long.class).getResultList();
    }

    @Transactional
    public void clearCalendarEntry(EventCalendarEntry entry, boolean deleted) {
        em.createStatement("DELETE FROM EventCalendarEntry c WHERE c.eventId = :id AND c.requestKey = :key "
                        + "AND c.deleted = :deleted")
                .setParameter("id", entry.getEventId())
                .setParameter("key", entry.getRequestKey())
                .setParameter("deleted", deleted)
                .execute();
    }

    /**
     * Creates or changes the member's answer to an event.
     *
     * @return the event with its attendances, or null when the event or member does not exist
     */
    @Transactional
    @WithSpan
    public Event saveAttendance(Long eventId, Long userId, String status) {
        Telemetry.attrs("event.id", eventId, "user.id", userId, "event.attendance.status", status);

        // Row lock: answers to one event are saved one after the other, so a double click changes the
        // first answer instead of adding a second one (unique event + user).
        Event event = em.find(Event.class, eventId, LockModeType.PESSIMISTIC_WRITE);
        if (event == null) {
            return null;
        }
        User user = em.find(User.class, userId);
        if (user == null) {
            return null;
        }

        jakarta.persistence.TypedQuery<model.EventAttendance> query = em.createQuery(
                "SELECT a FROM EventAttendance a WHERE a.user.id = :userId AND a.event.id = :eventId",
                model.EventAttendance.class);
        query.setParameter("userId", userId);
        query.setParameter("eventId", eventId);

        java.util.List<model.EventAttendance> list = query.getResultList();
        if (list.isEmpty()) {
            model.EventAttendance attendance = new model.EventAttendance();
            attendance.setUser(user);
            attendance.setEvent(event);
            attendance.setStatus(status);
            em.persist(attendance);
        } else {
            list.getFirst().setStatus(status);
        }

        em.flush();
        // Attendance may have been loaded earlier in this request.
        em.refresh(event);
        // The response shows the creator's name; this session closes with the transaction.
        org.hibernate.Hibernate.initialize(event.getCreator());
        return event;
    }
}

package resources;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.validation.Valid;

import model.Event;
import model.User;
import model.Users.Roles;
import orm.EventOrm;
import orm.PackingOrm;
import orm.UserOrm;
import tools.HtmlSanitizer;
import model.Forum.ForumPost;
import model.EventAttendance;
import tools.AuditLogger;
import tools.NotificationService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.List;
import java.util.Map;
import java.util.Set;
import model.Packing.PackingProgress;
import tools.Telemetry;

@Path("/event")
@RequestScoped
public class EventResource {

    private static final DateTimeFormatter EVENT_FORUM_TITLE_DATE_FORMAT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm 'Uhr'");

    @Inject
    EventOrm eventOrm;

    @Inject
    PackingOrm packingOrm;

    @Inject
    UserOrm userOrm;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    @Inject
    HtmlSanitizer htmlSanitizer;

    @Inject
    NotificationService notificationService;

    @Inject
    @ConfigProperty(name = "app.frontend-url", defaultValue = "http://localhost:5173")
    String frontendUrl;

    @Inject
    tools.EventCalendarSync calendarSync;

    /** Forum topic that receives the discussion post of each new event. */
    @Inject
    @ConfigProperty(name = "app.events.forum-topic-id", defaultValue = "1")
    Long eventTopicId;

    /**
     * Without parameters all events are returned. {@code year} or an ISO date range
     * ({@code from} inclusive, {@code to} exclusive) limit the list.
     */
    @GET
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response getAllEvents(@QueryParam("year") Integer year,
                                 @QueryParam("from") String from,
                                 @QueryParam("to") String to,
                                 @QueryParam("summary") boolean summary) {
        List<Event> list;
        try {
            if (year != null) {
                if (year < 1900 || year > 9999) return Response.status(400).entity("Ungültiges Jahr").build();
                LocalDateTime start = LocalDate.of(year, 1, 1).atStartOfDay();
                list = eventOrm.getEventsBetween(start, start.plusYears(1), !summary);
            } else if (from != null || to != null) {
                LocalDateTime start = from != null ? LocalDate.parse(from).atStartOfDay() : LocalDateTime.of(1900, 1, 1, 0, 0);
                LocalDateTime end = to != null ? LocalDate.parse(to).atStartOfDay() : LocalDateTime.of(9999, 1, 1, 0, 0);
                list = eventOrm.getEventsBetween(start, end, !summary);
            } else {
                list = eventOrm.getAllEvents(!summary);
            }
        } catch (java.time.format.DateTimeParseException _) {
            return Response.status(400).entity("Datum muss im Format JJJJ-MM-TT angegeben werden").build();
        }
        return privateResponse(summary ? summariesForReader(list) : forReader(list));
    }

    @GET
    @Path("/years")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public List<Integer> getEventYears() {
        return eventOrm.getEventYears();
    }

    @GET
    @Path("/upcoming")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response getUpcomingEvents(@QueryParam("summary") boolean summary) {
        List<Event> list = eventOrm.getUpcomingEvents(3, !summary);
        return privateResponse(summary ? summariesForReader(list) : forReader(list));
    }

    @GET
    @Path("/{id}")
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response getEventDetails(@PathParam("id") Long id) {
        Event event = eventOrm.getEventById(id);
        if (event == null) return Response.status(404).entity("Event nicht gefunden").build();
        return privateResponse(forReader(event));
    }

    /**
     * Not transactional on purpose: the event and its forum post are written in one database
     * transaction, the calendar call happens after the commit (see EventCalendarSync).
     *
     * @param pollOptionId optional poll option the event is created from; it is linked to the
     *                     event (creator of the poll's post or moderators only, once per option)
     */
    @POST
    @RolesAllowed({ "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response addEvent(@Valid Event input, @QueryParam("pollOption") Long pollOptionId) {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "CREATE", "Event",
                input.getTitle(), pollOptionId != null ? "pollOption=" + pollOptionId : null);

        // Only user-editable fields; ids, links and sync state are never taken from the client.
        Event event = new Event();
        String error = applyUserFields(event, input);
        if (error != null) {
            return Response.status(400).entity(error).build();
        }

        ForumPost post = new ForumPost();
        post.setTitle(formatEventTitleForPost(event));
        post.setContent(formatEventPostContent(event));

        Event created;
        try {
            created = eventOrm.addEvent(event, user.getId(), post, eventTopicId, frontendUrl, pollOptionId);
        } catch (EventOrm.PollOptionLinkException e) {
            return Response.status(e.status).entity(e.getMessage()).build();
        } catch (EventOrm.ForumPostFailedException e) {
            Telemetry.warn("Event not created", e, "event.title", event.getTitle(), "forum.topic.id", eventTopicId, "http.response.status_code", e.status);
            boolean topicMissing = e.status == 404;
            String message = topicMissing
                    ? "Das Forum-Thema für Events (app.events.forum-topic-id=" + eventTopicId + ") existiert nicht."
                    : e.getMessage();
            return Response.status(topicMissing ? 500 : e.status).entity(message).build();
        } catch (Exception e) {
            Telemetry.error("Creating event failed", e);
            return Response.status(500).entity("Fehler beim Erstellen des Events").build();
        }

        calendarSync.enqueueSync(created.getId());
        Event stored = eventOrm.getEventById(created.getId());
        notificationService.recordEvent(stored, "CREATED", user.getId(), frontendUrl);
        return Response.status(201).entity(forReader(stored)).build();
    }

    /**
     * Copies the sanitised, user-editable fields and validates them.
     *
     * @return an error message for the client, or null if the input is valid
     */
    private String applyUserFields(Event target, Event input) {
        target.setTitle(tools.HtmlSanitizer.plainText(input.getTitle()));
        target.setLocation(htmlSanitizer.sanitizeTitle(input.getLocation()));
        target.setEventDate(input.getEventDate());
        target.setEventEndDate(input.getEventEndDate());
        // Plain text like the title: the pages show it as text, only the forum post escapes it.
        target.setDescription(tools.HtmlSanitizer.plainText(input.getDescription()));

        if (target.getTitle() == null || target.getTitle().isBlank() || target.getLocation() == null
                || target.getLocation().isBlank() || target.getEventDate() == null) {
            return "Alle Felder müssen ausgefüllt sein.";
        }
        if (target.getEventEndDate() != null && target.getEventEndDate().isBefore(target.getEventDate())) {
            return "Das Ende darf nicht vor dem Beginn liegen.";
        }
        if (target.getDescription() != null && target.getDescription().length() > Event.DESCRIPTION_MAX_LENGTH) {
            return "Die Beschreibung ist zu lang (max. " + Event.DESCRIPTION_MAX_LENGTH + " Zeichen).";
        }
        return null;
    }

    static String formatEventTitleForPost(Event event) {
        String title = "Event: " + event.getTitle();
        if (event.getEventDate() == null) {
            return title;
        }
        return title + " (" + event.getEventDate().format(EVENT_FORUM_TITLE_DATE_FORMAT) + ")";
    }

    static String formatEventPostContent(Event event) {
        return "<p><strong>Termin:</strong> " + formatEventDateForPost(event.getEventDate(), event.getEventEndDate()) + "</p>"
                // Location and description are plain text.
                + "<p><strong>Ort:</strong> " + tools.HtmlSanitizer.escapeText(event.getLocation()) + "</p>"
                + "<hr/>"
                + "<p>" + tools.HtmlSanitizer.escapeText(event.getDescription()).replaceAll("\\R", "<br>") + "</p>";
    }

    private static String formatEventDateForPost(java.time.LocalDateTime dateTime, java.time.LocalDateTime endDateTime) {
        if (dateTime == null)
            return "";
        String startStr = dateTime.format(DateTimeFormatter.ofPattern("dd.MM.yyyy 'um' HH:mm 'Uhr'"));
        if (endDateTime != null) {
            if (dateTime.toLocalDate().equals(endDateTime.toLocalDate())) {
                return startStr + " bis " + endDateTime.format(DateTimeFormatter.ofPattern("HH:mm 'Uhr'"));
            } else {
                return startStr + " bis " + endDateTime.format(DateTimeFormatter.ofPattern("dd.MM.yyyy 'um' HH:mm 'Uhr'"));
            }
        }
        return startStr;
    }

    /** Not transactional: see {@link #addEvent}. The forum post is updated with the event. */
    @PUT
    @RolesAllowed({ "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateEvent(@Valid Event event) {
        Telemetry.attr("event.id", event.getId());
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", "Event",
                event.getId());

        Event existing = event.getId() != null ? eventOrm.getEventById(event.getId()) : null;
        if (existing == null) {
            return Response.status(404).entity("Event nicht gefunden").build();
        }

        // Authorization check: creator or moderator
        boolean isCreator = existing.getCreator() != null && existing.getCreator().getId().equals(user.getId());
        if (!isCreator && !model.Users.Roles.isModerator(user.getRole())) {
            return Response.status(403).entity("Nur der Ersteller oder ein Moderator darf dieses Event bearbeiten.")
                    .build();
        }

        Event changes = new Event();
        String error = applyUserFields(changes, event);
        if (error != null) {
            return Response.status(400).entity(error).build();
        }

        Event updated;
        try {
            updated = eventOrm.updateEvent(existing.getId(), changes, formatEventTitleForPost(changes),
                    formatEventPostContent(changes), user.getId());
        } catch (Exception e) {
            Telemetry.error("Updating event failed", e, "event.id", event.getId());
            return Response.status(500).entity("Fehler beim Aktualisieren des Events").build();
        }
        if (updated == null) {
            return Response.status(404).entity("Event nicht gefunden").build();
        }

        calendarSync.enqueueSync(updated.getId());
        notificationService.recordEvent(updated, "UPDATED", user.getId(), frontendUrl);
        eventOrm.detach(existing);
        return Response.ok(forReader(eventOrm.getEventById(updated.getId()))).build();
    }

    /** Deletes the event and any generated announcement; the calendar entry is removed after the commit. */
    @DELETE
    @Path("/{id}")
    @RolesAllowed({ "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteEvent(@PathParam("id") Long id) {
        Telemetry.attr("event.id", id);
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "DELETE", "Event", id);

        Event existing = eventOrm.getEventById(id);
        if (existing == null) {
            return Response.status(404).entity("Event nicht gefunden").build();
        }

        // Authorization check: creator or moderator
        boolean isCreator = existing.getCreator() != null && existing.getCreator().getId().equals(user.getId());
        if (!isCreator && !model.Users.Roles.isModerator(user.getRole())) {
            return Response.status(403).entity("Nur der Ersteller oder ein Moderator darf dieses Event löschen.")
                    .build();
        }

        try {
            eventOrm.deleteEvent(id);
        } catch (Exception e) {
            Telemetry.error("Deleting event failed", e, "event.id", id);
            return Response.status(500).entity("Fehler beim Löschen des Events").build();
        }
        calendarSync.enqueueDelete(id);
        notificationService.recordEvent(existing, "DELETED", user.getId(), frontendUrl);
        return Response.ok().entity("Event gelöscht").build();
    }

    /** Visitors may RSVP as guests; only team members appear in the non-respondent list. */
    @POST
    @Path("/{id}/attendance")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response setAttendance(@PathParam("id") Long eventId, EventAttendance attendanceInput) {
        Telemetry.attr("event.id", eventId);
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        if (attendanceInput == null || attendanceInput.getStatus() == null) {
            return Response.status(400).entity("Ungültiger Status").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "ATTEND", "Event",
                eventId, "status=" + attendanceInput.getStatus());

        Event event = eventOrm.getEventById(eventId);
        if (event == null) {
            return Response.status(404).entity("Event nicht gefunden").build();
        }
        if (eventOrm.hasPassed(event)) {
            return Response.status(409)
                    .entity("Das Event ist vorbei. Teilnahmen können nur noch Vorstand und Admins über „Teilnehmer“ ändern.")
                    .build();
        }

        String status = attendanceInput.getStatus().toUpperCase();
        if (!"YES".equals(status) && !"NO".equals(status) && !"MAYBE".equals(status)) {
            return Response.status(400).entity("Ungültiger Status").build();
        }

        // Delegates to EventOrm which handles DB persistence AND cache invalidation
        Event updatedEvent = eventOrm.saveAttendance(eventId, user.getId(), status);
        if (updatedEvent == null) {
            return Response.status(500).entity("Fehler beim Speichern der Teilnahme").build();
        }

        notificationService.acknowledgeEvent(user.getId(), eventId);

        return Response.ok(forReader(updatedEvent)).build();
    }

    @POST
    @Path("/{id}/attendance/{userId}")
    @RolesAllowed({ "Vorstand", "Admin" })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response setAttendanceForUser(@PathParam("id") Long eventId, @PathParam("userId") Long userId,
            EventAttendance attendanceInput) {
        Telemetry.attrs("event.id", eventId, "event.attendance.user.id", userId);
        User actor = userPrincipalResolver.resolveUser();
        if (actor == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }

        User target = userOrm.findById(userId);
        if (target == null) {
            return Response.status(404).entity("Benutzer nicht gefunden").build();
        }
        if (!model.Users.Roles.hasRequiredRole(target.getRole(), model.Users.Roles.FRESHMAN)) {
            return Response.status(400).entity("Nur Teammitglieder können als Teilnehmer eingetragen werden.").build();
        }

        String status = attendanceInput == null || attendanceInput.getStatus() == null
                ? null : attendanceInput.getStatus().toUpperCase(java.util.Locale.ROOT);
        if (!"YES".equals(status) && !"NO".equals(status) && !"MAYBE".equals(status)) {
            return Response.status(400).entity("Ungültiger Status").build();
        }

        AuditLogger.crud(actor.getUserName(), actor.getId(), "ATTEND", "Event", eventId,
                "status=" + status + " user=" + target.getUserName());

        Event updatedEvent = eventOrm.saveAttendance(eventId, userId, status);
        if (updatedEvent == null) {
            return Response.status(404).entity("Event nicht gefunden").build();
        }

        return Response.ok(forReader(updatedEvent)).build();
    }

    @GET
    @Path("/by-post/{postId}")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response getEventByPost(@PathParam("postId") Long postId) {
        List<Event> events = eventsForPost(postId);
        if (events.isEmpty()) {
            // Most forum posts are not event announcements, so this is optional.
            return Response.noContent().build();
        }
        return privateResponse(forReader(events.getFirst()));
    }

    @GET
    @Path("/for-post/{postId}")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response getEventsByPost(@PathParam("postId") Long postId) {
        return privateResponse(forReader(eventsForPost(postId)));
    }

    private static Response privateResponse(Object body) {
        return Response.ok(body).header("Cache-Control", "private, no-store").build();
    }

    private List<Event> eventsForPost(Long postId) {
        User viewer = userPrincipalResolver.resolveUser();
        return eventOrm.getEventsByForumPostId(postId, viewer == null ? Roles.VSISITOR : viewer.getRole());
    }

    @io.quarkus.runtime.annotations.RegisterForReflection
    public record EventSummary(Long id, String title, String description, LocalDateTime eventDate,
            LocalDateTime eventEndDate, String location, String creatorName, Long forumPostId,
            String forumPostUrl, boolean reusesForumPost, Map<String, Long> attendanceCounts,
            String myAttendanceStatus, PackingProgress packingProgress) {}

    private List<EventSummary> summariesForReader(List<Event> events) {
        if (events.isEmpty()) return List.of();
        User viewer = userPrincipalResolver.resolveUser();
        String role = viewer == null ? Roles.VSISITOR : viewer.getRole();
        List<Long> ids = events.stream().map(Event::getId).toList();
        var counts = eventOrm.attendanceCounts(ids);
        Map<Long, String> statuses = viewer == null ? Map.of() : eventOrm.attendanceForViewer(ids, viewer.getId());
        Map<Long, PackingProgress> progress = Roles.hasRequiredRole(role, Roles.FRESHMAN)
                ? packingOrm.progress(ids) : Map.of();
        var visiblePosts = visibleReusedPosts(events, role);
        return events.stream().map(event -> {
            boolean showPost = showForumPost(event, visiblePosts);
            return new EventSummary(event.getId(), event.getTitle(), event.getDescription(), event.getEventDate(),
                    event.getEventEndDate(), event.getLocation(), event.getCreatorName(),
                    showPost ? event.getForumPostId() : null, showPost ? event.getForumPostUrl() : null,
                    event.isReusesForumPost(), counts.getOrDefault(event.getId(), Map.of()),
                    statuses.get(event.getId()), progress.get(event.getId()));
        }).toList();
    }

    private Set<Long> visibleReusedPosts(List<Event> events, String viewerRole) {
        return eventOrm.visibleForumPosts(events.stream().filter(Event::isReusesForumPost)
                .map(Event::getForumPostId).filter(java.util.Objects::nonNull).distinct().toList(), viewerRole);
    }

    private static boolean showForumPost(Event event, Set<Long> visibleReusedPosts) {
        return !event.isReusesForumPost()
                || (event.getForumPostId() != null && visibleReusedPosts.contains(event.getForumPostId()));
    }

    /**
     * Returns per-request copies of the given events with the non-respondent list for the current
     * reader. Events come from shared caches, so they must never be modified here.
     */
    private List<Event> forReader(List<Event> events) {
        if (events == null || events.isEmpty()) {
            return events;
        }
        User currentUser = userPrincipalResolver.resolveUser();
        String viewerRole = currentUser == null ? Roles.VSISITOR : currentUser.getRole();
        boolean isTeam = Roles.hasRequiredRole(viewerRole, Roles.FRESHMAN);
        List<User> team = isTeam ? userOrm.getTeamMembers() : null;
        var progress = isTeam ? packingOrm.progress(events.stream().map(Event::getId).toList())
                : java.util.Map.<Long, model.Packing.PackingProgress>of();
        var visiblePosts = visibleReusedPosts(events, viewerRole);

        List<Event> result = new java.util.ArrayList<>(events.size());
        for (Event e : events) {
            List<String> nonResps = new java.util.ArrayList<>();
            if (team != null) {
                java.util.Set<String> respondedUsernames = new java.util.HashSet<>();
                if (e.getAttendances() != null) {
                    for (EventAttendance att : e.getAttendances()) {
                        if (att.getUser() != null) {
                            respondedUsernames.add(att.getUser().getUserName());
                        }
                    }
                }
                for (User u : team) {
                    if (!respondedUsernames.contains(u.getUserName())) {
                        nonResps.add(u.getUserName());
                    }
                }
            }
            Event copy = e.copyWithNonRespondents(nonResps);
            copy.setPackingProgress(progress.get(e.getId()));
            copy.setMyAttendanceStatus(statusOf(e, currentUser));
            if (!showForumPost(e, visiblePosts)) {
                copy.setForumPostId(null);
                copy.setForumPostUrl(null);
            }
            result.add(copy);
        }
        return result;
    }

    /** The reader's own answer. Visitors need it: names in the answer list are hidden from them. */
    private static String statusOf(Event event, User reader) {
        if (reader == null || event.getAttendances() == null) return null;
        return event.getAttendances().stream()
                .filter(a -> a.getUser() != null && reader.getId().equals(a.getUser().getId()))
                .map(EventAttendance::getStatus).findFirst().orElse(null);
    }

    private Event forReader(Event event) {
        return event == null ? null : forReader(java.util.Collections.singletonList(event)).getFirst();
    }
}

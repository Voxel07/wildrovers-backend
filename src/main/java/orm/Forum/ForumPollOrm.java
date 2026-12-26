package orm.Forum;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ArrayNode;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.core.Response;
import model.Forum.ForumPost;
import model.Forum.Polls.Polls;
import model.Forum.Polls.PollOptions;
import model.User;
import java.util.List;
import java.util.Objects;
import tools.HtmlSanitizer;
import tools.Telemetry;
import io.opentelemetry.instrumentation.annotations.WithSpan;

@ApplicationScoped
public class ForumPollOrm {

    /** Upper limit for options per poll; the date generator can otherwise produce long lists. */
    public static final int MAX_OPTIONS = 60;

    /** Longest question or option text. */
    public static final int MAX_TEXT_LENGTH = 255;
    public static final String TEXT_TOO_LONG = "Ein Text darf höchstens " + MAX_TEXT_LENGTH + " Zeichen lang sein.";
    public static final String OPTION_WITHOUT_TEXT = "Jede Option braucht einen Text. Entferne Optionen, die du nicht mehr brauchst.";
    private static final String NO_DATA = "Keine Daten übermittelt.";
    private static final String OPTIONS_MISSING = "Die Optionen fehlen.";
    public static final String ANONYMITY_LOCKED = "Die Anonymität kann nach der ersten Stimme nicht mehr aufgehoben werden.";

    private static final java.util.regex.Pattern HTTP_LINK =
            java.util.regex.Pattern.compile("(?i)https?://[^\\s\\p{Cc}/?#\\\\<>\"]+([/?#][^\\s\\p{Cc}<>\"]*)?");

    @Inject
    EntityManager em;

    /**
     * Strips HTML from the question and the option texts (plain text: tags stripped, entities decoded)
     * and enforces {@link #MAX_TEXT_LENGTH}. Changes the objects in place.
     *
     * @return an error message for the client, or null if the texts are valid
     */
    static String cleanTexts(Polls poll) {
        if (poll.getQuestion() != null) {
            String question = HtmlSanitizer.plainText(poll.getQuestion());
            if (question != null && question.length() > MAX_TEXT_LENGTH) {
                return TEXT_TOO_LONG;
            }
            poll.setQuestion(question);
        }
        if (poll.getOptions() != null) {
            for (PollOptions option : poll.getOptions()) {
                String text = HtmlSanitizer.plainText(option.getOptionText());
                if (text == null || text.isBlank()) return OPTION_WITHOUT_TEXT;
                if (text.length() > MAX_TEXT_LENGTH) {
                    return TEXT_TOO_LONG;
                }
                option.setOptionText(text);
            }
        }
        return null;
    }

    /** Whether anybody has voted in the poll. */
    private boolean hasVotes(Long pollId) {
        Long pollVotes = em.createQuery("SELECT COUNT(u) FROM Polls p JOIN p.votedUsers u WHERE p.id = :id", Long.class)
                .setParameter("id", pollId).getSingleResult();
        if (pollVotes > 0) return true;
        return em.createQuery("SELECT COUNT(u) FROM PollOptions o JOIN o.votedUsers u WHERE o.poll.id = :id", Long.class)
                .setParameter("id", pollId).getSingleResult() > 0;
    }

    /**
     * Checks the option list of a create or update request.
     *
     * @return an error message for the client, or null if the options are valid
     */
    static String validateOptions(List<PollOptions> options) {
        if (options == null) return null;
        if (options.size() > MAX_OPTIONS) {
            return "Eine Umfrage darf höchstens " + MAX_OPTIONS + " Optionen haben.";
        }
        for (PollOptions option : options) {
            if (option.getOptionEndDate() != null && option.getOptionDate() == null) {
                return "Eine Option mit Enddatum braucht ein Startdatum.";
            }
            if (option.getOptionEndDate() != null && option.getOptionEndDate().isBefore(option.getOptionDate())) {
                return "Das Enddatum einer Option darf nicht vor dem Startdatum liegen.";
            }
            // A blank link is no link; others must be http(s) addresses, as for the poll itself.
            String link = option.getLink() == null ? null : option.getLink().trim();
            if (link == null || link.isEmpty()) {
                option.setLink(null);
            } else {
                String linkError = linkError(link);
                if (linkError != null) return linkError;
                option.setLink(link);
            }
        }
        return null;
    }

    /**
     * Checks and normalises the vote limit and link of a create or update request: a limit only
     * applies to multiple-choice polls, a blank link is no link.
     *
     * @return an error message for the client, or null if the settings are valid
     */
    static String validateSettings(Polls poll) {
        if (!Boolean.TRUE.equals(poll.getAllowMultiple())) {
            poll.setMaxVotes(null);
        } else if (poll.getMaxVotes() != null && poll.getMaxVotes() < 2) {
            return "Bei Mehrfachauswahl müssen mindestens 2 Stimmen erlaubt sein.";
        }

        String link = poll.getLink() == null ? null : poll.getLink().trim();
        if (link == null || link.isEmpty()) {
            poll.setLink(null);
            return null;
        }
        String linkError = linkError(link);
        if (linkError != null) return linkError;
        poll.setLink(link);
        return null;
    }

    /**
     * Checks a trimmed, non-empty link: an http(s) address of at most {@link Polls#LINK_MAX_LENGTH}
     * characters. Also used by collective orders.
     *
     * @return an error message for the client, or null if the link is valid
     */
    static String linkError(String link) {
        if (link.length() > Polls.LINK_MAX_LENGTH) {
            return "Der Link darf höchstens " + Polls.LINK_MAX_LENGTH + " Zeichen lang sein.";
        }
        // Not java.net.URI: it refuses characters that shops use and browsers accept (|, [], umlauts, _ in the host).
        if (!HTTP_LINK.matcher(link).matches()) {
            return "Der Link muss mit http:// oder https:// beginnen und darf keine Leerzeichen enthalten.";
        }
        return null;
    }

    @Transactional
    @WithSpan
    public Response createPoll(Long postId, Polls poll, Long userId) {
        Telemetry.attrs("forum.post.id", postId, "user.id", userId);
        if (postId == null) return Response.status(400).entity("Es muss ein Post angegeben werden").build();
        if (poll == null) return Response.status(400).entity(NO_DATA).build();
        if (poll.getOptions() == null) return Response.status(400).entity(OPTIONS_MISSING).build();
        ForumPost post = em.find(ForumPost.class, postId);
        if (post == null) {
            return Response.status(Response.Status.NOT_FOUND).entity("Post nicht gefunden").build();
        }

        User user = em.find(User.class, userId);
        if (user == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Benutzer nicht gefunden").build();
        }

        if (!model.Users.Roles.hasRequiredRole(user.getRole(), post.getTopic().getCategory().getVisibility())) {
            return Response.status(Response.Status.FORBIDDEN).entity("Du hast keine Berechtigung für diese Kategorie.")
                    .build();
        }

        // Check if user is creator of post or admin (a deleted member's post has no creator)
        if (!isPostCreator(post, userId) && !model.Users.Roles.isModerator(user.getRole())) {
            return Response.status(Response.Status.FORBIDDEN).entity("Nicht berechtigt").build();
        }

        String optionError = validateOptions(poll.getOptions());
        if (optionError == null) optionError = validateSettings(poll);
        if (optionError == null) optionError = cleanTexts(poll);
        if (optionError != null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(optionError).build();
        }
        if (poll.getClosingDate() != null && poll.getClosingDate().isBefore(Polls.today())) {
            return Response.status(400).entity("Das Abstimmungsende liegt in der Vergangenheit.").build();
        }

        poll.setPost(post);
        poll.setCreatorId(userId);
        poll.setClosedAt(null);
        for (PollOptions option : poll.getOptions()) {
            option.setPoll(poll);
            option.setVotes(0L);
            // Links to events are only set when an event is created from the option.
            option.setEventId(null);
        }

        em.persist(poll);
        post.getPolls().add(poll);
        em.merge(post);

        return Response.status(Response.Status.CREATED).entity(poll).build();
    }

    @Transactional
    @WithSpan
    public Response vote(Long pollId, List<Long> optionIds, Long userId) {
        Telemetry.attrs("poll.id", pollId, "poll.option.ids", optionIds, "poll.option.count", optionIds != null ? optionIds.size() : 0, "user.id", userId);
        // Row lock: votes on one poll run one after the other, so the voter lists and counts stay consistent.
        Polls poll = em.find(Polls.class, pollId, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (poll == null) {
            return Response.status(Response.Status.NOT_FOUND).entity("Umfrage nicht gefunden").build();
        }

        User user = em.find(User.class, userId);
        if (user == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Benutzer nicht gefunden").build();
        }

        if (!model.Users.Roles.hasRequiredRole(user.getRole(),
                poll.getPost().getTopic().getCategory().getVisibility())) {
            return Response.status(Response.Status.FORBIDDEN).entity("Du hast keine Berechtigung für diese Kategorie.")
                    .build();
        }

        if (poll.isClosed()) {
            return Response.status(409).entity("Diese Umfrage ist beendet.").build();
        }

        if (optionIds == null || optionIds.isEmpty()) {
            return Response.status(Response.Status.BAD_REQUEST).entity("Keine Optionen ausgewählt").build();
        }

        // If not multiple selection and multiple selected, block
        if (!Boolean.TRUE.equals(poll.getAllowMultiple()) && optionIds.size() > 1) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("Mehrfachauswahl ist für diese Umfrage nicht erlaubt").build();
        }
        Integer maxVotes = poll.getMaxVotes();
        if (Boolean.TRUE.equals(poll.getAllowMultiple()) && maxVotes != null
                && new java.util.HashSet<>(optionIds).size() > maxVotes) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("Du kannst höchstens " + maxVotes + " Optionen wählen.").build();
        }

        // Only ids and counts are read, never the voter list of any option: the vote is applied
        // with direct statements on the join tables. The poll row lock above serialises voters.
        List<Long> pollOptionIdList = em.createQuery("SELECT o.id FROM PollOptions o WHERE o.poll.id = :pollId", Long.class)
                                         .setParameter("pollId", pollId)
                                         .getResultList();
        // Validate before changing anything: returning an error does not roll back earlier changes.
        java.util.Set<Long> pollOptionIds = new java.util.HashSet<>(pollOptionIdList);
        if (!pollOptionIds.containsAll(optionIds)) {
            return Response.status(Response.Status.BAD_REQUEST).entity("Ungültige Option").build();
        }

        // Remove previous votes in this poll by this user
        em.createNativeStatement("DELETE FROM FORUM_POLL_OPTION_VOTES WHERE user_id = :userId AND option_id IN "
                + "(SELECT id FROM FORUM_POLL_OPTIONS WHERE poll_id = :pollId)")
                .setParameter("userId", userId).setParameter("pollId", pollId).execute();

        // Add user to new selected options
        for (Long optionId : new java.util.LinkedHashSet<>(optionIds)) {
            em.createNativeStatement("INSERT INTO FORUM_POLL_OPTION_VOTES (option_id, user_id) VALUES (:optionId, :userId)")
                    .setParameter("optionId", optionId).setParameter("userId", userId).execute();
        }
        // The stored counters follow the join table.
        em.createNativeStatement("UPDATE FORUM_POLL_OPTIONS SET votes = (SELECT COUNT(*) FROM FORUM_POLL_OPTION_VOTES v "
                + "WHERE v.option_id = FORUM_POLL_OPTIONS.id) WHERE poll_id = :pollId")
                .setParameter("pollId", pollId).execute();

        // Ensure user is in votedUsers list of the poll
        Long pollVotes = em.createQuery("SELECT COUNT(u) FROM Polls p JOIN p.votedUsers u WHERE p.id = :pollId AND u.id = :userId",
                Long.class).setParameter("pollId", pollId).setParameter("userId", userId).getSingleResult();
        if (pollVotes == 0) {
            em.createNativeStatement("INSERT INTO FORUM_POLL_VOTES (poll_id, user_id) VALUES (:pollId, :userId)")
                    .setParameter("pollId", pollId).setParameter("userId", userId).execute();
        }

        // Return fresh poll details with updated vote counts. The options are serialised after the
        // transaction, so they must be loaded here (LazyInitializationException otherwise); they have not
        // been loaded in this session yet, so they carry the counters written above.
        Polls updatedPoll = em.find(Polls.class, pollId);
        org.hibernate.Hibernate.initialize(updatedPoll.getOptions());
        return Response.ok(updatedPoll).build();
    }

    @WithSpan
    public List<Long> getVotedOptionIds(Long pollId, Long userId) {
        return em.createQuery(
            "SELECT o.id FROM PollOptions o JOIN o.votedUsers u WHERE o.poll.id = :pollId AND u.id = :userId",
            Long.class
        )
        .setParameter("pollId", pollId)
        .setParameter("userId", userId)
        .getResultList();
    }

    /**
     * Returns voter names grouped by option for a given poll.
     * Returns empty names if the poll is anonymous, and null if the poll does not
     * exist or its category is not visible to the given role (same rule as post reads).
     */
    @WithSpan
    public ArrayNode getVoterNames(Long pollId, String viewerRole) {
        Polls poll = em.find(Polls.class, pollId);
        if (poll == null || !canView(poll, viewerRole)) {
            return null;
        }

        ArrayNode result = JsonNodeFactory.instance.arrayNode();

        for (PollOptions option : poll.getOptions()) {
            ArrayNode names = JsonNodeFactory.instance.arrayNode();

            // Only expose voter names if the poll is NOT anonymous
            if (!Boolean.TRUE.equals(poll.getAnonymous())) {
                // Force-load the lazy votedUsers collection
                List<User> voters = option.getVotedUsers();
                if (voters != null) {
                    for (User u : voters) {
                        names.add(u.getUserName());
                    }
                }
            }

            result.add(JsonNodeFactory.instance.objectNode()
                .put("optionId", option.getId())
                .set("voterNames", names));
        }

        return result;
    }

    private static boolean canView(Polls poll, String viewerRole) {
        ForumPost post = poll.getPost();
        if (post == null || post.getTopic() == null || post.getTopic().getCategory() == null) {
            return false;
        }
        return post.getTopic().getCategory().isVisibleTo(viewerRole);
    }

    private static boolean isCreator(Polls poll, Long userId) {
        if (poll.getCreatorId() != null) return poll.getCreatorId().equals(userId);
        return isPostCreator(poll.getPost(), userId);
    }

    private static boolean isPostCreator(ForumPost post, Long userId) {
        User creator = post.getCreatorObj();
        return creator != null && creator.getId().equals(userId);
    }

    @Transactional
    public Response closePoll(Long pollId, User user) {
        Polls poll = pollId == null ? null : em.find(Polls.class, pollId, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (poll == null || !canView(poll, user.getRole())) {
            return Response.status(404).entity("Umfrage nicht gefunden").build();
        }
        if (!isCreator(poll, user.getId())) {
            return Response.status(403).entity("Nur der Ersteller darf die Umfrage beenden.").build();
        }
        if (!poll.isClosed()) poll.setClosedAt(System.currentTimeMillis());
        org.hibernate.Hibernate.initialize(poll.getOptions());
        return Response.ok(poll).build();
    }

    /**
     * Updates an existing poll: question, allowMultiple, maxVotes, anonymous, link and options.
     * Options with an ID are updated (text change, votes preserved).
     * Options without an ID are created as new.
     * Existing options not present in the update are deleted along with their votes.
     */
    @Transactional
    @WithSpan
    public Response updatePoll(Long pollId, Polls updatedPoll, Long userId) {
        Telemetry.attrs("poll.id", pollId, "user.id", userId);
        Polls poll = em.find(Polls.class, pollId, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (poll == null) {
            return Response.status(Response.Status.NOT_FOUND).entity("Umfrage nicht gefunden").build();
        }

        User user = em.find(User.class, userId);
        if (user == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Benutzer nicht gefunden").build();
        }

        ForumPost post = poll.getPost();
        if (post == null) {
            return Response.status(Response.Status.NOT_FOUND).entity("Zugehöriger Post nicht gefunden").build();
        }

        // Only post creator or admin can edit
        if (!canView(poll, user.getRole())
                || (!isCreator(poll, userId)
                && (post.getCreatorObj() == null || !post.getCreatorObj().getId().equals(userId))
                && !model.Users.Roles.isModerator(user.getRole()))) {
            return Response.status(Response.Status.FORBIDDEN).entity("Nicht berechtigt").build();
        }
        if (poll.isClosed()) {
            return Response.status(409).entity("Diese Umfrage ist beendet.").build();
        }
        if (updatedPoll == null) return Response.status(400).entity(NO_DATA).build();
        // Options left out must not count as "delete them all".
        if (!updatedPoll.optionsProvided() || updatedPoll.getOptions() == null) {
            return Response.status(400).entity(OPTIONS_MISSING).build();
        }
        if (updatedPoll.closingDateProvided() && !Objects.equals(updatedPoll.getClosingDate(), poll.getClosingDate())) {
            if (!isCreator(poll, userId)) {
                return Response.status(403).entity("Nur der Ersteller darf das Abstimmungsende ändern.").build();
            }
            if (updatedPoll.getClosingDate() != null && updatedPoll.getClosingDate().isBefore(Polls.today())) {
                return Response.status(400).entity("Das Abstimmungsende liegt in der Vergangenheit.").build();
            }
        }

        // Validate before changing anything: returning an error does not roll back earlier changes.
        String optionError = validateOptions(updatedPoll.getOptions());
        if (optionError == null) optionError = validateSettings(updatedPoll);
        if (optionError == null) optionError = cleanTexts(updatedPoll);
        if (optionError != null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(optionError).build();
        }
        // Voters of an anonymous poll were promised anonymity: it cannot be lifted once there are votes.
        if (Boolean.TRUE.equals(poll.getAnonymous()) && !Boolean.TRUE.equals(updatedPoll.getAnonymous())
                && hasVotes(pollId)) {
            return Response.status(409).entity(ANONYMITY_LOCKED).build();
        }

        // Update poll fields
        if (updatedPoll.getQuestion() != null && !updatedPoll.getQuestion().isBlank()) {
            poll.setQuestion(updatedPoll.getQuestion());
        }
        poll.setAllowMultiple(updatedPoll.getAllowMultiple());
        poll.setAnonymous(updatedPoll.getAnonymous());
        // A lower limit keeps votes already cast; it applies when a user votes again.
        poll.setMaxVotes(updatedPoll.getMaxVotes());
        poll.setLink(updatedPoll.getLink());
        if (updatedPoll.closingDateProvided()) poll.setClosingDate(updatedPoll.getClosingDate());

        // Collect IDs of options that should remain
        java.util.Set<Long> keptOptionIds = new java.util.HashSet<>();
        // New options join poll.getOptions() only after the removal loop below: they get their id on
        // persist, which is not in keptOptionIds.
        List<PollOptions> newOptions = new java.util.ArrayList<>();
        for (PollOptions incoming : updatedPoll.getOptions()) {
            if (incoming.getId() != null) {
                // Existing option — update text, dates and link, preserve votes and the event link
                PollOptions existing = em.find(PollOptions.class, incoming.getId());
                if (existing != null && existing.getPoll().getId().equals(pollId)) {
                    existing.setOptionText(incoming.getOptionText());
                    existing.setOptionDate(incoming.getOptionDate());
                    existing.setOptionEndDate(incoming.getOptionEndDate());
                    existing.setLink(incoming.getLink());
                    em.merge(existing);
                    keptOptionIds.add(incoming.getId());
                }
            } else {
                // New option
                incoming.setPoll(poll);
                incoming.setVotes(0L);
                incoming.setEventId(null);
                em.persist(incoming);
                newOptions.add(incoming);
            }
        }

        // Delete options that were removed from the update payload. They also leave poll.getOptions(),
        // which is the list the response is built from (em.find would return this same instance).
        java.util.Iterator<PollOptions> optionIterator = poll.getOptions().iterator();
        while (optionIterator.hasNext()) {
            PollOptions existing = optionIterator.next();
            if (!keptOptionIds.contains(existing.getId())) {
                // Delete votes for this option first
                em.createNativeStatement("DELETE FROM FORUM_POLL_OPTION_VOTES WHERE option_id = :optId")
                    .setParameter("optId", existing.getId()).execute();
                optionIterator.remove();
                em.remove(existing);
            }
        }
        poll.getOptions().addAll(newOptions);

        em.flush();
        return Response.ok(poll).build();
    }

    @Transactional
    @WithSpan
    public Response deletePoll(Long pollId, Long userId) {
        Telemetry.attrs("poll.id", pollId, "user.id", userId);
        Polls poll = em.find(Polls.class, pollId);
        if (poll == null) {
            return Response.status(Response.Status.NOT_FOUND).entity("Umfrage nicht gefunden").build();
        }

        User user = em.find(User.class, userId);
        if (user == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Benutzer nicht gefunden").build();
        }

        ForumPost post = poll.getPost();
        if (post == null) {
            return Response.status(Response.Status.NOT_FOUND).entity("Zugehöriger Post nicht gefunden").build();
        }

        if (!canView(poll, user.getRole())) {
            return Response.status(Response.Status.NOT_FOUND).entity("Umfrage nicht gefunden").build();
        }

        // Only post creator or admin can delete (a deleted member's post has no creator)
        if (!isPostCreator(post, userId) && !model.Users.Roles.isModerator(user.getRole())) {
            return Response.status(Response.Status.FORBIDDEN).entity("Nicht berechtigt").build();
        }

        // Delete poll option votes
        em.createNativeStatement("DELETE FROM FORUM_POLL_OPTION_VOTES WHERE option_id IN (SELECT id FROM FORUM_POLL_OPTIONS WHERE poll_id = :pollId)")
                .setParameter("pollId", pollId).execute();
        // Delete poll votes
        em.createNativeStatement("DELETE FROM FORUM_POLL_VOTES WHERE poll_id = :pollId")
                .setParameter("pollId", pollId).execute();
        // Delete poll options
        em.createStatement("DELETE FROM PollOptions o WHERE o.poll.id = :pollId")
                .setParameter("pollId", pollId).execute();
        // Remove poll from post's collection to satisfy orphanRemoval / cascade
        post.getPolls().remove(poll);
        em.merge(post);
        // Delete poll
        em.remove(poll);
        em.flush();

        return Response.ok("Umfrage erfolgreich gelöscht").build();
    }
}

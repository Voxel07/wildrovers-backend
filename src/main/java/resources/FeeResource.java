package resources;

import java.math.BigDecimal;
import java.time.LocalDate;

import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import model.FeeRound;
import model.TreasuryEntry;
import model.User;
import model.Users.Roles;
import model.Forum.ForumTopic;
import orm.FeeOrm;
import tools.AuditLogger;
import tools.Telemetry;

/**
 * Yearly member fees, shown as a list inside one forum post per year (in the Mitgliedsbeiträge
 * topic). Team members see who has paid and report their own payment; Vorstand and Admin approve
 * or reject reports and can mark payments directly. Approval books the fee in the Teamkasse.
 */
@Path("/fees")
@RequestScoped
@Produces(MediaType.APPLICATION_JSON)
public class FeeResource {

    static final int NOTE_MAX = 255;

    @Inject
    FeeOrm feeOrm;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    @Inject
    orm.Forum.ForumTopicOrm forumTopicOrm;

    @Inject
    orm.Forum.SpecialTopicTracker specialTopics;

    /** Body of POST /fees/rounds. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public static class RoundRequest {
        public Integer year;
        public BigDecimal amount;
        /** Optional text above the list, e.g. the bank details. */
        public String text;
    }

    /** Body of PUT /fees/rounds/{id}. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public static class AmountRequest {
        public BigDecimal amount;
    }

    /** Body of POST /fees/rounds/{id}/claim: the member's own report. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public static class ClaimRequest {
        public String account;
        public LocalDate paidOn;
        public String note;
    }

    /** Body of POST /fees/rounds/{id}/members/{userId}/approve. All fields fall back to the report or the round. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public static class ApproveRequest {
        public BigDecimal amount;
        public String account;
        public LocalDate date;
    }

    /** Body of POST /fees/rounds/{id}/members/{userId}/reject. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public static class RejectRequest {
        public String reason;
    }

    /** A year that has a round, for the "new year" dialog. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record RoundSummary(Long id, int year, BigDecimal amount, Long postId) { }

    /** Answer of GET /fees/topic. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record TopicInfo(boolean exists, Long topicId, String topic, Long categoryId, String categoryName,
            java.util.List<RoundSummary> rounds) { }

    /** Where the Mitgliedsbeiträge topic is and which years already have a post. */
    @GET
    @Path("/topic")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    public Response getTopic() {
        ForumTopic topic = forumTopicOrm.findSpecialTopic(ForumTopic.FEES);
        java.util.List<RoundSummary> rounds = feeOrm.rounds().stream()
                .map(r -> new RoundSummary(r.getId(), r.getFeeYear(), r.getAmount(), r.getForumPostId())).toList();
        if (topic == null) {
            return Response.ok(new TopicInfo(false, null, null, null, null, rounds)).build();
        }
        return Response.ok(new TopicInfo(true, topic.getId(), topic.getTopic(), topic.getCategoryId(),
                topic.getCategoryName(), rounds)).build();
    }

    /** The fee list shown in a post, or 204 when the post has none. */
    @GET
    @Path("/for-post/{postId}")
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    public Response forPost(@PathParam("postId") Long postId) {
        User user = currentUser();
        FeeRound round = feeOrm.findRoundByPost(postId);
        if (round == null) {
            return Response.noContent().build();
        }
        return Response.ok(feeOrm.view(round, user)).header("Cache-Control", "private, no-store").build();
    }

    /** Starts a year: creates its post in the Mitgliedsbeiträge topic. */
    @POST
    @Path("/rounds")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    public Response createRound(RoundRequest req) {
        User user = currentUser();
        if (req == null || req.year == null) {
            return Response.status(400).entity("Bitte das Beitragsjahr angeben.").build();
        }
        int thisYear = tools.Time.today().getYear();
        if (req.year < 2000 || req.year > thisYear + 2) {
            return Response.status(400).entity("Bitte ein gültiges Beitragsjahr angeben.").build();
        }
        String amountError = checkAmount(req.amount);
        if (amountError != null) {
            return Response.status(400).entity(amountError).build();
        }
        String text = req.text == null ? null : req.text.replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", "").strip();
        if (text != null && text.length() > 2000) {
            return Response.status(400).entity("Der Text darf höchstens 2000 Zeichen lang sein.").build();
        }
        FeeRound round = feeOrm.createRound(req.year, req.amount, text, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "CREATE", "FeeRound", round.getId(),
                "Jahr " + round.getFeeYear() + ", " + round.getAmount() + " €, Beitrag " + round.getForumPostId());
        return Response.status(201).entity(new RoundSummary(round.getId(), round.getFeeYear(), round.getAmount(),
                round.getForumPostId())).build();
    }

    /** Changes the fee of a year. Payments already booked keep their amount. */
    @PUT
    @Path("/rounds/{id}")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    public Response updateAmount(@PathParam("id") Long id, AmountRequest req) {
        User user = currentUser();
        String amountError = checkAmount(req == null ? null : req.amount);
        if (amountError != null) {
            return Response.status(400).entity(amountError).build();
        }
        FeeRound round = feeOrm.updateAmount(id, req.amount);
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", "FeeRound", id, "Betrag " + req.amount);
        feeListChanged(round, user);
        return Response.ok(feeOrm.view(round, user)).build();
    }

    /** The member reports their own payment; it waits for Vorstand or Admin. */
    @POST
    @Path("/rounds/{id}/claim")
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    public Response claim(@PathParam("id") Long id, ClaimRequest req) {
        User user = currentUser();
        if (req == null || !TreasuryResource.ACCOUNTS.contains(req.account)) {
            return Response.status(400).entity("Bitte angeben, wohin du bezahlt hast (Bankkonto oder PayPal).").build();
        }
        LocalDate today = tools.Time.today();
        if (req.paidOn == null || req.paidOn.getYear() < 2000 || req.paidOn.isAfter(today)) {
            return Response.status(400).entity("Bitte das Datum der Zahlung angeben (nicht in der Zukunft).").build();
        }
        String note = TreasuryResource.clean(req.note);
        if (note.length() > NOTE_MAX) {
            return Response.status(400).entity("Die Notiz darf höchstens 255 Zeichen lang sein.").build();
        }
        FeeRound round = feeOrm.findRound(id);
        if (round == null) {
            return Response.status(404).entity("Beitragsjahr nicht gefunden.").build();
        }
        feeOrm.claim(id, user, req.account, req.paidOn, note.isEmpty() ? null : note);
        AuditLogger.crud(user.getUserName(), user.getId(), "CLAIM", "YearlyFee", user.getId(),
                "Jahr " + round.getFeeYear() + " " + req.account + " " + req.paidOn);
        feeListChanged(round, user);
        return Response.ok(feeOrm.view(feeOrm.findRound(id), user)).build();
    }

    /** The member takes back their report before it is approved. */
    @DELETE
    @Path("/rounds/{id}/claim")
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    public Response withdraw(@PathParam("id") Long id) {
        User user = currentUser();
        feeOrm.withdraw(id, user);
        FeeRound round = feeOrm.findRound(id);
        feeListChanged(round, user);
        return Response.ok(feeOrm.view(round, user)).build();
    }

    /**
     * Confirms a member's payment (with or without their report): books it in the Teamkasse and
     * marks the fee as paid in the member's profile.
     */
    @POST
    @Path("/rounds/{id}/members/{userId}/approve")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    public Response approve(@PathParam("id") Long id, @PathParam("userId") Long userId, ApproveRequest req) {
        User user = currentUser();
        FeeRound round = feeOrm.findRound(id);
        if (round == null) {
            return Response.status(404).entity("Beitragsjahr nicht gefunden.").build();
        }
        ApproveRequest body = req == null ? new ApproveRequest() : req;
        BigDecimal amount = body.amount != null ? body.amount : round.getAmount();
        String amountError = checkAmount(amount);
        if (amountError != null) {
            return Response.status(400).entity(amountError).build();
        }
        // Default: what the member reported, else the bank account and today.
        FeeOrm.MemberFee reported = feeOrm.view(round, user).members().stream()
                .filter(m -> m.userId().equals(userId)).findFirst().orElse(null);
        String account = body.account != null ? body.account
                : reported != null && reported.account() != null ? reported.account() : TreasuryEntry.BANK;
        if (!TreasuryResource.ACCOUNTS.contains(account)) {
            return Response.status(400).entity("Bitte das Konto wählen (Bankkonto oder PayPal).").build();
        }
        LocalDate date = body.date != null ? body.date
                : reported != null && reported.paidOn() != null ? reported.paidOn() : tools.Time.today();
        if (date.getYear() < 2000 || date.isAfter(tools.Time.today().plusYears(1))) {
            return Response.status(400).entity("Bitte ein gültiges Datum angeben.").build();
        }
        TreasuryEntry entry = feeOrm.approve(id, userId, user, amount, account, date);
        AuditLogger.crud(user.getUserName(), user.getId(), "APPROVE", "YearlyFee", userId,
                "Jahr " + round.getFeeYear() + ", Buchung " + entry.getId() + " " + entry.getAmount() + " " + account);
        try {
            specialTopics.treasuryChanged(user, "CREATED", entry);
        } catch (Exception e) {
            Telemetry.warn("Recording a Teamkasse change failed", e);
        }
        feeListChanged(round, user);
        return Response.ok(feeOrm.view(feeOrm.findRound(id), user)).build();
    }

    /** The payment cannot be found: the member's report is marked as rejected, with the reason. */
    @POST
    @Path("/rounds/{id}/members/{userId}/reject")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    public Response reject(@PathParam("id") Long id, @PathParam("userId") Long userId, RejectRequest req) {
        User user = currentUser();
        String reason = TreasuryResource.clean(req == null ? null : req.reason);
        if (reason.isEmpty() || reason.length() > NOTE_MAX) {
            return Response.status(400).entity("Bitte einen Grund angeben (höchstens 255 Zeichen).").build();
        }
        feeOrm.reject(id, userId, user, reason);
        AuditLogger.crud(user.getUserName(), user.getId(), "REJECT", "YearlyFee", userId, "Runde " + id + ": " + reason);
        FeeRound round = feeOrm.findRound(id);
        feeListChanged(round, user);
        return Response.ok(feeOrm.view(round, user)).build();
    }

    /** The year's list changed: its post is unread again for everyone but {@code user}. */
    private void feeListChanged(FeeRound round, User user) {
        if (round == null) return;
        try {
            specialTopics.feeListChanged(round.getFeeYear(), user);
        } catch (Exception e) {
            Telemetry.warn("Recording a fee list change failed", e);
        }
    }

    static String checkAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.compareTo(TreasuryResource.MAX_AMOUNT) > 0) {
            return "Der Betrag muss größer als 0 sein.";
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            return "Der Betrag darf höchstens zwei Nachkommastellen haben.";
        }
        return null;
    }

    private User currentUser() {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            throw new WebApplicationException(Response.status(401).entity("Nicht eingeloggt").build());
        }
        Telemetry.attr("user.id", user.getId());
        return user;
    }
}

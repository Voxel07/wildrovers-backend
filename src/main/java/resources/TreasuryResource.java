package resources;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import model.TreasuryEntry;
import model.User;
import model.Users.Roles;
import orm.TreasuryOrm;
import tools.AuditLogger;
import tools.Telemetry;

/**
 * Team cash on two accounts, the bank account and PayPal: money coming in (member fees,
 * donations), going out (investments, expenses) and moved between the accounts. Team members (Frischling and up) can read it; Vorstand and Admin record and
 * delete bookings. Every booking keeps who entered it.
 */
@Path("/treasury")
@RequestScoped
public class TreasuryResource {

    static final Set<String> CATEGORIES = Set.of("MEMBER_FEE", "DONATION", "INVESTMENT", "EXPENSE", "REFUND", "OTHER");
    static final String TRANSFER_CATEGORY = "TRANSFER";
    /** The team's accounts, in display order. */
    static final List<String> ACCOUNTS = List.of(TreasuryEntry.BANK, TreasuryEntry.PAYPAL);
    static final BigDecimal MAX_AMOUNT = new BigDecimal("1000000");
    static final int DESCRIPTION_MAX = 255;
    static final int NAME_MAX = 100;

    @Inject
    TreasuryOrm treasuryOrm;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    @Inject
    orm.Forum.ForumTopicOrm forumTopicOrm;

    /** Answer of GET /treasury/topic: where the Teamkasse topic is, if there is one. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record TopicInfo(boolean exists, Long topicId, String topic, Long categoryId, String categoryName) { }

    /** Body of POST /treasury. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public static class EntryRequest {
        public String direction;
        /** BANK or PAYPAL; for a transfer the account the money left. */
        public String account;
        /** Transfers only: the account the money went to. */
        public String toAccount;
        public BigDecimal amount;
        public LocalDate date;
        public String category;
        public String description;
        /** Member who paid (IN) or received (OUT). Takes precedence over partyName. */
        public Long partyUserId;
        /** Free-text payer or recipient when it is not a member. */
        public String partyName;
        /** Member fees only: the year the fee is for (default: the booking's year). */
        public Integer feeYear;
    }

    /** Current balance of one account. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record AccountBalance(String account, BigDecimal balance) { }

    /** Answer of GET /treasury. {@code balance} is the sum over both accounts. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record Ledger(BigDecimal balance, List<AccountBalance> accounts,
            boolean canEdit, List<TreasuryEntry> entries) { }

    @GET
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response getLedger() {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        List<TreasuryEntry> entries = treasuryOrm.list();
        Map<String, BigDecimal> balances = new LinkedHashMap<>();
        ACCOUNTS.forEach(a -> balances.put(a, BigDecimal.ZERO));
        for (TreasuryEntry e : entries) {
            switch (e.getDirection()) {
                case TreasuryEntry.IN -> balances.merge(e.getAccount(), e.getAmount(), BigDecimal::add);
                case TreasuryEntry.OUT -> balances.merge(e.getAccount(), e.getAmount().negate(), BigDecimal::add);
                case TreasuryEntry.TRANSFER -> {
                    balances.merge(e.getAccount(), e.getAmount().negate(), BigDecimal::add);
                    balances.merge(e.getToAccount(), e.getAmount(), BigDecimal::add);
                }
                default -> { }
            }
        }
        List<AccountBalance> accounts = balances.entrySet().stream()
                .map(b -> new AccountBalance(b.getKey(), b.getValue())).toList();
        BigDecimal total = balances.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return Response.ok(new Ledger(total, accounts, Roles.isModerator(user.getRole()), entries)).build();
    }

    /**
     * Whether the Teamkasse topic exists and where. The new-topic form offers to create it only
     * while there is none.
     */
    @GET
    @Path("/topic")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response getTopic() {
        model.Forum.ForumTopic topic = forumTopicOrm.findSpecialTopic(model.Forum.ForumTopic.TREASURY);
        if (topic == null) {
            return Response.ok(new TopicInfo(false, null, null, null, null)).build();
        }
        return Response.ok(new TopicInfo(true, topic.getId(), topic.getTopic(),
                topic.getCategoryId(), topic.getCategoryName())).build();
    }

    /** Accounts to pick as payer or recipient in the booking form. */
    @GET
    @Path("/members")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response getMembers() {
        return Response.ok(treasuryOrm.activeMembers()).build();
    }

    @POST
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response addEntry(EntryRequest req) {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        if (req == null) {
            return Response.status(400).entity("Keine Buchung übergeben.").build();
        }

        String direction = req.direction == null ? "" : req.direction.trim().toUpperCase();
        boolean transfer = TreasuryEntry.TRANSFER.equals(direction);
        if (!TreasuryEntry.IN.equals(direction) && !TreasuryEntry.OUT.equals(direction) && !transfer) {
            return Response.status(400).entity("Bitte Einnahme, Ausgabe oder Umbuchung wählen.").build();
        }
        if (req.account == null || !ACCOUNTS.contains(req.account)) {
            return Response.status(400).entity("Bitte das Konto wählen (Bankkonto oder PayPal).").build();
        }
        if (transfer && (req.toAccount == null || !ACCOUNTS.contains(req.toAccount) || req.toAccount.equals(req.account))) {
            return Response.status(400).entity("Eine Umbuchung braucht zwei verschiedene Konten.").build();
        }
        if (req.amount == null || req.amount.signum() <= 0 || req.amount.compareTo(MAX_AMOUNT) > 0) {
            return Response.status(400).entity("Der Betrag muss größer als 0 und höchstens 1.000.000 € sein.").build();
        }
        if (req.amount.stripTrailingZeros().scale() > 2) {
            return Response.status(400).entity("Der Betrag darf höchstens zwei Nachkommastellen haben.").build();
        }
        LocalDate today = LocalDate.now();
        if (req.date == null || req.date.getYear() < 2000 || req.date.isAfter(today.plusYears(1))) {
            return Response.status(400).entity("Bitte ein gültiges Datum angeben.").build();
        }
        String category = transfer ? TRANSFER_CATEGORY : req.category;
        if (!transfer && (category == null || !CATEGORIES.contains(category))) {
            return Response.status(400).entity("Unbekannte Kategorie.").build();
        }
        String description = clean(req.description);
        if (description.isEmpty() || description.length() > DESCRIPTION_MAX) {
            return Response.status(400).entity("Bitte angeben, wofür das Geld ist (höchstens 255 Zeichen).").build();
        }

        Long partyUserId = null;
        String partyName = null;
        if (transfer) {
            // Money stays with the team: there is no payer or recipient.
        } else if (req.partyUserId != null) {
            User party = treasuryOrm.findUser(req.partyUserId);
            if (party == null) {
                return Response.status(400).entity("Das gewählte Mitglied gibt es nicht.").build();
            }
            partyUserId = party.getId();
            partyName = party.getUserName();
        } else {
            partyName = clean(req.partyName);
            if (partyName.isEmpty() || partyName.length() > NAME_MAX) {
                String who = TreasuryEntry.IN.equals(direction) ? "von wem das Geld kam" : "wer das Geld bekommen hat";
                return Response.status(400).entity("Bitte angeben, " + who + " (höchstens 100 Zeichen).").build();
            }
        }

        // A member fee paid by a member marks that member's yearly fee for this year as paid.
        Integer feeYear = null;
        if (TreasuryEntry.IN.equals(direction) && "MEMBER_FEE".equals(category)) {
            feeYear = req.feeYear != null ? req.feeYear : req.date.getYear();
            if (feeYear < 2000 || feeYear > today.getYear() + 2) {
                return Response.status(400).entity("Bitte ein gültiges Beitragsjahr angeben.").build();
            }
        }

        TreasuryEntry entry = new TreasuryEntry();
        entry.setDirection(direction);
        entry.setAccount(req.account);
        entry.setToAccount(transfer ? req.toAccount : null);
        entry.setAmount(req.amount.setScale(2));
        entry.setDate(req.date);
        entry.setCategory(category);
        entry.setFeeYear(feeYear);
        entry.setDescription(description);
        entry.setPartyUserId(partyUserId);
        entry.setPartyName(partyName);
        entry.setRecordedById(user.getId());
        entry.setRecordedByName(user.getUserName());
        entry.setCreatedAt(System.currentTimeMillis());

        try {
            TreasuryEntry created = treasuryOrm.create(entry);
            AuditLogger.crud(user.getUserName(), user.getId(), "CREATE", "TreasuryEntry", created.getId(),
                    direction + " " + created.getAmount() + " " + created.getAccount()
                            + (transfer ? " -> " + created.getToAccount() : " " + created.getCategory() + " " + partyName)
                            + (created.isFeeMarked() ? " (Beitrag " + feeYear + " als bezahlt markiert)" : ""));
            return Response.status(201).entity(created).build();
        } catch (Exception e) {
            Telemetry.error("Creating treasury entry failed", e);
            return Response.status(500).entity("Fehler beim Speichern der Buchung").build();
        }
    }

    @DELETE
    @Path("/{id}")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteEntry(@PathParam("id") Long id) {
        Telemetry.attr("treasury.id", id);
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        TreasuryEntry existing = treasuryOrm.find(id);
        if (existing == null) {
            return Response.status(404).entity("Buchung nicht gefunden").build();
        }
        // The details keep what was deleted, since the row itself is gone afterwards.
        AuditLogger.crud(user.getUserName(), user.getId(), "DELETE", "TreasuryEntry", id,
                existing.getDirection() + " " + existing.getAmount() + " " + existing.getAccount()
                        + (existing.getToAccount() != null ? " -> " + existing.getToAccount() : "") + " "
                        + existing.getCategory() + " " + existing.getDate() + " "
                        + (existing.getPartyName() != null ? existing.getPartyName() : "")
                        + (existing.isFeeMarked() ? " Beitrag " + existing.getFeeYear() : "") + " (gebucht von "
                        + existing.getRecordedByName() + ")");
        try {
            treasuryOrm.delete(id);
            return Response.noContent().build();
        } catch (Exception e) {
            Telemetry.error("Deleting treasury entry failed", e);
            return Response.status(500).entity("Fehler beim Löschen der Buchung").build();
        }
    }

    /** Trims and drops control characters. The frontend renders these fields as text. */
    static String clean(String value) {
        if (value == null) return "";
        return value.replaceAll("\\p{Cntrl}", " ").trim();
    }
}

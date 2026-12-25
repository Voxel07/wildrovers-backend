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
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import model.TreasuryEntry;
import model.TreasuryReceipt;
import model.User;
import model.Users.Roles;
import orm.TreasuryOrm;
import tools.AuditLogger;
import tools.Telemetry;

/**
 * Team cash on two accounts, the bank account and PayPal: money coming in (member fees,
 * donations), going out (investments, expenses) and moved between the accounts. Team members (Frischling and up) can read it; Vorstand and Admin record, edit and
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

    @Inject
    tools.TreasuryReceiptStore receiptStore;

    @Inject
    tools.ImageDecodeGate decodeGate;

    @Inject
    orm.Forum.SpecialTopicTracker specialTopics;

    /** Receipts per booking. A booking is usually one purchase; a few pages or photos are plenty. */
    static final int MAX_RECEIPTS = 10;
    static final long MAX_RECEIPT_BYTES = 10L * 1024L * 1024L;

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
        /**
         * Spending only: paid directly to a shop or seller (e.g. where an order was placed) instead
         * of to a person. partyName is then the shop; partyUserId must be left out.
         */
        public Boolean directPayment;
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
        // Summed by the database: the balances do not depend on loading and adding up every booking.
        Map<String, BigDecimal> balances = treasuryOrm.balances(ACCOUNTS);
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

    /**
     * The current user opened the Teamkasse: marks it as read (the topic list shows it as unread
     * after bookings change) and counts a view of its topic. Kept out of GET so that silent
     * refetches do not count.
     */
    @POST
    @Path("/seen")
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    public Response markSeen() {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        model.Forum.ForumTopic topic = forumTopicOrm.findSpecialTopic(model.Forum.ForumTopic.TREASURY);
        if (topic == null) {
            return Response.noContent().build();
        }
        try {
            forumTopicOrm.recordTopicView(topic.getId(), user.getId());
        } catch (Exception _) {
            // A parallel request created the marker first (unique key); nothing to do.
            Telemetry.event("treasury.seen_already_recorded", "forum.topic.id", topic.getId());
        }
        try {
            forumTopicOrm.countTopicView(topic.getId());
        } catch (Exception e) {
            Telemetry.warn("Counting a Teamkasse view failed", e, "forum.topic.id", topic.getId());
        }
        return Response.noContent().build();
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

        TreasuryEntry entry = new TreasuryEntry();
        Response invalid = fill(entry, req, null);
        if (invalid != null) {
            return invalid;
        }
        entry.setRecordedById(user.getId());
        entry.setRecordedByName(user.getUserName());
        entry.setCreatedAt(System.currentTimeMillis());
        String direction = entry.getDirection();
        boolean transfer = TreasuryEntry.TRANSFER.equals(direction);
        String partyName = entry.getPartyName();
        Integer feeYear = entry.getFeeYear();

        try {
            TreasuryEntry created = treasuryOrm.create(entry);
            AuditLogger.crud(user.getUserName(), user.getId(), "CREATE", "TreasuryEntry", created.getId(),
                    direction + " " + created.getAmount() + " " + created.getAccount()
                            + (transfer ? " -> " + created.getToAccount() : " " + created.getCategory() + " " + partyName)
                            + (created.isFeeMarked() ? " (Beitrag " + feeYear + " als bezahlt markiert)" : ""));
            changed(user, "CREATED", created, feeYear);
            return Response.status(201).entity(created).build();
        } catch (Exception e) {
            Telemetry.error("Creating treasury entry failed", e);
            return Response.status(500).entity("Fehler beim Speichern der Buchung").build();
        }
    }

    /**
     * Changes a booking. Who entered it and its receipts stay; the booking keeps who changed it
     * last. A changed member fee moves the paid mark (see TreasuryOrm#update).
     */
    @PUT
    @Path("/{id}")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateEntry(@PathParam("id") Long id, EntryRequest req) {
        Telemetry.attr("treasury.id", id);
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        if (req == null) {
            return Response.status(400).entity("Keine Buchung übergeben.").build();
        }
        TreasuryEntry existing = treasuryOrm.find(id);
        if (existing == null) {
            return Response.status(404).entity("Buchung nicht gefunden").build();
        }
        // Read before the change: the audit log keeps the old values.
        String before = summary(existing);
        Integer feeYearBefore = existing.getFeeYear();
        TreasuryEntry changes = new TreasuryEntry();
        Response invalid = fill(changes, req, existing);
        if (invalid != null) {
            return invalid;
        }
        try {
            TreasuryEntry updated = treasuryOrm.update(id, changes, user.getUserName());
            if (updated == null) {
                return Response.status(404).entity("Buchung nicht gefunden").build();
            }
            AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", "TreasuryEntry", id,
                    before + " => " + summary(updated));
            changed(user, "UPDATED", updated, feeYearBefore);
            if (updated.getFeeYear() != null && !updated.getFeeYear().equals(feeYearBefore)) {
                feeListChanged(updated.getFeeYear(), user);
            }
            return Response.ok(updated).build();
        } catch (Exception e) {
            Telemetry.error("Updating treasury entry failed", e);
            return Response.status(500).entity("Fehler beim Speichern der Buchung").build();
        }
    }

    /**
     * The Teamkasse changed: unread for the others, and bookings ({@code action} set) go into the
     * forum news. A member fee booking also changes the fee list of {@code feeYear}.
     */
    private void changed(User user, String action, TreasuryEntry entry, Integer feeYear) {
        try {
            specialTopics.treasuryChanged(user, action, entry);
        } catch (Exception e) {
            Telemetry.warn("Recording a Teamkasse change failed", e);
        }
        feeListChanged(feeYear, user);
    }

    /** The fee list of {@code feeYear} changed (nothing when it is null). */
    private void feeListChanged(Integer feeYear, User user) {
        if (feeYear == null) return;
        try {
            specialTopics.feeListChanged(feeYear, user);
        } catch (Exception e) {
            Telemetry.warn("Recording a fee list change failed", e);
        }
    }

    /** One line for the audit log. */
    private static String summary(TreasuryEntry e) {
        return e.getDirection() + " " + e.getAmount() + " " + e.getAccount()
                + (e.getToAccount() != null ? " -> " + e.getToAccount() : "") + " "
                + e.getCategory() + " " + e.getDate() + " "
                + (e.getPartyName() != null ? e.getPartyName() : "")
                + (e.getFeeYear() != null ? " Beitrag " + e.getFeeYear() + (e.isFeeMarked() ? " (markiert)" : "") : "")
                + " \"" + e.getDescription() + "\"";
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
            List<String> files = treasuryOrm.receiptFiles(id);
            treasuryOrm.delete(id);
            files.forEach(receiptStore::delete);
            changed(user, "DELETED", existing, existing.getFeeYear());
            return Response.noContent().build();
        } catch (Exception e) {
            Telemetry.error("Deleting treasury entry failed", e);
            return Response.status(500).entity("Fehler beim Löschen der Buchung").build();
        }
    }

    /** Multipart body of POST /treasury/{id}/receipts. */
    public static class ReceiptForm {
        @org.jboss.resteasy.reactive.RestForm("file")
        public org.jboss.resteasy.reactive.multipart.FileUpload file;
    }

    /**
     * Attaches a receipt (Beleg) to a booking: one image per request (JPEG, PNG, GIF or BMP, at
     * most 10 MB). It is stored upright and scaled down to a long edge of 2560 px.
     */
    @POST
    @Path("/{id}/receipts")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response addReceipt(@PathParam("id") Long id, @jakarta.ws.rs.BeanParam ReceiptForm form) {
        Telemetry.attr("treasury.id", id);
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        if (form == null || form.file == null) {
            return Response.status(400).entity("Kein Bild übermittelt.").build();
        }
        if (form.file.size() > MAX_RECEIPT_BYTES) {
            return Response.status(400).entity("Das Bild ist zu groß (höchstens 10 MB).").build();
        }
        if (treasuryOrm.find(id) == null) {
            return Response.status(404).entity("Buchung nicht gefunden").build();
        }
        if (treasuryOrm.receiptCount(id) >= MAX_RECEIPTS) {
            return Response.status(409).entity("Eine Buchung kann höchstens " + MAX_RECEIPTS + " Belege haben.").build();
        }

        String originalName = form.file.fileName();
        String extension = originalName != null && originalName.contains(".")
                ? originalName.substring(originalName.lastIndexOf('.') + 1) : null;
        tools.TreasuryReceiptStore.Stored stored;
        try {
            stored = decodeGate.call(() -> receiptStore.save(form.file.uploadedFile().toFile(), extension));
        } catch (jakarta.ws.rs.WebApplicationException e) {
            return e.getResponse();
        } catch (Exception e) {
            Telemetry.error("Storing treasury receipt failed", e);
            return Response.status(500).entity("Fehler beim Speichern des Belegs").build();
        }
        if (stored == null) {
            return Response.status(400).entity("Das Bild konnte nicht gelesen werden. Bitte ein Foto als JPEG oder PNG mit höchstens 40 Megapixeln hochladen.").build();
        }

        TreasuryReceipt receipt = new TreasuryReceipt();
        receipt.setFileName(stored.fileName());
        receipt.setWidth(stored.width());
        receipt.setHeight(stored.height());
        receipt.setUploadedById(user.getId());
        receipt.setUploadedByName(user.getUserName());
        receipt.setCreatedAt(System.currentTimeMillis());
        try {
            TreasuryReceipt saved = treasuryOrm.addReceipt(id, receipt, MAX_RECEIPTS);
            if (saved == null) {
                receiptStore.delete(stored.fileName());
                return Response.status(404).entity("Buchung nicht gefunden").build();
            }
            AuditLogger.crud(user.getUserName(), user.getId(), "CREATE", "TreasuryReceipt", saved.getId(),
                    "Beleg zu Buchung " + id);
            changed(user, null, null, null);
            return Response.status(201).entity(saved.info()).build();
        } catch (IllegalStateException _) {
            receiptStore.delete(stored.fileName());
            return Response.status(409).entity("Eine Buchung kann höchstens " + MAX_RECEIPTS + " Belege haben.").build();
        } catch (Exception e) {
            receiptStore.delete(stored.fileName());
            Telemetry.error("Saving treasury receipt failed", e);
            return Response.status(500).entity("Fehler beim Speichern des Belegs").build();
        }
    }

    /** The receipt image. Team members can see it like the rest of the ledger. */
    @GET
    @Path("/receipts/{receiptId}")
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces({ "image/jpeg", "image/png" })
    public Response getReceipt(@PathParam("receiptId") Long receiptId) {
        Telemetry.attr("treasury.receipt.id", receiptId);
        TreasuryReceipt receipt = treasuryOrm.findReceipt(receiptId);
        java.nio.file.Path path = receipt == null ? null : receiptStore.path(receipt.getFileName());
        if (path == null || !java.nio.file.Files.isRegularFile(path)) {
            return Response.status(404).type(MediaType.TEXT_PLAIN).entity("Beleg nicht gefunden").build();
        }
        // A receipt never changes: a new upload gets a new id.
        return Response.ok(path.toFile(), receipt.getMediaType())
                .header("Cache-Control", "private, max-age=86400, immutable")
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Disposition", "inline; filename=\"beleg-" + receiptId
                        + (receipt.getMediaType().equals("image/png") ? ".png" : ".jpg") + "\"")
                .build();
    }

    @DELETE
    @Path("/receipts/{receiptId}")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteReceipt(@PathParam("receiptId") Long receiptId) {
        Telemetry.attr("treasury.receipt.id", receiptId);
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        TreasuryReceipt receipt = treasuryOrm.findReceipt(receiptId);
        if (receipt == null) {
            return Response.status(404).entity("Beleg nicht gefunden").build();
        }
        String fileName = receipt.getFileName();
        Long entryId = receipt.getEntry().getId();
        try {
            treasuryOrm.deleteReceipt(receiptId);
            receiptStore.delete(fileName);
            AuditLogger.crud(user.getUserName(), user.getId(), "DELETE", "TreasuryReceipt", receiptId,
                    "Beleg von Buchung " + entryId + " (hochgeladen von " + receipt.getUploadedByName() + ")");
            changed(user, null, null, null);
            return Response.noContent().build();
        } catch (Exception e) {
            Telemetry.error("Deleting treasury receipt failed", e);
            return Response.status(500).entity("Fehler beim Löschen des Belegs").build();
        }
    }

    /**
     * Checks a booking from the form (POST and PUT) and copies it into {@code entry}.
     *
     * @param existing the booking being changed; null for a new one
     * @return null when it is valid, otherwise the 400 answer
     */
    private Response fill(TreasuryEntry entry, EntryRequest req, TreasuryEntry existing) {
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
        LocalDate today = tools.Time.today();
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

        boolean directPayment = Boolean.TRUE.equals(req.directPayment);
        if (directPayment && !TreasuryEntry.OUT.equals(direction)) {
            return Response.status(400).entity("Nur eine Ausgabe kann direkt an einen Händler gehen.").build();
        }
        if (directPayment && req.partyUserId != null) {
            return Response.status(400).entity("Eine Direktzahlung geht an einen Händler, nicht an ein Mitglied.").build();
        }

        Long partyUserId = null;
        String partyName = null;
        if (transfer) {
            // Money stays with the team: there is no payer or recipient.
        } else if (existing != null && req.partyUserId != null && req.partyUserId.equals(existing.getPartyUserId())) {
            // Unchanged member: the booking keeps the name it was made with, also when the account is deleted.
            partyUserId = existing.getPartyUserId();
            partyName = existing.getPartyName();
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
                String who = TreasuryEntry.IN.equals(direction) ? "von wem das Geld kam"
                        : directPayment ? "wo bezahlt wurde" : "wer das Geld bekommen hat";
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
        entry.setDirectPayment(directPayment);
        return null;
    }

    /**
     * Trims, drops control characters and strips HTML (plain text, entities decoded). The frontend renders
     * these fields as text; stripping keeps markup out of the stored data for any other consumer.
     */
    static String clean(String value) {
        if (value == null) return "";
        String text = tools.HtmlSanitizer.plainText(value.replaceAll("\\p{Cntrl}", " "));
        return text == null ? "" : text.trim();
    }
}

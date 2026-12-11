package orm.Forum;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.FeeRound;
import model.TreasuryEntry;
import model.User;
import model.Forum.ForumTopic;
import model.Users.Roles;
import orm.FeeOrm;
import tools.NotificationService;
import tools.Telemetry;
import tools.Time;

/**
 * Keeps the read state of the special topics in step with their content, which changes without
 * new posts: the Teamkasse (bookings) and the Mitgliedsbeiträge posts (the fee list of a year).
 * A change marks the content as unread for everyone but the person who made it. Teamkasse
 * bookings are also announced to forum subscribers (forum news e-mail and webhooks).
 *
 * Callers invoke this after their own change is committed; a failure here is logged and never
 * undoes the change.
 */
@ApplicationScoped
public class SpecialTopicTracker {

    @Inject
    EntityManager em;

    @Inject
    ForumTopicOrm forumTopicOrm;

    @Inject
    ForumPostOrm forumPostOrm;

    @Inject
    FeeOrm feeOrm;

    @Inject
    NotificationService notificationService;

    @ConfigProperty(name = "app.frontend-url", defaultValue = "http://localhost:5173")
    String frontendUrl;

    /**
     * The Teamkasse changed.
     *
     * @param action  CREATED, UPDATED or DELETED for a booking; null for changes that are not
     *                announced (receipts)
     * @param entry   the booking (for DELETED as it was before), used for the announcement
     */
    @Transactional
    @WithSpan
    public void treasuryChanged(User actor, String action, TreasuryEntry entry) {
        try {
            ForumTopic topic = forumTopicOrm.findSpecialTopic(ForumTopic.TREASURY);
            if (topic == null) return;
            long now = Time.currentTimeInMillis();
            em.createQuery("UPDATE ForumTopic t SET t.contentChangedAt = :now WHERE t.id = :id")
                    .setParameter("now", now)
                    .setParameter("id", topic.getId())
                    .executeUpdate();
            if (actor != null) {
                forumTopicOrm.recordTopicView(topic.getId(), actor.getId());
            }
            if (action != null && entry != null && entry.getId() != null) {
                notificationService.record("FORUM", "TREASURY_" + action, entry.getId(),
                        "Teamkasse: " + describe(action, entry), frontendUrl + "/Forum/Topic/" + topic.getId(),
                        null, false, actor != null ? actor.getId() : null, audience(topic));
            }
        } catch (Exception e) {
            Telemetry.warn("Recording a Teamkasse change failed", e);
        }
    }

    /** The fee list of a year changed (payment marked, reported, approved, rejected, amount). */
    @Transactional
    @WithSpan
    public void feeListChanged(Integer year, User actor) {
        if (year == null) return;
        try {
            FeeRound round = feeOrm.findRoundByYear(year);
            if (round == null || round.getForumPostId() == null) return;
            Long postId = round.getForumPostId();
            em.createQuery("UPDATE ForumPost p SET p.contentChangedAt = :now WHERE p.id = :id")
                    .setParameter("now", Time.currentTimeInMillis())
                    .setParameter("id", postId)
                    .executeUpdate();
            if (actor != null) {
                forumPostOrm.recordPostView(postId, actor.getId());
            }
        } catch (Exception e) {
            Telemetry.warn("Recording a fee list change failed", e, "fee.year", year);
        }
    }

    /** The Teamkasse is for team members; the category may be stricter. */
    private static String audience(ForumTopic topic) {
        String visibility = topic.getCategory() != null ? topic.getCategory().getVisibility() : null;
        if (visibility == null || visibility.isBlank() || Roles.hasRequiredRole(Roles.FRESHMAN, visibility)) {
            return Roles.FRESHMAN;
        }
        return visibility;
    }

    /** One line for the news e-mail, e.g. "Neue Einnahme: 40,00 € (Bankkonto) – Mitgliedsbeitrag 2026". */
    static String describe(String action, TreasuryEntry entry) {
        String what = switch (entry.getDirection() == null ? "" : entry.getDirection()) {
            case TreasuryEntry.IN -> "Einnahme";
            case TreasuryEntry.OUT -> "Ausgabe";
            case TreasuryEntry.TRANSFER -> "Umbuchung";
            default -> "Buchung";
        };
        String prefix = switch (action) {
            case "CREATED" -> "Neue " + what;
            case "UPDATED" -> what + " geändert";
            case "DELETED" -> what + " gelöscht";
            default -> what;
        };
        String account = TreasuryEntry.TRANSFER.equals(entry.getDirection())
                ? accountName(entry.getAccount()) + " → " + accountName(entry.getToAccount())
                : accountName(entry.getAccount());
        String text = prefix + ": " + money(entry.getAmount()) + " (" + account + ")";
        if (entry.getDescription() != null && !entry.getDescription().isBlank()) {
            text += " – " + entry.getDescription();
        }
        return text.length() > 480 ? text.substring(0, 480) + "…" : text;
    }

    private static String accountName(String account) {
        if (TreasuryEntry.BANK.equals(account)) return "Bankkonto";
        if (TreasuryEntry.PAYPAL.equals(account)) return "PayPal";
        return account == null ? "?" : account;
    }

    private static String money(BigDecimal amount) {
        if (amount == null) return "?";
        return NumberFormat.getCurrencyInstance(Locale.GERMANY).format(amount).replace(' ', ' ');
    }
}

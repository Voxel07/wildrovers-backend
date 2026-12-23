package tools;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.User;
import model.Users.Roles;
import model.notifications.NotificationPreference;
import model.notifications.UserWebhook;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@ApplicationScoped
public class NotificationPreferenceService {
    public static final List<String> RESOURCE_TYPES = List.of("EVENT", "FORUM", "FORUM_REPLY", "GALLERY", "SIGNUP");
    @Inject EntityManager em;
    @Inject WebhookCrypto crypto;
    @Inject WebhookSender webhookSender;

    public List<NotificationPreference> getPreferences(Long userId) {
        return em.createQuery("SELECT p FROM NotificationPreference p WHERE p.user.id = :userId", NotificationPreference.class)
                .setParameter("userId", userId).getResultList();
    }

    public UserWebhook getWebhook(Long userId) {
        List<UserWebhook> result = em.createQuery("SELECT w FROM UserWebhook w WHERE w.user.id = :userId", UserWebhook.class)
                .setParameter("userId", userId).getResultList();
        return result.isEmpty() ? null : result.getFirst();
    }

    /**
     * Stores the notification choices and, when given, the webhook URL. The URL check resolves the
     * host name (DNS), which can take seconds, so it runs before the transaction is opened and
     * never holds a database connection.
     */
    public String save(Long userId, Map<String, ChannelSelection> selections, String webhookUrl) {
        if (webhookUrl != null && !webhookUrl.isBlank()) {
            webhookSender.validateUrl(webhookUrl.trim());
        }
        return saveValidated(userId, selections, webhookUrl);
    }

    /** Types missing in {@code selections} keep their setting. */
    @Transactional
    String saveValidated(Long userId, Map<String, ChannelSelection> selections, String webhookUrl) {
        User user = em.find(User.class, userId);
        if (user == null) throw new IllegalArgumentException("Benutzer nicht gefunden");
        List<String> allowedTypes = resourceTypesFor(user);
        boolean wantsWebhook = allowedTypes.stream()
                .map(selections::get)
                .anyMatch(selection -> selection != null && selection.webhook());
        UserWebhook webhook = getWebhook(userId);
        String newSecret = null;
        if (webhookUrl != null && !webhookUrl.isBlank()) {
            String currentUrl = webhook == null ? null : crypto.decrypt(webhook.getUrlEncrypted());
            if (webhook == null) {
                webhook = new UserWebhook();
                webhook.setUser(user);
                newSecret = crypto.newSecret();
                webhook.setSecretEncrypted(crypto.encrypt(newSecret));
            } else if (!webhookUrl.trim().equals(currentUrl)) {
                webhook.setVerifiedAt(null);
            }
            webhook.setUrlEncrypted(crypto.encrypt(webhookUrl.trim()));
            webhook.setEnabled(true);
            // Entering an address, new or repaired, ends the pause after repeated failures.
            resume(webhook);
            // Only now: the insert happens at once and needs the address.
            if (webhook.getId() == null) em.persist(webhook);
        }
        if (wantsWebhook && webhook == null) throw new IllegalArgumentException("Bitte zuerst eine Webhook-URL angeben");

        long now = System.currentTimeMillis();
        Map<String, NotificationPreference> existing = new HashMap<>();
        getPreferences(userId).forEach(p -> existing.put(p.getResourceType(), p));
        for (String type : RESOURCE_TYPES) {
            NotificationPreference preference = existing.get(type);
            ChannelSelection selected = allowedTypes.contains(type) ? selections.get(type) : new ChannelSelection(false, false);
            if (selected == null) {
                selected = preference == null ? new ChannelSelection(false, false)
                        : new ChannelSelection(preference.isEmailEnabled(), preference.isWebhookEnabled());
            }
            if (preference == null) {
                preference = new NotificationPreference();
                preference.setUser(user);
                preference.setResourceType(type);
                em.persist(preference);
            }
            preference.setEmailEnabled(selected.email());
            preference.setWebhookEnabled(selected.webhook());
            preference.setUpdatedAt(now);
        }
        return newSecret;
    }

    public List<String> resourceTypesFor(User user) {
        if (Roles.ADMIN.equals(user.getRole()) || Roles.ALDERMEN.equals(user.getRole())) {
            return RESOURCE_TYPES;
        }
        return RESOURCE_TYPES.stream().filter(type -> !"SIGNUP".equals(type)).toList();
    }

    @Transactional
    public String rotateSecret(Long userId) {
        UserWebhook webhook = getWebhook(userId);
        if (webhook == null) throw new IllegalArgumentException("Kein Webhook konfiguriert");
        String secret = crypto.newSecret();
        webhook.setSecretEncrypted(crypto.encrypt(secret));
        webhook.setVerifiedAt(null);
        return secret;
    }

    @Transactional
    public void deleteWebhook(Long userId) {
        UserWebhook webhook = getWebhook(userId);
        if (webhook != null) em.remove(webhook);
        getPreferences(userId).forEach(p -> p.setWebhookEnabled(false));
    }

    /** Where to deliver to; null without an active webhook or while it pauses after repeated failures. */
    public WebhookTarget target(Long userId) {
        Long resumesAt = webhookResumesAt(userId);
        return resumesAt == null || resumesAt > System.currentTimeMillis() ? null : testTarget(userId);
    }

    /** When deliveries may go out: 0 for now, a later time while paused, null without an active webhook. */
    public Long webhookResumesAt(Long userId) {
        UserWebhook webhook = getWebhook(userId);
        if (webhook == null || !webhook.isEnabled()) return null;
        return webhook.getDisabledUntil() == null ? 0L : webhook.getDisabledUntil();
    }

    /** Ends the pause and makes the news that waited for it due at once. */
    private void resume(UserWebhook webhook) {
        webhook.setFailureCount(0);
        webhook.setDisabledUntil(null);
        webhook.setLastError(null);
        em.createStatement("UPDATE NotificationReceipt r SET r.webhookNextAttemptAt = :now, r.webhookAttempts = 0 "
                + "WHERE r.user.id = :userId AND r.webhookRequested = true AND r.acknowledgedAt IS NULL "
                + "AND r.webhookNextAttemptAt > :now")
                .setParameter("now", System.currentTimeMillis())
                .setParameter("userId", webhook.getUser().getId()).execute();
    }

    /** Like {@link #target}, but also while paused: a successful test ends the pause. */
    public WebhookTarget testTarget(Long userId) {
        UserWebhook webhook = getWebhook(userId);
        if (webhook == null || !webhook.isEnabled()) return null;
        return new WebhookTarget(webhook.getId(), crypto.decrypt(webhook.getUrlEncrypted()), crypto.decrypt(webhook.getSecretEncrypted()));
    }

    @Transactional
    public void recordWebhookResult(Long webhookId, boolean success, String error) {
        UserWebhook webhook = em.find(UserWebhook.class, webhookId);
        if (webhook == null) return;
        long now = System.currentTimeMillis();
        if (success) {
            if (webhook.getVerifiedAt() == null) webhook.setVerifiedAt(now);
            webhook.setLastSuccessAt(now);
            if (webhook.getFailureCount() > 0 || webhook.getDisabledUntil() != null) resume(webhook);
            webhook.setLastError(null);
        } else {
            webhook.setLastFailureAt(now);
            webhook.setFailureCount(webhook.getFailureCount() + 1);
            // Only an HTTP status or a fixed text is shown to the user, never a library error with
            // resolved addresses or host names (those go to the server log by the caller).
            webhook.setLastError(error != null && error.matches("HTTP [0-9]{3}") ? error : WebhookSender.CONNECTION_FAILED);
            if (webhook.getFailureCount() >= 6) webhook.setDisabledUntil(now + 86_400_000L);
        }
    }

    public record ChannelSelection(boolean email, boolean webhook) {}
    public record WebhookTarget(Long id, String url, String secret) {}
}

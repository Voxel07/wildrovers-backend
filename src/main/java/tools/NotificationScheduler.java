package tools;

import io.quarkus.scheduler.Scheduled;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.annotation.PostConstruct;

import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import static io.quarkus.scheduler.Scheduled.ConcurrentExecution.SKIP;

@ApplicationScoped
@Startup
public class NotificationScheduler {
    @Inject NotificationService notifications;
    @Inject NotificationPreferenceService preferences;
    @Inject Email email;
    @Inject WebhookSender webhookSender;
    @ConfigProperty(name = "app.frontend-url", defaultValue = "http://localhost:5173") String frontendUrl;

    @PostConstruct
    void started() {
    }

    @Scheduled(every = "${notification.mail.delivery-interval:15s}", concurrentExecution = SKIP)
    void deliverEmails() {
        try {
            // Recipients and content are decided now, right before sending, not when the item was recorded.
            notifications.prepareDueEmails();
        } catch (Exception e) {
            Telemetry.warn("Preparing due notification e-mails failed", e);
            io.quarkus.logging.Log.warn("Preparing due notification e-mails failed", e);
        }
        java.util.List<NotificationService.DeliveryBatch> emailEvents = notifications.dueEventBatches("EMAIL");
        if (!emailEvents.isEmpty()) {
            deliver(emailEvents.subList(0, 1), "EMAIL", "event.notification");
        } else {
            java.util.List<NotificationService.DeliveryBatch> digests = notifications.dueDigestBatches("EMAIL");
            if (!digests.isEmpty()) deliver(digests.subList(0, 1), "EMAIL", "notification.digest");
        }
    }

    @Scheduled(every = "${notification.webhook.delivery-interval:5s}", concurrentExecution = SKIP)
    void deliverWebhooks() {
        deliver(notifications.dueEventBatches("WEBHOOK"), "WEBHOOK", "event.notification");
        deliver(notifications.dueDigestBatches("WEBHOOK"), "WEBHOOK", "notification.immediate");
    }

    @Scheduled(cron = "${notification.digest.cron:0 0 6 * * ?}", timeZone = "${notification.time-zone:Europe/Berlin}", concurrentExecution = SKIP)
    void deliverDailyDigest() {
        // The frequent worker drains due digests gradually so Zoho never receives
        // a 06:00 burst. This trigger remains as an explicit scheduler/health marker.
    }

    private void deliver(java.util.List<NotificationService.DeliveryBatch> batches, String channel, String eventType) {
        for (NotificationService.DeliveryBatch batch : batches) {
            try {
                boolean sent;
                if ("EMAIL".equals(channel)) {
                    Telemetry.event("notification.delivery_attempt", "notification.channel", channel,
                            "user.id", batch.userId(), "notification.items", batch.items().size(), "notification.attempts", batch.attempts());
                    NotificationMail.Rendered mail = "event.notification".equals(eventType)
                            ? NotificationMail.event(batch, frontendUrl)
                            : NotificationMail.digest(batch, frontendUrl);
                    sent = email.trySendNotificationMail(batch.email(), mail.subject(), mail.html(), mail.text());
                } else {
                    NotificationPreferenceService.WebhookTarget target = preferences.target(batch.userId());
                    if (target == null) continue;
                    String deliveryId = UUID.randomUUID().toString();
                    int status = webhookSender.send(target.url(), target.secret(), eventType, json(batch, deliveryId, eventType), deliveryId);
                    sent = status >= 200 && status < 300;
                    preferences.recordWebhookResult(target.id(), sent, "HTTP " + status);
                }
                if (sent) {
                    notifications.markDelivered(batch.receiptIds(), channel);
                    Telemetry.event("notification.delivered", "notification.channel", channel, "user.id", batch.userId(),
                            "notification.items", batch.items().size());
                } else {
                    Telemetry.warn("Notification deferred by delivery limits", "notification.channel", channel, "user.id", batch.userId(),
                            "notification.attempts", batch.attempts());
                    notifications.markRetry(batch.receiptIds(), channel, batch.attempts());
                }
            } catch (Exception e) {
                Telemetry.warn("Notification delivery failed", e, "notification.channel", channel, "user.id", batch.userId(),
                        "notification.attempts", batch.attempts());
                notifications.markRetry(batch.receiptIds(), channel, batch.attempts());
            }
        }
    }

    private String json(NotificationService.DeliveryBatch batch, String deliveryId, String type) {
        StringBuilder items = new StringBuilder();
        for (NotificationService.DeliveryItem item : batch.items()) {
            if (!items.isEmpty()) items.append(',');
            items.append("{\"id\":").append(item.id()).append(",\"resource\":\"").append(jsonEscape(item.resource()))
                    .append("\",\"action\":\"").append(jsonEscape(item.action())).append("\",\"entityId\":").append(item.entityId())
                    .append(",\"title\":\"").append(jsonEscape(item.title())).append("\",\"url\":")
                    .append(item.url() == null ? "null" : "\"" + jsonEscape(item.url()) + "\"").append('}');
        }
        return "{\"id\":\"" + deliveryId + "\",\"type\":\"" + type + "\",\"createdAt\":"
                + System.currentTimeMillis() + ",\"notifications\":[" + items + "]}";
    }

    private String jsonEscape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }
}

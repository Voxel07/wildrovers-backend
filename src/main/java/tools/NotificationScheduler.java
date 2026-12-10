package tools;

import io.quarkus.scheduler.Scheduled;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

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

    /** Deliveries to different receivers run side by side, so one slow receiver cannot hold up the rest. */
    static final int WEBHOOK_THREADS = 4;

    private final java.util.concurrent.ExecutorService webhookExecutor = java.util.concurrent.Executors.newFixedThreadPool(
            WEBHOOK_THREADS, new java.util.concurrent.ThreadFactory() {
                private final java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();

                @Override
                public Thread newThread(Runnable task) {
                    Thread thread = new Thread(task, "webhook-delivery-" + count.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                }
            });

    @PostConstruct
    void started() {
    }

    @PreDestroy
    void stopped() {
        webhookExecutor.shutdownNow();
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
            deliver(emailEvents.subList(0, 1), "EMAIL", "Wild Rovers - Event-Benachrichtigung", "event.notification");
        } else {
            java.util.List<NotificationService.DeliveryBatch> digests = notifications.dueDigestBatches("EMAIL");
            if (!digests.isEmpty()) deliver(digests.subList(0, 1), "EMAIL", "Wild Rovers - Verpasste Neuigkeiten", "notification.digest");
        }
    }

    @Scheduled(every = "${notification.webhook.delivery-interval:15s}", concurrentExecution = SKIP)
    void deliverWebhooks() {
        java.util.List<NotificationService.DeliveryBatch> events = notifications.dueEventBatches("WEBHOOK");
        java.util.List<NotificationService.DeliveryBatch> digests = notifications.dueDigestBatches("WEBHOOK");
        // One task per receiver (a receiver's own batches stay in order); up to WEBHOOK_THREADS run at once.
        java.util.Map<Long, java.util.List<Runnable>> perUser = new java.util.LinkedHashMap<>();
        for (NotificationService.DeliveryBatch batch : events) {
            perUser.computeIfAbsent(batch.userId(), id -> new java.util.ArrayList<>())
                    .add(() -> deliverOne(batch, "WEBHOOK", null, "event.notification"));
        }
        for (NotificationService.DeliveryBatch batch : digests) {
            perUser.computeIfAbsent(batch.userId(), id -> new java.util.ArrayList<>())
                    .add(() -> deliverOne(batch, "WEBHOOK", null, "notification.immediate"));
        }
        java.util.List<java.util.concurrent.Future<?>> running = new java.util.ArrayList<>();
        for (java.util.List<Runnable> work : perUser.values()) {
            running.add(webhookExecutor.submit(() -> inRequestContext(() -> work.forEach(Runnable::run))));
        }
        for (java.util.concurrent.Future<?> future : running) {
            try {
                future.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (java.util.concurrent.ExecutionException e) {
                Telemetry.warn("Webhook delivery task failed", e.getCause());
            }
        }
    }

    /** Worker threads have no request context; the persistence calls of a delivery need one. */
    private static void inRequestContext(Runnable work) {
        io.quarkus.arc.ManagedContext context = io.quarkus.arc.Arc.container().requestContext();
        boolean activated = !context.isActive();
        if (activated) context.activate();
        try {
            work.run();
        } finally {
            if (activated) context.terminate();
        }
    }

    @Scheduled(cron = "${notification.digest.cron:0 0 6 * * ?}", timeZone = "${notification.time-zone:Europe/Berlin}", concurrentExecution = SKIP)
    void deliverDailyDigest() {
        // The frequent worker drains due digests gradually so Zoho never receives
        // a 06:00 burst. This trigger remains as an explicit scheduler/health marker.
    }

    private void deliver(java.util.List<NotificationService.DeliveryBatch> batches, String channel, String subject, String eventType) {
        for (NotificationService.DeliveryBatch batch : batches) {
            deliverOne(batch, channel, subject, eventType);
        }
    }

    private void deliverOne(NotificationService.DeliveryBatch batch, String channel, String subject, String eventType) {
        try {
            boolean sent;
            if ("EMAIL".equals(channel)) {
                Telemetry.event("notification.delivery_attempt", "notification.channel", channel,
                        "user.id", batch.userId(), "notification.items", batch.items().size(), "notification.attempts", batch.attempts());
                sent = email.trySendNotificationMail(batch.email(), subject, html(batch));
            } else {
                NotificationPreferenceService.WebhookTarget target = preferences.target(batch.userId());
                if (target == null) return;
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
            // The details (addresses, host names, library messages) stay in the server log.
            io.quarkus.logging.Log.warnf("%s notification delivery for user %s failed: %s", channel, batch.userId(), e.toString());
            Telemetry.warn("Notification delivery failed", e, "notification.channel", channel, "user.id", batch.userId(),
                    "notification.attempts", batch.attempts());
            notifications.markRetry(batch.receiptIds(), channel, batch.attempts());
        }
    }

    private String html(NotificationService.DeliveryBatch batch) {
        StringBuilder rows = new StringBuilder();
        for (NotificationService.DeliveryItem item : batch.items()) {
            rows.append("<li><strong>").append(escape(item.title())).append("</strong>");
            if (item.url() != null) rows.append(" - <a href=\"").append(escape(item.url())).append("\">Ansehen</a>");
            rows.append("</li>");
        }
        return "<!doctype html><html><body><h2>Wild Rovers</h2><p>Hallo " + escape(batch.username())
                + ",</p><p>du hast folgende Neuigkeiten:</p><ul>" + rows + "</ul><p><a href=\"" + escape(frontendUrl)
                + "/Profil\">Benachrichtigungen verwalten und als gelesen markieren</a></p></body></html>";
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

    private String escape(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
    private String jsonEscape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }
}

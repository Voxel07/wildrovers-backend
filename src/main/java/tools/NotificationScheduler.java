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

    /** After this many failed mails in one run the mail server is probably down: wait for the next run. */
    static final int MAX_MAIL_FAILURES_PER_RUN = 3;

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

    /** Sends one mail per run (the provider's limit); an address that fails does not hold up the next one. */
    @Scheduled(every = "${notification.mail.delivery-interval:15s}", concurrentExecution = SKIP)
    void deliverEmails() {
        try {
            // Recipients and content are decided now, right before sending, not when the item was recorded.
            notifications.prepareDueEmails();
        } catch (Exception e) {
            Telemetry.warn("Preparing due notification e-mails failed", e);
            io.quarkus.logging.Log.warn("Preparing due notification e-mails failed", e);
        }
        int failures = 0;
        for (NotificationService.DeliveryBatch batch : notifications.dueEventBatches("EMAIL")) {
            if (deliverOne(batch, "EMAIL", "event.notification") || ++failures >= MAX_MAIL_FAILURES_PER_RUN) return;
        }
        for (NotificationService.DeliveryBatch batch : notifications.dueDigestBatches("EMAIL")) {
            if (deliverOne(batch, "EMAIL", "notification.digest") || ++failures >= MAX_MAIL_FAILURES_PER_RUN) return;
        }
    }

    @Scheduled(every = "${notification.webhook.delivery-interval:15s}", concurrentExecution = SKIP)
    void deliverWebhooks() {
        java.util.List<NotificationService.DeliveryBatch> events = notifications.dueEventBatches("WEBHOOK");
        java.util.List<NotificationService.DeliveryBatch> digests = notifications.dueDigestBatches("WEBHOOK");
        // One task per receiver (a receiver's own batches stay in order); up to WEBHOOK_THREADS run at once.
        java.util.Map<Long, java.util.List<Runnable>> perUser = new java.util.LinkedHashMap<>();
        for (NotificationService.DeliveryBatch batch : events) {
            perUser.computeIfAbsent(batch.userId(), _ -> new java.util.ArrayList<>())
                    .add(() -> deliverOne(batch, "WEBHOOK", "event.notification"));
        }
        for (NotificationService.DeliveryBatch batch : digests) {
            perUser.computeIfAbsent(batch.userId(), _ -> new java.util.ArrayList<>())
                    .add(() -> deliverOne(batch, "WEBHOOK", "notification.immediate"));
        }
        java.util.List<java.util.concurrent.Future<?>> running = new java.util.ArrayList<>();
        for (java.util.List<Runnable> work : perUser.values()) {
            running.add(webhookExecutor.submit(() -> inRequestContext(() -> work.forEach(Runnable::run))));
        }
        for (java.util.concurrent.Future<?> future : running) {
            try {
                future.get();
            } catch (InterruptedException _) {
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

    /** @return false if the attempt failed; true if it was sent or has to wait (quota, paused webhook) */
    boolean deliverOne(NotificationService.DeliveryBatch batch, String channel, String eventType) {
        try {
            boolean sent;
            if ("EMAIL".equals(channel)) {
                Telemetry.event("notification.delivery_attempt", "notification.channel", channel,
                        "user.id", batch.userId(), "notification.items", batch.items().size(), "notification.attempts", batch.attempts());
                NotificationMail.Rendered mail = "event.notification".equals(eventType)
                        ? NotificationMail.event(batch, frontendUrl)
                        : NotificationMail.digest(batch, frontendUrl);
                switch (email.trySendNotificationMail(batch.email(), mail.subject(), mail.html(), mail.text())) {
                    case SENT -> sent = true;
                    case QUOTA_REACHED -> {
                        notifications.postpone(batch.receiptIds(), channel,
                                System.currentTimeMillis() + NotificationService.QUOTA_DELAY_MS);
                        return true;
                    }
                    default -> sent = false;
                }
            } else {
                NotificationPreferenceService.WebhookTarget target = preferences.target(batch.userId());
                if (target == null) {
                    // Paused or removed: must not take up the queue until then.
                    Long resumeAt = preferences.webhookResumesAt(batch.userId());
                    if (resumeAt == null) notifications.giveUp(batch.receiptIds(), channel);
                    else notifications.postpone(batch.receiptIds(), channel, resumeAt);
                    return true;
                }
                String deliveryId = UUID.randomUUID().toString();
                int status;
                try {
                    status = webhookSender.send(target.url(), target.secret(), eventType, json(batch, deliveryId, eventType), deliveryId);
                } catch (Exception e) {
                    // A refused address, DNS failure, timeout or broken connection is a failed attempt
                    // just like a non-2xx answer: it counts towards disabling the webhook. Only the
                    // send is covered here, so an error after a successful send is never counted.
                    try {
                        preferences.recordWebhookResult(target.id(), false, WebhookSender.CONNECTION_FAILED);
                    } catch (Exception recordError) {
                        e.addSuppressed(recordError);
                    }
                    throw e;
                }
                sent = status >= 200 && status < 300;
                preferences.recordWebhookResult(target.id(), sent, "HTTP " + status);
            }
            if (sent) {
                notifications.markDelivered(batch.receiptIds(), channel);
                Telemetry.event("notification.delivered", "notification.channel", channel, "user.id", batch.userId(),
                        "notification.items", batch.items().size());
            } else {
                Telemetry.warn("Notification not accepted by its receiver", "notification.channel", channel, "user.id", batch.userId(),
                        "notification.attempts", batch.attempts());
                notifications.markRetry(batch.receiptIds(), channel, batch.attempts());
            }
            return sent;
        } catch (Exception e) {
            // The details (addresses, host names, library messages) stay in the server log.
            io.quarkus.logging.Log.warnf("%s notification delivery for user %s failed: %s", channel, batch.userId(), e.toString());
            Telemetry.warn("Notification delivery failed", e, "notification.channel", channel, "user.id", batch.userId(),
                    "notification.attempts", batch.attempts());
            notifications.markRetry(batch.receiptIds(), channel, batch.attempts());
            return false;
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

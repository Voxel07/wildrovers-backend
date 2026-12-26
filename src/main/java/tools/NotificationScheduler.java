package tools;

import tools.NotificationService.Channel;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.annotation.PreDestroy;

import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import static io.quarkus.scheduler.Scheduled.ConcurrentExecution.SKIP;

@ApplicationScoped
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
        for (NotificationService.DeliveryBatch batch : notifications.dueEventBatches(Channel.EMAIL)) {
            if (deliverOne(batch, Channel.EMAIL, "event.notification") || ++failures >= MAX_MAIL_FAILURES_PER_RUN) return;
        }
        for (NotificationService.DeliveryBatch batch : notifications.dueDigestBatches(Channel.EMAIL)) {
            if (deliverOne(batch, Channel.EMAIL, "notification.digest") || ++failures >= MAX_MAIL_FAILURES_PER_RUN) return;
        }
    }

    @Scheduled(every = "${notification.webhook.delivery-interval:15s}", concurrentExecution = SKIP)
    void deliverWebhooks() {
        java.util.List<NotificationService.DeliveryBatch> events = notifications.dueEventBatches(Channel.WEBHOOK);
        java.util.List<NotificationService.DeliveryBatch> digests = notifications.dueDigestBatches(Channel.WEBHOOK);
        // One task per receiver (a receiver's own batches stay in order); up to WEBHOOK_THREADS run at once.
        java.util.Map<Long, java.util.List<Runnable>> perUser = new java.util.LinkedHashMap<>();
        for (NotificationService.DeliveryBatch batch : events) {
            perUser.computeIfAbsent(batch.userId(), _ -> new java.util.ArrayList<>())
                    .add(() -> deliverOne(batch, Channel.WEBHOOK, "event.notification"));
        }
        for (NotificationService.DeliveryBatch batch : digests) {
            perUser.computeIfAbsent(batch.userId(), _ -> new java.util.ArrayList<>())
                    .add(() -> deliverOne(batch, Channel.WEBHOOK, "notification.immediate"));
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

    private enum Outcome { SENT, FAILED, DEFERRED }

    /** @return false if the attempt failed; true if it was sent or has to wait (quota, paused webhook) */
    boolean deliverOne(NotificationService.DeliveryBatch batch, Channel channel, String eventType) {
        try {
            Outcome outcome = channel == Channel.EMAIL ? sendMail(batch, eventType) : sendWebhook(batch, eventType);
            if (outcome == Outcome.SENT) {
                notifications.markDelivered(batch.receiptIds(), channel);
                Telemetry.event("notification.delivered", "notification.channel", channel, "user.id", batch.userId(),
                        "notification.items", batch.items().size());
            } else if (outcome == Outcome.FAILED) {
                Telemetry.warn("Notification not accepted by its receiver", "notification.channel", channel, "user.id", batch.userId(),
                        "notification.attempts", batch.attempts());
                notifications.markRetry(batch.receiptIds(), channel, batch.attempts());
            }
            return outcome != Outcome.FAILED;
        } catch (Exception e) {
            // The details (addresses, host names, library messages) stay in the server log.
            io.quarkus.logging.Log.warnf("%s notification delivery for user %s failed: %s", channel, batch.userId(), e.toString());
            Telemetry.warn("Notification delivery failed", e, "notification.channel", channel, "user.id", batch.userId(),
                    "notification.attempts", batch.attempts());
            notifications.markRetry(batch.receiptIds(), channel, batch.attempts());
            return false;
        }
    }

    private Outcome sendMail(NotificationService.DeliveryBatch batch, String eventType) {
        Telemetry.event("notification.delivery_attempt", "notification.channel", Channel.EMAIL,
                "user.id", batch.userId(), "notification.items", batch.items().size(), "notification.attempts", batch.attempts());
        NotificationMail.Rendered mail = "event.notification".equals(eventType)
                ? NotificationMail.event(batch, frontendUrl)
                : NotificationMail.digest(batch, frontendUrl);
        return switch (email.trySendNotificationMail(batch.email(), mail.subject(), mail.html(), mail.text())) {
            case SENT -> Outcome.SENT;
            case QUOTA_REACHED -> {
                notifications.postpone(batch.receiptIds(), Channel.EMAIL,
                        System.currentTimeMillis() + NotificationService.QUOTA_DELAY_MS);
                yield Outcome.DEFERRED;
            }
            default -> Outcome.FAILED;
        };
    }

    private Outcome sendWebhook(NotificationService.DeliveryBatch batch, String eventType) throws Exception {
        NotificationPreferenceService.WebhookTarget target = preferences.target(batch.userId());
        if (target == null) {
            // Paused or removed: must not take up the queue until then.
            Long resumeAt = preferences.webhookResumesAt(batch.userId());
            if (resumeAt == null) notifications.giveUp(batch.receiptIds(), Channel.WEBHOOK);
            else notifications.postpone(batch.receiptIds(), Channel.WEBHOOK, resumeAt);
            return Outcome.DEFERRED;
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
        boolean accepted = status >= 200 && status < 300;
        preferences.recordWebhookResult(target.id(), accepted, "HTTP " + status);
        return accepted ? Outcome.SENT : Outcome.FAILED;
    }

    private String json(NotificationService.DeliveryBatch batch, String deliveryId, String type) {
        ObjectNode payload = JsonNodeFactory.instance.objectNode()
                .put("id", deliveryId)
                .put("type", type)
                .put("createdAt", System.currentTimeMillis());
        ArrayNode notificationNodes = payload.putArray("notifications");
        for (NotificationService.DeliveryItem item : batch.items()) {
            notificationNodes.addObject()
                    .put("id", item.id())
                    .put("resource", item.resource())
                    .put("action", item.action())
                    .put("entityId", item.entityId())
                    .put("title", item.title())
                    .put("url", item.url());
        }
        return payload.toString();
    }
}

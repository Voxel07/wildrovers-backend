package tools;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A webhook send that throws counts as a failed attempt, like a non-2xx answer. */
class NotificationSchedulerWebhookFailureTest {

    static final long WEBHOOK_ID = 77L;

    /** recordWebhookResult calls as "id success error". */
    final List<String> recorded = new ArrayList<>();
    final List<String> retried = new ArrayList<>();
    final List<String> delivered = new ArrayList<>();

    private NotificationScheduler scheduler(WebhookSender sender) {
        NotificationScheduler scheduler = new NotificationScheduler();
        scheduler.webhookSender = sender;
        scheduler.preferences = new NotificationPreferenceService() {
            @Override
            public WebhookTarget target(Long userId) {
                return new WebhookTarget(WEBHOOK_ID, "https://hooks.example/x", "secret");
            }

            @Override
            public void recordWebhookResult(Long webhookId, boolean success, String error) {
                recorded.add(webhookId + " " + success + " " + error);
            }
        };
        scheduler.notifications = new NotificationService() {
            @Override
            public void markRetry(List<Long> receiptIds, NotificationService.Channel channel, int attempts) {
                retried.add(receiptIds + " " + channel);
            }

            @Override
            public void markDelivered(List<Long> receiptIds, NotificationService.Channel channel) {
                delivered.add(receiptIds + " " + channel);
            }
        };
        return scheduler;
    }

    private static NotificationService.DeliveryBatch batch() {
        return new NotificationService.DeliveryBatch(5L, "a@b.c", "user", List.of(1L, 2L),
                List.of(new NotificationService.DeliveryItem(9L, "EVENT", "CREATED", 3L, "Grillen", "/events",
                        0L, null, false)), 0);
    }

    private static WebhookSender throwing(Exception e) {
        return new WebhookSender() {
            @Override
            public int send(String url, String secret, String eventType, String body, String deliveryId) throws Exception {
                throw e;
            }
        };
    }

    private static WebhookSender answering(int status) {
        return new WebhookSender() {
            @Override
            public int send(String url, String secret, String eventType, String body, String deliveryId) {
                return status;
            }
        };
    }

    @Test
    void aRejectedAddressCountsAsAFailedAttemptAndIsRetried() {
        scheduler(throwing(new WebhookSender.UrlRejectedException("host x resolves to non-public address 127.0.0.1", null)))
                .deliverOne(batch(), NotificationService.Channel.WEBHOOK, "event.notification");
        assertEquals(List.of(WEBHOOK_ID + " false " + WebhookSender.CONNECTION_FAILED), recorded);
        assertEquals(List.of("[1, 2] WEBHOOK"), retried);
        assertTrue(delivered.isEmpty());
    }

    @Test
    void aTimeoutCountsAsAFailedAttemptAndIsRetried() {
        scheduler(throwing(new java.net.SocketTimeoutException("Read timed out")))
                .deliverOne(batch(), NotificationService.Channel.WEBHOOK, "event.notification");
        assertEquals(List.of(WEBHOOK_ID + " false " + WebhookSender.CONNECTION_FAILED), recorded);
        assertEquals(List.of("[1, 2] WEBHOOK"), retried);
    }

    @Test
    void aNon2xxAnswerIsStillRecordedWithItsStatus() {
        scheduler(answering(500)).deliverOne(batch(), NotificationService.Channel.WEBHOOK, "event.notification");
        assertEquals(List.of(WEBHOOK_ID + " false HTTP 500"), recorded);
        assertEquals(List.of("[1, 2] WEBHOOK"), retried);
    }

    @Test
    void aSuccessfulSendIsRecordedOnceAndNeverAsAFailure() {
        scheduler(answering(204)).deliverOne(batch(), NotificationService.Channel.WEBHOOK, "event.notification");
        assertEquals(List.of(WEBHOOK_ID + " true HTTP 204"), recorded);
        assertEquals(List.of("[1, 2] WEBHOOK"), delivered);
        assertTrue(retried.isEmpty());
    }
}

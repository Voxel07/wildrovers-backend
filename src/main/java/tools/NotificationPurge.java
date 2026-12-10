package tools;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;
import java.util.List;

/**
 * Nightly removal of old notifications. Receipts (one row per recipient) are deleted when their
 * item happened before the retention period, then the items that no receipt references any more.
 * Rows go in batches of {@value #BATCH_SIZE}, one short transaction per batch, so the purge never
 * holds locks on the notification tables for long.
 */
@ApplicationScoped
public class NotificationPurge {

    public static final int BATCH_SIZE = 1000;

    @Inject
    EntityManager em;

    @ConfigProperty(name = "notification.retention-days", defaultValue = "180")
    int retentionDays;

    /** 04:30 Europe/Berlin by default (see NOTIFICATION_PURGE_CRON). */
    @Scheduled(cron = "${notification.purge.cron:0 30 4 * * ?}",
            timeZone = "${notification.time-zone:Europe/Berlin}",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void scheduledPurge() {
        try {
            long cutoff = System.currentTimeMillis() - Duration.ofDays(Math.max(1, retentionDays)).toMillis();
            int[] deleted = purgeOlderThan(cutoff);
            Telemetry.event("notification.purged", "notification.receipts.deleted", deleted[0],
                    "notification.items.deleted", deleted[1]);
        } catch (Exception e) {
            Telemetry.error("Notification purge failed", e);
        }
    }

    /**
     * Deletes the receipts of items that occurred before {@code cutoffMillis}, then those items
     * once no receipt is left.
     *
     * @return {receipts deleted, items deleted}
     */
    public int[] purgeOlderThan(long cutoffMillis) {
        int receipts = 0;
        int items = 0;
        int batch;
        do {
            batch = QuarkusTransaction.requiringNew().call(() -> deleteBatch(
                    "SELECT r.id FROM NotificationReceipt r WHERE r.item.occurredAt < :cutoff ORDER BY r.id",
                    "DELETE FROM NotificationReceipt r WHERE r.id IN (:ids)", cutoffMillis));
            receipts += batch;
        } while (batch == BATCH_SIZE);
        do {
            batch = QuarkusTransaction.requiringNew().call(() -> deleteBatch(
                    "SELECT i.id FROM NotificationItem i WHERE i.occurredAt < :cutoff AND NOT EXISTS ("
                            + "SELECT 1 FROM NotificationReceipt r WHERE r.item = i) ORDER BY i.id",
                    "DELETE FROM NotificationItem i WHERE i.id IN (:ids)", cutoffMillis));
            items += batch;
        } while (batch == BATCH_SIZE);
        return new int[] { receipts, items };
    }

    private int deleteBatch(String selectIds, String delete, long cutoffMillis) {
        List<Long> ids = em.createQuery(selectIds, Long.class)
                .setParameter("cutoff", cutoffMillis)
                .setMaxResults(BATCH_SIZE)
                .getResultList();
        if (ids.isEmpty()) return 0;
        em.createQuery(delete).setParameter("ids", ids).executeUpdate();
        return ids.size();
    }
}

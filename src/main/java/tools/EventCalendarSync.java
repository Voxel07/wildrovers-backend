package tools;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import model.EventCalendarEntry;
import orm.EventOrm;

import static io.quarkus.scheduler.Scheduled.ConcurrentExecution.SKIP;

/**
 * Mirrors Wild Rovers events after their database transaction commits. A request only
 * {@linkplain #enqueueSync enqueues} the event id and returns at once; one background worker
 * thread talks to the remote calendar, so no request thread ever waits for it or for a lock.
 * The scheduler retries calendar changes that could not be sent (the pending/retry columns make
 * the work resumable), also through that single worker.
 */
@ApplicationScoped
public class EventCalendarSync {

    /** Requests queue their sync right after the commit; the retry leaves those alone for a while. */
    private static final long RETRY_GRACE_MILLIS = 2 * 60 * 1000L;

    @Inject
    EventOrm eventOrm;

    @Inject
    DiyCalendarService calendar;

    /**
     * The only thread that performs remote calendar calls, so writes are serialised without a
     * lock that request threads could wait on. The persisted key and original create payload also
     * make retries safe if the calendar accepted a request before a timeout.
     */
    private final java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "event-calendar-sync");
        thread.setDaemon(true);
        return thread;
    });

    @jakarta.annotation.PreDestroy
    void stopped() {
        worker.shutdownNow();
    }

    /** Queues a create/update of the event's calendar entry; returns immediately. */
    public void enqueueSync(Long eventId) {
        enqueue(() -> sync(eventId), "event.id", eventId);
    }

    /** Queues the removal of the event's calendar entry; returns immediately. */
    public void enqueueDelete(Long eventId) {
        enqueue(() -> delete(eventId), "event.id", eventId);
    }

    private java.util.concurrent.Future<?> enqueue(Runnable task, String key, Object value) {
        if (!calendar.isConfigured()) return java.util.concurrent.CompletableFuture.completedFuture(null);
        try {
            return worker.submit(() -> inRequestContext(task));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // Shutting down: the pending marker stays in the database and the next start retries it.
            Telemetry.warn("Calendar sync not queued", e, key, value);
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
    }

    /** The worker thread has no request context; the persistence calls of a sync need one. */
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

    /**
     * Performs the remote sync on the calling thread. Request handlers use {@link #enqueueSync};
     * only the worker (and tests) call this directly.
     */
    public void sync(Long eventId) {
        if (!calendar.isConfigured()) return;
        try {
            EventOrm.CalendarSyncWork work = eventOrm.stageCalendarSync(eventId, calendar.targetCalendar(), calendar::payload);
            if (work == null) return;
            EventCalendarEntry entry = work.entry();
            String remoteId = entry.getCalendarEventId();
            if (remoteId == null) {
                remoteId = calendar.createEvent(entry);
            }
            if (!work.payload().equals(entry.getCreatePayload())
                    && !calendar.updateEvent(entry.getCalendarId(), remoteId, work.payload())) {
                // The remote event was removed. The next retry stages a new create.
                eventOrm.clearCalendarEntry(entry, false);
                return;
            }
            eventOrm.markCalendarSynced(work, remoteId);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Telemetry.error("Calendar sync failed; will retry", e, "event.id", eventId);
        }
    }

    /** Performs the remote deletion on the calling thread; request handlers use {@link #enqueueDelete}. */
    public void delete(Long eventId) {
        if (!calendar.isConfigured()) return;
        try {
            EventCalendarEntry entry = eventOrm.findCalendarDeletion(eventId);
            if (entry == null) return;
            // Recover the ID if the event was deleted while its create was unconfirmed.
            String remoteId = entry.getCalendarEventId();
            if (remoteId == null) {
                remoteId = calendar.createEvent(entry);
            }
            calendar.deleteEvent(entry.getCalendarId(), remoteId);
            eventOrm.clearCalendarEntry(entry, true);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Telemetry.error("Calendar delete failed; will retry", e, "event.id", eventId);
        }
    }

    @Scheduled(every = "${events.calendar.retry-interval:5m}", delayed = "1m", concurrentExecution = SKIP)
    void retryPending() {
        if (!calendar.isConfigured()) return;
        // Everything runs on the single worker; this scheduler thread (not a request thread) waits for it.
        java.util.List<java.util.concurrent.Future<?>> queued = new java.util.ArrayList<>();
        for (Long id : eventOrm.getPendingCalendarDeletionIds()) {
            queued.add(enqueue(() -> delete(id), "event.id", id));
        }
        for (Long id : eventOrm.getPendingCalendarSyncIds(System.currentTimeMillis() - RETRY_GRACE_MILLIS)) {
            queued.add(enqueue(() -> sync(id), "event.id", id));
        }
        for (java.util.concurrent.Future<?> future : queued) {
            try {
                future.get();
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return;
            } catch (java.util.concurrent.ExecutionException e) {
                Telemetry.warn("Calendar retry failed", e.getCause());
            }
        }
    }
}

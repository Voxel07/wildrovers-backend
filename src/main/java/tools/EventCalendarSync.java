package tools;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import model.EventCalendarEntry;
import orm.EventOrm;

import static io.quarkus.scheduler.Scheduled.ConcurrentExecution.SKIP;

/**
 * Mirrors Wild Rovers events after their database transaction commits.
 * The scheduler retries calendar changes that could not be sent immediately.
 */
@ApplicationScoped
public class EventCalendarSync {

    /** The request thread syncs right after the commit; the retry leaves those alone for a while. */
    private static final long RETRY_GRACE_MILLIS = 2 * 60 * 1000L;

    @Inject
    EventOrm eventOrm;

    @Inject
    DiyCalendarService calendar;

    /**
     * Serialises remote writes from requests and the scheduler. The persisted key and original
     * create payload also make retries safe if the calendar accepted a request before a timeout.
     */
    public synchronized void sync(Long eventId) {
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
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Telemetry.error("Calendar sync failed; will retry", e, "event.id", eventId);
        }
    }

    public synchronized void delete(Long eventId) {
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
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Telemetry.error("Calendar delete failed; will retry", e, "event.id", eventId);
        }
    }

    @Scheduled(every = "${events.calendar.retry-interval:5m}", delayed = "1m", concurrentExecution = SKIP)
    void retryPending() {
        if (!calendar.isConfigured()) return;
        for (Long id : eventOrm.getPendingCalendarDeletionIds()) {
            delete(id);
        }
        for (Long id : eventOrm.getPendingCalendarSyncIds(System.currentTimeMillis() - RETRY_GRACE_MILLIS)) {
            sync(id);
        }
    }
}

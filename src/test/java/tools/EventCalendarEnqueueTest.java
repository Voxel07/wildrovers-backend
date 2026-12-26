package tools;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.TestResourceScope;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import model.Event;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B6: a request only queues the calendar sync; a slow calendar never holds the request thread. */
@QuarkusTest
@WithTestResource(value = CalendarStub.class, scope = TestResourceScope.MATCHING_RESOURCES)
class EventCalendarEnqueueTest {
    @Inject EntityManager em;
    @Inject EventCalendarSync calendarSync;
    @Inject orm.EventOrm eventOrm;

    @Test
    void enqueuingReturnsImmediatelyWhileTheWorkerTalksToTheSlowCalendar() throws Exception {
        long id = QuarkusTransaction.requiringNew().call(() -> {
            Event event = new Event();
            event.setTitle("Queued event");
            event.setDescription("<p>x</p>");
            event.setLocation("Club room");
            event.setEventDate(LocalDateTime.of(2041, 1, 10, 12, 0));
            em.persist(event);
            return event.getId();
        });

        CalendarStub.requests.clear();
        CalendarStub.responder = exchange -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            CalendarStub.created(exchange);
        };

        long started = System.nanoTime();
        calendarSync.enqueueSync(id);
        calendarSync.enqueueSync(id);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;
        assertTrue(elapsedMillis < 500, "enqueue took " + elapsedMillis + " ms");

        long deadline = System.currentTimeMillis() + 15_000;
        while (CalendarStub.requests.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50);
        assertTrue(!CalendarStub.requests.isEmpty(), "the worker thread must call the calendar");
        assertEquals("POST", CalendarStub.requests.getFirst().method());

        // Let both syncs finish and remove the event: the calendar tests share one application.
        while (CalendarStub.requests.size() < 2 && System.currentTimeMillis() < deadline) Thread.sleep(50);
        while (pending(id) && System.currentTimeMillis() < deadline) Thread.sleep(50);
        CalendarStub.responder = exchange -> exchange.sendResponseHeaders(204, -1);
        eventOrm.deleteEvent(id);
        calendarSync.delete(id);
    }

    private boolean pending(long id) {
        return QuarkusTransaction.requiringNew().call(() -> em.find(Event.class, id).getCalendarSyncRequested() != null);
    }
}

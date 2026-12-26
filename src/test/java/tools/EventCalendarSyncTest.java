package tools;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.TestResourceScope;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.persistence.EntityManager;
import model.Event;
import org.junit.jupiter.api.Test;
import orm.EventOrm;

import java.io.StringReader;
import java.time.LocalDateTime;
import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@WithTestResource(value = CalendarStub.class, scope = TestResourceScope.MATCHING_RESOURCES)
class EventCalendarSyncTest {
    @Inject EntityManager em;
    @Inject EventOrm eventOrm;
    @Inject EventCalendarSync calendarSync;

    @Test
    void retriesAnUnconfirmedCreateWithTheSamePayloadAndRetriesDeletion() {
        Event initial = event("Winter & summer");
        String notes = "Training & planning. ".repeat(35).strip();
        initial.setDescription(notes);
        long id = QuarkusTransaction.requiringNew().call(() -> {
            em.persist(initial);
            return initial.getId();
        });

        CalendarStub.requests.clear();
        // The first create and the first deletion fail.
        CalendarStub.responder = exchange -> {
            switch (CalendarStub.requests.size()) {
                case 1, 4 -> exchange.sendResponseHeaders(503, -1);
                case 2, 3 -> CalendarStub.created(exchange);
                case 5 -> exchange.sendResponseHeaders(204, -1);
                default -> exchange.sendResponseHeaders(500, -1);
            }
        };

        // No pending marker on this pre-existing event. The scheduler discovers it for backfill.
        calendarSync.retryPending();
        eventOrm.updateEvent(id, event("New title"), null, null, null);
        calendarSync.sync(id);
        eventOrm.deleteEvent(id);
        calendarSync.delete(id);
        calendarSync.retryPending();

        var requests = CalendarStub.requests;
        assertEquals(List.of("POST", "POST", "PUT", "DELETE", "DELETE"),
                requests.stream().map(CalendarStub.Request::method).toList());
        assertTrue(requests.stream().allMatch(request -> "Bearer test-admin-token".equals(request.authorization())));
        assertTrue(requests.stream().allMatch(request -> ("calendar=" + CalendarStub.CALENDAR_ID).equals(request.query())));
        assertNotNull(requests.getFirst().key());
        assertEquals(requests.getFirst(), requests.get(1));
        assertEquals("/api/v1/events", requests.getFirst().path());
        for (CalendarStub.Request request : requests.subList(2, 5)) {
            assertEquals("/api/v1/events/" + CalendarStub.EVENT_ID, request.path());
        }
        try (var json = Json.createReader(new StringReader(requests.getFirst().body()))) {
            var payload = json.readObject();
            assertEquals("Winter & summer", payload.getString("title"));
            assertEquals(notes, payload.getString("description"));
            assertEquals("2040-01-10T12:00:00+01:00", payload.getString("starts_at"));
            assertEquals("2040-01-10T14:00:00+01:00", payload.getString("ends_at"));
        }
        try (var json = Json.createReader(new StringReader(requests.get(2).body()))) {
            assertEquals("New title", json.readObject().getString("title"));
        }
        assertTrue(eventOrm.getPendingCalendarDeletionIds().isEmpty());
    }

    @Test
    void exposesTheRunningBackendVersionToAnonymousVisitors() {
        given().get("/version").then().statusCode(200)
                .header("Cache-Control", "no-store").body("version", is("v-test-backend"));
    }

    private Event event(String title) {
        var event = new Event();
        event.setTitle(title);
        event.setDescription("Training & planning");
        event.setLocation("Club room");
        event.setEventDate(LocalDateTime.of(2040, 1, 10, 12, 0));
        return event;
    }
}

package tools;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.persistence.EntityManager;
import model.Event;
import org.junit.jupiter.api.Test;
import orm.EventOrm;

import java.io.IOException;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@QuarkusTestResource(value = EventCalendarSyncTest.CalendarStub.class, restrictToAnnotatedClass = true)
class EventCalendarSyncTest {
    @Inject EntityManager em;
    @Inject EventOrm eventOrm;
    @Inject EventCalendarSync calendarSync;

    @Test
    void retriesAnUnconfirmedCreateWithTheSamePayloadAndRetriesDeletion() {
        Event initial = event("Winter &amp; summer");
        String notes = "Training & planning. ".repeat(35).strip();
        initial.setDescription("<p>" + notes.replace("&", "&amp;") + "</p>");
        long id = QuarkusTransaction.requiringNew().call(() -> {
            initial.setGoogleCalendarEventId("legacy-google-id");
            em.persist(initial);
            return initial.getId();
        });

        // No pending marker on this pre-existing event. The scheduler discovers it for backfill.
        calendarSync.retryPending();
        eventOrm.updateEvent(id, event("New title"), null, null, null);
        calendarSync.sync(id);
        eventOrm.deleteEvent(id);
        calendarSync.delete(id);
        calendarSync.retryPending();

        var requests = CalendarStub.requests;
        assertEquals(List.of("POST", "POST", "PUT", "DELETE", "DELETE"),
                requests.stream().map(Request::method).toList());
        assertTrue(requests.stream().allMatch(request -> "Bearer test-admin-token".equals(request.authorization())));
        assertTrue(requests.stream().allMatch(request -> ("calendar=" + CalendarStub.CALENDAR_ID).equals(request.query())));
        assertNotNull(requests.getFirst().key());
        assertEquals(requests.getFirst(), requests.get(1));
        assertEquals("/api/v1/events", requests.getFirst().path());
        for (Request request : requests.subList(2, 5)) {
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
        event.setDescription("<p>Training &amp; planning</p>");
        event.setLocation("Club room");
        event.setEventDate(LocalDateTime.of(2040, 1, 10, 12, 0));
        return event;
    }

    record Request(String method, String path, String query, String key, String authorization, String body) {}

    public static class CalendarStub implements QuarkusTestResourceLifecycleManager {
        static final String EVENT_ID = "97173b70-f0c9-4c86-b612-9906fb6d58de";
        static final String CALENDAR_ID = "3334141c-71cc-4ceb-afbf-1c996941cfe8";
        static final List<Request> requests = new CopyOnWriteArrayList<>();
        private HttpServer server;

        @Override
        public Map<String, String> start() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            server.createContext("/api/v1/events", this::respond);
            server.start();
            return Map.of("events.calendar.url", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "events.calendar.token", "test-admin-token",
                    "events.calendar.id", CALENDAR_ID,
                    "app.release-version", "v-test-backend",
                    "quarkus.scheduler.enabled", "false");
        }

        private void respond(HttpExchange exchange) throws IOException {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        exchange.getRequestURI().getQuery(),
                        headers.getFirst("Idempotency-Key"), headers.getFirst("Authorization"),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));

                switch (requests.size()) {
                    case 1, 4 -> exchange.sendResponseHeaders(503, -1);
                    case 2, 3 -> {
                        byte[] body = ("{\"id\":\"" + EVENT_ID + "\"}").getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    }
                    case 5 -> exchange.sendResponseHeaders(204, -1);
                    default -> exchange.sendResponseHeaders(500, -1);
                }
            }
        }

        @Override
        public void stop() {
            if (server != null) server.stop(0);
            requests.clear();
        }
    }
}

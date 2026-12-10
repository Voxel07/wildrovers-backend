package tools;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import model.Event;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B6: a request only queues the calendar sync; a slow calendar never holds the request thread. */
@QuarkusTest
@QuarkusTestResource(value = EventCalendarEnqueueTest.SlowCalendar.class, restrictToAnnotatedClass = true)
class EventCalendarEnqueueTest {
    @Inject EntityManager em;
    @Inject EventCalendarSync calendarSync;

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

        long started = System.nanoTime();
        calendarSync.enqueueSync(id);
        calendarSync.enqueueSync(id);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;
        assertTrue(elapsedMillis < 500, "enqueue took " + elapsedMillis + " ms");

        long deadline = System.currentTimeMillis() + 15_000;
        while (SlowCalendar.requests.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50);
        assertTrue(!SlowCalendar.requests.isEmpty(), "the worker thread must call the calendar");
        assertEquals("POST", SlowCalendar.requests.getFirst());
    }

    public static class SlowCalendar implements QuarkusTestResourceLifecycleManager {
        static final List<String> requests = new CopyOnWriteArrayList<>();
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
                    "events.calendar.token", "test-token",
                    "events.calendar.id", "3334141c-71cc-4ceb-afbf-1c996941cfe8",
                    "quarkus.scheduler.enabled", "false");
        }

        private void respond(HttpExchange exchange) throws IOException {
            try (exchange) {
                requests.add(exchange.getRequestMethod());
                exchange.getRequestBody().readAllBytes();
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                byte[] body = "{\"id\":\"97173b70-f0c9-4c86-b612-9906fb6d58de\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        }

        @Override
        public void stop() {
            if (server != null) server.stop(0);
            requests.clear();
        }
    }
}

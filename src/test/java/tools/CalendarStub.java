package tools;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Fake DIY Calendar shared by the calendar tests, so they share one application boot. Each test
 * clears {@link #requests} and sets {@link #responder} before it triggers a call.
 */
public class CalendarStub implements QuarkusTestResourceLifecycleManager {
    static final String EVENT_ID = "97173b70-f0c9-4c86-b612-9906fb6d58de";
    static final String CALENDAR_ID = "3334141c-71cc-4ceb-afbf-1c996941cfe8";
    static final List<Request> requests = new CopyOnWriteArrayList<>();
    static volatile Responder responder;
    private HttpServer server;

    record Request(String method, String path, String query, String key, String authorization, String body) {}

    interface Responder {
        void respond(HttpExchange exchange) throws IOException;
    }

    static void created(HttpExchange exchange) throws IOException {
        byte[] body = ("{\"id\":\"" + EVENT_ID + "\"}").getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public Map<String, String> start() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/api/v1/events", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        exchange.getRequestURI().getQuery(),
                        headers.getFirst("Idempotency-Key"), headers.getFirst("Authorization"),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                responder.respond(exchange);
            }
        });
        server.start();
        return Map.of("events.calendar.url", "http://127.0.0.1:" + server.getAddress().getPort(),
                "events.calendar.token", "test-admin-token",
                "events.calendar.id", CALENDAR_ID,
                "app.release-version", "v-test-backend",
                "quarkus.scheduler.enabled", "false");
    }

    @Override
    public void stop() {
        if (server != null) server.stop(0);
        requests.clear();
    }
}

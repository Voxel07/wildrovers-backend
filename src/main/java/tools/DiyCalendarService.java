package tools;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.json.Json;
import model.Event;
import model.EventCalendarEntry;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.owasp.html.Encoding;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class DiyCalendarService {
    @ConfigProperty(name = "events.calendar.url")
    Optional<String> calendarUrl;

    @ConfigProperty(name = "events.calendar.token")
    Optional<String> token;

    @ConfigProperty(name = "events.calendar.id", defaultValue = "shared")
    String calendarId;

    @ConfigProperty(name = "notification.time-zone", defaultValue = "Europe/Berlin")
    ZoneId timeZone;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public boolean isConfigured() {
        return calendarUrl.filter(url -> !url.isBlank()).isPresent()
                && token.filter(value -> !value.isBlank()).isPresent();
    }

    String targetCalendar() {
        return calendarId;
    }

    String payload(Event event) {
        var start = event.getEventDate().atZone(timeZone).toOffsetDateTime().truncatedTo(ChronoUnit.SECONDS);
        var end = event.getEventEndDate() == null
                ? event.getEventDate().plusHours(2).atZone(timeZone).toOffsetDateTime()
                : event.getEventEndDate().atZone(timeZone).toOffsetDateTime();
        end = end.truncatedTo(ChronoUnit.SECONDS);
        if (!end.isAfter(start)) {
            end = start.plusSeconds(1);
        }

        // Event descriptions are stored as sanitised HTML. Calendar descriptions are plain text.
        String description = event.getDescription() == null ? "" : Encoding.decodeHtml(event.getDescription()
                .replaceAll("(?i)<(?:br\\b[^>]*|/(?:p|div|li|tr|blockquote|h[1-6]))>", "\n")
                .replaceAll("<[^>]+>", ""), false);
        if (event.getForumPostUrl() != null && !event.getForumPostUrl().isBlank()) {
            description += "\n\nDiskussion im Forum: " + event.getForumPostUrl();
        }
        String location = event.getLocation() == null ? "" : Encoding.decodeHtml(event.getLocation(), false);

        return Json.createObjectBuilder()
                .add("title", calendarText(Encoding.decodeHtml(event.getTitle(), false), 160))
                .add("description", calendarText(description, 4000))
                .add("location", calendarText(location, 250))
                .add("starts_at", start.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                .add("ends_at", end.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                .build().toString();
    }

    private static String calendarText(String text, int limit) {
        String cleaned = text.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", "").strip();
        int length = cleaned.codePointCount(0, cleaned.length());
        return cleaned.substring(0, cleaned.offsetByCodePoints(0, Math.min(length, limit)));
    }

    @WithSpan
    public String createEvent(EventCalendarEntry entry) throws IOException, InterruptedException {
        var response = send(request(entry.getCalendarId(), "")
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", entry.getRequestKey())
                .POST(HttpRequest.BodyPublishers.ofString(entry.getCreatePayload())));
        if (response.statusCode() != 200 && response.statusCode() != 201) {
            throw requestFailed("create", response.statusCode());
        }
        try (var reader = Json.createReader(new StringReader(response.body()))) {
            return UUID.fromString(reader.readObject().getString("id")).toString();
        }
    }

    @WithSpan
    public boolean updateEvent(String calendar, String id, String payload) throws IOException, InterruptedException {
        var response = send(request(calendar, "/" + id)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(payload)));
        if (response.statusCode() == 404) return false;
        if (response.statusCode() != 200) throw requestFailed("update", response.statusCode());
        return true;
    }

    @WithSpan
    public void deleteEvent(String calendar, String id) throws IOException, InterruptedException {
        var response = send(request(calendar, "/" + id).DELETE());
        if (response.statusCode() != 204 && response.statusCode() != 404) {
            throw requestFailed("delete", response.statusCode());
        }
    }

    private HttpRequest.Builder request(String calendar, String path) {
        String base = calendarUrl.orElseThrow().strip().replaceFirst("/+$", "");
        String query = "?calendar=" + URLEncoder.encode(calendar, StandardCharsets.UTF_8);
        return HttpRequest.newBuilder(URI.create(base + "/api/v1/events" + path + query))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + token.orElseThrow());
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static IOException requestFailed(String operation, int status) {
        return new IOException("DIY Calendar " + operation + " failed with HTTP " + status);
    }
}

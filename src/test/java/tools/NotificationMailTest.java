package tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/** Links in notification mails keep their colours in mail clients that recolour links. */
class NotificationMailTest {

    private static final Pattern LINK = Pattern.compile(
            "<a href=\"[^\"]*\" style=\"[^\"]*color:(#[0-9a-f]{6});\"><span style=\"color:(#[0-9a-f]{6});\">");

    private static NotificationService.DeliveryBatch batch(NotificationService.DeliveryItem... items) {
        return new NotificationService.DeliveryBatch(1L, "camo@example.org", "camo", List.of(), List.of(items), 0);
    }

    @Test
    void digestLinksCarryTheirColourOnAnInnerSpan() {
        String html = NotificationMail.digest(batch(
                new NotificationService.DeliveryItem(1L, "SIGNUP", "CREATED", 5L, "Neue Registrierung: Toastbrot.TV",
                        "https://wild-rovers.de/Benutzerverwaltung", 1_765_000_000_000L, null, false),
                new NotificationService.DeliveryItem(2L, "SIGNUP", "CREATED", 6L, "Neue Registrierung: Luca1234",
                        "https://wild-rovers.de/Benutzerverwaltung", 1_765_000_100_000L, null, false)),
                "https://wild-rovers.de").html();

        assertEquals(html.split("<a ", -1).length - 1, LINK.matcher(html).results().count(),
                "every link has its colour on the link and on a span inside");
        Matcher m = LINK.matcher(html);
        while (m.find()) assertEquals(m.group(1), m.group(2));
        assertTrue(html.contains("color:#ff9800;\"><span style=\"color:#ff9800;\">Ansehen&nbsp;&rsaquo;"));
        assertTrue(html.contains("color:#1e1e1e;\"><span style=\"color:#1e1e1e;\">Zur Website"));
        assertTrue(html.contains("color:#cfd8dc;\"><span style=\"color:#cfd8dc;\">Benachrichtigungen verwalten"));
        assertTrue(html.contains("<style>a{color:inherit;}"));
        assertTrue(html.contains("seit deinem letzten Besuch auf der Seite ist Folgendes passiert:"));
        preview(html);
    }

    /** {@code -Dmail.preview=file.html} writes the mail to look at in a browser. */
    private static void preview(String html) {
        String target = System.getProperty("mail.preview");
        if (target == null || target.isBlank()) return;
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of(target), html);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    void eventButtonKeepsItsTextColour() {
        String html = NotificationMail.event(batch(
                new NotificationService.DeliveryItem(3L, "EVENT", "CREATED", 7L, "Beerzone",
                        "https://wild-rovers.de/Events/7", 1_765_000_000_000L, 1_766_000_000_000L, true)),
                "https://wild-rovers.de").html();
        assertTrue(html.contains("<span style=\"color:#1e1e1e;\">Zu- oder absagen</span>"));
    }
}

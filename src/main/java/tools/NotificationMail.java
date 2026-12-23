package tools;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders notification e-mails (daily news digest and single event mails).
 * The markup is table based with inline styles so it survives mail clients that strip
 * {@code <style>} blocks; colours follow the other Wild Rovers mails.
 */
final class NotificationMail {
    private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM., HH:mm 'Uhr'", Locale.GERMAN);
    private static final DateTimeFormatter EVENT_DAY = DateTimeFormatter.ofPattern("EEEE, dd.MM.yyyy", Locale.GERMAN);
    private static final DateTimeFormatter EVENT_TIME = DateTimeFormatter.ofPattern("HH:mm 'Uhr'", Locale.GERMAN);

    private static final String PAGE = "#0d1117";
    private static final String CARD = "#1e1e1e";
    private static final String ROW = "#262626";
    private static final String BORDER = "#2f2f2f";
    private static final String ACCENT = "#ff9800";
    private static final String TEXT = "#e6e6e6";
    private static final String MUTED = "#9aa5ad";
    /** Footer link: lighter than the footer text, so it reads as a link on the dark card. */
    private static final String FOOTER_LINK = "#cfd8dc";
    private static final String BUTTON_TEXT = "#1e1e1e";
    private static final String FONT = "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";

    /** Section order and headings of the digest. */
    private static final Map<String, String> SECTIONS = new LinkedHashMap<>();
    static {
        SECTIONS.put("EVENT", "Events");
        SECTIONS.put("FORUM_REPLY", "Antworten & Erwähnungen");
        SECTIONS.put("FORUM", "Forum");
        SECTIONS.put("GALLERY", "Galerie");
        SECTIONS.put("SIGNUP", "Neue Registrierungen");
    }

    private NotificationMail() {
    }

    record Rendered(String subject, String html, String text) {
    }

    static Rendered digest(NotificationService.DeliveryBatch batch, String frontendUrl) {
        List<NotificationService.DeliveryItem> items = batch.items();
        int count = items.size();
        String subject = "Wild Rovers - " + (count == 1 ? "1 Neuigkeit" : count + " Neuigkeiten");

        Map<String, List<NotificationService.DeliveryItem>> grouped = new LinkedHashMap<>();
        for (String resource : SECTIONS.keySet())
            grouped.put(resource, new ArrayList<>());
        for (NotificationService.DeliveryItem item : items)
            grouped.computeIfAbsent(item.resource(), _ -> new ArrayList<>()).add(item);

        StringBuilder body = new StringBuilder();
        StringBuilder text = new StringBuilder();
        // The digest holds only news not yet seen on the site, so it speaks of the last visit.
        body.append(paragraph("Hallo <strong style=\"color:" + TEXT + ";\">" + escape(batch.username())
                + "</strong>,<br>seit deinem letzten Besuch auf der Seite ist Folgendes passiert:"));
        text.append("Hallo ").append(nullToEmpty(batch.username()))
                .append(",\n\nseit deinem letzten Besuch auf der Seite ist Folgendes passiert:\n");

        for (Map.Entry<String, List<NotificationService.DeliveryItem>> section : grouped.entrySet()) {
            if (section.getValue().isEmpty())
                continue;
            String heading = SECTIONS.getOrDefault(section.getKey(), section.getKey());
            body.append(sectionHeading(heading, section.getValue().size()));
            text.append("\n").append(heading.toUpperCase(Locale.GERMAN)).append("\n");
            for (NotificationService.DeliveryItem item : section.getValue()) {
                body.append(itemRow(item));
                text.append("- ").append(actionLabel(item)).append(": ").append(displayTitle(item));
                if (linkable(item))
                    text.append("\n  ").append(item.url());
                text.append("\n");
            }
        }

        body.append(button("Zur Website", frontendUrl));
        String preheader = preheader(items);
        return new Rendered(subject, page(subject, preheader, "Deine Neuigkeiten", body.toString(), frontendUrl),
                text + footerText(frontendUrl));
    }

    static Rendered event(NotificationService.DeliveryBatch batch, String frontendUrl) {
        NotificationService.DeliveryItem item = batch.items().getFirst();
        boolean deleted = "DELETED".equals(item.action());
        String label = actionLabel(item);
        String subject = "Wild Rovers - " + label + ": " + nullToEmpty(item.title());

        StringBuilder body = new StringBuilder();
        StringBuilder text = new StringBuilder();
        body.append(paragraph("Hallo <strong style=\"color:" + TEXT + ";\">" + escape(batch.username()) + "</strong>,"));
        text.append("Hallo ").append(nullToEmpty(batch.username())).append(",\n\n");

        // Event card
        body.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" "
                + "style=\"background:" + ROW + ";border:1px solid " + BORDER + ";border-left:4px solid "
                + (deleted ? "#e57373" : ACCENT) + ";border-radius:10px;margin:8px 0 24px;\"><tr><td style=\"padding:20px 22px;\">");
        body.append(tag(label, deleted ? "#e57373" : ACCENT));
        body.append("<div style=\"font-family:" + FONT + ";font-size:22px;line-height:1.3;font-weight:700;color:" + TEXT
                + ";margin:10px 0 6px;" + (deleted ? "text-decoration:line-through;" : "") + "\">" + escape(item.title()) + "</div>");
        text.append(label).append(": ").append(nullToEmpty(item.title())).append("\n");
        if (item.eventStartAt() != null) {
            var start = Instant.ofEpochMilli(item.eventStartAt()).atZone(ZONE);
            String day = EVENT_DAY.format(start);
            String time = EVENT_TIME.format(start);
            body.append("<div style=\"font-family:" + FONT + ";font-size:15px;color:" + MUTED + ";\">&#128197;&nbsp; "
                    + escape(day) + " &middot; " + escape(time) + "</div>");
            text.append(day).append(", ").append(time).append("\n");
        }
        body.append("</td></tr></table>");

        String message;
        if (deleted)
            message = "Dieses Event wurde abgesagt und findet nicht statt.";
        else if (item.requiresResponse())
            message = "UPDATED".equals(item.action())
                    ? "Am Event hat sich etwas geändert. Bitte gib kurz Bescheid, ob du dabei bist."
                    : "Bitte gib kurz Bescheid, ob du dabei bist.";
        else if ("UPDATED".equals(item.action()))
            message = "Am Event hat sich etwas geändert. Bitte prüfe, ob deine Antwort noch passt.";
        else
            message = "Alle Details findest du auf der Website.";
        body.append(paragraph(escape(message)));
        text.append("\n").append(message).append("\n");

        if (!deleted && item.url() != null) {
            body.append(button(item.requiresResponse() ? "Zu- oder absagen" : "Event ansehen", item.url()));
            text.append(item.url()).append("\n");
        }
        return new Rendered(subject, page(subject, message, "Event-Benachrichtigung", body.toString(), frontendUrl),
                text + footerText(frontendUrl));
    }

    // --- building blocks -------------------------------------------------------------------

    private static String page(String title, String preheader, String kicker, String content, String frontendUrl) {
        String today = DateTimeFormatter.ofPattern("dd.MM.yyyy").format(Instant.now().atZone(ZONE));
        return "<!DOCTYPE html><html lang=\"de\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"color-scheme\" content=\"dark\"><meta name=\"supported-color-schemes\" content=\"dark\">"
                + "<title>" + escape(title) + "</title>"
                // Mail clients give links their own colours (blue, or pink when visited); the colour
                // also sits on a span inside every link (see link()), these rules cover the rest.
                + "<style>a{color:inherit;}"
                + "a[x-apple-data-detectors]{color:inherit!important;text-decoration:none!important;}"
                + "u+#body a,#MessageViewBody a{color:inherit;text-decoration:none;}</style></head>"
                + "<body id=\"body\" style=\"margin:0;padding:0;background:" + PAGE + ";\">"
                // Hidden preview text shown next to the subject in the inbox.
                + "<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;color:" + PAGE + ";\">"
                + escape(preheader) + "&#847;&zwnj;&nbsp;&#847;&zwnj;&nbsp;&#847;&zwnj;&nbsp;</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"" + PAGE
                + "\" style=\"background:" + PAGE + ";\"><tr><td align=\"center\" style=\"padding:32px 12px;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" "
                + "style=\"max-width:600px;background:" + CARD + ";border:1px solid " + BORDER + ";border-radius:14px;\">"
                // Header
                + "<tr><td style=\"padding:26px 32px 22px;border-bottom:3px solid " + ACCENT + ";\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>"
                + "<td style=\"font-family:" + FONT + ";font-size:24px;font-weight:800;letter-spacing:1px;color:" + ACCENT
                + ";\">WILD ROVERS</td>"
                + "<td align=\"right\" style=\"font-family:" + FONT + ";font-size:12px;color:" + MUTED
                + ";text-transform:uppercase;letter-spacing:1px;\">" + escape(kicker) + "<br>" + today + "</td>"
                + "</tr></table></td></tr>"
                // Content
                + "<tr><td style=\"padding:28px 32px 8px;\">" + content + "</td></tr>"
                // Footer
                + "<tr><td style=\"padding:20px 32px 26px;border-top:1px solid " + BORDER + ";font-family:" + FONT
                + ";font-size:12px;line-height:1.6;color:#6b747b;\">"
                + "Du erh&auml;ltst diese Mail, weil du E-Mail-Benachrichtigungen aktiviert hast.<br>"
                + link(frontendUrl + "/Profil", "Benachrichtigungen verwalten", FOOTER_LINK, "text-decoration:underline;")
                + "</td></tr></table></td></tr></table></body></html>";
    }

    private static String paragraph(String html) {
        return "<p style=\"margin:0 0 18px;font-family:" + FONT + ";font-size:16px;line-height:1.55;color:#b0bec5;\">"
                + html + "</p>";
    }

    private static String sectionHeading(String heading, int count) {
        return "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:22px 0 8px;\"><tr>"
                + "<td style=\"font-family:" + FONT + ";font-size:13px;font-weight:700;letter-spacing:1.2px;"
                + "text-transform:uppercase;color:" + MUTED + ";\">" + escape(heading)
                + "&nbsp;&nbsp;<span style=\"display:inline-block;min-width:18px;padding:1px 7px;border-radius:10px;background:"
                + BORDER + ";color:" + TEXT + ";font-size:11px;text-align:center;\">" + count + "</span></td></tr></table>";
    }

    private static String itemRow(NotificationService.DeliveryItem item) {
        boolean deleted = item.action() != null && item.action().endsWith("DELETED");
        String color = deleted ? "#e57373" : ACCENT;
        StringBuilder row = new StringBuilder();
        row.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"background:")
                .append(ROW).append(";border:1px solid ").append(BORDER).append(";border-left:3px solid ").append(color)
                .append(";border-radius:8px;margin:0 0 8px;\"><tr>")
                .append("<td style=\"padding:12px 14px;\">")
                .append(tag(actionLabel(item), color))
                .append("<div style=\"font-family:").append(FONT).append(";font-size:15px;font-weight:600;line-height:1.4;color:")
                .append(TEXT).append(";margin-top:6px;").append(deleted ? "text-decoration:line-through;" : "").append("\">")
                .append(escape(displayTitle(item))).append("</div>")
                .append("<div style=\"font-family:").append(FONT).append(";font-size:12px;color:#6b747b;margin-top:3px;\">")
                .append(escape(WHEN.format(Instant.ofEpochMilli(item.occurredAt()).atZone(ZONE)))).append("</div></td>");
        if (linkable(item)) {
            row.append("<td align=\"right\" valign=\"middle\" style=\"padding:12px 14px 12px 0;white-space:nowrap;\">")
                    .append(link(item.url(), "Ansehen&nbsp;&rsaquo;", ACCENT,
                            "font-family:" + FONT + ";font-size:14px;font-weight:600;text-decoration:none;"))
                    .append("</td>");
        }
        return row.append("</tr></table>").toString();
    }

    private static String tag(String label, String color) {
        return "<span style=\"display:inline-block;font-family:" + FONT + ";font-size:11px;font-weight:700;letter-spacing:.6px;"
                + "text-transform:uppercase;color:" + color + ";\">" + escape(label) + "</span>";
    }

    private static String button(String label, String url) {
        return "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" align=\"center\" style=\"margin:26px auto 22px;\">"
                + "<tr><td align=\"center\" bgcolor=\"" + ACCENT + "\" style=\"border-radius:8px;background:" + ACCENT + ";\">"
                + link(url, escape(label), BUTTON_TEXT, "display:inline-block;padding:13px 28px;font-family:" + FONT
                        + ";font-size:16px;font-weight:700;text-decoration:none;border-radius:8px;")
                + "</td></tr></table>";
    }

    /**
     * A link in {@code color}. The colour is also set on a span inside, because some clients
     * (Outlook, Gmail apps, dark modes) replace the colour of the link itself.
     * {@code labelHtml} must already be escaped.
     */
    private static String link(String url, String labelHtml, String color, String style) {
        return "<a href=\"" + escape(url) + "\" style=\"" + style + "color:" + color + ";\">"
                + "<span style=\"color:" + color + ";\">" + labelHtml + "</span></a>";
    }

    private static String footerText(String frontendUrl) {
        return "\n--\nDu erhältst diese Mail, weil du E-Mail-Benachrichtigungen aktiviert hast.\n"
                + "Benachrichtigungen verwalten: " + frontendUrl + "/Profil\n";
    }

    private static String preheader(List<NotificationService.DeliveryItem> items) {
        StringBuilder text = new StringBuilder();
        for (NotificationService.DeliveryItem item : items) {
            if (text.length() > 90) {
                text.append(" …");
                break;
            }
            if (!text.isEmpty())
                text.append(", ");
            text.append(displayTitle(item));
        }
        return text.toString();
    }

    // --- wording ---------------------------------------------------------------------------

    static String actionLabel(NotificationService.DeliveryItem item) {
        String resource = nullToEmpty(item.resource());
        String action = nullToEmpty(item.action());
        if (action.startsWith("TREASURY_"))
            return "Teamkasse";
        return switch (resource) {
            case "EVENT" -> switch (action) {
                case "CREATED" -> "Neues Event";
                case "UPDATED" -> "Event geändert";
                case "DELETED" -> "Event abgesagt";
                default -> "Event";
            };
            case "FORUM" -> switch (action) {
                case "CREATED" -> "Neuer Beitrag";
                case "UPDATED" -> "Beitrag bearbeitet";
                case "DELETED" -> "Beitrag gelöscht";
                default -> "Forum";
            };
            case "FORUM_REPLY" -> switch (action) {
                case "ANSWERED" -> "Neue Antwort";
                case "MENTIONED" -> "Erwähnt";
                default -> "Forum";
            };
            case "GALLERY" -> switch (action) {
                case "CREATED" -> "Neues Album";
                case "UPDATED" -> "Album aktualisiert";
                case "DELETED" -> "Album entfernt";
                default -> "Galerie";
            };
            case "SIGNUP" -> "Registrierung";
            default -> "Neuigkeit";
        };
    }

    /** The section heading already says "Teamkasse"/"Registrierung", so the title drops that prefix. */
    private static String displayTitle(NotificationService.DeliveryItem item) {
        String title = nullToEmpty(item.title());
        for (String prefix : new String[] { "Neue Registrierung: ", "Teamkasse: " }) {
            if (title.startsWith(prefix) && title.length() > prefix.length())
                return title.substring(prefix.length());
        }
        return title;
    }

    private static boolean linkable(NotificationService.DeliveryItem item) {
        return item.url() != null && !item.url().isBlank() && !nullToEmpty(item.action()).endsWith("DELETED");
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    static String escape(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}

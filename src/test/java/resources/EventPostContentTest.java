package resources;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

import model.Event;

/** The generated forum post of an event escapes the plain-text location and description. */
class EventPostContentTest {
    @Test
    void locationIsEscapedInThePostHtml() {
        Event event = new Event();
        event.setEventDate(LocalDateTime.of(2031, 11, 8, 10, 0));
        event.setLocation("Platz <b>A</b> & \"B\"");
        String html = EventResource.formatEventPostContent(event);
        assertTrue(html.contains("<strong>Ort:</strong> Platz &lt;b&gt;A&lt;/b&gt; &amp; &quot;B&quot;</p>"), html);
    }

    @Test
    void descriptionIsEscapedAndKeepsItsLines() {
        Event event = new Event();
        event.setDescription("Essen & Trinken\n<b>Zelt</b>");
        String html = EventResource.formatEventPostContent(event);
        assertTrue(html.endsWith("<p>Essen &amp; Trinken<br>&lt;b&gt;Zelt&lt;/b&gt;</p>"), html);
    }
}

package orm.Forum;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Texts of collective orders are plain text, like the other non-HTML fields. */
class ForumOrderTextTest {

    private static ForumOrderOrm.OrderRequest request(String title, String description, String itemName) {
        ForumOrderOrm.OrderRequest req = new ForumOrderOrm.OrderRequest();
        req.title = title;
        req.description = description;
        ForumOrderOrm.ItemRequest item = new ForumOrderOrm.ItemRequest();
        item.name = itemName;
        req.items = List.of(item);
        return req;
    }

    @Test
    void tagsAreStrippedAndEntitiesStayDecoded() {
        ForumOrderOrm.OrderRequest req = request("  Topf & <b>Deckel</b> ", "<script>x()</script>Shirts", "<i>Größe</i> M & L");
        assertNull(ForumOrderOrm.validate(req));
        assertEquals("Topf & Deckel", req.title);
        assertEquals("Shirts", req.description);
        assertEquals("Größe M & L", req.items.get(0).name);
    }

    @Test
    void lineBreaksInTheDescriptionStay() {
        // The sanitizer normalises CRLF to LF; the breaks themselves are kept.
        ForumOrderOrm.OrderRequest req = request("Bestellung", "Zeile 1\nZeile 2\r\nZeile 3", "Shirt");
        assertNull(ForumOrderOrm.validate(req));
        assertEquals("Zeile 1\nZeile 2\nZeile 3", req.description);
    }

    @Test
    void aTitleOfOnlyMarkupIsMissing() {
        ForumOrderOrm.OrderRequest req = request("<b></b>", null, "Shirt");
        assertEquals("Bitte einen Titel angeben.", ForumOrderOrm.validate(req));
    }
}

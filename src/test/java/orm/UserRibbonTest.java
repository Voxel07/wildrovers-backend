package orm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** Banner (ribbon) text and color on the team card, as users set them on their profile. */
class UserRibbonTest {

    @Test
    void textIsStoredAsPlainText() {
        assertEquals("Sani", UserOrm.cleanRibbon("  <b>Sani</b> "));
        assertEquals("Grill & Chill", UserOrm.cleanRibbon("Grill &amp; Chill"));
        // Script blocks go with their content.
        assertNull(UserOrm.cleanRibbon("<script>alert(1)</script>"));
        assertEquals("Hi", UserOrm.cleanRibbon("<script>alert(1)</script>Hi"));
        // Encoded tags decode to text; the brackets are removed so no tag-like text is stored.
        assertEquals("img src=x", UserOrm.cleanRibbon("&lt;img src=x&gt;"));
        // Control characters, zero-width and bidi override characters, repeated spaces.
        assertEquals("Team Lead", UserOrm.cleanRibbon("Team\u200b\u202e\u0007   Lead"));
        assertEquals("A B", UserOrm.cleanRibbon("A\u00a0\u00a0B"));
        assertNull(UserOrm.cleanRibbon("   "));
        assertNull(UserOrm.cleanRibbon("<i></i>"));
        assertNull(UserOrm.cleanRibbon(null));
    }

    @Test
    void textHasAtMostFifteenCharacters() {
        assertEquals("123456789012345", UserOrm.cleanRibbon("123456789012345"));
        assertThrows(IllegalArgumentException.class, () -> UserOrm.cleanRibbon("1234567890123456"));
        // Characters, not UTF-16 units: 15 emoji fit.
        assertEquals("🎖".repeat(15), UserOrm.cleanRibbon("🎖".repeat(15)));
        // Markup does not count, only the text that is left.
        assertEquals("Scharfschütze", UserOrm.cleanRibbon("<b>Scharfschütze</b>"));
    }

    @Test
    void colorIsAHexColorOrNull() {
        assertEquals("#ff9800", UserOrm.cleanRibbonColor(" #FF9800 "));
        assertNull(UserOrm.cleanRibbonColor(""));
        assertNull(UserOrm.cleanRibbonColor(null));
        for (String bad : new String[] { "red", "#fff", "#12345g", "#ff9800;background:url(x)", "url(x)", "#ff98000" }) {
            assertThrows(IllegalArgumentException.class, () -> UserOrm.cleanRibbonColor(bad), bad);
        }
    }
}

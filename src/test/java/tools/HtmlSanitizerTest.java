package tools;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HtmlSanitizerTest {
    private final HtmlSanitizer sanitizer = new HtmlSanitizer();

    @Test
    void positioningStyleAndForeignClassAreRemoved() {
        String out = sanitizer.sanitize("<a style=\"position:fixed;inset:0;z-index:9999\" class=\"evil\" href=\"https://example.com/\">x</a>");
        assertFalse(out.contains("position"), out);
        assertFalse(out.contains("inset"), out);
        assertFalse(out.contains("z-index"), out);
        assertFalse(out.contains("evil"), out);
        assertFalse(out.contains("class="), out);
        assertTrue(out.contains("href=\"https://example.com/\""), out);
        assertTrue(out.contains(">x</a>"), out);
    }

    @Test
    void onlyColourBackgroundAndAlignmentSurviveInStyles() {
        String out = sanitizer.sanitize("<p style=\"color: red; background-color: #00ff00; text-align: center; "
                + "top:0; left:0; width:100%; margin:0 auto; font-size:50px; position:absolute\">t</p>");
        assertTrue(out.contains("color:red"), out);
        assertTrue(out.contains("background-color:#00ff00"), out);
        assertTrue(out.contains("text-align:center"), out);
        for (String forbidden : new String[] { "top", "left", "width", "margin", "font-size", "position" }) {
            assertFalse(out.contains(forbidden), forbidden + " in " + out);
        }
    }

    @Test
    void styleValuesWithUrlsOrExpressionsAreDropped() {
        for (String style : new String[] { "color:url(http://evil.test/x)", "background-color:url(javascript:alert(1))",
                "color:expression(alert(1))", "background-color:expression(alert(1))" }) {
            String out = sanitizer.sanitize("<span style=\"" + style + "\">t</span>");
            assertFalse(out.contains("url("), out);
            assertFalse(out.contains("expression"), out);
            assertFalse(out.contains("style="), out);
        }
    }

    @Test
    void quillClassesStayAndOtherTokensAreDropped() {
        String out = sanitizer.sanitize("<p class=\"ql-align-center ql-indent-2 evil ql-size-large ql-font-serif ql-direction-rtl ql-syntax x ql-align-\">a</p>");
        assertTrue(out.contains("class=\"ql-align-center ql-indent-2 ql-size-large ql-font-serif ql-direction-rtl\""), out);
        assertFalse(out.contains("evil"), out);
        assertFalse(out.contains("ql-syntax"), out);
    }

    @Test
    void stripHtmlKeepsOnlyText() {
        assertEquals("fett", HtmlSanitizer.stripHtml("<b>fett</b>"));
        assertEquals("", HtmlSanitizer.stripHtml("<script>alert(1)</script>").replace("alert(1)", ""));
        assertEquals(null, HtmlSanitizer.stripHtml(null));
    }

    @Test
    void plainTextStripsTagsButKeepsEntitiesDecoded() {
        assertEquals("Topf & Deckel", HtmlSanitizer.plainText("Topf & <b>Deckel</b>"));
        assertEquals("a", HtmlSanitizer.plainText("<script>x</script>a"));
        assertEquals("1 < 2 + 3 = \"x\" @ y", HtmlSanitizer.plainText("  1 &lt; 2 + 3 = \"x\" @ y "));
        assertEquals(null, HtmlSanitizer.plainText(null));
        assertEquals("", HtmlSanitizer.plainText(""));
    }
}

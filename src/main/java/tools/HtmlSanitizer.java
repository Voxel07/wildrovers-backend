package tools;

import org.owasp.html.CssSchema;
import org.owasp.html.HtmlPolicyBuilder;
import org.owasp.html.PolicyFactory;
import org.owasp.html.Sanitizers;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Sanitizes user-submitted HTML to prevent stored XSS attacks.
 * Allows a safe forum subset of HTML tags while stripping all scripts,
 * event handlers, javascript: hrefs, and data: image URIs.
 *
 * Uses OWASP Java HTML Sanitizer with allowStandardUrlProtocols() which
 * permits only http/https/ftp and blocks javascript: and data: URIs.
 */
@ApplicationScoped
public class HtmlSanitizer {

    /**
     * Images may only point at uploaded forum files. A remote image would let its author collect
     * the IP address and visit time of every reader. An origin in front of the path is allowed
     * because {@link ForumImageStore#canonicalize} strips it afterwards; data: URIs are extracted
     * into files before sanitising.
     */
    static final java.util.regex.Pattern FORUM_IMAGE_SRC = java.util.regex.Pattern.compile(
            "^(?:https?://[^/\\s\"'<>]+)?/forum/img/(?:" + ForumImageStore.ID_PATTERN + ")/(?:full|thumb)/"
                    + "(?:" + ForumImageStore.FILE_PATTERN + ")(?:\\?[^\\s\"'<>]*)?$");

    private static final PolicyFactory FORUM_IMAGES = new HtmlPolicyBuilder()
            .allowElements("img")
            .allowAttributes("alt", "title").onElements("img")
            .allowAttributes("width", "height").matching(java.util.regex.Pattern.compile("[0-9]{1,4}(%|px)?")).onElements("img")
            .allowAttributes("src").matching(FORUM_IMAGE_SRC).onElements("img")
            .allowUrlProtocols("http", "https")
            .toFactory();

    /**
     * The only CSS the editor needs: text colour, background colour and alignment. Everything else
     * (position, z-index, inset, top, left, size, margins, url(...) values, ...) is dropped, so a
     * post can never overlay or restyle the page around it.
     * <p>
     * "rgb()" and "rgba()" are the colour functions: {@link CssSchema#withProperties} keeps a function
     * value only when the function is listed too. Quill writes every colour as {@code rgb(r, g, b)}
     * (the browser normalises the picker's hex value), so without them all colours were dropped.
     */
    static final java.util.List<String> ALLOWED_STYLE_PROPERTIES =
            java.util.List.of("color", "background-color", "text-align", "rgb()", "rgba()");

    private static final PolicyFactory STYLES = new HtmlPolicyBuilder()
            .allowStyling(CssSchema.withProperties(ALLOWED_STYLE_PROPERTIES))
            .toFactory();

    /** Class names Quill writes for alignment, indentation, size, font and direction. */
    private static final java.util.regex.Pattern ALLOWED_CLASS =
            java.util.regex.Pattern.compile("^ql-(align|indent|size|font|direction)-[a-z0-9-]+$");

    /** Keeps the allowed class tokens of a class attribute; the attribute is dropped when none is left. */
    static String filterClassTokens(String element, String attribute, String value) {
        if (value == null) return null;
        StringBuilder kept = new StringBuilder();
        for (String token : value.trim().split("\\s+")) {
            if (!token.isEmpty() && ALLOWED_CLASS.matcher(token).matches()) {
                if (kept.length() > 0) kept.append(' ');
                kept.append(token);
            }
        }
        return kept.length() == 0 ? null : kept.toString();
    }

    /**
     * Forum-safe HTML policy built from OWASP pre-built policies plus
     * custom heading/code/blockquote elements.
     * allowStandardUrlProtocols() strips javascript: and data: URIs automatically.
     */
    private static final PolicyFactory FORUM_POLICY =
        Sanitizers.FORMATTING          // b, i, u, s, em, strong, strike, sub, sup, tt
        .and(Sanitizers.BLOCKS)        // p, div, h1-h6, blockquote, pre, br, hr, ul, ol, li
        .and(Sanitizers.LINKS)         // a[href] — http/https only
        .and(FORUM_IMAGES)             // img[src] — only our own /forum/img/ files
        .and(Sanitizers.TABLES)        // table, thead, tbody, tr, td, th
        .and(STYLES)                   // style attribute: color, background-color, text-align only
        .and(new HtmlPolicyBuilder()   // extra tags Quill uses
            .allowElements("code", "pre", "span", "sub", "sup")
            .allowAttributes("class").matching(HtmlSanitizer::filterClassTokens).globally()
            .allowStandardUrlProtocols()
            .toFactory());

    /**
     * Sanitize an HTML string. Returns the input unchanged if null or blank.
     */
    public String sanitize(String html) {
        if (html == null || html.isBlank()) return html;
        return FORUM_POLICY.sanitize(html);
    }

    /**
     * A plain-text field (post titles, topic names, gallery titles, locations): tags are stripped
     * and entities decoded, as in {@link #plainText}. The frontend renders these as text, so they
     * must not be stored entity-encoded: "Grillen &amp; Chillen" would show literally, and every
     * edit would encode the "&amp;" once more.
     */
    public String sanitizeTitle(String title) {
        return stripHtml(title);
    }

    private static final PolicyFactory NO_HTML = new HtmlPolicyBuilder().toFactory();

    /**
     * A plain-text field (names, notes, poll texts): every tag is stripped, then the entities the
     * sanitizer writes for {@code & < > " + = @} are decoded again, so {@code Topf & <b>Deckel</b>}
     * is stored as {@code Topf & Deckel}. The frontend renders these fields as text, never as HTML,
     * so the stored value must not be entity-encoded. {@link #sanitizeTitle} does the same.
     */
    public static String plainText(String text) {
        if (text == null) return null;
        return org.owasp.html.Encoding.decodeHtml(NO_HTML.sanitize(text)).trim();
    }

    private static final java.util.regex.Pattern BLOCK_END = java.util.regex.Pattern.compile(
            "<(?:br|/p|/li|/h[1-6]|/blockquote|/div|/pre|/td|/tr)\\b[^>]*>", java.util.regex.Pattern.CASE_INSENSITIVE);
    /** Whitespace including no-break spaces: the forum editor writes every space as {@code &nbsp;}. */
    private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("[\\s\\u00a0]+");

    /**
     * Plain text of forum HTML for the search: block ends become spaces (so {@code <p>a</p><p>b</p>}
     * is "a b", not "ab"), every tag is stripped, entities are decoded and whitespace collapsed.
     */
    public static String searchText(String html) {
        if (html == null || html.isBlank()) return "";
        String spaced = BLOCK_END.matcher(html).replaceAll(" ");
        String text = plainText(spaced);
        return text == null ? "" : collapseWhitespace(text);
    }

    /** Every run of whitespace, including no-break spaces, as one space; none at the ends. */
    public static String collapseWhitespace(String text) {
        return WHITESPACE.matcher(text).replaceAll(" ").trim();
    }

    /** Escapes plain text for use inside HTML (element content or a quoted attribute). */
    public static String escapeText(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    /** Static variant of {@link #sanitizeTitle} for code that has no injected sanitizer. */
    public static String stripHtml(String text) {
        if (text == null || text.isBlank()) return text;
        return plainText(text);
    }
}

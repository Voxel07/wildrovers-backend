package tools;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * URLs of forum images. Content is stored with canonical, origin-less URLs
 * ({@code /forum/img/{id}/{variant}/{file}}). When it is returned to an authorised reader, they are
 * rewritten to the public API origin and carry a short-lived HMAC signature, because {@code <img>}
 * requests cannot send the bearer token.
 */
@ApplicationScoped
// Created at startup so that a missing signing key in prod fails the boot, not the first image request.
@io.quarkus.runtime.Startup
public class ForumImageUrls {

    /** src/href attribute that points at a forum image (any origin, optional query). */
    static final Pattern IMAGE_URL_ATTRIBUTE = Pattern.compile(
            "(src|href)=([\"'])(?:https?://[^/\"'\\s>]+)?/forum/img/(" + ForumImageStore.ID_PATTERN + ")/(full|thumb)/("
                    + ForumImageStore.FILE_PATTERN + ")(?:\\?[^\"'\\s>]*)?\\2",
            Pattern.CASE_INSENSITIVE);

    /**
     * Signed URLs stay valid for 24–48 hours and are stable within a 24 hour window, so browsers
     * keep post images cached for a day instead of refetching them every few hours.
     */
    static final long SIGNATURE_WINDOW_SECONDS = 24L * 60L * 60L;

    @ConfigProperty(name = "app.base-url", defaultValue = "http://localhost:8080")
    String publicApiUrl;

    @ConfigProperty(name = "forum.images.signing-key")
    Optional<String> configuredSigningKey;

    @Inject
    ForumImageAccess imageAccess;

    /** True in prod: a random key would invalidate all signed URLs on every restart and differ per instance. */
    @ConfigProperty(name = "forum.images.require-signing-key", defaultValue = "false")
    boolean requireSigningKey;

    static final int MIN_SIGNING_KEY_LENGTH = 32;

    private byte[] signingKey;

    @PostConstruct
    void init() {
        String key = configuredSigningKey.map(String::trim).orElse("");
        if (requireSigningKey && key.length() < MIN_SIGNING_KEY_LENGTH) {
            throw new IllegalStateException("forum.images.signing-key (FORUM_IMAGE_SIGNING_KEY) must be set to a stable"
                    + " value of at least " + MIN_SIGNING_KEY_LENGTH + " characters");
        }
        if (!key.isEmpty()) {
            signingKey = sha256(key.getBytes(StandardCharsets.UTF_8));
        } else {
            signingKey = new byte[32];
            new SecureRandom().nextBytes(signingKey);
        }
        while (publicApiUrl.endsWith("/")) {
            publicApiUrl = publicApiUrl.substring(0, publicApiUrl.length() - 1);
        }
    }

    /** Removes origin and signature from every forum image URL. */
    public String canonicalize(String html) {
        if (html == null || !html.contains("/forum/img/")) return html;
        Matcher m = IMAGE_URL_ATTRIBUTE.matcher(html);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String replacement = m.group(1) + "=" + m.group(2) + canonicalPath(m.group(3), m.group(4), m.group(5))
                    + m.group(2);
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * Rewrites stored post image URLs to absolute, signed URLs for a reader who is allowed to
     * see the content. Temporary uploads are never signed here.
     */
    public String signForOutput(String html) {
        if (html == null || !html.contains("/forum/img/")) return html;
        html = linkThumbnails(html);
        Matcher m = IMAGE_URL_ATTRIBUTE.matcher(html);
        java.util.Set<Long> referencedPosts = new java.util.HashSet<>();
        while (m.find()) {
            if (!m.group(3).startsWith("tmp_")) referencedPosts.add(Long.valueOf(m.group(3)));
        }
        java.util.Set<Long> readablePosts = imageAccess.readablePostIds(referencedPosts);
        m.reset();
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String replacement = m.group(0);
            if (!m.group(3).startsWith("tmp_") && readablePosts.contains(Long.valueOf(m.group(3)))) {
                replacement = m.group(1) + "=" + m.group(2)
                        + signedUrl(m.group(3), m.group(4), m.group(5)).replace("&", "&amp;") + m.group(2);
            } else {
                // Strip any supplied signature as well: a public post must never redistribute it.
                replacement = m.group(1) + "=" + m.group(2)
                        + canonicalPath(m.group(3), m.group(4), m.group(5)) + m.group(2);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Adds full-size links to uploaded thumbnails, including older stored posts. */
    static String linkThumbnails(String html) {
        Matcher tags = Pattern.compile("<a\\b[^>]*>|</a\\s*>|<img\\b[^>]*>", Pattern.CASE_INSENSITIVE).matcher(html);
        StringBuilder result = new StringBuilder();
        int anchorDepth = 0;
        while (tags.find()) {
            String tag = tags.group();
            String lower = tag.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("</a")) anchorDepth = Math.max(0, anchorDepth - 1);
            else if (lower.startsWith("<a")) anchorDepth++;
            else if (anchorDepth == 0) {
                Matcher url = IMAGE_URL_ATTRIBUTE.matcher(tag);
                if (url.find() && "src".equalsIgnoreCase(url.group(1)) && "thumb".equalsIgnoreCase(url.group(4))) {
                    tag = "<a href=\"" + canonicalPath(url.group(3), "full", url.group(5))
                            + "\" target=\"_blank\" rel=\"noopener noreferrer\">" + tag + "</a>";
                }
            }
            tags.appendReplacement(result, Matcher.quoteReplacement(tag));
        }
        tags.appendTail(result);
        return result.toString();
    }

    public String signedUrl(String id, String variant, String file) {
        long exp = (System.currentTimeMillis() / 1000L / SIGNATURE_WINDOW_SECONDS + 2) * SIGNATURE_WINDOW_SECONDS;
        String path = canonicalPath(id, variant, file);
        return publicApiUrl + path + "?exp=" + exp + "&sig=" + signature(path, exp);
    }

    public boolean verify(String id, String variant, String file, Long exp, String sig) {
        if (exp == null || sig == null || exp < System.currentTimeMillis() / 1000L) return false;
        byte[] expected = signature(canonicalPath(id, variant, file), exp).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, sig.getBytes(StandardCharsets.US_ASCII));
    }

    public static String canonicalPath(String id, String variant, String file) {
        return "/forum/img/" + id + "/" + variant + "/" + file;
    }

    private String signature(String path, long exp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            byte[] digest = mac.doFinal((path + "\n" + exp).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}

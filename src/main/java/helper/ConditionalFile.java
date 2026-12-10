package helper;

import jakarta.ws.rs.core.Response;

import java.io.File;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * Serves a file with {@code Last-Modified} (file mtime) and {@code ETag} (mtime and size) and
 * answers {@code If-None-Match} / {@code If-Modified-Since} with 304, so browsers and proxies
 * revalidate images with a header exchange instead of downloading them again. The file itself is
 * handed to the server as a {@link File}, which streams it instead of loading it into memory.
 *
 * <p>Callers must have done their access checks before: a 304 reveals nothing the 200 would not.
 */
public final class ConditionalFile {
    private ConditionalFile() { }

    /** {@code ifNoneMatch} / {@code ifModifiedSince} are the raw request header values (may be null). */
    public static Response respond(File file, String mediaType, String cacheControl, String ifNoneMatch,
            String ifModifiedSince, String... extraHeaders) {
        long modifiedMillis = file.lastModified();
        long size = file.length();
        // HTTP dates have a resolution of one second.
        long modifiedSeconds = modifiedMillis / 1000L;
        String etag = "\"" + Long.toHexString(modifiedMillis) + "-" + Long.toHexString(size) + "\"";
        String lastModified = DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.US)
                .format(Instant.ofEpochSecond(modifiedSeconds).atZone(ZoneOffset.UTC));

        boolean notModified;
        if (ifNoneMatch != null && !ifNoneMatch.isBlank()) {
            notModified = etagMatches(ifNoneMatch, etag);
        } else {
            notModified = isNotModifiedSince(ifModifiedSince, modifiedSeconds);
        }

        Response.ResponseBuilder builder = notModified ? Response.notModified() : Response.ok(file, mediaType);
        builder.header("ETag", etag).header("Last-Modified", lastModified).header("Cache-Control", cacheControl);
        for (int i = 0; i + 1 < extraHeaders.length; i += 2) {
            builder.header(extraHeaders[i], extraHeaders[i + 1]);
        }
        return builder.build();
    }

    /** True when the list of entity tags in {@code If-None-Match} contains {@code etag} (weak comparison) or {@code *}. */
    static boolean etagMatches(String header, String etag) {
        for (String candidate : header.split(",")) {
            String tag = candidate.trim();
            if (tag.equals("*")) return true;
            if (tag.startsWith("W/")) tag = tag.substring(2);
            if (tag.equals(etag)) return true;
        }
        return false;
    }

    static boolean isNotModifiedSince(String header, long modifiedSeconds) {
        if (header == null || header.isBlank()) return false;
        try {
            long since = ZonedDateTime.parse(header.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond();
            return modifiedSeconds <= since;
        } catch (DateTimeParseException e) {
            return false;
        }
    }
}

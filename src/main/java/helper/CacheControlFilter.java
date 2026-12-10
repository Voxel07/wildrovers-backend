package helper;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.ext.Provider;

/**
 * API responses carry personal data and are different for every reader, so they must never end
 * up in a shared cache or be replayed from the browser's history: every response that does not
 * set its own {@code Cache-Control} gets {@code private, no-store}. Successful image and file
 * responses (photos, forum images, receipts) are left alone; they set their own headers.
 */
@Provider
public class CacheControlFilter implements ContainerResponseFilter {

    public static final String NO_STORE = "private, no-store";

    @Override
    public void filter(ContainerRequestContext request, ContainerResponseContext response) {
        if (response.getHeaders().containsKey(HttpHeaders.CACHE_CONTROL)) return;
        if (response.getStatus() < 400 && isBinary(response.getMediaType())) return;
        response.getHeaders().putSingle(HttpHeaders.CACHE_CONTROL, NO_STORE);
    }

    /** Anything that is not JSON or text is a file. */
    private static boolean isBinary(MediaType type) {
        if (type == null) return false;
        if (type.isCompatible(MediaType.APPLICATION_JSON_TYPE) || "json".equalsIgnoreCase(type.getSubtype())
                || type.getSubtype().toLowerCase(java.util.Locale.ROOT).endsWith("+json")) {
            return false;
        }
        return !"text".equalsIgnoreCase(type.getType());
    }
}

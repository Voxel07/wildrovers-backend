package helper;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;

/**
 * Session ids ({@code sid} claim of the access JWT = primary key of the {@code AUTH_SESSION} row) whose
 * session was ended, so that their access tokens stop working at once instead of at expiry. An
 * entry only has to outlive the longest access token that can still carry the id, so it lives for
 * the access-token TTL. In-process: another instance learns about a logout when the token expires
 * (or the account's token version changes).
 */
@ApplicationScoped
public class RevokedSessionCache {

    static final long MAX_ENTRIES = 100_000;

    @ConfigProperty(name = "app.auth.access-token-ttl", defaultValue = "15m")
    Duration accessTokenTtl;

    private volatile Cache<String, Boolean> revoked;

    @PostConstruct
    void init() {
        revoked = Caffeine.newBuilder().expireAfterWrite(accessTokenTtl).maximumSize(MAX_ENTRIES).build();
    }

    public void revoke(Long sessionId) {
        if (sessionId != null) revoked.put(String.valueOf(sessionId), Boolean.TRUE);
    }

    public boolean isRevoked(String sessionId) {
        return sessionId != null && revoked.getIfPresent(sessionId) != null;
    }
}

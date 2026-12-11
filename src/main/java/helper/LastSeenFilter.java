package helper;

import java.time.Duration;

import io.quarkus.security.identity.SecurityIdentity;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.ext.Provider;
import orm.UserOrm;
import tools.Telemetry;

/**
 * Keeps "zuletzt online" current: every authenticated request (local session or Authentik token)
 * counts as activity. Written at most once a minute per account, off the request thread, so a
 * busy page costs one small UPDATE per minute and never slows a request down.
 */
@Provider
@ApplicationScoped
public class LastSeenFilter implements ContainerRequestFilter {

    /** How often the activity of one account is written at most. */
    static final Duration WRITE_INTERVAL = Duration.ofMinutes(1);

    @Inject
    SecurityIdentity identity;

    @Inject
    UserOrm userOrm;

    private final com.github.benmanes.caffeine.cache.Cache<Long, Boolean> recentlyWritten =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .expireAfterWrite(WRITE_INTERVAL)
                    .maximumSize(10_000)
                    .build();

    /** Lets the next request of the account write its activity again (used by tests). */
    public void forget(Long userId) {
        recentlyWritten.invalidate(userId);
    }

    @Override
    public void filter(ContainerRequestContext requestContext) {
        if (identity == null || identity.isAnonymous()) return;
        Long userId = identity.getAttribute(AccountStatus.USER_ID_ATTRIBUTE);
        if (userId == null || identity.getAttribute(AccountStatus.DENIED_ATTRIBUTE) != null) return;
        if (recentlyWritten.asMap().putIfAbsent(userId, Boolean.TRUE) != null) return;
        long now = System.currentTimeMillis();
        Infrastructure.getDefaultWorkerPool().execute(() -> {
            try {
                userOrm.touchLastSeen(userId, now);
            } catch (Exception e) {
                recentlyWritten.invalidate(userId);
                Telemetry.warn("Recording last activity failed", e, "user.id", userId);
            }
        });
    }
}

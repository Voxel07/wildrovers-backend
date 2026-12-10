package tools;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.AppSettings;


/**
 * Application-scoped service for reading and writing global app settings.
 * Persists settings to the APP_SETTINGS table (single row, id = 1).
 *
 * On first startup Hibernate creates the table (schema-management.strategy=update)
 * and the first call to getSettings() seeds the row with defaults.
 */
@ApplicationScoped
public class SignupSettings {

    private static final Long SETTINGS_ID = 1L;

    @Inject
    EntityManager em;

    /**
     * Returns the persisted settings row, creating it with defaults if absent.
     */
    @Transactional
    public AppSettings getSettings() {
        AppSettings settings = em.find(AppSettings.class, SETTINGS_ID);
        if (settings == null) {
            Telemetry.event("settings.defaults_created");
            settings = new AppSettings();
            settings.setId(SETTINGS_ID);
            settings.setSignupEnabled(true);
            em.persist(settings);
        }
        return settings;
    }

    /** The flag is read on every signup page view and signup; it is remembered for {@value #CACHE_SECONDS} s. */
    static final int CACHE_SECONDS = 30;

    private final com.github.benmanes.caffeine.cache.Cache<Long, Boolean> signupEnabledCache =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .expireAfterWrite(CACHE_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                    .maximumSize(1)
                    .build();

    public boolean isSignupEnabled() {
        return signupEnabledCache.get(SETTINGS_ID, id -> getSettings().isSignupEnabled());
    }

    /** Stores the flag and forgets the cached value once the change is committed. */
    public void setSignupEnabled(boolean enabled) {
        try {
            storeSignupEnabled(enabled);
        } finally {
            signupEnabledCache.invalidate(SETTINGS_ID);
        }
    }

    @Transactional
    void storeSignupEnabled(boolean enabled) {
        Telemetry.attr("signup.enabled", enabled);
        AppSettings settings = em.find(AppSettings.class, SETTINGS_ID);
        if (settings == null) {
            settings = new AppSettings();
            settings.setId(SETTINGS_ID);
        }
        settings.setSignupEnabled(enabled);
        em.merge(settings);
    }
}

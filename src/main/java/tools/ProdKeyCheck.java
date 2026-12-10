package tools;

import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * In production the secrets that protect stored data and signed URLs must be real: at least
 * {@value #MIN_LENGTH} characters and not one of the placeholders from {@code .env.example} (or the
 * development default). The application refuses to start otherwise. The keys are used as they
 * are (their derivation is unchanged, so existing data stays readable); only weak or copied
 * example values are rejected.
 */
@ApplicationScoped
@Startup
public class ProdKeyCheck {

    static final int MIN_LENGTH = 32;

    /** Values copied from {@code .env.example} or the development default; never acceptable in production. */
    static final Set<String> PLACEHOLDERS = Set.of(
            "replace-with-a-long-random-value",
            "replace-with-another-long-random-value",
            "replace-with-a-third-long-random-value",
            "change-this-development-key");

    @ConfigProperty(name = "app.auth.session-encryption-key") Optional<String> sessionKey;
    @ConfigProperty(name = "notification.webhook.encryption-key") Optional<String> webhookKey;
    @ConfigProperty(name = "forum.images.signing-key") Optional<String> imageSigningKey;

    @PostConstruct
    void check() {
        if (LaunchMode.current() != LaunchMode.NORMAL) return;
        Map<String, String> keys = new LinkedHashMap<>();
        keys.put("AUTH_SESSION_ENCRYPTION_KEY", sessionKey.orElse(null));
        keys.put("NOTIFICATION_WEBHOOK_ENCRYPTION_KEY", webhookKey.orElse(null));
        keys.put("FORUM_IMAGE_SIGNING_KEY", imageSigningKey.orElse(null));
        List<String> problems = problems(keys);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Refusing to start in production: " + String.join("; ", problems));
        }
    }

    /** One message per key that is missing, too short or a placeholder. */
    static List<String> problems(Map<String, String> keys) {
        List<String> problems = new ArrayList<>();
        keys.forEach((name, value) -> {
            String key = value == null ? "" : value.trim();
            if (key.length() < MIN_LENGTH) {
                problems.add(name + " must be set to a random value of at least " + MIN_LENGTH + " characters");
            } else if (PLACEHOLDERS.contains(key)) {
                problems.add(name + " still has the placeholder value from .env.example (generate one with: openssl rand -base64 48)");
            }
        });
        return problems;
    }
}

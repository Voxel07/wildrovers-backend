package tools;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProdKeyCheckTest {
    private static final String GOOD = "x".repeat(40);

    private static Map<String, String> keys(String a, String b, String c) {
        Map<String, String> keys = new LinkedHashMap<>();
        keys.put("AUTH_SESSION_ENCRYPTION_KEY", a);
        keys.put("NOTIFICATION_WEBHOOK_ENCRYPTION_KEY", b);
        keys.put("FORUM_IMAGE_SIGNING_KEY", c);
        return keys;
    }

    @Test
    void acceptsLongRandomValues() {
        assertTrue(ProdKeyCheck.problems(keys(GOOD, GOOD + "1", "y".repeat(32))).isEmpty());
    }

    @Test
    void rejectsShortMissingAndBlankKeys() {
        var problems = ProdKeyCheck.problems(keys("short", null, "   "));
        assertEquals(3, problems.size());
        assertTrue(problems.get(0).startsWith("AUTH_SESSION_ENCRYPTION_KEY"));
    }

    @Test
    void rejectsThePlaceholdersFromEnvExampleEvenWhenLongEnough() {
        // "replace-with-a-long-random-value" has exactly 32 characters: only the placeholder check catches it.
        assertEquals(32, "replace-with-a-long-random-value".length());
        var problems = ProdKeyCheck.problems(keys("replace-with-a-third-long-random-value",
                "replace-with-a-long-random-value", "replace-with-another-long-random-value"));
        assertEquals(3, problems.size());
        assertTrue(problems.stream().allMatch(p -> p.contains("placeholder")));
    }
}

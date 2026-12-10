package tools;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Failed-login limits: per (account, address) and per account, counting only recorded failures. */
class RateLimiterLoginTest {

    private static RateLimiter limiter() {
        RateLimiter limiter = new RateLimiter();
        limiter.enabled = true;
        return limiter;
    }

    @Test
    void checkingDoesNotConsumeAnything() {
        RateLimiter limiter = limiter();
        for (int i = 0; i < 200; i++) {
            assertEquals(0, limiter.loginRetryAfter("alice", "198.51.100.1"));
        }
    }

    @Test
    void tenFailuresBlockThatAccountAndAddressOnly() {
        RateLimiter limiter = limiter();
        for (int i = 0; i < 9; i++) limiter.recordLoginFailure("Alice", "198.51.100.1");
        assertEquals(0, limiter.loginRetryAfter("alice", "198.51.100.1"));
        limiter.recordLoginFailure(" alice ", "198.51.100.1"); // normalised: trimmed and lower-cased
        assertTrue(limiter.loginRetryAfter("ALICE", "198.51.100.1") > 0);
        assertEquals(0, limiter.loginRetryAfter("alice", "198.51.100.2"), "another address is not blocked yet");
        assertEquals(0, limiter.loginRetryAfter("bob", "198.51.100.1"), "another account is not blocked");
    }

    @Test
    void fiftyFailuresFromManyAddressesBlockTheAccountEverywhere() {
        RateLimiter limiter = limiter();
        for (int i = 0; i < 50; i++) limiter.recordLoginFailure("carol", "203.0.113." + i);
        assertTrue(limiter.loginRetryAfter("carol", "192.0.2.99") > 0);
        assertEquals(0, limiter.loginRetryAfter("dave", "192.0.2.99"));
    }

    @Test
    void disabledLimiterNeverBlocks() {
        RateLimiter limiter = new RateLimiter();
        limiter.enabled = false;
        for (int i = 0; i < 100; i++) limiter.recordLoginFailure("erin", "198.51.100.1");
        assertEquals(0, limiter.loginRetryAfter("erin", "198.51.100.1"));
    }
}

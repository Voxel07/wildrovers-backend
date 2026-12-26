package tools;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.quarkus.elytron.security.common.BcryptUtil;

/** bcrypt hashes for fixtures, computed once: hashing again before every test took a third of the suite's time. */
public final class TestPasswords {
    private static final Map<String, String> HASHES = new ConcurrentHashMap<>();

    private TestPasswords() { }

    /** A hash with cost 10, as stored before the cost was raised; the next login upgrades it. */
    public static String hash(String password) {
        return hash(password, 10);
    }

    public static String hash(String password, int cost) {
        return HASHES.computeIfAbsent(cost + ":" + password, _ -> BcryptUtil.bcryptHash(password, cost));
    }
}

package tools;

import io.quarkus.elytron.security.common.BcryptUtil;

/**
 * The one place that decides how passwords are hashed: bcrypt with the {@code $2a$} prefix at
 * {@link #COST}. Hashes created with a lower cost stay valid and are upgraded on the next
 * successful local login ({@link #needsRehash}).
 */
public final class PasswordHasher {

    /** bcrypt cost (log2 of the iteration count). */
    public static final int COST = 12;

    private static final java.util.regex.Pattern COST_PATTERN =
            java.util.regex.Pattern.compile("^\\$2[abxy]?\\$(\\d{2})\\$");

    private PasswordHasher() { }

    public static String hash(String password) {
        return BcryptUtil.bcryptHash(password, COST);
    }

    public static boolean matches(String password, String storedHash) {
        return BcryptUtil.matches(password, storedHash);
    }

    /** True for a bcrypt hash whose cost is below {@link #COST}. Other values are left alone. */
    public static boolean needsRehash(String storedHash) {
        if (storedHash == null) return false;
        java.util.regex.Matcher m = COST_PATTERN.matcher(storedHash);
        return m.find() && Integer.parseInt(m.group(1)) < COST;
    }
}

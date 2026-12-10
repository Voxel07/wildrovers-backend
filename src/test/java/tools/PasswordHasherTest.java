package tools;

import io.quarkus.elytron.security.common.BcryptUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordHasherTest {

    @Test
    void newHashesUseCostTwelveWithThe2aPrefix() {
        String hash = PasswordHasher.hash("secret-pw");
        assertTrue(hash.startsWith("$2a$12$"), hash);
        assertTrue(BcryptUtil.matches("secret-pw", hash));
        assertFalse(PasswordHasher.needsRehash(hash));
    }

    @Test
    void cheaperHashesNeedRehash() {
        assertTrue(PasswordHasher.needsRehash(BcryptUtil.bcryptHash("pw", 10)));
        assertTrue(PasswordHasher.needsRehash("$2a$04$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz01234"));
        assertFalse(PasswordHasher.needsRehash(BcryptUtil.bcryptHash("pw", 13)));
        assertFalse(PasswordHasher.needsRehash(null));
        assertFalse(PasswordHasher.needsRehash("test1234"));
    }
}

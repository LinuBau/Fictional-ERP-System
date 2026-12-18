package erp.fw.auth;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("unit")
class PasswordHasherTest {

    @Test
    void hashesWithUniqueSaltsAndVerifiesCorrectly() {
        // Fast parameters for unit speed while exercising real Argon2id algorithm
        PasswordHasher hasher = new PasswordHasher(2048, 1, 1, 2);

        String hash1 = hasher.hash("SuperSecret123!");
        String hash2 = hasher.hash("SuperSecret123!");

        assertTrue(hash1.startsWith("$argon2id$v=19$m=2048,t=1,p=1$"));
        assertNotEquals(hash1, hash2, "Each hash must use a fresh random salt");

        assertTrue(hasher.verify("SuperSecret123!", hash1));
        assertTrue(hasher.verify("SuperSecret123!", hash2));
        assertFalse(hasher.verify("WrongPassword!", hash1));
        assertFalse(hasher.verify("", hash1));
        assertFalse(hasher.verify("SuperSecret123!", "not-a-valid-phc-hash"));

        // Dummy verification must execute cleanly without throwing
        hasher.verifyDummy("nonexistent-user-attempt");
    }
}

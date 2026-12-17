package erp.fw.core;

import erp.fw.audit.AuditJsonSerializer;
import erp.fw.auth.TokenCrypto;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("unit")
class WorkflowCoreModelTest {

    record SampleSnapshot(String title, BigDecimal price, Instant updatedAt) {
    }

    @Test
    void callerIdentityDefensivelyCopiesRolesAndMatchesAllowedRoles() {
        Set<Role> mutable = new HashSet<>();
        mutable.add(Role.CUSTOMER);
        CallerIdentity caller = new CallerIdentity(UUID.randomUUID(), "alice", mutable);
        mutable.add(Role.ADMIN);

        assertFalse(caller.hasRole(Role.ADMIN));
        assertTrue(caller.hasAnyRole(Set.of()));
        assertTrue(caller.hasAnyRole(Set.of(Role.EMPLOYEE, Role.CUSTOMER)));
        assertFalse(caller.hasAnyRole(Set.of(Role.EMPLOYEE, Role.ADMIN)));
    }

    @Test
    void workflowSpecValidatesInvariants() {
        // Idempotent mutation cannot be READ_ONLY
        assertThrows(IllegalArgumentException.class, () ->
                new WorkflowSpec("bad.read", TxMode.READ_ONLY, true, Set.of(Role.CUSTOMER), true, 1));

        // Idempotent mutation cannot be unauthenticated
        assertThrows(IllegalArgumentException.class, () ->
                new WorkflowSpec("bad.anon", TxMode.READ_WRITE, false, Set.of(), true, 1));

        // Allowed roles require requiresAuth = true
        assertThrows(IllegalArgumentException.class, () ->
                new WorkflowSpec("bad.roles", TxMode.READ_ONLY, false, Set.of(Role.EMPLOYEE), false, 0));

        WorkflowSpec valid = WorkflowSpec.idempotentWrite("music.order.place", Set.of(Role.CUSTOMER));
        assertTrue(valid.idempotentMutation());
        assertTrue(valid.txMode().isWrite());
    }

    @Test
    void tokenCryptoProduces32ByteSha256AndDefensiveRequestHashes() {
        String token1 = TokenCrypto.generateOpaqueToken();
        String token2 = TokenCrypto.generateOpaqueToken();
        assertNotEquals(token1, token2);
        assertEquals(43, token1.length());

        byte[] hash = TokenCrypto.sha256(token1);
        assertEquals(32, hash.length);
        assertEquals(64, TokenCrypto.toHex(hash).length());

        assertTrue(TokenCrypto.constantTimeEquals("csrf-secret-123", "csrf-secret-123"));
        assertFalse(TokenCrypto.constantTimeEquals("csrf-secret-123", "csrf-secret-124"));
        assertFalse(TokenCrypto.constantTimeEquals("csrf-secret-123", null));

        WorkflowRequest req = WorkflowRequest.authenticatedGet(token1, Locale.GERMAN);
        byte[] copy = req.sessionTokenHashCopy().orElseThrow();
        copy[0] ^= (byte) 0xFF;
        assertNotEquals(copy[0], req.sessionTokenHashCopy().orElseThrow()[0],
                "Mutating returned hash array must not corrupt WorkflowRequest internal state");
        assertEquals(Optional.empty(), WorkflowRequest.anonymous("127.0.0.1", Locale.ENGLISH).sessionTokenHash());
    }

    @Test
    void auditJsonSerializerRoundTripsRecordsWithInstantAndBigDecimal() {
        SampleSnapshot original = new SampleSnapshot(
                "Come Together",
                new BigDecimal("10.99"),
                Instant.parse("2026-12-17T23:00:00Z")
        );
        String json = AuditJsonSerializer.toJsonOrNull(original);
        SampleSnapshot restored = AuditJsonSerializer.fromJson(json, SampleSnapshot.class);
        assertEquals(original, restored);
    }
}

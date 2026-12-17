package erp.fw.auth;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("unit")
class ConcurrencyGateTest {

    @Test
    void enforcesSeparateWriteAndReadLimitsPerActorAndEvictsIdleSlots() {
        ConcurrencyGate gate = new ConcurrencyGate(2, 3, Duration.ZERO);

        Optional<ConcurrencyGate.Permit> w1 = gate.tryAcquire("sid:userA", true);
        Optional<ConcurrencyGate.Permit> w2 = gate.tryAcquire("sid:userA", true);
        Optional<ConcurrencyGate.Permit> w3Overflow = gate.tryAcquire("sid:userA", true);

        assertTrue(w1.isPresent());
        assertTrue(w2.isPresent());
        assertFalse(w3Overflow.isPresent(), "3rd concurrent write for same user must be rejected");

        // Reads for the same user have their own separate semaphore quota
        Optional<ConcurrencyGate.Permit> r1 = gate.tryAcquire("sid:userA", false);
        assertTrue(r1.isPresent(), "Read workflow should still succeed while write quota is full");

        // Another user is completely unaffected
        Optional<ConcurrencyGate.Permit> otherUserWrite = gate.tryAcquire("sid:userB", true);
        assertTrue(otherUserWrite.isPresent(), "Other user must not be blocked by userA");
        assertEquals(2, gate.activeActorCount());

        // Release all permits (including double-close idempotency check) and assert zero memory leak
        w1.get().close();
        w1.get().close();
        w2.get().close();
        r1.get().close();
        otherUserWrite.get().close();

        assertEquals(0, gate.activeActorCount(), "Idle actor slots must be evicted when active permits reach zero");
    }
}

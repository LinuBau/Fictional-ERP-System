package erp.fw.auth;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Layer 1 Stage A Per-User / Per-IP Concurrency Gate (runs BEFORE HikariCP connection acquisition).
 * <p>
 * Uses reference-counted fair Semaphores (non-pinning on Java 21 Virtual Threads) and automatically
 * evicts idle actor keys so memory stays bounded to currently active in-flight requests only.
 */
public final class ConcurrencyGate {

    public static final int DEFAULT_MAX_CONCURRENT_WRITES = 2;
    public static final int DEFAULT_MAX_CONCURRENT_READS = 8;
    public static final Duration DEFAULT_ACQUIRE_TIMEOUT = Duration.ofMillis(250);

    private final int maxConcurrentWrites;
    private final int maxConcurrentReads;
    private final Duration acquireTimeout;
    private final ConcurrentHashMap<String, ActorSlot> slots = new ConcurrentHashMap<>();

    public ConcurrencyGate() {
        this(DEFAULT_MAX_CONCURRENT_WRITES, DEFAULT_MAX_CONCURRENT_READS, DEFAULT_ACQUIRE_TIMEOUT);
    }

    public ConcurrencyGate(int maxConcurrentWrites, int maxConcurrentReads, Duration acquireTimeout) {
        if (maxConcurrentWrites < 1) {
            throw new IllegalArgumentException("maxConcurrentWrites must be >= 1");
        }
        if (maxConcurrentReads < 1) {
            throw new IllegalArgumentException("maxConcurrentReads must be >= 1");
        }
        Objects.requireNonNull(acquireTimeout, "acquireTimeout must not be null");
        if (acquireTimeout.isNegative()) {
            throw new IllegalArgumentException("acquireTimeout must be >= 0ms");
        }
        this.maxConcurrentWrites = maxConcurrentWrites;
        this.maxConcurrentReads = maxConcurrentReads;
        this.acquireTimeout = acquireTimeout;
    }

    /**
     * Attempts to acquire an in-flight permit for the given actor key and workflow mode.
     *
     * @param actorKey     hashed session token or "ip:<address>"
     * @param writeRequest true for READ_WRITE / SERIALIZABLE_WRITE workflows, false for READ_ONLY
     * @return Permit handle to close in finally, or empty if the actor exceeded their concurrency quota
     */
    public Optional<Permit> tryAcquire(String actorKey, boolean writeRequest) {
        String normalizedKey = (actorKey == null || actorKey.isBlank()) ? "anon" : actorKey;
        ActorSlot slot = slots.compute(normalizedKey, (k, existing) -> {
            if (existing == null) {
                return new ActorSlot(new Semaphore(maxConcurrentWrites, true),
                        new Semaphore(maxConcurrentReads, true), 1);
            }
            existing.activeRefs++;
            return existing;
        });

        Semaphore target = writeRequest ? slot.writeSemaphore : slot.readSemaphore;
        boolean acquired = false;
        try {
            long waitMs = acquireTimeout.toMillis();
            if (waitMs == 0L) {
                acquired = target.tryAcquire();
            } else {
                acquired = target.tryAcquire(waitMs, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        if (!acquired) {
            decrementRef(normalizedKey);
            return Optional.empty();
        }

        return Optional.of(new Permit(normalizedKey, target));
    }

    public int activeActorCount() {
        return slots.size();
    }

    private void decrementRef(String key) {
        slots.computeIfPresent(key, (k, existing) -> {
            existing.activeRefs--;
            return existing.activeRefs <= 0 ? null : existing;
        });
    }

    public final class Permit implements AutoCloseable {
        private final String key;
        private final Semaphore semaphore;
        private boolean closed = false;

        private Permit(String key, Semaphore semaphore) {
            this.key = key;
            this.semaphore = semaphore;
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                semaphore.release();
                decrementRef(key);
            }
        }
    }

    private static final class ActorSlot {
        final Semaphore writeSemaphore;
        final Semaphore readSemaphore;
        int activeRefs;

        ActorSlot(Semaphore writeSemaphore, Semaphore readSemaphore, int activeRefs) {
            this.writeSemaphore = writeSemaphore;
            this.readSemaphore = readSemaphore;
            this.activeRefs = activeRefs;
        }
    }
}

package erp.fw.auth;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.Semaphore;

/**
 * Pure-Java Argon2id password hasher (Bouncy Castle) with a CPU-bound Semaphore gate.
 * <p>
 * Must ALWAYS be invoked in Stage A (outside any PostgreSQL transaction) so expensive password
 * hashing never holds a HikariCP connection or saturates Virtual Thread carrier threads.
 */
public final class PasswordHasher {

    private static final SecureRandom CSPRNG = new SecureRandom();
    private static final Base64.Encoder B64_ENC = Base64.getEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getDecoder();

    // OWASP-aligned Argon2id defaults (19 MiB memory, 2 iterations, 1 lane)
    public static final int DEFAULT_MEMORY_KB = 19_456;
    public static final int DEFAULT_ITERATIONS = 2;
    public static final int DEFAULT_PARALLELISM = 1;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;

    private final int memoryKb;
    private final int iterations;
    private final int parallelism;
    private final Semaphore cpuGate;
    private final String dummyHashForTimingEqualization;

    public PasswordHasher() {
        this(DEFAULT_MEMORY_KB, DEFAULT_ITERATIONS, DEFAULT_PARALLELISM,
                Math.max(2, Runtime.getRuntime().availableProcessors()));
    }

    public PasswordHasher(int memoryKb, int iterations, int parallelism, int maxConcurrentHashes) {
        if (memoryKb < 1024 || iterations < 1 || parallelism < 1 || maxConcurrentHashes < 1) {
            throw new IllegalArgumentException("Invalid Argon2id parameters");
        }
        this.memoryKb = memoryKb;
        this.iterations = iterations;
        this.parallelism = parallelism;
        this.cpuGate = new Semaphore(maxConcurrentHashes, true);
        this.dummyHashForTimingEqualization = hash("timing-equalization-placeholder-secret");
    }

    public String hash(String rawPassword) {
        if (rawPassword == null || rawPassword.isEmpty()) {
            throw new IllegalArgumentException("Password must not be empty");
        }
        byte[] salt = new byte[SALT_BYTES];
        CSPRNG.nextBytes(salt);
        byte[] derived = derive(rawPassword, salt, memoryKb, iterations, parallelism);
        return "$argon2id$v=19$m=" + memoryKb + ",t=" + iterations + ",p=" + parallelism
                + "$" + B64_ENC.encodeToString(salt)
                + "$" + B64_ENC.encodeToString(derived);
    }

    public boolean verify(String rawPassword, String encodedHash) {
        if (rawPassword == null || rawPassword.isEmpty() || encodedHash == null || encodedHash.isBlank()) {
            return false;
        }
        String[] parts = encodedHash.split("\\$");
        // Expected: ["", "argon2id", "v=19", "m=...,t=...,p=...", "<salt>", "<hash>"]
        if (parts.length != 6 || !"argon2id".equals(parts[1]) || !"v=19".equals(parts[2])) {
            return false;
        }
        int parsedMem = -1;
        int parsedIter = -1;
        int parsedPara = -1;
        for (String kv : parts[3].split(",")) {
            if (kv.startsWith("m=")) {
                parsedMem = parsePositiveInt(kv.substring(2));
            } else if (kv.startsWith("t=")) {
                parsedIter = parsePositiveInt(kv.substring(2));
            } else if (kv.startsWith("p=")) {
                parsedPara = parsePositiveInt(kv.substring(2));
            }
        }
        if (parsedMem < 1 || parsedIter < 1 || parsedPara < 1) {
            return false;
        }
        try {
            byte[] salt = B64_DEC.decode(parts[4]);
            byte[] expectedHash = B64_DEC.decode(parts[5]);
            byte[] actualHash = derive(rawPassword, salt, parsedMem, parsedIter, parsedPara);
            return MessageDigest.isEqual(expectedHash, actualHash);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Performs a dummy verification when a username does not exist to mitigate timing enumeration.
     */
    public void verifyDummy(String rawPassword) {
        verify(rawPassword == null || rawPassword.isEmpty() ? "x" : rawPassword, dummyHashForTimingEqualization);
    }

    private byte[] derive(String password, byte[] salt, int memKb, int iter, int para) {
        try {
            cpuGate.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for password hashing permit", e);
        }
        try {
            Argon2Parameters params = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withMemoryAsKB(memKb)
                    .withIterations(iter)
                    .withParallelism(para)
                    .withSalt(salt)
                    .build();
            Argon2BytesGenerator generator = new Argon2BytesGenerator();
            generator.init(params);
            byte[] output = new byte[HASH_BYTES];
            generator.generateBytes(password.getBytes(StandardCharsets.UTF_8), output);
            return output;
        } finally {
            cpuGate.release();
        }
    }

    private static int parsePositiveInt(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}

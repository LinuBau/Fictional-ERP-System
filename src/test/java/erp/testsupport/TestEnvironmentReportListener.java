package erp.testsupport;

import erp.fw.db.PostgresTestSupport;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * JUnit Platform listener that automatically writes human-readable environment reports
 * under target/test-env/ (<TestClass>-env.txt + latest-env.txt) for every test execution.
 */
public final class TestEnvironmentReportListener implements TestExecutionListener {

    private static final DateTimeFormatter TS_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z").withZone(ZoneId.systemDefault());

    private Instant planStartedAt;
    private final Map<TestIdentifier, Instant> startTimes = new ConcurrentHashMap<>();
    private final Map<String, List<RecordedTest>> resultsByClass = new LinkedHashMap<>();

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        planStartedAt = Instant.now();
        startTimes.clear();
        synchronized (resultsByClass) {
            resultsByClass.clear();
        }
    }

    @Override
    public void executionStarted(TestIdentifier testIdentifier) {
        if (testIdentifier.isTest()) {
            startTimes.put(testIdentifier, Instant.now());
        }
    }

    @Override
    public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
        if (!testIdentifier.isTest()) {
            return;
        }
        Instant started = startTimes.getOrDefault(testIdentifier, Instant.now());
        long durationMs = Math.max(0L, Duration.between(started, Instant.now()).toMillis());
        String className = resolveClassName(testIdentifier);
        String testName = testIdentifier.getDisplayName();
        String status = testExecutionResult.getStatus().name();
        boolean usesDb = testIdentifier.getTags().stream()
                .anyMatch(t -> "db".equals(t.getName()) || "load".equals(t.getName()));
        String errorSummary = testExecutionResult.getThrowable()
                .map(t -> t.getClass().getSimpleName() + ": " + t.getMessage())
                .orElse("");

        synchronized (resultsByClass) {
            resultsByClass.computeIfAbsent(className, k -> new ArrayList<>())
                    .add(new RecordedTest(className, testName, status, durationMs, usesDb, errorSummary));
        }
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        try {
            Path outDir = Path.of("target", "test-env");
            Files.createDirectories(outDir);

            PostgresTestSupport.DbEnvironmentInfo dbInfo = PostgresTestSupport.describeEnvironment();
            String envHeader = buildEnvironmentBlock(dbInfo);

            StringBuilder masterReport = new StringBuilder();
            masterReport.append("================================================================================\n");
            masterReport.append(" ERP WORKFLOW FRAMEWORK - TEST ENVIRONMENT & EXECUTION REPORT\n");
            masterReport.append("================================================================================\n");
            masterReport.append(envHeader).append("\n");
            masterReport.append("--------------------------------------------------------------------------------\n");
            masterReport.append(" EXECUTED TESTS\n");
            masterReport.append("--------------------------------------------------------------------------------\n");

            int totalTests = 0;
            synchronized (resultsByClass) {
                for (Map.Entry<String, List<RecordedTest>> entry : resultsByClass.entrySet()) {
                    String fqcn = entry.getKey();
                    String simpleClass = simpleName(fqcn);
                    List<RecordedTest> classTests = entry.getValue();
                    boolean classUsesDb = classTests.stream().anyMatch(RecordedTest::usesPostgres);
                    totalTests += classTests.size();

                    StringBuilder classReport = new StringBuilder();
                    classReport.append("================================================================================\n");
                    classReport.append(" TEST CLASS ENVIRONMENT REPORT: ").append(fqcn).append("\n");
                    classReport.append("================================================================================\n");
                    classReport.append("Test Uses Postgres  : ")
                            .append(classUsesDb ? "YES (Database / Integration Test)" : "NO (In-Memory / Bytecode Test)")
                            .append("\n");
                    classReport.append(classUsesDb ? envHeader : buildEnvironmentBlock(
                            new PostgresTestSupport.DbEnvironmentInfo(
                                    PostgresTestSupport.DbMode.NOT_STARTED,
                                    dbInfo.dockerAvailable(),
                                    "N/A (not used by this test class)",
                                    "N/A (not used by this test class)",
                                    "N/A (not used by this test class)",
                                    "N/A"
                            ))).append("\n");
                    classReport.append("--------------------------------------------------------------------------------\n");
                    classReport.append(" TEST CASES (").append(classTests.size()).append(")\n");
                    classReport.append("--------------------------------------------------------------------------------\n");

                    masterReport.append("\n[").append(fqcn).append("]\n");
                    for (RecordedTest rt : classTests) {
                        String line = String.format("  - %-7s (%4d ms) %s%s%n",
                                rt.status(),
                                rt.durationMs(),
                                rt.testName(),
                                rt.errorSummary().isEmpty() ? "" : " -> " + rt.errorSummary());
                        classReport.append(line);
                        masterReport.append(line);
                    }

                    Path classFile = outDir.resolve(simpleClass + "-env.txt");
                    Files.writeString(classFile, classReport.toString(), StandardCharsets.UTF_8);
                }
            }

            if (totalTests == 0) {
                masterReport.append("  (No tests matched the selected filter/profile)\n");
            }

            Files.writeString(outDir.resolve("latest-env.txt"), masterReport.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Warning: Failed to write test-env report: " + e.getMessage());
        }
    }

    private String buildEnvironmentBlock(PostgresTestSupport.DbEnvironmentInfo dbInfo) {
        String osName = System.getProperty("os.name", "unknown");
        String osVersion = System.getProperty("os.version", "unknown");
        String osArch = System.getProperty("os.arch", "unknown");
        boolean isWsl = isRunningInsideWsl(osName);
        String platformType = isWsl
                ? "WSL / Linux (" + osName + " " + osVersion + " " + osArch + ")"
                : osName + " " + osVersion + " (" + osArch + ")";

        String hostname = resolveHostname();
        String wslDistro = System.getenv("WSL_DISTRO_NAME");

        StringBuilder sb = new StringBuilder();
        sb.append("Timestamp           : ").append(TS_FMT.format(planStartedAt != null ? planStartedAt : Instant.now())).append("\n");
        sb.append("Host / Platform     : ").append(hostname).append(" | ").append(platformType);
        if (wslDistro != null && !wslDistro.isBlank()) {
            sb.append(" [WSL Distro: ").append(wslDistro).append("]");
        }
        sb.append("\n");
        sb.append("Working Directory   : ").append(Path.of("").toAbsolutePath()).append("\n");
        sb.append("Java Runtime        : ").append(System.getProperty("java.vm.name", ""))
                .append(" ").append(System.getProperty("java.runtime.version", "")).append("\n");
        sb.append("JAVA_HOME / Binary  : ").append(System.getProperty("java.home", "")).append("\n");
        sb.append("Pinned Thread Trace : -Djdk.tracePinnedThreads=")
                .append(System.getProperty("jdk.tracePinnedThreads", "not-set")).append("\n");
        sb.append("Docker Available    : ").append(dbInfo.dockerAvailable()).append("\n");
        sb.append("PostgreSQL Mode     : ").append(dbInfo.mode()).append("\n");
        sb.append("PostgreSQL Source   : ").append(dbInfo.runtimeLocation()).append("\n");
        sb.append("PostgreSQL Data Dir : ").append(dbInfo.dataDirectory()).append("\n");
        sb.append("PostgreSQL JDBC URL : ").append(dbInfo.jdbcUrl()).append("\n");
        sb.append("PostgreSQL Version  : ").append(dbInfo.serverVersion());
        return sb.toString();
    }

    private static boolean isRunningInsideWsl(String osName) {
        if (!osName.toLowerCase().contains("linux")) {
            return false;
        }
        if (System.getenv("WSL_DISTRO_NAME") != null || System.getenv("WSL_INTEROP") != null) {
            return true;
        }
        try {
            Path procVersion = Path.of("/proc/version");
            if (Files.isReadable(procVersion)) {
                String content = Files.readString(procVersion).toLowerCase();
                return content.contains("microsoft") || content.contains("wsl");
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    private static String resolveHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown-host";
        }
    }

    private static String resolveClassName(TestIdentifier id) {
        TestSource source = id.getSource().orElse(null);
        if (source instanceof MethodSource ms) {
            return ms.getClassName();
        }
        if (source instanceof ClassSource cs) {
            return cs.getClassName();
        }
        String uniqueId = id.getUniqueId();
        int classIdx = uniqueId.indexOf("[class:");
        if (classIdx >= 0) {
            int end = uniqueId.indexOf(']', classIdx);
            if (end > classIdx) {
                return uniqueId.substring(classIdx + 7, end);
            }
        }
        return "UnknownTestClass";
    }

    private static String simpleName(String fqcn) {
        int lastDot = fqcn.lastIndexOf('.');
        return (lastDot >= 0) ? fqcn.substring(lastDot + 1) : fqcn;
    }

    private record RecordedTest(
            String className,
            String testName,
            String status,
            long durationMs,
            boolean usesPostgres,
            String errorSummary
    ) {
    }
}

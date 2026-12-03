package com.jme3.renderer.vulkan;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * GPU smoke runner: launches every Vulkan demo in its own JVM with validation layers
 * enabled, then fails when a demo crashes, times out, logs a Vulkan validation error,
 * or reports a non-zero {@code [stats] dropped:} counter (previously-silent failures —
 * UBO-ring overflow, queue-full drops, deferred-release exceptions). Demos run with
 * {@code -Djme3.vulkan.stats=true} so that summary line is always printed.
 *
 * <p>Invoked by the {@code gpuSmoke} Gradle task; this is a tool, not a JUnit test.</p>
 *
 * <pre>
 * .\gradlew gpuSmoke
 * .\gradlew gpuSmoke -PgpuSmokeFrames=300
 * .\gradlew gpuSmoke "-PgpuSmokeOnly=VulkanMsaaTest,VulkanMrtTest"
 * </pre>
 *
 * <p>Per-demo output is written to {@code build/gpu-smoke/<Demo>.log}.</p>
 */
public final class GpuSmokeRunner {

    /** Demos that can run unattended (compute demos self-skip when unsupported). */
    private static final List<String> DEFAULT_DEMOS = Arrays.asList(
            "VulkanSmokeTest",
            "VulkanHelloTest",
            "VulkanContextRestartTest",
            "VulkanContextResizeTest",
            "VulkanStockUnshadedTest",
            "VulkanStockLightingTest",
            "VulkanStockPbrTest",
            "VulkanStockPbrIblTest",
            "VulkanStockSkyTest",
            "VulkanStockShaderNodesTest",
            "VulkanRttTest",
            "VulkanFilterTest",
            "VulkanShadowTest",
            "VulkanInstancingTest",
            "VulkanInterleavedMeshTest",
            "VulkanMrtTest",
            "VulkanMsaaTest",
            "VulkanMainMsaaTest",
            "VulkanStencilWireframeTest",
            "VulkanUboTest",
            "VulkanSamplerArrayTest",
            "VulkanParticleTest",
            "VulkanBloomTest",
            "VulkanWaterTest",
            "VulkanDdsTest",
            "VulkanTessellationTest",
            "VulkanGeometryShaderTest",
            "VulkanTessGeomTest",
            "VulkanOffscreenReadbackTest",
            "VulkanCubeMapRtTest",
            "VulkanDeferredTest",
            "VulkanTerrainTest",
            "VulkanGpuTimerTest",
            "VulkanPerStepGpuTimerTest",
            "VulkanAuroraTest",
            "VulkanMultiSetTextureTest",
            "VulkanMultiSetTextureTest1",
            "VulkanDynamicResourceScaleTest",
            "VulkanUpdateBufferDataTest",
            "VulkanDynamicTextureTest",
            "VulkanVariantTest",
            // C7b 起：正确性护栏进 smoke。探针 exit 1 = 串材质回归；parity 跑默认
            // checksum 模式（compare 断言由专用 runVulkan 命令做）。两者都自退出。
            "VulkanMaterialCacheProbeTest",
            "VulkanParityTest",
            "VulkanComputeTest",
            "VulkanSSBOTest");

    /** 非零丢弃计数（C7 项 7）：[stats] dropped: 行任一计数器 >0 = 曾经静默失败。
     *  锚定 "[stats] dropped:" 前缀，避免 demo 自己的 "… dropped: N …" 日志误触发；
     *  闸依赖退出时打印的 [stats] 行——demo 在打印前提前退出/被 kill 的场景由 exit code / timeout 兜底。 */
    private static final java.util.regex.Pattern DROPPED_COUNTER =
            java.util.regex.Pattern.compile("\\[stats\\] dropped:\\s.*=\\s*[1-9]");

    /** 行首的 [skip] 标记（compute/GS demo 在设备不支持时打印并退出）。 */
    private static final java.util.regex.Pattern SKIP_MARKER =
            java.util.regex.Pattern.compile("(?m)^\\[skip\\]");

    /** Lower-case markers that always indicate a broken run. */
    private static final String[] ERROR_MARKERS = {
        "validation error",
        // VVL 的错误前缀（VkContext 的 debug callback 输出），例如
        // "[VK-VALIDATION][ERROR] vkGetQueryPoolResults(): query not reset".
        "[vk-validation][error]",
        "vk_error",
        "exception in thread",
        "assetnotfoundexception",
        "outofmemoryerror",
        "unsatisfiedlinkerror",
    };

    private static final String DEMO_PACKAGE = "com.jme3.lwjgl.test.";

    private GpuSmokeRunner() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        int frames = 60;
        long timeoutSeconds = 300L;
        Path logDir = Paths.get("build", "gpu-smoke");
        List<String> demos = new ArrayList<>();

        for (String arg : args) {
            if (arg.startsWith("--frames=")) {
                frames = Integer.parseInt(arg.substring("--frames=".length()).trim());
            } else if (arg.startsWith("--timeout=")) {
                timeoutSeconds = Long.parseLong(arg.substring("--timeout=".length()).trim());
            } else if (arg.startsWith("--log-dir=")) {
                logDir = Paths.get(arg.substring("--log-dir=".length()).trim());
            } else if (arg.startsWith("--only=")) {
                for (String demo : arg.substring("--only=".length()).split(",")) {
                    String trimmed = demo.trim();
                    if (!trimmed.isEmpty()) {
                        demos.add(trimmed.contains(".") ? trimmed : DEMO_PACKAGE + trimmed);
                    }
                }
            } else if (arg.startsWith("--")) {
                System.err.println("Unknown option: " + arg);
                System.exit(2);
            } else {
                demos.add(arg.contains(".") ? arg : DEMO_PACKAGE + arg);
            }
        }
        if (demos.isEmpty()) {
            for (String demo : DEFAULT_DEMOS) {
                demos.add(DEMO_PACKAGE + demo);
            }
        }

        Files.createDirectories(logDir);
        cleanLogs(logDir);

        String javaBinary = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        boolean mac = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac");

        System.out.println("gpuSmoke: " + demos.size() + " demo(s), " + frames
                + " frames each, validation layers required, logs in " + logDir);

        List<String> failures = new ArrayList<>();
        for (String demo : demos) {
            String simpleName = demo.substring(demo.lastIndexOf('.') + 1);
            System.out.printf("  %-34s", simpleName);
            System.out.flush();

            List<String> command = new ArrayList<>();
            command.add(javaBinary);
            command.add("-Djme3.vulkan.demo.frames=" + frames);
            command.add("-Djme3.vulkan.demo.validation=true");
            command.add("-Djme3.vulkan.requireValidation=true");
            // C7 项 7：让每个 demo 在退出时打印 [stats] dropped: 行，非零计数即失败。
            command.add("-Djme3.vulkan.stats=true");
            // 让冒烟测试用独立缓存目录：不污染用户缓存，且 demo 顺序执行时后一个能复用前一个的 blob
            command.add("-Djme3.vulkan.pipelineCacheDir="
                    + logDir.resolve("cache").toAbsolutePath());
            if (mac) {
                command.add("-XstartOnFirstThread");
            }
            command.add("-cp");
            command.add(classpath);
            command.add(VulkanLauncher.class.getName());
            command.add(demo);

            Path logFile = logDir.resolve(simpleName + ".log");
            RunOutcome outcome = run(command, logFile, timeoutSeconds);
            Files.write(logFile, outcome.output.getBytes(StandardCharsets.UTF_8));

            String problem = findProblem(outcome);
            if (problem == null) {
                System.out.println("ok");
            } else {
                System.out.println("FAIL");
                failures.add(simpleName + ": " + problem + "  (log: " + logFile + ")");
                for (String line : outcome.output.split("\\R")) {
                    if (isErrorLine(line)) {
                        System.out.println("      " + line.trim());
                    }
                }
            }
        }

        if (!failures.isEmpty()) {
            System.err.println();
            System.err.println("gpuSmoke failed for " + failures.size() + "/" + demos.size()
                    + " demo(s):");
            for (String failure : failures) {
                System.err.println("  " + failure);
            }
            System.exit(1);
        }
        System.out.println("gpuSmoke: all " + demos.size() + " demo(s) passed");
    }

    private static void cleanLogs(Path logDir) throws IOException {
        File[] files = logDir.toFile().listFiles((dir, name) -> name.endsWith(".log"));
        if (files != null) {
            for (File file : files) {
                Files.deleteIfExists(file.toPath());
            }
        }
    }

    private static RunOutcome run(List<String> command, Path logFile, long timeoutSeconds)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        Process process = builder.start();

        StringBuilder output = new StringBuilder();
        Thread reader = new Thread(() -> {
            try (java.io.BufferedReader in = new java.io.BufferedReader(
                    new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    synchronized (output) {
                        output.append(line).append('\n');
                    }
                }
            } catch (IOException e) {
                synchronized (output) {
                    output.append("[gpuSmoke] failed to read output: ").append(e).append('\n');
                }
            }
        }, "gpuSmoke-reader-" + logFile.getFileName());
        reader.setDaemon(true);
        reader.start();

        boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            process.waitFor(10, TimeUnit.SECONDS);
        }
        reader.join(5000L);

        synchronized (output) {
            if (!finished) {
                output.append("[gpuSmoke] timed out after ").append(timeoutSeconds).append("s\n");
            }
            return new RunOutcome(finished ? process.exitValue() : -1, output.toString(), !finished);
        }
    }

    private static String findProblem(RunOutcome outcome) {
        if (outcome.timedOut) {
            return "timed out";
        }
        for (String line : outcome.output.split("\\R")) {
            if (isErrorLine(line)) {
                return "log matched: " + line.trim();
            }
        }
        if (outcome.exitCode != 0) {
            return "exit code " + outcome.exitCode;
        }
        // C7：dropped/cachePressure 闸依赖退出时的 [stats] 行。System.exit 早退的 demo
        // （如探针）必须在 exit 前自己打印 stats.summary()，否则在这里判失败——
        // 不允许存在“既没跑、也没被门禁看见”的第三类运行。[skip] 行首锚定：中途出现
        // “[skip] …”说明性文字不能当免检牌（现存两个真 skip demo 的标记都在行首）。
        if (!SKIP_MARKER.matcher(outcome.output).find()
                && !outcome.output.contains("[stats] dropped:")) {
            return "no [stats] dropped: summary and no [skip] marker — escaped the drop gate";
        }
        return null;
    }

    private static boolean isErrorLine(String line) {
        String lower = line.toLowerCase(Locale.ROOT);
        for (String marker : ERROR_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        // 丢弃计数是大小写敏感的 [stats] 行，用原样匹配（C7 项 7）。
        if (DROPPED_COUNTER.matcher(line).find()) {
            return true;
        }
        return false;
    }

    private static final class RunOutcome {
        final int exitCode;
        final String output;
        final boolean timedOut;

        RunOutcome(int exitCode, String output, boolean timedOut) {
            this.exitCode = exitCode;
            this.output = output;
            this.timedOut = timedOut;
        }
    }
}

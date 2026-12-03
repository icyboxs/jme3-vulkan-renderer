package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.vulkan.VKRenderer;
import com.jme3.renderer.vulkan.VulkanRuntime;
import com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats;
import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * draw 规模阶梯基准（main() 入口，phase1 §5 / C3）。
 *
 * <p>目的：把「每 draw 提交成本」随 draw 数的标度测出来，作为阶段 2 全部 A/B 的
 * 对照基线。三个场景模式见 {@link #MODES}：
 * same/mixed 是 unique-mesh（autoInstance 永不合并，测变体净开销），
 * shared 是唯一可合并形态（测 Layer 3 收益）。</p>
 *
 * <p>几何为 {@code Box(0.5,0.5,0.5)} 的<b>独立 Mesh 实例</b>——复刻"每个 Geometry
 * 自带 Mesh"的真实布局（{@code DrawCmdBuilder} 因此用布局签名而非对象身份做缓存键）。
 * 相机在每档内固定（仅按网格尺寸取景，保证 N 个 draw 全部入队不被视锥剔除；
 * 不做动画 ⇒ 帧间差异只来自提交成本）；<b>不使用</b> {@code readFrameBuffer}，
 * 避免离屏 flush 的 GPU 等待污染 {@code [stats] build} 段（{@code VulkanRuntimeStats}
 * 的 frameBuildNanos 注释偏差 (2)）。</p>
 *
 * <p>运行（默认 same/mixed × 1000/5000，每档 warmup 30 + 采样 120）：</p>
 * <pre>{@code
 * .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanDrawScaleBenchTest" `
 *   "-Djme3.vulkan.bench.draws=1000,5000" "-Djme3.vulkan.stats=true" "-Djme3.vulkan.demo.frames=650"
 * }</pre>
 *
 * <p>有效性硬规则：某档运行期间任一丢弃计数器（UBO 环 / 队列满 / copy 满）发生变化，
 * 该档数据作废并打印 {@code [bench] ... INVALID}——"变快"不允许来自"少画了东西"。</p>
 */
public class VulkanDrawScaleBenchTest extends LegacyApplication {

    private static final int WARMUP_FRAMES = 30;
    private static final int MEASURE_FRAMES = 120;
    /**
     * 三个场景模式：
     * <ul>
     *   <li><b>same</b>：N 个独立 Mesh + 1 个共享 Material（unique-mesh，谓词 5 下
     *       autoInstance 永不合并，测变体净开销的对照）；</li>
     *   <li><b>mixed</b>：N 个独立 Mesh + N 个独立 Material（真实材质分布）；</li>
     *   <li><b>shared</b>（C13/Q4b）：1 个 Mesh 实例被 N 个 Geometry 复用 + 1 个共享
     *       Material——唯一能触发 Layer 3 合并的形态（同 pipelineKey/batchKey/meshGpu
     *       身份），用来测合并的真实收益。autoInstance 关时 shared 与 same 提交等价。</li>
     * </ul>
     */
    private static final String[] MODES = {"same", "mixed", "shared"};
    /**
     * env-anchor 相对锚点（ms）：IMMEDIATE/images=2 <b>完整阶梯轮</b>（默认 draws=1000,5000，
     * 4 档 × 150 帧 = 600 帧）的稳态 present——基线表就是这个 regime 录的。实测三次：
     * 2.811 / 2.767 / 2.734（±2%）。单档诊断轮（draws=1000，仅 300 帧）落在另一个
     * regime（≈1.25ms），会被正确地标 DRIFTED——它本来就不该与基线表互比。
     * 换机器/驱动后用 {@code -Djme3.vulkan.bench.anchor=N} 覆盖，或 {@code =off}/0 关闭判定只打印。
     */
    private static final double ENV_ANCHOR_PRESENT_MS = readAnchorOverride(2.811);

    /** @return 锚点值；{@code <= 0} 表示关闭 DRIFTED 判定（仍打印实际值）。 */
    private static double readAnchorOverride(double machineDefault) {
        String v = System.getProperty("jme3.vulkan.bench.anchor");
        if (v == null || v.trim().isEmpty()) {
            return machineDefault;
        }
        if ("off".equalsIgnoreCase(v.trim())) {
            return 0.0;
        }
        try {
            double d = Double.parseDouble(v.trim());
            return Math.max(0.0, d);
        } catch (NumberFormatException e) {
            System.out.println("[bench] bad -Djme3.vulkan.bench.anchor='" + v + "'; using default");
            return machineDefault;
        }
    }

    private final int[] drawLadder;
    /** 场景 = mode × drawCount 的笛卡尔积。 */
    private final int scenarios;
    private final int totalFrames;

    private Node scene;
    private ViewPort viewPort;
    private Camera camera;

    private int scenarioIndex;
    private int framesInScenario;
    private int frameCounter;
    private boolean finished;
    private final List<long[]> samples = new ArrayList<>();
    private int sampleCount;
    private long lastFrameNanos;

    // 本档起点处的丢弃计数快照（场景切换时重置），非零增量 ⇒ 数据作废。
    private long snapUboOverflow;
    private long snapQueueFull;
    private long snapCopiesFull;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        if (com.jme3.renderer.vulkan.VulkanRuntimeOptions.isVulkanRequested()) {
            settings.setRenderer(com.jme3.renderer.vulkan.VulkanSystemDelegate.RENDERER_NAME);
        } else {
            settings.setCustomRenderer(VulkanContext.class);
        }
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setVSync(false);
        settings.setTitle("Vulkan draw-scale bench");
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanDrawScaleBenchTest app = new VulkanDrawScaleBenchTest();
        app.setSettings(settings);
        app.start();
    }

    public VulkanDrawScaleBenchTest() {
        this.drawLadder = parseDraws(System.getProperty("jme3.vulkan.bench.draws", "1000,5000"));
        this.scenarios = MODES.length * drawLadder.length;
        // 默认给足全部档位；-Djme3.vulkan.demo.frames 可截断（尾档会因提前结算而样本数少）。
        this.totalFrames = Integer.getInteger("jme3.vulkan.demo.frames",
                (WARMUP_FRAMES + MEASURE_FRAMES) * scenarios + 10);
    }

    private static int[] parseDraws(String spec) {
        String[] parts = spec.split(",");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = Integer.parseInt(parts[i].trim());
            if (out[i] <= 0) {
                throw new IllegalArgumentException("bad -Djme3.vulkan.bench.draws entry: " + parts[i]);
            }
        }
        return out;
    }

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        camera = new Camera(settings.getWidth(), settings.getHeight());
        camera.setFrustumPerspective(45f,
                (float) settings.getWidth() / Math.max(1, settings.getHeight()), 0.1f, 5000f);

        viewPort = renderManager.createMainView("Main", camera);
        viewPort.setClearFlags(true, true, true);
        viewPort.setBackgroundColor(ColorRGBA.Black);

        scene = new Node("Scene");
        viewPort.attachScene(scene);

        for (int i = 0; i < scenarios; i++) {
            samples.add(new long[MEASURE_FRAMES]);
        }
        enterScenario(0);
        lastFrameNanos = System.nanoTime();
    }

    @Override
    public void update() {
        super.update();
        if (finished) {
            return;
        }

        long now = System.nanoTime();
        long delta = now - lastFrameNanos;
        lastFrameNanos = now;

        framesInScenario++;
        long[] bucket = samples.get(scenarioIndex);
        if (framesInScenario > WARMUP_FRAMES && sampleCount < MEASURE_FRAMES) {
            bucket[sampleCount++] = delta;
        }

        // LegacyApplication 不会自己推进场景图/渲染——必须显式调用。
        scene.updateGeometricState();
        renderManager.render(timer.getTimePerFrame(), true);

        frameCounter++;
        if (framesInScenario >= WARMUP_FRAMES + MEASURE_FRAMES || frameCounter >= totalFrames) {
            reportScenario(scenarioIndex);
            int next = scenarioIndex + 1;
            if (next >= scenarios || frameCounter >= totalFrames) {
                finished = true;
                printDroppedSummary();
                stop();
            } else {
                enterScenario(next);
            }
        }
    }

    private void enterScenario(int index) {
        scenarioIndex = index;
        framesInScenario = 0;
        sampleCount = 0;

        // 记录丢弃计数快照，reportScenario 用它判定本档数据是否作废。
        snapUboOverflow = currentUboOverflow();
        snapQueueFull = com.jme3.renderer.vulkan.render.DrawQueue.drawsDropped();
        snapCopiesFull = com.jme3.renderer.vulkan.render.DrawQueue.copiesDropped();

        String mode = MODES[index / drawLadder.length];
        int draws = drawLadder[index % drawLadder.length];

        scene.detachAllChildren();
        float extent = buildGrid(mode, draws);
        frameCamera(extent);
        System.out.println("[bench] scenario mode=" + mode + " draws=" + draws);
    }

    /**
     * 独立 Mesh 实例的网格阵列，正方形排布。
     *
     * @return 网格边长（世界单位），供相机取景
     */
    private float buildGrid(String mode, int count) {
        float spacing = 1.1f;
        int side = (int) Math.ceil(Math.sqrt((double) count));
        float half = (side - 1) * spacing * 0.5f;
        boolean shareMesh = "shared".equals(mode);
        Mesh singleMesh = shareMesh ? new Box(0.5f, 0.5f, 0.5f) : null;
        Material shared = null;
        if ("same".equals(mode) || shareMesh) {
            shared = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            shared.setColor("Color", ColorRGBA.Green);
        }
        int made = 0;
        outer:
        for (int z = 0; z < side; z++) {
            for (int x = 0; x < side; x++) {
                if (made >= count) {
                    break outer;
                }
                // shared 模式复用同一 Mesh 对象（同一 VkMeshGpu 身份 ⇒ 谓词 5 通过）；
                // 其余模式维持"每 Geometry 独立 Mesh"的真实所有权形态。
                Mesh box = singleMesh != null ? singleMesh : new Box(0.5f, 0.5f, 0.5f);
                Geometry g = new Geometry("b" + made, box);
                Material m = shared;
                if (m == null) {
                    m = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
                    m.setColor("Color", ColorRGBA.Green);
                }
                g.setMaterial(m);
                g.setLocalTranslation(x * spacing - half, 0f, z * spacing - half);
                scene.attachChild(g);
                made++;
            }
        }
        return (side - 1) * spacing;
    }

    /**
     * 近似俯视取景：高度按 fov 反算，保证整张网格（含对角线）在视锥内——
     * "draws=N" 必须真的是 N 个入队 draw，剔除会虚报档位。0.15 的横向偏移
     * 避免视线与 up=(0,1,0) 退化。
     */
    private void frameCamera(float extent) {
        double vfov = Math.toRadians(45.0);
        double hFov = 2.0 * Math.atan(Math.tan(vfov / 2.0) * (double) settings.getWidth() / Math.max(1, settings.getHeight()));
        float need = (float) (extent * Math.sqrt(2.0)); // 对角线覆盖，含 box 自身半径余量
        float dist = (float) (need / (2.0 * Math.min(Math.tan(vfov / 2.0), Math.tan(hFov / 2.0)))) * 1.2f;
        camera.setLocation(new Vector3f(0f, dist, dist * 0.15f));
        camera.lookAt(new Vector3f(0f, 0f, 0f), Vector3f.UNIT_Y);
        camera.update();
    }

    private long currentUboOverflow() {
        if (!(renderManager.getRenderer() instanceof VKRenderer)) {
            return 0L; // 非 Vulkan renderer（不应发生），UBO 环计数不可用时按 0 处理
        }
        VulkanRuntime rt = ((VKRenderer) renderManager.getRenderer()).getRuntime();
        VulkanRuntimeStats s = rt == null ? null : rt.getStats();
        return s == null ? 0L : s.drawsDroppedUboOverflow;
    }

    private void reportScenario(int index) {
        String mode = MODES[index / drawLadder.length];
        int draws = drawLadder[index % drawLadder.length];

        long dUbo = currentUboOverflow() - snapUboOverflow;
        long dQueue = com.jme3.renderer.vulkan.render.DrawQueue.drawsDropped() - snapQueueFull;
        long dCopies = com.jme3.renderer.vulkan.render.DrawQueue.copiesDropped() - snapCopiesFull;

        long[] copy = Arrays.copyOf(samples.get(index), sampleCount);
        Arrays.sort(copy);
        if (copy.length == 0) {
            System.out.println("[bench] mode=" + mode + " draws=" + draws + " INVALID no-samples");
            return;
        }
        double median = copy[copy.length / 2] / 1_000_000.0;
        double p90 = copy[(int) Math.round(0.90 * (copy.length - 1))] / 1_000_000.0;
        double min = copy[0] / 1_000_000.0;
        double max = copy[copy.length - 1] / 1_000_000.0;
        System.out.println(String.format(Locale.ROOT,
                "[bench] mode=%s draws=%d median=%.2fms p90=%.2fms min=%.2f max=%.2f",
                mode, draws, median, p90, min, max));
        if (dUbo != 0 || dQueue != 0 || dCopies != 0) {
            // phase1 §5.1：dropped 非 0 ⇒ 该档作废（画面缺内容时"快"没有意义）。
            System.out.println("[bench] mode=" + mode + " draws=" + draws
                    + " INVALID dropped-during-scenario uboOverflow=" + dUbo
                    + " queueFull=" + dQueue + " copiesFull=" + dCopies);
        }
    }

    private void printDroppedSummary() {
        System.out.println("[bench] dropped-total: uboOverflow=" + currentUboOverflow()
                + " queueFull=" + com.jme3.renderer.vulkan.render.DrawQueue.drawsDropped()
                + " copiesFull=" + com.jme3.renderer.vulkan.render.DrawQueue.copiesDropped());

        // 环境 sanity 锚点（C5）：present 成本对驱动/显示状态极敏感，跨天绝对值不可比。
        // 相对锚点 = 完整阶梯轮的稳态 present（基线表 regime，见常量注释）。判定带 ±50%：
        // 高于带 ⇒ 环境漂移（vsync 误开 ≈16ms、驱动重置）；低于带 ⇒ 单档诊断轮或并行
        // 干扰/离屏模式（C7b 时代实测过 0.11ms 的"太快"异常）——两种方向都作废重跑。
        if (!(renderManager.getRenderer() instanceof VKRenderer)) {
            return;
        }
        VulkanRuntime rt = ((VKRenderer) renderManager.getRenderer()).getRuntime();
        VulkanRuntimeStats s = rt == null ? null : rt.getStats();
        if (s == null || s.frameStageCount == 0) {
            return;
        }
        double presentMs = s.framePresentNanos / 1_000_000.0 / s.frameStageCount;
        String flag;
        if (ENV_ANCHOR_PRESENT_MS > 0.0
                && Math.abs(presentMs - ENV_ANCHOR_PRESENT_MS) / ENV_ANCHOR_PRESENT_MS > 0.5) {
            // 高于带：环境漂移（vsync 误开/驱动重置）。低于带：单档诊断轮或并行干扰、
            // 离屏模式（"太快"同样是异常，C7b 时代实测过 0.11ms 的污染轮）。
            flag = "  <-- DRIFTED (>±50% vs anchor): numbers void, re-run";
        } else {
            flag = ENV_ANCHOR_PRESENT_MS <= 0.0 ? "  (anchor off)" : "";
        }
        System.out.printf(Locale.ROOT,
                "[bench] env-anchor: images=%d present=%.3fms mode=%s%s%n",
                s.swapchainImageCount, presentMs,
                com.jme3.renderer.vulkan.context.VkContext.describePresentMode(s.swapchainPresentMode), flag);
    }
}

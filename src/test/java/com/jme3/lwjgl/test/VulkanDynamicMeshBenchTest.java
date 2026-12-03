package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.system.AppSettings;
import com.jme3.util.BufferUtils;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Locale;

/**
 * 动态网格上传基准（main() 入口）。
 *
 * <p>测量「客户端每帧改顶点数据」在 Vulkan 后端上的真实成本，覆盖两条更新路径：</p>
 * <ul>
 *   <li><b>updateData</b>：沿用同一个 {@link VertexBuffer} 对象（{@code vb.updateData(...)}）；</li>
 *   <li><b>replace</b>：每帧用新的 {@link VertexBuffer} 覆盖属性（{@code BitmapText} /
 *       动态几何的常见写法，走 {@code reuploadReplacedVertexBuffers}）。</li>
 * </ul>
 *
 * <p>四个场景（每个场景先跑 warmup 帧丢弃，再采样 measure 帧）：</p>
 * <table>
 *   <tr><th>场景</th><th>网格数 × 顶点数</th><th>更新方式</th></tr>
 *   <tr><td>A</td><td>1 × 100k</td><td>updateData</td></tr>
 *   <tr><td>B</td><td>1 × 100k</td><td>replace</td></tr>
 *   <tr><td>C</td><td>100 × 1k</td><td>updateData</td></tr>
 *   <tr><td>D</td><td>100 × 1k</td><td>replace</td></tr>
 * </table>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanDynamicMeshBenchTest"}，
 * 用 {@code -Djme3.vulkan.demo.frames=N} 控制总帧数；
 * 配合 {@code -Djme3.vulkan.stats=true} 可看到 {@code [stats] meshUpload} 的
 * vboCreate / vboDestroy / bufferWrites 计数（优化后稳态 vboCreate 应不再随帧增长）。</p>
 */
public class VulkanDynamicMeshBenchTest extends LegacyApplication {

    private static final int BIG_VERTS = 100_000;
    private static final int SMALL_MESHES = 100;
    private static final int SMALL_VERTS = 1_000;
    private static final int WARMUP_FRAMES = 60;
    private static final int MEASURE_FRAMES = 240;

    private static final int SCENARIOS = 4;

    private final int totalFrames =
            Integer.getInteger("jme3.vulkan.demo.frames", (WARMUP_FRAMES + MEASURE_FRAMES) * SCENARIOS);

    private Node scene;
    private ViewPort viewPort;
    private Material material;
    private Geometry[] geometries;

    private int scenario;
    private int framesInScenario;
    private int frameCounter;
    private boolean finished;
    private final long[][] samples = new long[SCENARIOS][MEASURE_FRAMES];
    private int sampleCount;
    private long lastFrameNanos;
    private FloatBuffer scratch;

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
        settings.setTitle("Vulkan dynamic mesh bench");
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanDynamicMeshBenchTest app = new VulkanDynamicMeshBenchTest();
        app.setSettings(settings);
        app.start();
    }

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera camera = new Camera(settings.getWidth(), settings.getHeight());
        camera.setFrustumPerspective(45f,
                (float) settings.getWidth() / Math.max(1, settings.getHeight()), 0.1f, 1000f);
        viewPort = renderManager.createMainView("Main", camera);
        viewPort.setClearFlags(true, true, true);
        viewPort.setBackgroundColor(ColorRGBA.Black);

        scene = new Node("Scene");
        viewPort.attachScene(scene);

        material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", ColorRGBA.Green);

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
        if (framesInScenario > WARMUP_FRAMES && sampleCount < MEASURE_FRAMES) {
            samples[scenario][sampleCount++] = delta;
        }

        // 本帧的顶点更新（在渲染之前，模拟客户端每帧重建动态网格）
        applyUpdate();

        scene.updateGeometricState();
        renderManager.render(timer.getTimePerFrame(), true);

        frameCounter++;
        if (framesInScenario >= WARMUP_FRAMES + MEASURE_FRAMES || frameCounter >= totalFrames) {
            reportScenario(scenario);
            int next = scenario + 1;
            if (next >= SCENARIOS || frameCounter >= totalFrames) {
                finished = true;
                stop();
            } else {
                enterScenario(next);
            }
        }
    }

    private void enterScenario(int next) {
        scenario = next;
        framesInScenario = 0;
        sampleCount = 0;
        scene.detachAllChildren();
        geometries = buildScenario(next);
        for (Geometry geometry : geometries) {
            scene.attachChild(geometry);
        }
        System.out.println("[bench] scenario=" + name(next)
                + " meshes=" + geometries.length
                + " vertsPerMesh=" + (next < 2 ? BIG_VERTS : SMALL_VERTS)
                + " update=" + (next % 2 == 0 ? "updateData" : "replace"));
    }

    private Geometry[] buildScenario(int index) {
        int meshCount = index < 2 ? 1 : SMALL_MESHES;
        int verts = index < 2 ? BIG_VERTS : SMALL_VERTS;
        Geometry[] out = new Geometry[meshCount];
        for (int i = 0; i < meshCount; i++) {
            Mesh mesh = new Mesh();
            mesh.setMode(Mesh.Mode.Triangles);
            mesh.setBuffer(VertexBuffer.Type.Position, 3, positions(verts, 0f));
            mesh.updateBound();
            Geometry geometry = new Geometry("Bench" + i, mesh);
            geometry.setMaterial(material);
            out[i] = geometry;
        }
        return out;
    }

    /** 每帧修改所有网格的 Position：偶数场景 updateData，奇数场景整块替换。 */
    private void applyUpdate() {
        boolean replace = scenario % 2 == 1;
        float phase = frameCounter * 0.01f;
        for (Geometry geometry : geometries) {
            Mesh mesh = geometry.getMesh();
            int verts = mesh.getVertexCount();
            FloatBuffer data = positions(verts, phase);
            if (replace) {
                mesh.clearBuffer(VertexBuffer.Type.Position);
                mesh.setBuffer(VertexBuffer.Type.Position, 3, data);
                mesh.updateBound();
            } else {
                mesh.getBuffer(VertexBuffer.Type.Position).updateData(data);
            }
        }
    }

    private FloatBuffer positions(int verts, float phase) {
        if (scratch == null || scratch.capacity() < verts * 3) {
            scratch = BufferUtils.createFloatBuffer(Math.max(verts * 3, BIG_VERTS * 3));
        }
        scratch.clear();
        for (int i = 0; i < verts; i++) {
            float f = i + phase;
            scratch.put((float) Math.sin(f * 0.01f) * 10f);
            scratch.put((float) Math.cos(f * 0.013f) * 10f);
            scratch.put((float) Math.sin(f * 0.007f) * 2f);
        }
        scratch.flip();
        return scratch;
    }

    private void reportScenario(int index) {
        long[] copy = Arrays.copyOf(samples[index], sampleCount);
        Arrays.sort(copy);
        if (copy.length == 0) {
            return;
        }
        double avgMs = 0;
        for (long v : copy) {
            avgMs += v / 1_000_000.0;
        }
        avgMs /= copy.length;
        long p50 = copy[(int) Math.round(0.50 * (copy.length - 1))];
        long p95 = copy[(int) Math.round(0.95 * (copy.length - 1))];
        System.out.println(String.format(Locale.ROOT,
                "[bench] %s avg=%.3f ms p50=%.3f ms p95=%.3f ms fps=%.1f",
                name(index), avgMs, p50 / 1_000_000.0, p95 / 1_000_000.0,
                1000.0 / Math.max(avgMs, 1e-6)));
    }

    private static String name(int index) {
        switch (index) {
            case 0:
                return "A-1x100k-updateData";
            case 1:
                return "B-1x100k-replace";
            case 2:
                return "C-100x1k-updateData";
            default:
                return "D-100x1k-replace";
        }
    }
}

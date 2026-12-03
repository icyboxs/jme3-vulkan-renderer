package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;

/**
 * per-task GPU 计时回归测试：同一帧里给两个渲染步骤（离屏“重”场景 / 主窗口“轻”场景）
 * 各分配一个 profiler task，断言两者拿到<b>不同</b>且“重的更大”的 GPU 耗时。
 *
 * <p>旧实现（{@code getProfilingTime()} 直接返回整帧耗时）会让两个 task 得到完全
 * 相同的数值，本测试因此失败；这也是 {@code GpuTaskProfiler} 的验收点。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanPerStepGpuTimerTest"}
 * （需要 {@code -Djme3.vulkan.demo.frames=N} 才会自动退出）。</p>
 */
public class VulkanPerStepGpuTimerTest extends LegacyApplication {

    private static final int RTT_SIZE = 1024;
    private static final int HEAVY_GEOMETRIES = 600;
    /** 丢弃预热帧（首帧 shader/pipeline 创建会把重场景的耗时光环化）。 */
    private static final int WARMUP_FRAMES = 20;

    private final Node mainScene = new Node("MainScene");
    private final Node heavyScene = new Node("HeavyScene");

    private ViewPort heavyView;

    private int heavyTask = -1;
    private int lightTask = -1;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    private long heavySumNanos;
    private long lightSumNanos;
    private int heavySamples;
    private int lightSamples;
    private int identicalSamples;

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Material shared = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        shared.setBoolean("UseMaterialColors", true);
        shared.setColor("Diffuse", new ColorRGBA(0.8f, 0.45f, 0.2f, 1f));
        shared.setColor("Ambient", new ColorRGBA(0.2f, 0.2f, 0.2f, 1f));
        shared.setColor("Specular", ColorRGBA.White);
        shared.setFloat("Shininess", 32f);

        // ---- 重步骤：离屏 1024²，600 个小盒子 ----
        Texture2D colorTex = new Texture2D(RTT_SIZE, RTT_SIZE, Image.Format.RGBA8);
        colorTex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        colorTex.setMagFilter(Texture.MagFilter.Bilinear);

        FrameBuffer frameBuffer = new FrameBuffer(RTT_SIZE, RTT_SIZE, 1);
        frameBuffer.setColorTexture(colorTex);
        frameBuffer.setDepthBuffer(Image.Format.Depth24);

        Camera heavyCam = new Camera(RTT_SIZE, RTT_SIZE);
        heavyCam.setFrustumPerspective(45f, 1f, 0.1f, 200f);
        heavyCam.setLocation(new Vector3f(0f, 0f, 18f));
        heavyCam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);

        Box box = new Box(0.18f, 0.18f, 0.18f);
        for (int i = 0; i < HEAVY_GEOMETRIES; i++) {
            Geometry geom = new Geometry("Heavy" + i, box);
            geom.setMaterial(shared);
            float a = (float) (i * 2.399963); // 黄金角螺旋，避免完全重叠
            float r = 1.2f + (i % 17) * 0.28f;
            geom.setLocalTranslation(
                    (float) Math.cos(a) * r,
                    (float) Math.sin(a) * r,
                    (i % 23) * 0.12f - 1.4f);
            heavyScene.attachChild(geom);
        }

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.5f, -2f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.1f));
        heavyScene.addLight(sun);
        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.3f));
        heavyScene.addLight(ambient);

        // 注册到 RenderManager 的 pre 列表（和 VulkanRttTest 一致），但仍由 update()
        // 显式渲染：这样两个步骤各自完整地落在一个 profiler task 里，
        // 也不会被 renderManager.render() 重复渲染一次。
        heavyView = renderManager.createPreView("HeavyView", heavyCam);
        heavyView.setClearFlags(true, true, true);
        heavyView.setBackgroundColor(new ColorRGBA(0.05f, 0.08f, 0.14f, 1f));
        heavyView.setOutputFrameBuffer(frameBuffer);
        heavyView.attachScene(heavyScene);

        // ---- 轻步骤：主窗口 viewport，一个球 ----
        ViewPort mainView = renderManager.createMainView("Main", getCamera());
        mainView.setClearFlags(true, true, true);
        mainView.setBackgroundColor(new ColorRGBA(0.05f, 0.06f, 0.08f, 1f));
        mainView.attachScene(mainScene);

        getCamera().setLocation(new Vector3f(0f, 0f, 5f));
        getCamera().lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);

        Geometry sphere = new Geometry("Light", new Sphere(16, 32, 1.2f));
        Material sphereMat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        sphereMat.setBoolean("UseMaterialColors", true);
        sphereMat.setColor("Diffuse", new ColorRGBA(0.3f, 0.6f, 0.9f, 1f));
        sphereMat.setColor("Ambient", new ColorRGBA(0.2f, 0.2f, 0.2f, 1f));
        sphere.setMaterial(sphereMat);
        mainScene.attachChild(sphere);

        DirectionalLight mainSun = new DirectionalLight();
        mainSun.setDirection(new Vector3f(-1f, -2f, -1f).normalizeLocal());
        mainSun.setColor(ColorRGBA.White.mult(0.9f));
        mainScene.addLight(mainSun);
        mainScene.addLight(ambient);

        Renderer renderer = renderManager.getRenderer();
        int[] tasks = renderer.generateProfilingTasks(2);
        if (tasks.length < 2) {
            throw new IllegalStateException("generateProfilingTasks(2) returned " + tasks.length
                    + " id(s); Caps.GpuTimerQuery must expose per-task ids");
        }
        heavyTask = tasks[0];
        lightTask = tasks[1];

        System.out.println("[App] per-step GPU timer ready: heavyTask=" + heavyTask
                + " lightTask=" + lightTask
                + " heavyGeoms=" + HEAVY_GEOMETRIES);
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        Renderer renderer = renderManager.getRenderer();

        heavyScene.updateGeometricState();
        mainScene.updateGeometricState();

        renderer.startProfiling(heavyTask);
        renderManager.renderViewPort(heavyView, tpf);
        renderer.stopProfiling();

        renderer.startProfiling(lightTask);
        renderManager.render(tpf, true);
        renderer.stopProfiling();

        if (frames >= WARMUP_FRAMES) {
            if (renderer.isTaskResultAvailable(heavyTask)) {
                heavySumNanos += renderer.getProfilingTime(heavyTask);
                heavySamples++;
            }
            if (renderer.isTaskResultAvailable(lightTask)) {
                lightSumNanos += renderer.getProfilingTime(lightTask);
                lightSamples++;
            }
            if (heavySamples > 0 && lightSamples > 0
                    && renderer.isTaskResultAvailable(heavyTask)
                    && renderer.isTaskResultAvailable(lightTask)
                    && renderer.getProfilingTime(heavyTask) == renderer.getProfilingTime(lightTask)) {
                identicalSamples++;
            }
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            finish();
        }
    }

    private void finish() {
        if (heavySamples == 0 || lightSamples == 0) {
            throw new IllegalStateException("per-task GPU timer returned no samples (heavy="
                    + heavySamples + ", light=" + lightSamples + ")");
        }
        long heavyAvg = heavySumNanos / heavySamples;
        long lightAvg = lightSumNanos / lightSamples;
        System.out.println("[perStepGpuTimer] heavy=" + us(heavyAvg) + "us (" + heavySamples
                + " samples) light=" + us(lightAvg) + "us (" + lightSamples
                + " samples) identical=" + identicalSamples);

        // 旧实现下两个 task 会拿到同一份整帧耗时，这里必须不同。
        if (identicalSamples > heavySamples / 2) {
            throw new IllegalStateException("per-task GPU timing is not per-task: "
                    + identicalSamples + "/" + heavySamples + " samples were identical");
        }
        if (heavyAvg <= lightAvg) {
            throw new IllegalStateException("heavy step (" + us(heavyAvg)
                    + "us) is not slower than light step (" + us(lightAvg) + "us)");
        }
        System.out.println("[demo] per-step GPU timer OK");
        stop();
    }

    private static long us(long nanos) {
        return nanos / 1000L;
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan Per-Step GPU Timer Test");
        s.setVSync(false);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanPerStepGpuTimerTest app = new VulkanPerStepGpuTimerTest();
        app.setSettings(s);
        app.start();
    }
}

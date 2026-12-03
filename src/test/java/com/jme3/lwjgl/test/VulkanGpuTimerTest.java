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
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;

/**
 * GPU 计时冒烟：通过 jME 的 {@code Renderer.generateProfilingTasks /
 * startProfiling / stopProfiling / getProfilingTime} 读取 GPU 耗时
 * （后端用 {@code GpuTaskProfiler} + {@code VkQueryPool} timestamp 实现，
 * 声明 {@code Caps.GpuTimerQuery}；每个 task 有自己的 query 对）。
 *
 * <p>验收：跑满 {@code -Djme3.vulkan.demo.frames=N} 后必须采到非零耗时，
 * 否则抛异常让 {@code gpuSmoke} 报红。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanGpuTimerTest"}</p>
 */
public class VulkanGpuTimerTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private Geometry sphere;

    private float fpsTime = 0f;
    private int fpsFrames = 0;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    private long minNanos = Long.MAX_VALUE;
    private long maxNanos;
    private long sumNanos;
    private int samples;

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        ViewPort viewPort = renderManager.createMainView("Main", cam);
        viewPort.setBackgroundColor(new ColorRGBA(0.05f, 0.06f, 0.08f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 5f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -2f, -1f));
        sun.setColor(ColorRGBA.White.mult(0.9f));
        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.25f));
        rootNode.addLight(sun);
        rootNode.addLight(ambient);

        sphere = new Geometry("Sphere", new Sphere(32, 64, 1.4f));
        Material mat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        mat.setBoolean("UseMaterialColors", true);
        mat.setColor("Diffuse", new ColorRGBA(0.8f, 0.4f, 0.25f, 1f));
        mat.setColor("Ambient", new ColorRGBA(0.2f, 0.2f, 0.2f, 1f));
        mat.setColor("Specular", ColorRGBA.White);
        mat.setFloat("Shininess", 64f);
        sphere.setMaterial(mat);
        rootNode.attachChild(sphere);

        System.out.println("[App] init done. gpuTimerCap="
                + renderManager.getRenderer().getCaps().contains(com.jme3.renderer.Caps.GpuTimerQuery));
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();

        fpsTime += tpf;
        fpsFrames++;
        if (fpsTime >= 1.0f) {
            int fps = Math.round(fpsFrames / fpsTime);
            fpsTime = 0f;
            fpsFrames = 0;
            if (context != null) {
                context.setTitle("Vulkan GPU Timer Test | FPS: " + fps);
            }
        }

        sphere.rotate(0.5f * tpf, 0.8f * tpf, 0.1f * tpf);
        rootNode.updateLogicalState(tpf);
        rootNode.updateGeometricState();

        if (context != null && context.isRenderable()) {
            Renderer renderer = renderManager.getRenderer();
            int[] tasks = renderer.generateProfilingTasks(1);
            if (tasks.length > 0) {
                renderer.startProfiling(tasks[0]);
            }
            renderManager.render(tpf, true);
            renderer.stopProfiling();

            if (tasks.length > 0 && renderer.isTaskResultAvailable(tasks[0])) {
                long nanos = renderer.getProfilingTime(tasks[0]);
                if (nanos > 0L) {
                    minNanos = Math.min(minNanos, nanos);
                    maxNanos = Math.max(maxNanos, nanos);
                    sumNanos += nanos;
                    samples++;
                }
            }
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            finish();
        }
    }

    private void finish() {
        if (samples == 0) {
            throw new IllegalStateException(
                    "GPU timer returned no samples: Caps.GpuTimerQuery is declared but "
                    + "getProfilingTime() stayed 0. Check the VkQueryPool timestamp wiring.");
        }
        System.out.println("[gpuTimer] samples=" + samples
                + " min=" + (minNanos / 1000) + "us"
                + " avg=" + (sumNanos / samples / 1000) + "us"
                + " max=" + (maxNanos / 1000) + "us");
        System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
        stop();
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan GPU Timer Test");
        s.setVSync(false);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanGpuTimerTest app = new VulkanGpuTimerTest();
        app.setSettings(s);
        app.start();
    }
}

package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue.Bucket;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial.CullHint;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;

/**
 * 极光演示：用测试专用的 {@code TestJ3md/Aurora.j3md}（手写 Vulkan 原生着色器）
 * 在全屏 Quad 上画一个极光效果，覆盖 {@code VULKAN_NATIVE} 快速路径与 GUI 后置视口。
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanAuroraTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 可让演示在 N 帧后自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 可开启 Vulkan 校验层。</p>
 */
public class VulkanAuroraTest extends LegacyApplication {

    private static final String MAT_DEF = "TestJ3md/Aurora.j3md";

    private final Node guiNode = new Node("Gui Node");
    private ViewPort guiViewPort;
    private Camera guiCam;
    private Geometry auroraQuad;

    private float fpsTime = 0f;
    private int fpsFrames = 0;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        int w = settings.getWidth();
        int h = settings.getHeight();

        guiCam = new Camera(w, h);
        guiCam.setParallelProjection(true);
        guiCam.setFrustumBottom(0);
        guiCam.setFrustumTop(h);
        guiCam.setFrustumLeft(0);
        guiCam.setFrustumRight(w);

        guiViewPort = renderManager.createPostView("Gui Default", guiCam);
        guiViewPort.setClearFlags(true, true, true);
        guiViewPort.setBackgroundColor(ColorRGBA.Black);
        guiViewPort.attachScene(guiNode);

        guiNode.setQueueBucket(Bucket.Gui);
        guiNode.setCullHint(CullHint.Never);

        Material mat = new Material(assetManager, MAT_DEF);
        auroraQuad = new Geometry("AuroraQuad", new Quad(w, h));
        auroraQuad.setMaterial(mat);
        guiNode.attachChild(auroraQuad);

        System.out.println("[App] init done.");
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
                context.setTitle("VKAurora Test | FPS: " + fps);
            }
        }

        guiNode.updateLogicalState(tpf);
        guiNode.updateGeometricState();

        if (context != null && context.isRenderable()) {
            renderManager.render(tpf, true);
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1920);
        s.setHeight(1080);
        s.setTitle("VKAurora Test");
        s.setVSync(false);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));
        VulkanAuroraTest app = new VulkanAuroraTest();
        app.setSettings(s);
        app.start();
    }
}

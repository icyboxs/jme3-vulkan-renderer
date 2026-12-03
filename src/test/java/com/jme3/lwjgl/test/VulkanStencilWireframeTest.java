package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.input.FlyByCamera;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;

/**
 * stencil + wireframe 演示（阶段 6）。
 *
 * <p>左侧：红色方块写 stencil=1，蓝色大方块用 {@code Equal 1} 只画在红块覆盖区域，
 * 验证模板测试与 {@code D24S8} 主深度模板缓冲。</p>
 *
 * <p>右侧：线框立方体验证 {@code RenderState.setWireframe(true)} 与
 * {@code setLineWidth(...)}（设备不支持时自动回退为实心/线宽 1）。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanStencilWireframeTest"}</p>
 */
public class VulkanStencilWireframeTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private ViewPort viewPort;
    private FlyByCamera flyCam;
    private float angle;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        viewPort = renderManager.createMainView("Main", cam);
        viewPort.setClearFlags(true, true, true);
        viewPort.setBackgroundColor(new ColorRGBA(0.05f, 0.06f, 0.08f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 14f));
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        // ---- 1) 模板写入：红色方块 ----
        Material stencilWriter = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        stencilWriter.setColor("Color", ColorRGBA.Red);
        stencilWriter.getAdditionalRenderState().setStencil(true,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Replace,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.TestFunction.Always,
                RenderState.TestFunction.Always);
        stencilWriter.getAdditionalRenderState().setFrontStencilReference(1);
        stencilWriter.getAdditionalRenderState().setBackStencilReference(1);
        stencilWriter.getAdditionalRenderState().setFrontStencilMask(0xFF);
        stencilWriter.getAdditionalRenderState().setBackStencilMask(0xFF);

        Geometry writer = new Geometry("StencilWriter", new Quad(4f, 4f));
        writer.setMaterial(stencilWriter);
        writer.setLocalTranslation(-6f, -2f, 0f);
        rootNode.attachChild(writer);

        // ---- 2) 模板测试：只有 stencil==1 的区域绘制 ----
        Material stencilReader = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        stencilReader.setColor("Color", ColorRGBA.Cyan);
        stencilReader.getAdditionalRenderState().setStencil(true,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.TestFunction.Equal,
                RenderState.TestFunction.Equal);
        stencilReader.getAdditionalRenderState().setFrontStencilReference(1);
        stencilReader.getAdditionalRenderState().setBackStencilReference(1);
        stencilReader.getAdditionalRenderState().setFrontStencilMask(0xFF);
        stencilReader.getAdditionalRenderState().setBackStencilMask(0xFF);
        stencilReader.getAdditionalRenderState().setDepthTest(false);

        Geometry reader = new Geometry("StencilReader", new Quad(8f, 8f));
        reader.setMaterial(stencilReader);
        reader.setLocalTranslation(-8f, -4f, -0.5f);
        // Transparent 桶保证在 Opaque（写模板的方块）之后绘制。
        reader.setQueueBucket(RenderQueue.Bucket.Transparent);
        rootNode.attachChild(reader);

        // ---- 3) 线框立方体 ----
        Material wire = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        wire.setColor("Color", ColorRGBA.Yellow);
        wire.getAdditionalRenderState().setWireframe(true);
        wire.getAdditionalRenderState().setLineWidth(2f);

        Geometry wireBox = new Geometry("WireBox", new Box(1.6f, 1.6f, 1.6f));
        wireBox.setMaterial(wire);
        wireBox.setLocalTranslation(4.5f, 0f, 0f);
        rootNode.attachChild(wireBox);

        System.out.println("[App] stencil + wireframe demo ready, bestDepthFormat="
                + renderer.getBestDepthTargetFormat());
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        angle += tpf * 0.5f;
        for (int i = 0; i < rootNode.getQuantity(); i++) {
            Geometry g = (Geometry) rootNode.getChild(i);
            if ("WireBox".equals(g.getName())) {
                g.setLocalRotation(new com.jme3.math.Quaternion().fromAngles(angle, angle * 0.7f, 0f));
            }
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            stop();
        }
        rootNode.updateGeometricState();
        renderManager.render(timer.getTimePerFrame(), true);
    }

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setTitle("Vulkan Stencil + Wireframe Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanStencilWireframeTest app = new VulkanStencilWireframeTest();
        app.setSettings(settings);
        app.start();
    }
}

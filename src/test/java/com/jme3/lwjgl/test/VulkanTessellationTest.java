package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.util.BufferUtils;

/**
 * Vulkan tessellation 冒烟：VS → TCS → TES → FS。
 *
 * <p>使用 jME 自带的 SimpleTess 材质，Quad 改成 {@link Mesh.Mode#Patch}
 * 并设置 4 个控制点。验证四阶段 shader、patch 拓扑和 patchControlPoints。</p>
 */
public class VulkanTessellationTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        ViewPort viewPort = renderManager.createMainView("Main", cam);
        viewPort.attachScene(rootNode);
        viewPort.setBackgroundColor(new ColorRGBA(0.05f, 0.05f, 0.08f, 1f));
        cam.setLocation(new Vector3f(0f, 0f, 10f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);

        Material material = new Material(assetManager, "TestJ3md/Tess/SimpleTess.j3md");
        material.setInt("TessellationFactor", 5);
        material.getAdditionalRenderState().setWireframe(true);

        Quad quad = new Quad(8f, 8f);
        quad.clearBuffer(VertexBuffer.Type.Index);
        quad.setBuffer(VertexBuffer.Type.Index, 4, BufferUtils.createIntBuffer(0, 1, 2, 3));
        quad.setMode(Mesh.Mode.Patch);
        quad.setPatchVertexCount(4);

        Geometry geometry = new Geometry("TessQuad", quad);
        geometry.setMaterial(material);
        geometry.setLocalTranslation(-4f, -4f, 0f);
        rootNode.attachChild(geometry);

        System.out.println("[App] tessellation ready: mode=" + quad.getMode()
                + " patchControlPoints=" + quad.getPatchVertexCount()
                + " caps=" + renderManager.getRenderer().getCaps());
    }

    @Override
    public void update() {
        super.update();
        if (context != null && context.isRenderable()) {
            rootNode.updateGeometricState();
            renderManager.render(timer.getTimePerFrame(), true);
        }
        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(960);
        settings.setHeight(540);
        settings.setTitle("Vulkan Tessellation Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanTessellationTest app = new VulkanTessellationTest();
        app.setSettings(settings);
        app.start();
    }
}

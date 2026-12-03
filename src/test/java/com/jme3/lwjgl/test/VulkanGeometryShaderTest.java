package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.system.AppSettings;
import com.jme3.util.BufferUtils;

/**
 * Vulkan geometry shader 冒烟：VS → GS → FS。
 *
 * <p>使用 jME 自带的 SimpleGeom 材质：输入一个 point，GS 输出一个 line_strip
 * 圆环。MoltenVK 不支持 geometry shader，此时打印 [skip] 并退出。</p>
 */
public class VulkanGeometryShaderTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);
    private boolean skipped;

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

        if (!renderManager.getRenderer().getCaps().contains(Caps.GeometryShader)) {
            System.out.println("[skip] GeometryShader cap is not available on this device; "
                    + "MoltenVK/Metal does not support geometry shaders.");
            skipped = true;
            return;
        }

        Material material = new Material(assetManager, "TestJ3md/Geom/SimpleGeom.j3md");

        Mesh point = new Mesh();
        point.setBuffer(VertexBuffer.Type.Position, 3,
                BufferUtils.createFloatBuffer(0f, 0f, 0f));
        point.setBuffer(VertexBuffer.Type.Index, 1, BufferUtils.createIntBuffer(0));
        point.setMode(Mesh.Mode.Points);

        Geometry geometry = new Geometry("GeometryPoint", point);
        geometry.setMaterial(material);
        rootNode.attachChild(geometry);

        System.out.println("[App] geometry shader ready: mode=" + point.getMode()
                + " caps=" + renderManager.getRenderer().getCaps());
    }

    @Override
    public void update() {
        super.update();

        if (skipped) {
            System.out.println("[skip] geometry shader unavailable; exiting instead of leaving the window open.");
            stop();
            return;
        }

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
        settings.setTitle("Vulkan Geometry Shader Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanGeometryShaderTest app = new VulkanGeometryShaderTest();
        app.setSettings(settings);
        app.start();
    }
}

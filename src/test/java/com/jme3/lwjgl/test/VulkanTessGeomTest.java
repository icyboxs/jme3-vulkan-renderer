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
 * Vulkan 五阶段图形管线冒烟：VS → TCS → TES → GS → FS。
 *
 * <p>输入一个三角形的 patch，TESC/TESE 细分，GS 透传三角形，FS 输出插值颜色。
 * 需要设备同时支持 tessellation 和 geometry；MoltenVK 缺少 GS，会打印 [skip]。</p>
 */
public class VulkanTessGeomTest extends LegacyApplication {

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

        if (!renderManager.getRenderer().getCaps().contains(Caps.TesselationShader)
                || !renderManager.getRenderer().getCaps().contains(Caps.GeometryShader)) {
            System.out.println("[skip] five-stage pipeline needs both TesselationShader and "
                    + "GeometryShader caps; not available on this device.");
            skipped = true;
            return;
        }

        Material material = new Material(assetManager, "TestJ3md/TessGeom/FiveStage.j3md");
        material.getAdditionalRenderState().setWireframe(true);

        Mesh patch = new Mesh();
        patch.setBuffer(VertexBuffer.Type.Position, 3, BufferUtils.createFloatBuffer(
                -4f, -4f, 0f,
                 4f, -4f, 0f,
                 0f,  4f, 0f));
        patch.setBuffer(VertexBuffer.Type.Index, 3, BufferUtils.createIntBuffer(0, 1, 2));
        patch.setMode(Mesh.Mode.Patch);
        patch.setPatchVertexCount(3);

        Geometry geometry = new Geometry("FiveStagePatch", patch);
        geometry.setMaterial(material);
        rootNode.attachChild(geometry);

        System.out.println("[App] five-stage ready: mode=" + patch.getMode()
                + " patchControlPoints=" + patch.getPatchVertexCount()
                + " caps=" + renderManager.getRenderer().getCaps());
    }

    @Override
    public void update() {
        super.update();

        if (skipped) {
            System.out.println("[skip] five-stage pipeline unavailable; exiting.");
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
        settings.setTitle("Vulkan Tessellation + Geometry Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanTessGeomTest app = new VulkanTessGeomTest();
        app.setSettings(settings);
        app.start();
    }
}

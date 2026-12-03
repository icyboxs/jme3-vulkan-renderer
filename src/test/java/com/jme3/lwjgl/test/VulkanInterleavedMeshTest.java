package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.input.FlyByCamera;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;

/**
 * 交错顶点缓冲演示：{@link Mesh#setInterleaved()}（把 Position/Normal/TexCoord
 * 合并进 {@code Type.InterleavedData}）。
 *
 * <p>左右两个盒子使用相同材质：左边是普通（每属性独立）缓冲，右边是交错缓冲。
 * 若交错数据的 stride/offset 抽取正确，两者外观应完全一致。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanInterleavedMeshTest"}</p>
 */
public class VulkanInterleavedMeshTest extends LegacyApplication {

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
        viewPort.setBackgroundColor(new ColorRGBA(0.06f, 0.08f, 0.11f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 2.5f, 9f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.4f, -1.2f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.1f));
        rootNode.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.35f));
        rootNode.addLight(ambient);

        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", ColorRGBA.White);
        material.setTexture("ColorMap", DemoTextures.checker());

        Geometry plain = new Geometry("PlainBox", new Box(1.2f, 1.2f, 1.2f));
        plain.setMaterial(material);
        plain.setLocalTranslation(-1.8f, 0f, 0f);
        rootNode.attachChild(plain);

        Box interleavedBox = new Box(1.2f, 1.2f, 1.2f);
        makeInterleaved(interleavedBox);
        Geometry interleaved = new Geometry("InterleavedBox", interleavedBox);
        interleaved.setMaterial(material);
        interleaved.setLocalTranslation(1.8f, 0f, 0f);
        rootNode.attachChild(interleaved);

        System.out.println("[App] interleaved vertex buffer demo ready"
                + " (left=separate, right=interleaved)");
    }

    /**
     * jME 的 {@code Mesh.setInterleaved()} 是已废弃 API，但它是构造真实交错缓冲的
     * 唯一标准入口：属性数据会被合并进 {@code Type.InterleavedData}，
     * 属性自身 data 置空并设置 stride/offset。
     */
    @SuppressWarnings("deprecation")
    private static void makeInterleaved(Mesh mesh) {
        mesh.setInterleaved();
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        angle += tpf * 0.5f;
        for (int i = 0; i < rootNode.getQuantity(); i++) {
            rootNode.getChild(i).setLocalRotation(
                    new com.jme3.math.Quaternion().fromAngles(0f, angle, 0f));
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            stop();
        }
        // LegacyApplication 不会自动更新场景图与渲染：修改场景之后、渲染之前刷新。
        rootNode.updateGeometricState();
        renderManager.render(timer.getTimePerFrame(), true);
    }

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setTitle("Vulkan Interleaved Mesh Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanInterleavedMeshTest app = new VulkanInterleavedMeshTest();
        app.setSettings(settings);
        app.start();
    }
}

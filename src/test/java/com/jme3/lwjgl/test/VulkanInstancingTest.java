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
import com.jme3.scene.Node;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;

/**
 * 实例化演示：标准 {@code Unshaded.j3md} + {@link InstancedNode}。
 *
 * <p>验证阶段 4 的顶点布局能力：</p>
 * <ul>
 *   <li>{@code Type.InstanceData}（mat4，16 个 float）作为 INSTANCE 输入率绑定；</li>
 *   <li>mat4 属性拆成 4 条连续的 vec4 attribute description；</li>
 *   <li>{@code renderMesh(mesh, lod, instanceCount, instanceData[])} 的实例数生效。</li>
 * </ul>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanInstancingTest"}</p>
 */
public class VulkanInstancingTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private ViewPort viewPort;
    private FlyByCamera flyCam;
    private InstancedNode instanced;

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
        viewPort.setBackgroundColor(new ColorRGBA(0.05f, 0.07f, 0.1f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 9f, 16f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(12f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.6f, -0.8f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.1f));
        rootNode.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.35f));
        rootNode.addLight(ambient);

        // 注意：InstancedNode 要求材质带 UseInstancing=true（标准 Unshaded 已声明该参数）。
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setBoolean("UseInstancing", true);
        material.setColor("Color", ColorRGBA.White);
        material.setTexture("ColorMap", DemoTextures.checker());

        instanced = new InstancedNode("Instances");

        // 所有实例共享同一个 Mesh 与 Material，才能合并成一个 InstancedGeometry
        // （121 个实例 → 一次 draw call）。
        com.jme3.scene.Mesh sharedMesh = new Sphere(10, 20, 0.45f);

        int side = 11;
        float spacing = 1.5f;
        float offset = (side - 1) * 0.5f;
        for (int x = 0; x < side; x++) {
            for (int z = 0; z < side; z++) {
                Geometry geometry = new Geometry("Sphere_" + x + "_" + z, sharedMesh);
                geometry.setMaterial(material);
                geometry.setLocalTranslation((x - offset) * spacing, 0f, (z - offset) * spacing);
                instanced.attachChild(geometry);
            }
        }
        instanced.instance();
        rootNode.attachChild(instanced);

        System.out.println("[App] InstancedNode ready, instances=" + (side * side)
                + ", drawables=" + instanced.getQuantity());
    }

    @Override
    public void update() {
        super.update();

        // LegacyApplication 不会自动更新场景图，必须手动调用。
        // 先更新实例数据，再刷新几何状态（实例数据的 bound 参与节点包围盒计算）。
        updateInstances(getCamera());
        rootNode.updateGeometricState();

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            stop();
        }
        renderManager.render(timer.getTimePerFrame(), true);
    }

    private void updateInstances(Camera camera) {
        for (int i = 0; i < instanced.getQuantity(); i++) {
            com.jme3.scene.Spatial child = instanced.getChild(i);
            if (child instanceof com.jme3.scene.instancing.InstancedGeometry) {
                ((com.jme3.scene.instancing.InstancedGeometry) child).updateInstances(camera);
            }
        }
    }

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setTitle("Vulkan Instancing Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanInstancingTest app = new VulkanInstancingTest();
        app.setSettings(settings);
        app.start();
    }
}

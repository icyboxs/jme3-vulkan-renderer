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
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.texture.Texture2D;

/**
 * 使用 <b>标准</b> {@code Common/MatDefs/Light/PBRLighting.j3md} 的演示。
 *
 * <p>覆盖：BaseColor / Metallic / Roughness / NormalMap / Emissive、方向光 + 环境光。
 * 未启用 LightProbe（IBL 需要预过滤环境贴图，属于后续阶段）。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanStockPbrTest"}</p>
 */
public class VulkanStockPbrTest extends LegacyApplication {

    private static final String MAT_DEF = "Common/MatDefs/Light/PBRLighting.j3md";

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
        viewPort.setBackgroundColor(new ColorRGBA(0.05f, 0.06f, 0.08f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 13f));
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.6f, -2f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.4f));
        rootNode.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(new ColorRGBA(0.25f, 0.28f, 0.32f, 1f));
        rootNode.addLight(ambient);

        Texture2D albedo = DemoTextures.checker();
        Texture2D normal = DemoTextures.flatNormal();

        // 金属度从 0 到 1 的一行
        float[] metallic = {0f, 0.25f, 0.5f, 0.75f, 1f};
        for (int i = 0; i < metallic.length; i++) {
            Material material = new Material(assetManager, MAT_DEF);
            material.setColor("BaseColor", ColorRGBA.Orange);
            material.setFloat("Metallic", metallic[i]);
            material.setFloat("Roughness", 0.35f);
            material.setTexture("BaseColorMap", albedo);
            material.setTexture("NormalMap", normal);
            addSphere("Metallic" + metallic[i], material, i * 2.2f - 4.4f, 2.4f);
        }

        // 粗糙度变化
        float[] roughness = {0.05f, 0.2f, 0.4f, 0.7f, 1f};
        for (int i = 0; i < roughness.length; i++) {
            Material material = new Material(assetManager, MAT_DEF);
            material.setColor("BaseColor", ColorRGBA.Cyan);
            material.setFloat("Metallic", 0.9f);
            material.setFloat("Roughness", roughness[i]);
            addSphere("Roughness" + roughness[i], material, i * 2.2f - 4.4f, -0.5f);
        }

        // 自发光
        Material emissive = new Material(assetManager, MAT_DEF);
        emissive.setColor("BaseColor", ColorRGBA.Black);
        emissive.setFloat("Metallic", 0f);
        emissive.setFloat("Roughness", 1f);
        emissive.setColor("Emissive", new ColorRGBA(0.1f, 0.9f, 1f, 1f));
        emissive.setFloat("EmissivePower", 4f);
        emissive.setFloat("EmissiveIntensity", 3f);
        addSphere("Emissive", emissive, 0f, -3.2f);

        System.out.println("[App] stock PBR materials ready, children=" + rootNode.getQuantity());
    }

    private void addSphere(String name, Material material, float x, float y) {
        Geometry geometry = new Geometry(name, new Sphere(32, 48, 0.95f));
        geometry.setMaterial(material);
        geometry.setLocalTranslation(x, y, 0f);
        rootNode.attachChild(geometry);
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        angle += tpf * 0.2f;
        for (int i = 0; i < rootNode.getQuantity(); i++) {
            rootNode.getChild(i).setLocalRotation(
                    new com.jme3.math.Quaternion().fromAngles(0f, angle, 0f));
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
        settings.setTitle("Vulkan Stock PBR Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanStockPbrTest app = new VulkanStockPbrTest();
        app.setSettings(settings);
        app.start();
    }
}

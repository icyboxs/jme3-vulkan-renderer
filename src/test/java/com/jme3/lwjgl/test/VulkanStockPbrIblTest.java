package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.input.FlyByCamera;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.light.LightProbe;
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
import com.jme3.texture.TextureCubeMap;

/**
 * PBR + IBL（{@link LightProbe}）演示。
 *
 * <p>手工构造一个 ready 的 LightProbe（预过滤立方体贴图 + 球谐系数），
 * 用于验证 {@code g_PrefEnvMap}（samplerCube）、{@code g_ShCoeffs}（vec3[9]）、
 * {@code g_LightProbeData} 的绑定路径（不依赖离线烘焙流程）。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanStockPbrIblTest"}</p>
 */
public class VulkanStockPbrIblTest extends LegacyApplication {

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
        viewPort.setClearFlags(true, true, true);
        viewPort.setBackgroundColor(new ColorRGBA(0.03f, 0.05f, 0.09f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 13f));
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.5f, -2f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.2f));
        rootNode.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(new ColorRGBA(0.05f, 0.06f, 0.08f, 1f));
        rootNode.addLight(ambient);

        // 手工构造一个可直接使用的 LightProbe（正常流程由 EnvironmentCamera 烘焙）
        TextureCubeMap prefiltered = DemoTextures.cubeMap(128);
        LightProbe probe = new LightProbe();
        probe.setPrefilteredMap(prefiltered);
        probe.setNbMipMaps(1);
        probe.setPosition(Vector3f.ZERO);
        probe.setShCoeffs(flatShCoeffs());
        probe.setReady(true);
        rootNode.addLight(probe);

        float[] metallic = {0f, 0.5f, 1f};
        float[] roughness = {0.1f, 0.5f, 0.9f};
        Material[] materials = new Material[metallic.length * roughness.length];

        int index = 0;
        for (int m = 0; m < metallic.length; m++) {
            for (int r = 0; r < roughness.length; r++) {
                Material mat = new Material(assetManager, MAT_DEF);
                mat.setColor("BaseColor", ColorRGBA.White);
                mat.setFloat("Metallic", metallic[m]);
                mat.setFloat("Roughness", roughness[r]);
                mat.setTexture("BaseColorMap", DemoTextures.checker());
                mat.setTexture("NormalMap", DemoTextures.flatNormal());
                materials[index] = mat;

                Geometry sphere = new Geometry("Sphere" + index, new Sphere(32, 48, 0.85f));
                sphere.setMaterial(mat);
                sphere.setLocalTranslation((r - 1) * 2.5f, (1 - m) * 2.5f, 0f);
                rootNode.attachChild(sphere);
                index++;
            }
        }

        System.out.println("[App] PBR + IBL (LightProbe) ready, NB_PROBES=1, children="
                + rootNode.getQuantity());
    }

    private static Vector3f[] flatShCoeffs() {
        Vector3f[] coeffs = new Vector3f[9];
        for (int i = 0; i < coeffs.length; i++) {
            // 轻微的天空色环境光，避免全黑（真实值应由烘焙生成）
            coeffs[i] = new Vector3f(0.18f, 0.22f, 0.3f);
        }
        return coeffs;
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        angle += tpf * 0.3f;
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
        settings.setTitle("Vulkan Stock PBR + IBL Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanStockPbrIblTest app = new VulkanStockPbrIblTest();
        app.setSettings(settings);
        app.start();
    }
}

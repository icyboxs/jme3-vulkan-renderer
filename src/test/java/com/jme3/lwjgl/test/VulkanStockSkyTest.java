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
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.texture.TextureCubeMap;
import com.jme3.util.SkyFactory;

/**
 * 使用 <b>标准</b> {@code Common/MatDefs/Misc/Sky.j3md} + 标准 {@code Lighting.j3md} 的演示。
 *
 * <p>验证立方体贴图上传（6 个面）、samplerCube 绑定，以及 Sky 材质的
 * {@code DepthWrite Off / DepthFunc Equal} 渲染状态。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanStockSkyTest"}</p>
 */
public class VulkanStockSkyTest extends LegacyApplication {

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
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 8f));
        cam.setFrustumFar(400f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(12f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.4f, -2f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.2f));
        rootNode.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.25f));
        rootNode.addLight(ambient);

        TextureCubeMap skyMap = DemoTextures.cubeMap(64);
        Spatial sky = SkyFactory.createSky(assetManager, skyMap, SkyFactory.EnvMapType.CubeMap);
        rootNode.attachChild(sky);

        Material lighting = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        lighting.setColor("Diffuse", ColorRGBA.White);
        lighting.setColor("Ambient", ColorRGBA.Gray);
        lighting.setColor("Specular", ColorRGBA.White);
        lighting.setFloat("Shininess", 48f);
        lighting.setBoolean("UseMaterialColors", true);
        lighting.setTexture("DiffuseMap", DemoTextures.checker());

        Geometry sphere = new Geometry("Sphere", new Sphere(32, 48, 1.6f));
        sphere.setMaterial(lighting);
        rootNode.attachChild(sphere);

        System.out.println("[App] stock Sky + cube map ready, children=" + rootNode.getQuantity());
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        angle += tpf * 0.6f;
        rootNode.setLocalRotation(new com.jme3.math.Quaternion().fromAngles(0f, angle * 0.2f, 0f));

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
        settings.setTitle("Vulkan Stock Sky Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanStockSkyTest app = new VulkanStockSkyTest();
        app.setSettings(settings);
        app.start();
    }
}

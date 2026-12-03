package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.input.FlyByCamera;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.light.PointLight;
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
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.texture.Texture2D;

/**
 * 使用 <b>标准</b> {@code Common/MatDefs/Light/Lighting.j3md} 的演示（不依赖任何 {@code VK*} 材质）。
 *
 * <p>覆盖：DiffuseMap / NormalMap / SpecularMap、UseMaterialColors、Shininess、
 * 方向光 + 点光 + 环境光、透明混合。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanStockLightingTest"}</p>
 */
public class VulkanStockLightingTest extends LegacyApplication {

    private static final String MAT_DEF = "Common/MatDefs/Light/Lighting.j3md";

    private final Node rootNode = new Node("Root");
    private ViewPort viewPort;
    private FlyByCamera flyCam;
    private PointLight pointLight;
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
        viewPort.setBackgroundColor(ColorRGBA.DarkGray);
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 14f));
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        addLights();
        addObjects();

        System.out.println("[App] stock Lighting materials ready, children=" + rootNode.getQuantity());
    }

    private void addLights() {
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -2f, -3f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(0.9f));

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.25f));

        pointLight = new PointLight();
        pointLight.setColor(ColorRGBA.Orange);
        pointLight.setRadius(14f);
        pointLight.setPosition(new Vector3f(0f, 0f, 4f));

        rootNode.addLight(sun);
        rootNode.addLight(ambient);
        rootNode.addLight(pointLight);
    }

    private void addObjects() {
        Texture2D diffuse = DemoTextures.checker();
        Texture2D normal = DemoTextures.flatNormal();
        Texture2D specular = DemoTextures.white();

        // 1) 纯颜色材质
        Material colored = new Material(assetManager, MAT_DEF);
        colored.setColor("Diffuse", ColorRGBA.Red);
        colored.setColor("Ambient", ColorRGBA.Red.mult(0.3f));
        colored.setColor("Specular", ColorRGBA.White);
        colored.setFloat("Shininess", 32f);
        colored.setBoolean("UseMaterialColors", true);
        addSphere("ColorOnly", colored, -4.5f, 1.5f);

        // 2) 完整贴图组：DiffuseMap + NormalMap + SpecularMap
        Material textured = new Material(assetManager, MAT_DEF);
        textured.setTexture("DiffuseMap", diffuse);
        textured.setTexture("NormalMap", normal);
        textured.setTexture("SpecularMap", specular);
        textured.setFloat("Shininess", 48f);
        addSphere("Textured", textured, -1.5f, 1.5f);

        // 3) AlphaMap / 透明
        Material transparent = new Material(assetManager, MAT_DEF);
        transparent.setColor("Diffuse", new ColorRGBA(0.2f, 0.6f, 1f, 0.45f));
        transparent.setColor("Ambient", new ColorRGBA(0.1f, 0.2f, 0.3f, 1f));
        transparent.setColor("Specular", ColorRGBA.White);
        transparent.setFloat("Shininess", 64f);
        transparent.setBoolean("UseMaterialColors", true);
        transparent.getAdditionalRenderState().setBlendMode(RenderState.BlendMode.Alpha);
        transparent.getAdditionalRenderState().setDepthWrite(false);
        Geometry transparentSphere = addSphere("Transparent", transparent, 1.5f, 1.5f);
        transparentSphere.setQueueBucket(RenderQueue.Bucket.Transparent);

        // 4) 高光泽行
        float[] shininess = {1f, 16f, 64f, 128f};
        for (int i = 0; i < shininess.length; i++) {
            Material material = new Material(assetManager, MAT_DEF);
            material.setColor("Diffuse", ColorRGBA.Cyan);
            material.setColor("Ambient", ColorRGBA.Cyan.mult(0.2f));
            material.setColor("Specular", ColorRGBA.White);
            material.setFloat("Shininess", shininess[i]);
            material.setBoolean("UseMaterialColors", true);
            addSphere("Shininess" + shininess[i], material, i * 2.4f - 3.6f, -1.8f);
        }
    }

    private Geometry addSphere(String name, Material material, float x, float y) {
        Geometry geometry = new Geometry(name, new Sphere(24, 48, 1.05f));
        geometry.setMaterial(material);
        geometry.setLocalTranslation(x, y, 0f);
        rootNode.attachChild(geometry);
        return geometry;
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        angle += tpf;
        if (pointLight != null) {
            pointLight.setPosition(new Vector3f(
                    (float) Math.cos(angle) * 4f,
                    (float) Math.sin(angle) * 2f,
                    4f));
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
        settings.setTitle("Vulkan Stock Lighting Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanStockLightingTest app = new VulkanStockLightingTest();
        app.setSettings(settings);
        app.start();
    }
}

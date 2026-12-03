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
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.BloomFilter;
import com.jme3.post.filters.FXAAFilter;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;

/**
 * 标准后处理演示：{@link FilterPostProcessor} + FXAA + Bloom。
 *
 * <p>验证阶段 3 的 RTT 链路：FilterPostProcessor 会创建多张离屏 FrameBuffer，
 * 把场景渲染进去，再逐级全屏 Pass 采样。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanFilterTest"}</p>
 */
public class VulkanFilterTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private ViewPort viewPort;
    private FlyByCamera flyCam;
    private Geometry glowing;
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
        viewPort.setBackgroundColor(new ColorRGBA(0.02f, 0.03f, 0.05f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 14f));
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.4f, -2f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.2f));
        rootNode.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.25f));
        rootNode.addLight(ambient);

        Material lit = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        lit.setColor("Diffuse", ColorRGBA.Cyan);
        lit.setColor("Ambient", new ColorRGBA(0.1f, 0.2f, 0.25f, 1f));
        lit.setColor("Specular", ColorRGBA.White);
        lit.setFloat("Shininess", 64f);
        lit.setBoolean("UseMaterialColors", true);
        lit.setTexture("DiffuseMap", DemoTextures.checker());

        for (int i = -2; i <= 2; i++) {
            Geometry sphere = new Geometry("Sphere" + i, new Sphere(24, 48, 0.9f));
            sphere.setMaterial(lit);
            sphere.setLocalTranslation(i * 2.4f, 0f, 0f);
            rootNode.attachChild(sphere);
        }

        // 自发光球体，用于观察 Bloom
        Material glow = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        glow.setColor("Color", new ColorRGBA(3f, 0.6f, 0.1f, 1f));
        glowing = new Geometry("Glow", new Sphere(24, 48, 1.4f));
        glowing.setMaterial(glow);
        glowing.setLocalTranslation(0f, 2.8f, 0f);
        rootNode.attachChild(glowing);

        FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
        fpp.addFilter(new FXAAFilter());
        fpp.addFilter(new BloomFilter(BloomFilter.GlowMode.Objects));
        viewPort.addProcessor(fpp);

        System.out.println("[App] FilterPostProcessor (FXAA + Bloom) ready");
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        angle += tpf;
        if (glowing != null) {
            glowing.setLocalTranslation((float) Math.cos(angle) * 3f, 2.8f, 0f);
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
        settings.setTitle("Vulkan Filter Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanFilterTest app = new VulkanFilterTest();
        app.setSettings(settings);
        app.start();
    }
}

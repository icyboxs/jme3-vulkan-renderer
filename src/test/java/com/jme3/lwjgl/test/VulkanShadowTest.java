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
import com.jme3.scene.shape.Box;
import com.jme3.shadow.DirectionalLightShadowRenderer;
import com.jme3.system.AppSettings;

/**
 * 标准阴影演示：{@link DirectionalLightShadowRenderer}。
 *
 * <p>验证阶段 3：深度纹理作为渲染附件、{@code PreShadow} 的深度-only Pass
 * （PolyOffset / ColorWrite Off）、以及 {@code PostShadow} 对深度贴图的采样。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanShadowTest"}</p>
 */
public class VulkanShadowTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private ViewPort viewPort;
    private FlyByCamera flyCam;
    private DirectionalLight sun;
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
        viewPort.setBackgroundColor(new ColorRGBA(0.35f, 0.45f, 0.6f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 6f, 14f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(12f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -2f, -1f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.1f));
        rootNode.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.25f));
        rootNode.addLight(ambient);

        // 地面
        Material groundMat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        groundMat.setColor("Diffuse", new ColorRGBA(0.55f, 0.55f, 0.5f, 1f));
        groundMat.setColor("Ambient", new ColorRGBA(0.15f, 0.15f, 0.12f, 1f));
        groundMat.setBoolean("UseMaterialColors", true);
        groundMat.setTexture("DiffuseMap", DemoTextures.checker());
        Geometry ground = new Geometry("Ground", new Box(10f, 0.2f, 10f));
        ground.setMaterial(groundMat);
        ground.setLocalTranslation(0f, -2f, 0f);
        rootNode.attachChild(ground);

        // 投射阴影的方块
        Material boxMat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        boxMat.setColor("Diffuse", ColorRGBA.Orange);
        boxMat.setColor("Ambient", new ColorRGBA(0.2f, 0.1f, 0.05f, 1f));
        boxMat.setColor("Specular", ColorRGBA.White);
        boxMat.setFloat("Shininess", 32f);
        boxMat.setBoolean("UseMaterialColors", true);

        for (int i = 0; i < 3; i++) {
            Geometry box = new Geometry("Box" + i, new Box(0.8f, 1.2f, 0.8f));
            box.setMaterial(boxMat);
            box.setLocalTranslation((i - 1) * 2.6f, 0.4f, 0f);
            rootNode.attachChild(box);
        }

        DirectionalLightShadowRenderer shadowRenderer =
                new DirectionalLightShadowRenderer(assetManager, 1024, 3);
        shadowRenderer.setLight(sun);
        shadowRenderer.setShadowIntensity(0.6f);
        // 验证 Caps.TextureShadowCompare：走 sampler2DShadow 硬件比较路径。
        shadowRenderer.setShadowCompareMode(com.jme3.shadow.CompareMode.Hardware);
        viewPort.addProcessor(shadowRenderer);

        System.out.println("[App] DirectionalLightShadowRenderer ready, compareMode="
                + shadowRenderer.getShadowCompareMode());
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        angle += tpf * 0.25f;
        sun.setDirection(new Vector3f(
                (float) Math.cos(angle) * 2f, -2f, (float) Math.sin(angle) * 2f).normalizeLocal());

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
        settings.setTitle("Vulkan Shadow Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanShadowTest app = new VulkanShadowTest();
        app.setSettings(settings);
        app.start();
    }
}

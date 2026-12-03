package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.BloomFilter;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;

/**
 * Bloom 后处理冒烟：{@code FilterPostProcessor} + {@link BloomFilter}（jme3-effects）。
 *
 * <p>验证链路：主 pass 渲染到离屏颜色附件 → BloomExtract/BloomFinal 等全屏 pass
 * （多张 offscreen FBO + 采样）→ 最终合成到交换链。这是对
 * {@code setFrameBuffer} 切换、offscreen 纹理采样与全屏 Quad 的组合测试。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanBloomTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 开启校验层。</p>
 */
public class VulkanBloomTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private final Node glowNode = new Node("Glow");

    private float fpsTime = 0f;
    private int fpsFrames = 0;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        ViewPort viewPort = renderManager.createMainView("Main", cam);
        viewPort.setBackgroundColor(new ColorRGBA(0.02f, 0.03f, 0.05f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 1.5f, 7f));
        cam.lookAt(new Vector3f(0f, 0.8f, 0f), Vector3f.UNIT_Y);

        addLight();
        buildScene();

        FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
        BloomFilter bloom = new BloomFilter(BloomFilter.GlowMode.Scene);
        bloom.setBloomIntensity(1.8f);
        bloom.setExposurePower(2.5f);
        bloom.setExposureCutOff(0.25f);
        bloom.setBlurScale(1.2f);
        fpp.addFilter(bloom);
        viewPort.addProcessor(fpp);

        System.out.println("[App] init done. children=" + rootNode.getQuantity()
                + ", bloomFilter=BloomFilter(GlowMode.Scene)");
    }

    private void buildScene() {
        // 地面
        Geometry floor = new Geometry("Floor", new Box(4f, 0.1f, 4f));
        Material floorMat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        floorMat.setBoolean("UseMaterialColors", true);
        floorMat.setColor("Diffuse", new ColorRGBA(0.22f, 0.24f, 0.3f, 1f));
        floorMat.setColor("Ambient", new ColorRGBA(0.1f, 0.1f, 0.14f, 1f));
        floor.setMaterial(floorMat);
        floor.setLocalTranslation(0f, -0.1f, 0f);
        rootNode.attachChild(floor);

        // 明亮的球体（Bloom 的主要来源）
        String[] names = {"Warm", "Cool", "Green"};
        ColorRGBA[] colors = {
            new ColorRGBA(1f, 0.55f, 0.15f, 1f),
            new ColorRGBA(0.2f, 0.6f, 1f, 1f),
            new ColorRGBA(0.3f, 1f, 0.4f, 1f)
        };
        for (int i = 0; i < 3; i++) {
            Geometry sphere = new Geometry(names[i], new Sphere(24, 48, 0.55f));
            Material mat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
            mat.setBoolean("UseMaterialColors", true);
            mat.setColor("Diffuse", colors[i]);
            mat.setColor("Ambient", colors[i].mult(0.4f));
            mat.setColor("Specular", ColorRGBA.White);
            mat.setFloat("Shininess", 64f);
            sphere.setMaterial(mat);
            sphere.setLocalTranslation(-2f + i * 2f, 0.7f, 0f);
            rootNode.attachChild(sphere);
        }

        // Unshaded 的自发光板，制造强高光让 bloom 明显
        Geometry panel = new Geometry("GlowPanel", new Box(1.2f, 0.05f, 0.4f));
        Material panelMat = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        panelMat.setColor("Color", new ColorRGBA(3.0f, 3.0f, 3.0f, 1f));
        panel.setMaterial(panelMat);
        panel.setLocalTranslation(0f, 2.2f, -1.5f);
        glowNode.attachChild(panel);
        rootNode.attachChild(glowNode);
    }

    private void addLight() {
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -2f, -1f));
        sun.setColor(ColorRGBA.White.mult(0.9f));

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.2f));

        rootNode.addLight(sun);
        rootNode.addLight(ambient);
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();

        fpsTime += tpf;
        fpsFrames++;
        if (fpsTime >= 1.0f) {
            int fps = Math.round(fpsFrames / fpsTime);
            fpsTime = 0f;
            fpsFrames = 0;
            if (context != null) {
                context.setTitle("Vulkan Bloom Test | FPS: " + fps);
            }
        }

        rootNode.updateLogicalState(tpf);
        rootNode.updateGeometricState();

        if (context != null && context.isRenderable()) {
            renderManager.render(tpf, true);
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan Bloom Test");
        s.setVSync(true);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanBloomTest app = new VulkanBloomTest();
        app.setSettings(s);
        app.start();
    }
}

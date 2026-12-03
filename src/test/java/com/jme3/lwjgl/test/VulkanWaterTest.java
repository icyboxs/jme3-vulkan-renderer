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
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.water.WaterFilter;

/**
 * 水面冒烟：{@code WaterFilter}（jme3-effects）——反射/折射离屏 pass + 法线贴图
 * （{@code water_normalmap.dds}，BC1）+ 深度纹理采样。
 *
 * <p>验证点：DDS/DXT1 上传、多个 offscreen 目标在同一个 FPP 内复用、深度纹理采样、
 * 水面 shader 的 UBO/采样器布局。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanWaterTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 开启校验层。</p>
 */
public class VulkanWaterTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");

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
        viewPort.setBackgroundColor(new ColorRGBA(0.45f, 0.6f, 0.75f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 5f, 14f));
        cam.lookAt(new Vector3f(0f, 1f, 0f), Vector3f.UNIT_Y);

        addLight();
        buildScene();

        FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
        WaterFilter water = new WaterFilter(rootNode, new Vector3f(-0.3f, -0.8f, -0.4f));
        water.setWaterHeight(0.8f);
        water.setWaterColor(new ColorRGBA(0.1f, 0.35f, 0.45f, 1f));
        water.setDeepWaterColor(new ColorRGBA(0.02f, 0.12f, 0.2f, 1f));
        water.setWaterTransparency(0.35f);
        water.setWaveScale(0.008f);
        water.setSpeed(0.6f);
        fpp.addFilter(water);
        viewPort.addProcessor(fpp);

        System.out.println("[App] init done. children=" + rootNode.getQuantity()
                + ", waterHeight=" + water.getWaterHeight());
    }

    private void buildScene() {
        // 水底
        Geometry floor = new Geometry("Floor", new Box(12f, 0.2f, 12f));
        Material floorMat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        floorMat.setBoolean("UseMaterialColors", true);
        floorMat.setColor("Diffuse", new ColorRGBA(0.45f, 0.4f, 0.28f, 1f));
        floorMat.setColor("Ambient", new ColorRGBA(0.2f, 0.18f, 0.12f, 1f));
        floor.setMaterial(floorMat);
        floor.setLocalTranslation(0f, -1f, 0f);
        rootNode.attachChild(floor);

        // 半浸没的方块，制造反射/折射对比
        for (int i = 0; i < 3; i++) {
            Geometry rock = new Geometry("Rock" + i, new Box(0.8f, 1.4f, 0.8f));
            Material mat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
            mat.setBoolean("UseMaterialColors", true);
            ColorRGBA c = i == 0 ? new ColorRGBA(0.8f, 0.35f, 0.25f, 1f)
                    : i == 1 ? new ColorRGBA(0.3f, 0.6f, 0.35f, 1f)
                            : new ColorRGBA(0.35f, 0.4f, 0.75f, 1f);
            mat.setColor("Diffuse", c);
            mat.setColor("Ambient", c.mult(0.3f));
            mat.setColor("Specular", ColorRGBA.White);
            mat.setFloat("Shininess", 32f);
            rock.setMaterial(mat);
            rock.setLocalTranslation(-3f + i * 3f, 0.2f, -2f + i * 1.5f);
            rootNode.attachChild(rock);
        }
    }

    private void addLight() {
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-0.4f, -1f, -0.6f));
        sun.setColor(ColorRGBA.White.mult(1.1f));

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.3f));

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
                context.setTitle("Vulkan Water Test | FPS: " + fps);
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
        s.setTitle("Vulkan Water Test");
        s.setVSync(true);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanWaterTest app = new VulkanWaterTest();
        app.setSettings(s);
        app.start();
    }
}

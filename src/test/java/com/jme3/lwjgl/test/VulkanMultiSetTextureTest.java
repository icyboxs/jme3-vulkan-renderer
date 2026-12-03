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

/**
 * 红色球体（多光泽度）演示：使用标准 {@code Common/MatDefs/Light/Lighting.j3md}
 * 摆一排 {@code Shininess} 递增的红色球体，验证标准材质的多 draw、光照与高光路径。
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanMultiSetTextureTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 可让演示在 N 帧后自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 可开启 Vulkan 校验层。</p>
 */
public class VulkanMultiSetTextureTest extends LegacyApplication {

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
        addLight();

        Camera cam = getCamera();
        ViewPort viewPort = renderManager.createMainView("Main", cam);
        viewPort.setBackgroundColor(ColorRGBA.DarkGray);
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 20f));
        cam.setFrustumFar(1000f);

        FlyByCamera flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(30f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        for (float shininess = 1, x = 0; shininess <= 128; shininess += 32f, x += 2.5f) {
            Geometry geom = createSphere(shininess);
            rootNode.attachChild(geom);
            geom.move(x, 0, 0);
        }

        System.out.println("[App] init done. children=" + rootNode.getQuantity());
    }

    private Geometry createSphere(float shininess) {
        Material mat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        mat.setColor("Diffuse", ColorRGBA.Red);
        mat.setColor("Ambient", ColorRGBA.Red);
        mat.setColor("Specular", ColorRGBA.White);
        mat.setFloat("Shininess", shininess);
        mat.setBoolean("UseMaterialColors", true);

        Geometry geom = new Geometry("Sphere_" + shininess, new Sphere(40, 36, 1));
        geom.setMaterial(mat);
        return geom;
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
                context.setTitle("Vulkan MultiSet Texture Test | FPS: " + fps);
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

    /**
     * 添加光源
     */
    private void addLight() {
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1, -2, -3));

        AmbientLight ambient = new AmbientLight();

        ColorRGBA lightColor = ColorRGBA.White.clone();
        sun.setColor(lightColor.mult(0.8f));
        ambient.setColor(lightColor.mult(0.2f));

        rootNode.addLight(sun);
        rootNode.addLight(ambient);
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1920);
        s.setHeight(1080);
        s.setTitle("Vulkan MultiSet Texture Test");
        s.setVSync(false);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));
        VulkanMultiSetTextureTest app = new VulkanMultiSetTextureTest();
        app.setSettings(s);
        app.start();
    }

}

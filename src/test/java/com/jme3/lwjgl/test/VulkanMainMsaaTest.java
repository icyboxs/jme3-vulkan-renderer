package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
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
import com.jme3.system.AppSettings;

/**
 * 主窗口 MSAA 演示：{@code settings.setSamples(4)} 时 default pass 以多重采样渲染，
 * pass 结束 resolve 到交换链图像。
 *
 * <p>用于验证：{@code PassKey.samples} 跟随 {@code AppSettings.getSamples()}、主窗口
 * MSAA 附件按 frame slot 缓存、resolve 前后的 layout 屏障、以及
 * {@code Caps.Multisample} 的条件声明。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanMainMsaaTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 开启校验层。</p>
 */
public class VulkanMainMsaaTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private Geometry box;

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
        viewPort.setBackgroundColor(new ColorRGBA(0.08f, 0.1f, 0.14f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 1.2f, 4.5f));
        cam.lookAt(new Vector3f(0f, 0.3f, 0f), Vector3f.UNIT_Y);

        addLight();

        box = new Geometry("MsaaBox", new Box(1f, 1f, 1f));
        Material mat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        mat.setBoolean("UseMaterialColors", true);
        mat.setColor("Diffuse", new ColorRGBA(0.85f, 0.35f, 0.25f, 1f));
        mat.setColor("Ambient", new ColorRGBA(0.2f, 0.2f, 0.2f, 1f));
        mat.setColor("Specular", ColorRGBA.White);
        mat.setFloat("Shininess", 48f);
        box.setMaterial(mat);
        rootNode.attachChild(box);

        System.out.println("[App] init done. requestedSamples=" + settings.getSamples()
                + ", caps.multisample="
                + renderManager.getRenderer().getCaps().contains(com.jme3.renderer.Caps.Multisample));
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
                context.setTitle("Vulkan Main MSAA Test | samples=" + settings.getSamples()
                        + " | FPS: " + fps);
            }
        }

        box.rotate(0.6f * tpf, 0.9f * tpf, 0.2f * tpf);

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

    private void addLight() {
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -2f, -1.5f));
        sun.setColor(ColorRGBA.White.mult(0.9f));

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.25f));

        rootNode.addLight(sun);
        rootNode.addLight(ambient);
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan Main MSAA Test");
        s.setVSync(true);
        s.setSamples(4);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanMainMsaaTest app = new VulkanMainMsaaTest();
        app.setSettings(s);
        app.start();
    }
}

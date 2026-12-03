package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;

/**
 * Minimal Vulkan smoke test: renders a quad and exits.
 *
 * <p>Exits after 30 frames by default; {@code -Djme3.vulkan.demo.frames=N} overrides
 * that, and {@code -Djme3.vulkan.demo.validation=true} enables the Vulkan validation
 * layers so this can be used as the cheapest "does the backend come up" check.</p>
 */
public class VulkanSmokeTest extends LegacyApplication {

    private static final int DEFAULT_FRAMES = 30;

    private int frames;
    private final int autoExitFrames =
            Integer.getInteger("jme3.vulkan.demo.frames", DEFAULT_FRAMES);
    private Node scene;
    private ViewPort viewPort;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        if (com.jme3.renderer.vulkan.VulkanRuntimeOptions.isVulkanRequested()) {
            settings.setRenderer(com.jme3.renderer.vulkan.VulkanSystemDelegate.RENDERER_NAME);
        } else {
            settings.setCustomRenderer(VulkanContext.class);
        }
        settings.setWidth(800);
        settings.setHeight(600);
        settings.setTitle("Vulkan Smoke Test");
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanSmokeTest app = new VulkanSmokeTest();
        app.setSettings(settings);
        app.start();
    }

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera camera = new Camera(settings.getWidth(), settings.getHeight());
        viewPort = renderManager.createMainView("Main", camera);
        viewPort.setClearFlags(true, true, true);
        viewPort.setBackgroundColor(ColorRGBA.Black);

        scene = new Node("Scene");
        viewPort.attachScene(scene);

        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", ColorRGBA.Green);
        Geometry geometry = new Geometry("Quad", new Quad(2f, 2f));
        geometry.setMaterial(material);
        scene.attachChild(geometry);
    }

    @Override
    public void update() {
        super.update();
        scene.updateGeometricState();
        renderManager.render(timer.getTimePerFrame(), true);
        if (autoExitFrames > 0 && ++frames >= autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }
}

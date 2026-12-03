package com.jme3.lwjgl.test;

import com.jme3.app.SimpleApplication;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.renderer.vulkan.window.VulkanContext;

/**
 * 窗口 resize 回归：窗口尺寸变化后，帧的 renderArea 必须跟随 swapchain 的真实
 * 尺寸，不能使用滞后的 {@link AppSettings} 尺寸。
 *
 * <p>旧实现里 {@code VulkanRuntimeFrameLoop} 用 {@code settings.getWidth()/getHeight()}
 * 构造 {@code VulkanFrameInfo}，而 swapchain 重建用的是 SDL 窗口的真实像素尺寸。
 * 两者在同一帧内不同步时，会录出超出 attachment 尺寸的 renderArea
 * （VUID-VkRenderingInfo-pNext-06079/06080），在 NVIDIA 上会触发驱动错误，
 * 随后的 {@code vkCreateDevice} 返回 -3。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanContextResizeTest"}。
 * {@code -Djme3.vulkan.demo.frames=N} 控制总帧数（默认 160）。</p>
 */
public class VulkanContextResizeTest extends SimpleApplication {

    private final int exitFrames = Math.max(120, Integer.getInteger("jme3.vulkan.demo.frames", 160));
    private final int downFrame = Math.max(20, exitFrames / 4);
    private final int upFrame = Math.max(40, exitFrames / 2);
    private final int restartFrame = Math.max(60, exitFrames * 3 / 4);

    private int frames;
    private boolean restartRequested;
    private Renderer initialRenderer;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(VulkanContext.class);
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setTitle("Vulkan context resize");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanContextResizeTest app = new VulkanContextResizeTest();
        app.setSettings(settings);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        initialRenderer = getRenderer();

        Thread.currentThread().setUncaughtExceptionHandler((thread, thrown) -> {
            System.err.println("[demo] FAILED: uncaught exception in " + thread);
            thrown.printStackTrace();
            System.exit(1);
        });

        Box box = new Box(1f, 1f, 1f);
        Geometry geom = new Geometry("Box", box);
        Material mat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        mat.setBoolean("UseMaterialColors", true);
        mat.setColor("Diffuse", new ColorRGBA(0.85f, 0.45f, 0.25f, 1f));
        mat.setColor("Ambient", new ColorRGBA(0.25f, 0.25f, 0.3f, 1f));
        mat.setColor("Specular", ColorRGBA.White);
        mat.setFloat("Shininess", 32f);
        geom.setMaterial(mat);
        rootNode.attachChild(geom);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -2f, -1f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(0.9f));
        rootNode.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.25f));
        rootNode.addLight(ambient);

        cam.setLocation(new Vector3f(3f, 2.5f, 5f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);

        System.out.println("[demo] resize down at " + downFrame
                + ", up at " + upFrame
                + ", restart at " + restartFrame
                + ", exit at " + exitFrames);
    }

    @Override
    public void update() {
        try {
            super.update();
        } catch (Throwable t) {
            System.err.println("[demo] FAILED at frame " + frames + ": " + t);
            t.printStackTrace();
            System.exit(1);
        }

        frames++;

        if (frames == downFrame) {
            System.out.println("[demo] resizing window down to 1000x700");
            resize(1000, 700);
        } else if (frames == upFrame) {
            System.out.println("[demo] resizing window up to 1600x900");
            resize(1600, 900);
        } else if (frames == restartFrame && !restartRequested) {
            restartRequested = true;
            System.out.println("[demo] restarting context at 1600x900");
            AppSettings target = new AppSettings(false);
            target.copyFrom(getContext().getSettings());
            target.setResolution(1600, 900);
            target.setWindowSize(1600, 900);
            setSettings(target);
            restart();
        } else if (restartRequested && frames > restartFrame + 2) {
            if (getRenderer() != initialRenderer
                    || getContext().getRenderer() != initialRenderer) {
                fail("Renderer identity changed across resize/restart");
            }
        }

        if (frames >= exitFrames) {
            System.out.println("[demo] resize + restart survived " + frames + " frames");
            stop();
        }
    }

    private void resize(int width, int height) {
        if (getContext() instanceof VulkanContext) {
            ((VulkanContext) getContext()).resizeWindow(width, height);
        } else {
            fail("context is not VulkanContext");
        }
    }

    private static void fail(String message) {
        System.err.println("[demo] FAILED: " + message);
        System.exit(1);
    }
}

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

/**
 * 上下文重启回归：{@code Application.restart()} 之后，jME 的 {@code RenderManager}
 * 仍然引用首次抓取的 {@link Renderer}，后端必须复用同一个 Renderer 实例。
 *
 * <p>旧实现每次 {@code restartContext()} 都新建 {@code VKRenderer}，而
 * {@code RenderManager} / 字体上传回调仍指向旧实例；旧实例绑定的 runtime 已经
 * cleanup（{@code meshManager == null}），重启后的第一帧就抛
 * {@code IllegalStateException: meshManager not initialized}。本用例在渲染中途
 * 触发一次重启，并断言 Renderer 身份不变、后续帧仍能正常渲染。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanContextRestartTest"}</p>
 *
 * <p>{@code -Djme3.vulkan.demo.frames=N} 控制总帧数（默认 60），在第 N/2 帧重启；
 * {@code -Djme3.vulkan.demo.validation=true} 开启校验层。</p>
 */
public class VulkanContextRestartTest extends SimpleApplication {

    private final int exitFrames = Math.max(20, Integer.getInteger("jme3.vulkan.demo.frames", 60));
    private final int restartFrame = Math.max(10, exitFrames / 2);

    private int frames;
    private boolean restartRequested;
    private Renderer initialRenderer;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setTitle("Vulkan context restart");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanContextRestartTest app = new VulkanContextRestartTest();
        app.setSettings(settings);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        initialRenderer = getRenderer();

        // 渲染线程上的兜底：restart 之后的 record/submit/present 若抛异常，
        // 不能只弹 jME 的错误对话框（无人值守时会挂住），直接以非零码退出。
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

        System.out.println("[demo] restart at frame " + restartFrame + ", exit at frame " + exitFrames);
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
        if (!restartRequested && frames >= restartFrame) {
            restartRequested = true;
            System.out.println("[demo] requesting context restart at frame " + frames);
            restart();
        }

        if (restartRequested && frames > restartFrame + 1) {
            // RenderManager 用的必须还是同一个 Renderer 对象；换了实例就说明
            // 后端没有遵守 jME 的 Renderer 身份契约（旧实例的 runtime 已清理）。
            if (getRenderer() != initialRenderer) {
                fail("Application.getRenderer() changed across context restart");
            }
            if (getContext().getRenderer() != initialRenderer) {
                fail("JmeContext.getRenderer() changed across context restart");
            }
        }

        if (frames >= exitFrames) {
            System.out.println("[demo] context restart survived " + (frames - restartFrame)
                    + " frames; renderer identity preserved");
            stop();
        }
    }

    private static void fail(String message) {
        System.err.println("[demo] FAILED: " + message);
        System.exit(1);
    }
}

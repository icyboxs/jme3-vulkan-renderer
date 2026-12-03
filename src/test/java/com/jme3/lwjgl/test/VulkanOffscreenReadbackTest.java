package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;

import java.nio.ByteBuffer;

/**
 * 离屏渲染 + CPU 回读冒烟：{@code ViewPort} → {@code FrameBuffer} → {@code readFrameBuffer}。
 *
 * <p>回归点：本后端把绘制推迟到 swapchain 帧末，而 jME 的
 * {@code Renderer.readFrameBuffer()} 是同步语义。AppState 里常见的写法是</p>
 *
 * <pre>
 *   renderManager.renderViewPort(offscreenVp, tpf);
 *   renderer.readFrameBufferWithFormat(fb, pixels, Image.Format.RGBA8);
 * </pre>
 *
 * <p>如果回读前不把离屏 pass 单独提交，就会读到上一帧甚至未初始化的内容
 * （{@code EnvironmentCamera}/{@code LightProbeFactory} 烘焙全黑）。本 demo
 * 用纯红全屏四边形断言回读像素。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanOffscreenReadbackTest"}，
 * 追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出。</p>
 */
public class VulkanOffscreenReadbackTest extends LegacyApplication {

    private static final int SIZE = 64;

    private final Node rootNode = new Node("Root");
    private final Node offscreenScene = new Node("OffscreenScene");

    private ViewPort offscreenView;
    private FrameBuffer offscreenFb;
    private ByteBuffer pixels;
    private Material offscreenMaterial;

    private int frames;
    private int samples;
    private int mismatches;
    private int lastR = -1;
    private int lastG = -1;
    private int lastB = -1;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    private static final ColorRGBA RED = new ColorRGBA(1f, 0f, 0f, 1f);
    private static final ColorRGBA GREEN = new ColorRGBA(0f, 1f, 0f, 1f);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        getCamera().setLocation(new Vector3f(0f, 0f, 10f));
        ViewPort mainView = renderManager.createMainView("Main", getCamera());
        mainView.attachScene(rootNode);
        mainView.setBackgroundColor(new ColorRGBA(0.05f, 0.05f, 0.08f, 1f));

        // ---- 离屏目标：64x64 的纯色渲染 ----
        Texture2D target = new Texture2D(SIZE, SIZE, Image.Format.RGBA8);
        target.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        target.setMagFilter(Texture.MagFilter.Bilinear);
        offscreenFb = new FrameBuffer(SIZE, SIZE, 1);
        offscreenFb.addColorTexture(target);

        Camera offCam = new Camera(SIZE, SIZE);
        offCam.setFrustumPerspective(45f, 1f, 0.1f, 20f);
        offCam.setLocation(new Vector3f(0f, 0f, 3f));
        offCam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);

        offscreenView = new ViewPort("Offscreen", offCam);
        offscreenView.setOutputFrameBuffer(offscreenFb);
        offscreenView.setClearFlags(true, true, false);
        offscreenView.setBackgroundColor(ColorRGBA.Black);
        offscreenView.attachScene(offscreenScene);

        Material red = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        red.setColor("Color", RED);
        red.getAdditionalRenderState().setDepthTest(false);
        offscreenMaterial = red;

        Quad quad = new Quad(6f, 6f);
        Geometry quadGeom = new Geometry("RedQuad", quad);
        quadGeom.setMaterial(red);
        quadGeom.setLocalTranslation(-3f, -3f, 0f);
        offscreenScene.attachChild(quadGeom);

        pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 4);

        // 顺便在主场景里采样这张离屏纹理，便于肉眼确认
        Material sample = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        sample.setTexture("ColorMap", target);
        Quad sampleQuad = new Quad(4f, 4f);
        Geometry sampleGeom = new Geometry("SampledTarget", sampleQuad);
        sampleGeom.setMaterial(sample);
        sampleGeom.setLocalTranslation(-2f, -2f, 0f);
        rootNode.attachChild(sampleGeom);

        System.out.println("[App] offscreen readback ready: fb=" + offscreenFb.getWidth()
                + "x" + offscreenFb.getHeight() + " format=" + Image.Format.RGBA8);
    }

    @Override
    public void update() {
        super.update();
        float tpf = timer.getTimePerFrame();

        rootNode.updateGeometricState();
        offscreenScene.updateGeometricState();

        if (context != null && context.isRenderable()) {
            // 每帧换颜色：如果回读发生在“本帧离屏 pass 提交之前”，读到的就是上一帧颜色，
            // 静态颜色无法暴露这个顺序问题。
            boolean expectRed = (frames & 1) == 0;
            offscreenMaterial.setColor("Color", expectRed ? RED : GREEN);

            // 1) 离屏 viewport（只是把绘制塞进队列）
            renderManager.renderViewPort(offscreenView, tpf);

            // 2) 立刻回读：后端必须在读取前把离屏 pass 提交掉
            Renderer renderer = renderManager.getRenderer();
            pixels.clear();
            renderer.readFrameBufferWithFormat(offscreenFb, pixels, Image.Format.RGBA8);
            int center = ((SIZE / 2) * SIZE + SIZE / 2) * 4;
            lastR = pixels.get(center) & 0xFF;
            lastG = pixels.get(center + 1) & 0xFF;
            lastB = pixels.get(center + 2) & 0xFF;
            samples++;

            boolean ok = expectRed
                    ? (lastR > 200 && lastG < 40 && lastB < 40)
                    : (lastG > 200 && lastR < 40 && lastB < 40);
            if (!ok) {
                mismatches++;
            }

            // 3) 正常主帧渲染
            renderManager.render(tpf, true);
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            finish();
        }
    }

    private void finish() {
        System.out.println("[demo] offscreen readback: samples=" + samples
                + " mismatches=" + mismatches
                + " lastCenterRgba=(" + lastR + "," + lastG + "," + lastB + ")");
        if (samples == 0 || mismatches > 0) {
            // 非零退出码让 gpuSmoke 失败（jME 会吞掉 update() 里的异常）
            System.err.println("[FAIL] readFrameBuffer() did not see the current offscreen draw: "
                    + mismatches + "/" + samples + " frame(s) returned a stale color "
                    + "(last center = (" + lastR + "," + lastG + "," + lastB + ")). "
                    + "The offscreen pass must be submitted before the CPU readback.");
            System.exit(1);
            return;
        }
        System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
        stop();
    }

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(960);
        settings.setHeight(540);
        settings.setTitle("Vulkan Offscreen Readback Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanOffscreenReadbackTest app = new VulkanOffscreenReadbackTest();
        app.setSettings(settings);
        app.start();
    }
}

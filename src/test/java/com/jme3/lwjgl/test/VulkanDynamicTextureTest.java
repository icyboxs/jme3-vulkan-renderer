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
import com.jme3.renderer.vulkan.VulkanSystemDelegate;
import com.jme3.system.JmeSystem;

import java.nio.ByteBuffer;

/**
 * 动态纹理更新冒烟：验证 {@code Image.setUpdateNeeded()} 与 {@code Texture.setImage(...)}
 * 在 Vulkan 后端真的会推送到 GPU。
 *
 * <p>回归点：后端曾经只在第一次采样时上传纹理，之后 {@code textureCache} 命中就直接返回，
 * 既不看 {@code Image.isUpdateNeeded()}，也不看 Image 实例是否被替换。jME 的动态字体
 * （{@code ttfdecoder} 按需烘焙字形到图集页）以及任何动画贴图都依赖这两条语义，缺了
 * 就会出现“文字缺字/花屏、贴图停在第一帧”。</p>
 *
 * <p>本 demo 把一张 {@code 32×32} 贴图画进 64×64 离屏目标，每次切换时改写同一 Image
 * 的像素（原地重传）或换一个新的 Image（重建），然后回读离屏中心像素，颜色必须是
 * 本帧刚写入的值。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanDynamicTextureTest"}，
 * 追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出。</p>
 */
public class VulkanDynamicTextureTest extends LegacyApplication {

    private static final int SIZE = 64;
    private static final int TEX = 32;

    private static final ColorRGBA RED = new ColorRGBA(1f, 0f, 0f, 1f);
    private static final ColorRGBA GREEN = new ColorRGBA(0f, 1f, 0f, 1f);

    private final Node rootNode = new Node("Root");
    private final Node offscreenScene = new Node("OffscreenScene");

    private ViewPort offscreenView;
    private FrameBuffer offscreenFb;
    private ByteBuffer pixels;

    private Texture2D dynamicTex;
    private Image texImage;

    private int frames;
    private int samples;
    private int mismatches;
    private int inPlaceUpdates;
    private int replacedImages;
    private int lastR = -1;
    private int lastG = -1;
    private int lastB = -1;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        getCamera().setLocation(new Vector3f(0f, 0f, 10f));
        ViewPort mainView = renderManager.createMainView("Main", getCamera());
        mainView.attachScene(rootNode);
        mainView.setBackgroundColor(new ColorRGBA(0.05f, 0.05f, 0.08f, 1f));

        // ---- 动态纹理：先写入红色，之后每帧切换红/绿 ----
        texImage = new Image(Image.Format.RGBA8, TEX, TEX, solidPixels(RED));
        dynamicTex = new Texture2D(texImage);
        dynamicTex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        dynamicTex.setMagFilter(Texture.MagFilter.Bilinear);

        // ---- 离屏目标：全屏四边形采样动态纹理 ----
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

        Material sample = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        sample.setTexture("ColorMap", dynamicTex);
        sample.getAdditionalRenderState().setDepthTest(false);
        Geometry quadGeom = new Geometry("DynamicQuad", new Quad(6f, 6f));
        quadGeom.setMaterial(sample);
        quadGeom.setLocalTranslation(-3f, -3f, 0f);
        offscreenScene.attachChild(quadGeom);

        // 主场景里也采样这张纹理，方便肉眼确认
        Material preview = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        preview.setTexture("ColorMap", dynamicTex);
        Geometry previewGeom = new Geometry("Preview", new Quad(4f, 4f));
        previewGeom.setMaterial(preview);
        previewGeom.setLocalTranslation(-2f, -2f, 0f);
        rootNode.attachChild(previewGeom);

        pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 4);

        System.out.println("[App] dynamic texture ready: " + TEX + "x" + TEX
                + " -> offscreen " + SIZE + "x" + SIZE);
    }

    @Override
    public void update() {
        super.update();
        float tpf = timer.getTimePerFrame();

        rootNode.updateGeometricState();
        offscreenScene.updateGeometricState();

        if (context != null && context.isRenderable()) {
            boolean expectRed = (frames & 1) == 0;
            applyPixels(expectRed ? RED : GREEN);

            // 1) 离屏 viewport（绘制进入队列，纹理更新在这里被 getOrCreate 检测到）
            renderManager.renderViewPort(offscreenView, tpf);

            // 2) 立刻回读：必须看到本帧刚更新的纹理内容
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

    /**
     * 两种更新路径交替覆盖：
     * <ul>
     *   <li>每帧：改写同一个 {@link Image} 的像素数据（{@code setData} 会置 updateNeeded），
     *       对应 jME 的“原地重传”语义；</li>
     *   <li>每 8 帧：换一个新的 {@link Image} 实例（{@code Texture.setImage}），
     *       对应动态字体图集从 1×1 占位图换成整页图。</li>
     * </ul>
     */
    private void applyPixels(ColorRGBA color) {
        if (frames > 0 && frames % 8 == 0) {
            texImage = new Image(Image.Format.RGBA8, TEX, TEX, solidPixels(color));
            dynamicTex.setImage(texImage);
            replacedImages++;
            System.out.println("[Test] texture image replaced #" + replacedImages);
            return;
        }
        texImage.setData(solidPixels(color));
        inPlaceUpdates++;
        if (inPlaceUpdates <= 4 || inPlaceUpdates % 32 == 0) {
            System.out.println("[Test] texture update #" + inPlaceUpdates);
        }
    }

    private static ByteBuffer solidPixels(ColorRGBA color) {
        int r = (int) (color.r * 255f);
        int g = (int) (color.g * 255f);
        int b = (int) (color.b * 255f);
        ByteBuffer buffer = BufferUtils.createByteBuffer(TEX * TEX * 4);
        for (int i = 0; i < TEX * TEX; i++) {
            buffer.put((byte) r).put((byte) g).put((byte) b).put((byte) 255);
        }
        buffer.flip();
        return buffer;
    }

    private void finish() {
        System.out.println("[demo] dynamic texture: samples=" + samples
                + " mismatches=" + mismatches
                + " inPlaceUpdates=" + inPlaceUpdates
                + " replacedImages=" + replacedImages
                + " lastCenterRgba=(" + lastR + "," + lastG + "," + lastB + ")");
        if (samples == 0 || mismatches > 0 || inPlaceUpdates == 0) {
            System.err.println("[FAIL] dynamic texture updates did not reach the GPU: "
                    + mismatches + "/" + samples + " sample(s) returned a stale color "
                    + "(last center = (" + lastR + "," + lastG + "," + lastB + ")). "
                    + "Image.setUpdateNeeded()/Texture.setImage() must trigger an upload.");
            System.exit(1);
            return;
        }
        System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
        stop();
    }

    public static void main(String[] args) {
        JmeSystem.setSystemDelegate(new VulkanSystemDelegate());

        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(960);
        settings.setHeight(540);
        settings.setTitle("Vulkan Dynamic Texture Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanDynamicTextureTest app = new VulkanDynamicTextureTest();
        app.setSettings(settings);
        app.start();
    }
}

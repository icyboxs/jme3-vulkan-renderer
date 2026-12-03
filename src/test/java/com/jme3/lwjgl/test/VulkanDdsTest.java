package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;

/**
 * DDS 回归演示：加载一张 <b>BC1(DXT1) + 完整 mip 链</b> 的 DDS 并采样。
 *
 * <p>验证点：</p>
 * <ul>
 *   <li>jME3 默认 loader（{@code General.cfg} 里的 {@code DDSLoader}）能读取 DDS；</li>
 *   <li>带 mip 链的压缩纹理上传后 <b>不会</b> 再被 {@code vkCmdBlitImage} 重算 mip
 *       （压缩格式没有 {@code BLIT_DST}；MoltenVK 上会触发
 *       {@code MTLPixelFormatBC3_RGBA_sRGB is not color renderable}）；</li>
 *   <li>{@code getMipMapSizes()} 的 mip 链被完整保留并可用于采样。</li>
 * </ul>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanDdsTest"}；
 * 追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出。</p>
 */
public class VulkanDdsTest extends LegacyApplication {

    private static final String DDS = "Textures/test_bc1_mips.dds";

    private final Node rootNode = new Node("Root");

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        ViewPort viewPort = renderManager.createMainView("Main", cam);
        viewPort.attachScene(rootNode);
        viewPort.setBackgroundColor(new ColorRGBA(0.05f, 0.05f, 0.08f, 1f));
        cam.setLocation(new Vector3f(0f, 0f, 5f));

        Texture dds = assetManager.loadTexture(DDS);
        // 触发 mip 采样路径：如果 mip 链被丢弃/被重算，画面和校验层都会暴露。
        dds.setMinFilter(Texture.MinFilter.Trilinear);

        Image image = dds.getImage();
        int mipLevels = (image.getMipMapSizes() != null && image.getMipMapSizes().length > 0)
                ? image.getMipMapSizes().length
                : 1;
        System.out.println("[App] DDS " + DDS + ": format=" + image.getFormat()
                + " size=" + image.getWidth() + "x" + image.getHeight()
                + " mipLevels=" + mipLevels + " colorSpace=" + image.getColorSpace());
        if (mipLevels < 4) {
            throw new IllegalStateException(
                    "DDS mip chain was not reported by the loader: mipLevels=" + mipLevels);
        }

        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setTexture("ColorMap", dds);

        Geometry quad = new Geometry("DdsQuad", new Quad(4f, 4f));
        quad.setMaterial(material);
        quad.setLocalTranslation(-2f, -2f, 0f);
        rootNode.attachChild(quad);

        System.out.println("[App] DDS regression ready, children=" + rootNode.getQuantity());
    }

    @Override
    public void update() {
        super.update();

        if (context != null && context.isRenderable()) {
            rootNode.updateGeometricState();
            renderManager.render(timer.getTimePerFrame(), true);
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(960);
        settings.setHeight(540);
        settings.setTitle("Vulkan DDS Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanDdsTest app = new VulkanDdsTest();
        app.setSettings(settings);
        app.start();
    }
}

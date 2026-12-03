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
import com.jme3.texture.TextureCubeMap;
import com.jme3.util.BufferUtils;

import java.nio.ByteBuffer;

/**
 * cube map 渲染目标冒烟：同一个 {@link FrameBuffer} 依次渲染 6 个 face 并回读。
 *
 * <p>回归点：</p>
 * <ul>
 *   <li>空的 {@link TextureCubeMap} 必须真的创建 VkImage（不能回退到白纹理）；</li>
 *   <li>cube face 必须使用单层 {@code 2D} 附件视图渲染，整张 {@code CUBE} 视图
 *       不能做颜色附件；</li>
 *   <li>同一个 FrameBuffer 切换 face 时，连续绘制必须拆成不同的 pass；</li>
 *   <li>{@code readFrameBuffer} 要按 face(layer) 回读，并在读取前提交离屏绘制。</li>
 * </ul>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanCubeMapRtTest"}，
 * 追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出。</p>
 */
public class VulkanCubeMapRtTest extends LegacyApplication {

    private static final int SIZE = 64;
    private static final TextureCubeMap.Face[] FACES = TextureCubeMap.Face.values();

    private final Node rootNode = new Node("Root");
    private final Node offscreenScene = new Node("OffscreenScene");

    private ViewPort offscreenView;
    private FrameBuffer offscreenFb;
    private TextureCubeMap cubeMap;
    private Material offscreenMaterial;
    private ByteBuffer pixels;

    private int frames;
    private int mismatches;
    private final boolean[] faceSeen = new boolean[6];
    private final int[] lastRgba = new int[4];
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

        // 空 cube map：由后端创建真实 VkImage / CUBE 视图
        cubeMap = new TextureCubeMap(SIZE, SIZE, Image.Format.RGBA8);
        cubeMap.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        cubeMap.setMagFilter(Texture.MagFilter.Bilinear);

        offscreenFb = new FrameBuffer(SIZE, SIZE, 1);
        // 初始 face，之后每次渲染前切换
        offscreenFb.setColorTexture(cubeMap, FACES[0]);

        Camera offCam = new Camera(SIZE, SIZE);
        offCam.setFrustumPerspective(45f, 1f, 0.1f, 20f);
        offCam.setLocation(new Vector3f(0f, 0f, 3f));
        offCam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);

        offscreenView = new ViewPort("CubeFace", offCam);
        offscreenView.setOutputFrameBuffer(offscreenFb);
        offscreenView.setClearFlags(true, true, false);
        offscreenView.setBackgroundColor(ColorRGBA.Black);
        offscreenView.attachScene(offscreenScene);

        offscreenMaterial = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        offscreenMaterial.setColor("Color", ColorRGBA.White);
        offscreenMaterial.getAdditionalRenderState().setDepthTest(false);

        Quad quad = new Quad(6f, 6f);
        Geometry quadGeom = new Geometry("FaceQuad", quad);
        quadGeom.setMaterial(offscreenMaterial);
        quadGeom.setLocalTranslation(-3f, -3f, 0f);
        offscreenScene.attachChild(quadGeom);

        pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 4);

        System.out.println("[App] cube map RT ready: " + SIZE + "x" + SIZE
                + " faces=" + FACES.length + " format=" + Image.Format.RGBA8);
    }

    @Override
    public void update() {
        super.update();
        float tpf = timer.getTimePerFrame();

        rootNode.updateGeometricState();
        offscreenScene.updateGeometricState();

        if (context != null && context.isRenderable()) {
            Renderer renderer = renderManager.getRenderer();
            for (int i = 0; i < FACES.length; i++) {
                // 每个 face 用一个只有 0/255 的 RGB 组合，避免 sRGB 编码带来的歧义
                boolean r = (i & 1) != 0;
                boolean g = (i & 2) != 0;
                boolean b = (i & 4) != 0;
                offscreenMaterial.setColor("Color",
                        new ColorRGBA(r ? 1f : 0f, g ? 1f : 0f, b ? 1f : 0f, 1f));

                offscreenFb.setColorTexture(cubeMap, FACES[i]);
                renderManager.renderViewPort(offscreenView, tpf);

                pixels.clear();
                renderer.readFrameBufferWithFormat(offscreenFb, pixels, Image.Format.RGBA8);
                int center = ((SIZE / 2) * SIZE + SIZE / 2) * 4;
                lastRgba[0] = pixels.get(center) & 0xFF;
                lastRgba[1] = pixels.get(center + 1) & 0xFF;
                lastRgba[2] = pixels.get(center + 2) & 0xFF;
                lastRgba[3] = pixels.get(center + 3) & 0xFF;

                int expectedByte = r ? 255 : 0;
                int expectedG = g ? 255 : 0;
                int expectedB = b ? 255 : 0;
                boolean ok = Math.abs(lastRgba[0] - expectedByte) <= 20
                        && Math.abs(lastRgba[1] - expectedG) <= 20
                        && Math.abs(lastRgba[2] - expectedB) <= 20;
                if (!ok) {
                    mismatches++;
                    System.out.println("[mismatch] face=" + FACES[i]
                            + " expected=(" + expectedByte + "," + expectedG + "," + expectedB + ")"
                            + " got=(" + lastRgba[0] + "," + lastRgba[1] + "," + lastRgba[2] + ")");
                } else {
                    faceSeen[i] = true;
                }
            }

            renderManager.render(tpf, true);
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            finish();
        }
    }

    private void finish() {
        int seen = 0;
        for (boolean ok : faceSeen) {
            if (ok) {
                seen++;
            }
        }
        System.out.println("[demo] cube map RT: facesOk=" + seen + "/6 mismatches=" + mismatches
                + " lastRgba=(" + lastRgba[0] + "," + lastRgba[1] + "," + lastRgba[2] + "," + lastRgba[3] + ")");
        if (seen < FACES.length) {
            System.err.println("[FAIL] cube map render target: " + (FACES.length - seen)
                    + "/" + FACES.length + " face(s) never produced the expected color. "
                    + "Empty TextureCubeMap must become a real image, and each face needs "
                    + "its own 2D attachment view.");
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
        settings.setTitle("Vulkan Cube Map Render Target Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanCubeMapRtTest app = new VulkanCubeMapRtTest();
        app.setSettings(settings);
        app.start();
    }
}

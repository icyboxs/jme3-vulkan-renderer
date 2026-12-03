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
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;

/**
 * MRT（Multiple Render Targets）演示。
 *
 * <p>离屏 {@link FrameBuffer} 绑定两个颜色附件（RGBA8 + RGBA16F），
 * 自定义材质 {@code TestJ3md/MRT.j3md} 同时写两个输出；
 * 主场景再把两张结果纹理贴到两个四边形上。</p>
 *
 * <p>验证点：</p>
 * <ul>
 *   <li>{@code PassKey} 每个颜色附件格式独立（RGBA8 / RGBA16F）；</li>
 *   <li>一个 Pass 内绑定多个颜色附件，管线 colorAttachmentFormats 数量匹配；</li>
 *   <li>多输出片元着色器（两个 {@code out}）的 location 分配正确；</li>
 *   <li>{@code FrameBuffer.addColorTexture} 的多目标路径。</li>
 * </ul>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanMrtTest"}</p>
 */
public class VulkanMrtTest extends LegacyApplication {

    private static final int SIZE = 512;
    private static final String MAT_DEF = "TestJ3md/MRT.j3md";

    private final Node mainScene = new Node("MainScene");
    private final Node offscreenScene = new Node("OffscreenScene");
    private ViewPort mainView;
    private ViewPort offscreenView;
    private FlyByCamera flyCam;

    private Geometry spinning;
    private float angle;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera mainCam = getCamera();
        mainCam.setLocation(new Vector3f(0f, 0f, 12f));
        mainCam.setFrustumFar(200f);

        mainView = renderManager.createMainView("Main", mainCam);
        mainView.setClearFlags(true, true, true);
        mainView.setBackgroundColor(ColorRGBA.DarkGray);
        mainView.attachScene(mainScene);

        flyCam = new FlyByCamera(mainCam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        // ---- MRT 离屏目标：RGBA8 + RGBA16F ----
        Texture2D color0 = new Texture2D(SIZE, SIZE, Image.Format.RGBA8);
        color0.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        color0.setMagFilter(Texture.MagFilter.Bilinear);
        color0.setWrap(Texture.WrapMode.EdgeClamp);

        Texture2D color1 = new Texture2D(SIZE, SIZE, Image.Format.RGBA16F);
        color1.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        color1.setMagFilter(Texture.MagFilter.Bilinear);
        color1.setWrap(Texture.WrapMode.EdgeClamp);

        FrameBuffer frameBuffer = new FrameBuffer(SIZE, SIZE, 1);
        frameBuffer.setColorTexture(color0);
        frameBuffer.addColorTexture(color1);
        frameBuffer.setMultiTarget(true);
        frameBuffer.setDepthBuffer(Image.Format.Depth24);

        Camera offCam = new Camera(SIZE, SIZE);
        offCam.setLocation(new Vector3f(0f, 0f, 8f));
        offCam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        offCam.setFrustumFar(200f);

        offscreenView = renderManager.createPreView("MrtView", offCam);
        offscreenView.setClearFlags(true, true, true);
        offscreenView.setBackgroundColor(new ColorRGBA(0.05f, 0.1f, 0.2f, 1f));
        offscreenView.setOutputFrameBuffer(frameBuffer);
        offscreenView.attachScene(offscreenScene);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.5f, -2f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.1f));
        offscreenScene.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.3f));
        offscreenScene.addLight(ambient);

        Material mrt = new Material(assetManager, MAT_DEF);
        mrt.setTexture("Map", DemoTextures.checker());

        spinning = new Geometry("MrtBox", new Box(1.2f, 1.2f, 1.2f));
        spinning.setMaterial(mrt);
        offscreenScene.attachChild(spinning);

        // ---- 主场景：分别显示两个附件 ----
        addScreen("Attachment0", color0, -3.6f);
        addScreen("Attachment1", color1, 0.1f);

        System.out.println("[App] MRT demo ready, size=" + SIZE
                + ", colorBuffers=" + frameBuffer.getNumColorBuffers());
    }

    private void addScreen(String name, Texture texture, float x) {
        Material screenMat = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        screenMat.setTexture("ColorMap", texture);
        Geometry screen = new Geometry(name, new Quad(3.4f, 3.4f));
        screen.setMaterial(screenMat);
        screen.setLocalTranslation(x, -1.7f, 0f);
        mainScene.attachChild(screen);
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        angle += tpf;
        if (spinning != null) {
            spinning.setLocalRotation(
                    new com.jme3.math.Quaternion().fromAngles(angle * 0.7f, angle, 0f));
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            stop();
        }
        mainScene.updateGeometricState();
        offscreenScene.updateGeometricState();
        renderManager.render(timer.getTimePerFrame(), true);
    }

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setTitle("Vulkan MRT Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanMrtTest app = new VulkanMrtTest();
        app.setSettings(settings);
        app.start();
    }
}

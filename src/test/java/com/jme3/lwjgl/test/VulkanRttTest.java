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
 * RTT（Render To Texture）演示：把场景渲染到离屏 {@link FrameBuffer}，
 * 再把该颜色纹理贴到主场景的四边形上。
 *
 * <p>验证阶段 3 的核心能力：{@code setFrameBuffer} 生效、离屏 Pass 的附件绑定与
 * 布局转换、以及渲染结果能被后续 Pass 采样。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanRttTest"}</p>
 */
public class VulkanRttTest extends LegacyApplication {

    private static final int RTT_SIZE = 512;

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
        mainCam.setLocation(new Vector3f(0f, 0f, 14f));
        mainCam.setFrustumFar(200f);

        mainView = renderManager.createMainView("Main", mainCam);
        mainView.setClearFlags(true, true, true);
        mainView.setBackgroundColor(ColorRGBA.DarkGray);
        mainView.attachScene(mainScene);

        flyCam = new FlyByCamera(mainCam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        // ---- 离屏渲染目标 ----
        Texture2D colorTex = new Texture2D(RTT_SIZE, RTT_SIZE, Image.Format.RGBA8);
        colorTex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        colorTex.setMagFilter(Texture.MagFilter.Bilinear);
        colorTex.setWrap(Texture.WrapMode.EdgeClamp);

        FrameBuffer frameBuffer = new FrameBuffer(RTT_SIZE, RTT_SIZE, 1);
        frameBuffer.setColorTexture(colorTex);
        frameBuffer.setDepthBuffer(Image.Format.Depth24);

        Camera offCam = new Camera(RTT_SIZE, RTT_SIZE);
        offCam.setLocation(new Vector3f(0f, 0f, 8f));
        offCam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        offCam.setFrustumFar(200f);

        offscreenView = renderManager.createPreView("RttView", offCam);
        offscreenView.setClearFlags(true, true, true);
        offscreenView.setBackgroundColor(new ColorRGBA(0.05f, 0.15f, 0.35f, 1f));
        offscreenView.setOutputFrameBuffer(frameBuffer);
        offscreenView.attachScene(offscreenScene);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.5f, -2f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.1f));
        offscreenScene.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.3f));
        offscreenScene.addLight(ambient);

        Material boxMat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        boxMat.setColor("Diffuse", ColorRGBA.Orange);
        boxMat.setColor("Ambient", new ColorRGBA(0.2f, 0.1f, 0.05f, 1f));
        boxMat.setColor("Specular", ColorRGBA.White);
        boxMat.setFloat("Shininess", 48f);
        boxMat.setBoolean("UseMaterialColors", true);
        boxMat.setTexture("DiffuseMap", DemoTextures.checker());

        spinning = new Geometry("RttBox", new Box(1.2f, 1.2f, 1.2f));
        spinning.setMaterial(boxMat);
        offscreenScene.attachChild(spinning);

        // ---- 主场景：显示 RTT 结果 ----
        Material screenMat = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        screenMat.setTexture("ColorMap", colorTex);
        Geometry screen = new Geometry("Screen", new Quad(7f, 7f));
        screen.setMaterial(screenMat);
        screen.setLocalTranslation(-3.5f, -3.5f, 0f);
        mainScene.attachChild(screen);

        System.out.println("[App] RTT demo ready, offscreen=" + RTT_SIZE + "x" + RTT_SIZE);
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
        settings.setTitle("Vulkan RTT Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanRttTest app = new VulkanRttTest();
        app.setSettings(settings);
        app.start();
    }
}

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
 * MSAA 演示：左侧 4x MSAA 离屏渲染，右侧单采样，用于对比边缘锯齿。
 *
 * <p>验证：{@code FrameBuffer(w,h,4)} → 多重采样颜色/深度附件 → PassKey.samples=4 →
 * 渲染后 {@code vkCmdResolveImage} 解析到单采样纹理 → 主场景采样。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanMsaaTest"}</p>
 */
public class VulkanMsaaTest extends LegacyApplication {

    private static final int SIZE = 512;

    private final Node mainScene = new Node("MainScene");
    private final Node offscreenScene = new Node("OffscreenScene");
    private ViewPort mainView;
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

        Camera offCam = new Camera(SIZE, SIZE);
        offCam.setLocation(new Vector3f(0f, 0f, 8f));
        offCam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        offCam.setFrustumFar(200f);

        Texture2D msaaColor = createTargetTexture(4);
        Texture2D plainColor = createTargetTexture(1);

        ViewPort msaaView = renderManager.createPreView("MsaaView", offCam);
        msaaView.setClearFlags(true, true, true);
        msaaView.setBackgroundColor(new ColorRGBA(0.08f, 0.12f, 0.2f, 1f));
        msaaView.setOutputFrameBuffer(createFrameBuffer(msaaColor, 4));
        msaaView.attachScene(offscreenScene);

        ViewPort plainView = renderManager.createPreView("PlainView", offCam);
        plainView.setClearFlags(true, true, true);
        plainView.setBackgroundColor(new ColorRGBA(0.08f, 0.12f, 0.2f, 1f));
        plainView.setOutputFrameBuffer(createFrameBuffer(plainColor, 1));
        plainView.attachScene(offscreenScene);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -1.5f, -2f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.1f));
        offscreenScene.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.3f));
        offscreenScene.addLight(ambient);

        Material lit = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        lit.setColor("Diffuse", ColorRGBA.Orange);
        lit.setColor("Ambient", new ColorRGBA(0.15f, 0.08f, 0.04f, 1f));
        lit.setColor("Specular", ColorRGBA.White);
        lit.setFloat("Shininess", 48f);
        lit.setBoolean("UseMaterialColors", true);
        lit.setTexture("DiffuseMap", DemoTextures.checker());

        spinning = new Geometry("MsaaBox", new Box(1.3f, 1.3f, 1.3f));
        spinning.setMaterial(lit);
        spinning.setLocalRotation(new com.jme3.math.Quaternion().fromAngles(0.4f, 0.5f, 0.1f));
        offscreenScene.attachChild(spinning);

        addScreen("Msaa", msaaColor, -3.6f);
        addScreen("Plain", plainColor, 0.1f);

        System.out.println("[App] MSAA demo ready, samples=4 vs 1, size=" + SIZE
                + ", caps.msaa=" + renderer.getCaps().contains(com.jme3.renderer.Caps.FrameBufferMultisample));
    }

    private static Texture2D createTargetTexture(int samples) {
        Texture2D tex = new Texture2D(SIZE, SIZE, Image.Format.RGBA8);
        // jME 要求纹理的 multiSamples 与 FrameBuffer 的 samples 一致。
        tex.getImage().setMultiSamples(samples);
        tex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        tex.setMagFilter(Texture.MagFilter.Bilinear);
        tex.setWrap(Texture.WrapMode.EdgeClamp);
        return tex;
    }

    private static FrameBuffer createFrameBuffer(Texture2D color, int samples) {
        FrameBuffer fb = new FrameBuffer(SIZE, SIZE, samples);
        fb.setColorTexture(color);
        fb.setDepthBuffer(Image.Format.Depth24);
        return fb;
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
        angle += tpf * 0.6f;
        if (spinning != null) {
            spinning.setLocalRotation(
                    new com.jme3.math.Quaternion().fromAngles(angle * 0.7f, angle, 0.2f));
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
        settings.setTitle("Vulkan MSAA Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanMsaaTest app = new VulkanMsaaTest();
        app.setSettings(settings);
        app.start();
    }
}

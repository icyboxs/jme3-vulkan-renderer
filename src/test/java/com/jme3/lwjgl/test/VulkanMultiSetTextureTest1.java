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
import com.jme3.system.AppSettings;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * 单次 draw 绑定多张纹理：一个立方体同时挂 {@code DiffuseMap} 与 {@code SpecularMap}
 * 两张程序化生成的棋盘纹理，验证标准 {@code Lighting.j3md} 下多个 sampler2D 的
 * 描述符绑定顺序与更新路径（无需任何外部图片文件）。
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanMultiSetTextureTest1"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 可让演示在 N 帧后自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 可开启 Vulkan 校验层。</p>
 */
public class VulkanMultiSetTextureTest1 extends LegacyApplication {

    private static final String MAT_DEF = "Common/MatDefs/Light/Lighting.j3md";

    private final Node rootNode = new Node("Root");

    private float fpsTime = 0f;
    private int fpsFrames = 0;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        ViewPort viewPort = renderManager.createMainView("Main", cam);
        viewPort.setBackgroundColor(ColorRGBA.DarkGray);
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 20f));
        cam.setFrustumFar(1000f);

        FlyByCamera flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(30f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        addLight();

        // 不依赖外部图片，直接构造两张棋盘纹理。
        Texture2D diffuseMap = buildCheckerTex(
                (byte) 255, (byte) 80, (byte) 80, (byte) 255,   // A
                (byte) 80, (byte) 255, (byte) 80, (byte) 255    // B
        );
        Texture2D specularMap = buildCheckerTex(
                (byte) 80, (byte) 80, (byte) 255, (byte) 255,   // A
                (byte) 255, (byte) 255, (byte) 0, (byte) 255    // B
        );

        Geometry geom = new Geometry("MultiSetBox", new Box(2f, 2f, 2f));

        Material mat = new Material(assetManager, MAT_DEF);
        mat.setBoolean("UseMaterialColors", false);
        mat.setFloat("Shininess", 32f);
        mat.setTexture("DiffuseMap", diffuseMap);
        mat.setTexture("SpecularMap", specularMap);

        geom.setMaterial(mat);
        rootNode.attachChild(geom);

        System.out.println("[App] init done. children=" + rootNode.getQuantity()
                + ", DiffuseMap=" + texInfo(mat.getParam("DiffuseMap"))
                + ", SpecularMap=" + texInfo(mat.getParam("SpecularMap"))
                + ", ColorTex=" + texInfo(diffuseMap)
                + ", ExtraTex=" + texInfo(specularMap));
    }

    private static String texInfo(com.jme3.material.MatParam param) {
        Object value = param == null ? null : param.getValue();
        return value instanceof Texture ? texInfo((Texture) value) : "missing";
    }

    private static String texInfo(Texture t) {
        if (t == null || t.getImage() == null) {
            return "null";
        }
        return t.getImage().getFormat() + " " + t.getImage().getWidth() + "x" + t.getImage().getHeight();
    }

    /**
     * 2x2 棋盘纹理，RGBA8
     */
    private static Texture2D buildCheckerTex(
            byte ar, byte ag, byte ab, byte aa,
            byte br, byte bg, byte bb, byte ba) {

        ByteBuffer data = BufferUtils.createByteBuffer(2 * 2 * 4);

        // row0: A B
        data.put(ar).put(ag).put(ab).put(aa);
        data.put(br).put(bg).put(bb).put(ba);

        // row1: B A
        data.put(br).put(bg).put(bb).put(ba);
        data.put(ar).put(ag).put(ab).put(aa);

        data.flip();

        Image img = new Image(Image.Format.RGBA8, 2, 2, data, null, ColorSpace.Linear);
        Texture2D tex = new Texture2D(img);

        tex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        tex.setMagFilter(Texture.MagFilter.Nearest);
        tex.setWrap(Texture.WrapMode.Repeat);
        tex.setAnisotropicFilter(1);

        return tex;
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();

        fpsTime += tpf;
        fpsFrames++;
        if (fpsTime >= 1.0f) {
            int fps = Math.round(fpsFrames / fpsTime);
            fpsTime = 0f;
            fpsFrames = 0;
            if (context != null) {
                context.setTitle("Vulkan MultiSet Texture Test | FPS: " + fps);
            }
        }

        rootNode.updateLogicalState(tpf);
        rootNode.updateGeometricState();

        if (context != null && context.isRenderable()) {
            renderManager.render(tpf, true);
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }

    private void addLight() {
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1, -2, -3));

        AmbientLight ambient = new AmbientLight();

        ColorRGBA lightColor = ColorRGBA.White.clone();
        sun.setColor(lightColor.mult(0.8f));
        ambient.setColor(lightColor.mult(0.2f));

        rootNode.addLight(sun);
        rootNode.addLight(ambient);
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1920);
        s.setHeight(1080);
        s.setTitle("Vulkan MultiSet Texture Test");
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanMultiSetTextureTest1 app = new VulkanMultiSetTextureTest1();
        app.setSettings(s);
        app.start();
    }
}

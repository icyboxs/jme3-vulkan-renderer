package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * 采样器数组演示：片元着色器声明 {@code uniform sampler2D Tex[4]}，
 * 后端需反射出 {@code descriptorCount = 4}、按 4 个元素创建描述符集布局，
 * 并把材质纹理写到元素 0、其余元素填白色占位纹理。
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanSamplerArrayTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 开启校验层。</p>
 */
public class VulkanSamplerArrayTest extends LegacyApplication {

    private static final String MAT_DEF = "TestJ3md/SamplerArray.j3md";

    private final Node guiNode = new Node("Gui Node");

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
        ViewPort viewPort = renderManager.createPostView("Gui", cam.clone());
        viewPort.setClearFlags(false, false, false);
        viewPort.attachScene(guiNode);

        Geometry quad = new Geometry("SamplerArrayQuad", new Quad(640f, 480f));
        quad.setLocalTranslation(0f, 0f, 0f);

        Material mat = new Material(assetManager, MAT_DEF);
        mat.setTexture("Tex", buildCheckerTex());
        mat.setColor("Color", ColorRGBA.White);
        quad.setMaterial(mat);
        guiNode.attachChild(quad);

        System.out.println("[App] init done. children=" + guiNode.getQuantity()
                + ", samplerArray=" + (mat.getParam("Tex") != null));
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
                context.setTitle("Vulkan Sampler Array Test | FPS: " + fps);
            }
        }

        guiNode.updateLogicalState(tpf);
        guiNode.updateGeometricState();

        if (context != null && context.isRenderable()) {
            renderManager.render(tpf, true);
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }

    /** 2x2 棋盘纹理，RGBA8：橙/青交替，便于肉眼确认元素 0 生效。 */
    private static Texture2D buildCheckerTex() {
        ByteBuffer data = BufferUtils.createByteBuffer(2 * 2 * 4);
        data.put((byte) 255).put((byte) 120).put((byte) 40).put((byte) 255);
        data.put((byte) 40).put((byte) 200).put((byte) 255).put((byte) 255);
        data.put((byte) 40).put((byte) 200).put((byte) 255).put((byte) 255);
        data.put((byte) 255).put((byte) 120).put((byte) 40).put((byte) 255);
        data.flip();

        Image img = new Image(Image.Format.RGBA8, 2, 2, data, null, ColorSpace.Linear);
        Texture2D tex = new Texture2D(img);
        tex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        tex.setMagFilter(Texture.MagFilter.Nearest);
        tex.setWrap(Texture.WrapMode.Repeat);
        return tex;
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan Sampler Array Test");
        s.setVSync(true);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanSamplerArrayTest app = new VulkanSamplerArrayTest();
        app.setSettings(s);
        app.start();
    }
}

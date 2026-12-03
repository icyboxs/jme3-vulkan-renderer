package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.effect.ParticleEmitter;
import com.jme3.effect.ParticleMesh;
import com.jme3.effect.shapes.EmitterSphereShape;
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
 * 粒子冒烟：{@code Common/MatDefs/Misc/Particle.j3md} + {@code ParticleMesh.Type.Triangle}
 * （四边形展开，不走 {@code POINT_SPRITE}），验证粒子的多变体材质、Alpha 混合、
 * 每帧更新的顶点数据与索引绘制。
 *
 * <p>点精灵（{@code PointSprite=true}）在 Vulkan 上不受支持，会由
 * {@code ShaderSourceExtractor} 抛出明确异常（见 TECHNICAL_DOC §35.2.1）。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanParticleTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 开启校验层。</p>
 */
public class VulkanParticleTest extends LegacyApplication {

    private final Node rootNode = new Node("Root");
    private Geometry box;
    private ParticleEmitter emitter;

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
        viewPort.setBackgroundColor(new ColorRGBA(0.04f, 0.05f, 0.08f, 1f));
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 2.2f, 6f));
        cam.lookAt(new Vector3f(0f, 1.2f, 0f), Vector3f.UNIT_Y);

        addLight();

        box = new Geometry("Floor", new Box(3f, 0.1f, 3f));
        Material floorMat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        floorMat.setBoolean("UseMaterialColors", true);
        floorMat.setColor("Diffuse", new ColorRGBA(0.3f, 0.32f, 0.36f, 1f));
        floorMat.setColor("Ambient", new ColorRGBA(0.15f, 0.15f, 0.2f, 1f));
        box.setMaterial(floorMat);
        box.setLocalTranslation(0f, 0f, 0f);
        rootNode.attachChild(box);

        emitter = new ParticleEmitter("Emitter", ParticleMesh.Type.Triangle, 400);
        Material mat = new Material(assetManager, "Common/MatDefs/Misc/Particle.j3md");
        mat.setTexture("Texture", softDotTexture());
        mat.setBoolean("PointSprite", false);
        emitter.setMaterial(mat);
        emitter.setImagesX(1);
        emitter.setImagesY(1);
        emitter.setStartColor(new ColorRGBA(1f, 0.65f, 0.2f, 1f));
        emitter.setEndColor(new ColorRGBA(0.7f, 0.1f, 0.05f, 0f));
        emitter.setStartSize(0.35f);
        emitter.setEndSize(0.02f);
        emitter.setGravity(new Vector3f(0f, 1.8f, 0f));
        emitter.setLowLife(0.9f);
        emitter.setHighLife(1.8f);
        emitter.setParticlesPerSec(160f);
        emitter.setShape(new EmitterSphereShape(Vector3f.ZERO, 0.25f));
        emitter.setLocalTranslation(0f, 0.6f, 0f);
        rootNode.attachChild(emitter);

        System.out.println("[App] init done. children=" + rootNode.getQuantity()
                + ", emitterType=" + ParticleMesh.Type.Triangle
                + ", particles=" + emitter.getParticlesPerSec());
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
                context.setTitle("Vulkan Particle Test | FPS: " + fps);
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
        sun.setDirection(new Vector3f(-1f, -2f, -1f));
        sun.setColor(ColorRGBA.White.mult(0.8f));

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.25f));

        rootNode.addLight(sun);
        rootNode.addLight(ambient);
    }

    /** 32x32 的软圆点，代替缺失的粒子贴图。 */
    private static Texture2D softDotTexture() {
        int size = 32;
        ByteBuffer data = BufferUtils.createByteBuffer(size * size * 4);
        float center = (size - 1) / 2f;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                float dx = (x - center) / center;
                float dy = (y - center) / center;
                float d = (float) Math.sqrt(dx * dx + dy * dy);
                float a = Math.max(0f, 1f - d);
                a = a * a;
                byte v = (byte) Math.round(255 * a);
                data.put(v).put(v).put(v).put(v);
            }
        }
        data.flip();

        Image img = new Image(Image.Format.RGBA8, size, size, data, null, ColorSpace.Linear);
        Texture2D tex = new Texture2D(img);
        tex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        tex.setMagFilter(Texture.MagFilter.Bilinear);
        tex.setWrap(Texture.WrapMode.Clamp);
        return tex;
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan Particle Test");
        s.setVSync(true);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanParticleTest app = new VulkanParticleTest();
        app.setSettings(s);
        app.start();
    }
}

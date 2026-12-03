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
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Quad;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.FloatBuffer;

/**
 * 延迟渲染冒烟：G-buffer（MRT，2 个颜色附件 + 深度纹理）→ 全屏合成 pass
 * 读取 albedo / 法线 / 深度并做方向光光照。
 *
 * <p><b>为什么不是引擎自带 Deferred：</b>3.10.0-beta3 里既没有
 * {@code Common/MatDefs/Light/GBuf.j3md}（只剩 shader），也没有
 * {@code DeferredLightingFilter}，{@code Deferred.j3md} 头部还写着
 * "Don't use this"。所以这里用 {@code TestJ3md/DeferredGBuf.j3md} +
 * {@code TestJ3md/DeferredShade.j3md} 搭一条等价最小管线，验证后端需要提供的
 * 能力：MRT 写入、深度纹理回读采样、offscreen→屏幕的全屏合成。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanDeferredTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 开启校验层。</p>
 */
public class VulkanDeferredTest extends LegacyApplication {

    private static final String GBUF_MAT = "TestJ3md/DeferredGBuf.j3md";
    private static final String SHADE_MAT = "TestJ3md/DeferredShade.j3md";

    private final Node sceneNode = new Node("Scene");
    private final Node quadNode = new Node("Composite");

    private Texture2D albedoTex;
    private Texture2D normalTex;
    private Texture2D depthTex;

    private float fpsTime = 0f;
    private int fpsFrames = 0;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        int w = settings.getWidth();
        int h = settings.getHeight();

        Camera cam = getCamera();
        cam.setLocation(new Vector3f(0f, 1.6f, 6.5f));
        cam.lookAt(new Vector3f(0f, 0.6f, 0f), Vector3f.UNIT_Y);

        // ===== G-buffer pass =====
        albedoTex = new Texture2D(w, h, Image.Format.RGBA8);
        albedoTex.getImage().setColorSpace(ColorSpace.Linear);
        normalTex = new Texture2D(w, h, Image.Format.RGBA8);
        normalTex.getImage().setColorSpace(ColorSpace.Linear);
        depthTex = new Texture2D(w, h, Image.Format.Depth24);

        com.jme3.texture.FrameBuffer gbuf = new com.jme3.texture.FrameBuffer(w, h, 1);
        gbuf.addColorTexture(albedoTex);
        gbuf.addColorTexture(normalTex);
        gbuf.setDepthTexture(depthTex);

        ViewPort gbufView = renderManager.createPreView("GBuffer", cam);
        gbufView.setOutputFrameBuffer(gbuf);
        gbufView.setClearFlags(true, true, true);
        gbufView.setBackgroundColor(new ColorRGBA(0.02f, 0.03f, 0.05f, 1f));
        gbufView.attachScene(sceneNode);

        buildScene();

        // ===== 合成 pass（GUI 正交相机 + 全屏 Quad）=====
        Camera guiCam = new Camera(w, h);
        guiCam.setParallelProjection(true);
        guiCam.setFrustumBottom(0);
        guiCam.setFrustumTop(h);
        guiCam.setFrustumLeft(0);
        guiCam.setFrustumRight(w);

        ViewPort compositeView = renderManager.createPostView("Composite", guiCam);
        compositeView.setClearFlags(true, true, true);
        compositeView.setBackgroundColor(ColorRGBA.Black);
        compositeView.attachScene(quadNode);
        quadNode.setQueueBucket(com.jme3.renderer.queue.RenderQueue.Bucket.Gui);
        quadNode.setCullHint(com.jme3.scene.Spatial.CullHint.Never);

        Material shade = new Material(assetManager, SHADE_MAT);
        shade.setTexture("AlbedoBuffer", albedoTex);
        shade.setTexture("NormalBuffer", normalTex);
        shade.setTexture("DepthBuffer", depthTex);

        Geometry quad = new Geometry("CompositeQuad", new Quad(w, h));
        quad.setMaterial(shade);
        quadNode.attachChild(quad);

        System.out.println("[App] init done. scene=" + sceneNode.getQuantity()
                + ", gbuffer=MRT(2)+depth, size=" + w + "x" + h);
    }

    private void buildScene() {
        addShadedGeometry(new Geometry("Floor", new Box(3.5f, 0.1f, 3.5f)),
                new ColorRGBA(0.55f, 0.5f, 0.35f, 1f), new Vector3f(0f, -0.1f, 0f));

        addShadedGeometry(new Geometry("Sphere", new Sphere(24, 48, 0.9f)),
                new ColorRGBA(0.85f, 0.35f, 0.2f, 1f), new Vector3f(-1.6f, 0.8f, 0f));

        addShadedGeometry(new Geometry("Box", new Box(0.7f, 0.7f, 0.7f)),
                new ColorRGBA(0.25f, 0.55f, 0.85f, 1f), new Vector3f(1.6f, 0.7f, 0.4f));
    }

    /**
     * 用顶点色携带 albedo，避免在原生 Vulkan shader 里依赖额外的 UBO。
     */
    private void addShadedGeometry(Geometry geom, ColorRGBA color, Vector3f translation) {
        geom.setLocalTranslation(translation);

        int vertexCount = geom.getMesh().getVertexCount();
        FloatBuffer colors = BufferUtils.createFloatBuffer(vertexCount * 4);
        for (int i = 0; i < vertexCount; i++) {
            colors.put(color.r).put(color.g).put(color.b).put(color.a);
        }
        colors.flip();
        geom.getMesh().setBuffer(VertexBuffer.Type.Color, 4, colors);

        Material mat = new Material(assetManager, GBUF_MAT);
        geom.setMaterial(mat);
        sceneNode.attachChild(geom);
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
                context.setTitle("Vulkan Deferred Test | FPS: " + fps);
            }
        }

        sceneNode.updateLogicalState(tpf);
        sceneNode.updateGeometricState();
        quadNode.updateLogicalState(tpf);
        quadNode.updateGeometricState();

        if (context != null && context.isRenderable()) {
            renderManager.render(tpf, true);
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan Deferred Test");
        s.setVSync(true);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanDeferredTest app = new VulkanDeferredTest();
        app.setSettings(s);
        app.start();
    }
}

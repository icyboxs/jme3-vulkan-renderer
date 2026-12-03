package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.font.BitmapFont;
import com.jme3.font.BitmapText;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.post.filters.BloomFilter;
import com.jme3.post.FilterPostProcessor;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Quad;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.terrain.geomipmap.TerrainLodControl;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * C4（phase1 §6.1）：逐像素 parity harness（main() 入口）。
 *
 * <p>一个静态场景同时压过五条回归高发路径：</p>
 * <ol>
 *   <li>{@code Lighting.j3md}（push-constant per-object 路径）与
 *       {@code PBRLighting.j3md}（union UBO 路径）各一份；</li>
 *   <li>{@code TerrainQuad}（LOD 换索引 → {@code MeshBufferState.indexChanged}
 *       → IBO 重建，jME 用 clearBuffer+setBuffer 换整个 Index buffer）；</li>
 *   <li>{@code BitmapText}（字体图集动态纹理 setImage 1×1→1024² 重建 + 空 mesh 跳过）；</li>
 *   <li>离屏 {@link FrameBuffer} + 主场景采样它（RTT pass 布局转换）；</li>
 *   <li>{@code BloomFilter}（多 pass 后处理 + copy）。</li>
 * </ol>
 *
 * <p>确定性：全程无动画（相机/几何/光照/文字固定），第 {@code -Djme3.vulkan.parity.frame}
 * （默认 40）帧用 {@code readFrameBufferWithFormat(null, ...)} 回读 swapchain 显示域像素。
 * 场景不含任何时间驱动 uniform（材质不声明 {@code WorldParameters { Time }}）。</p>
 *
 * <p>模式（互斥）：</p>
 * <ul>
 *   <li>{@code -Djme3.vulkan.parity.record=true}：把回读写成 baseline PNG 到
 *       {@code src/test/resources/parity/}（入库）；</li>
 *   <li>{@code -Djme3.vulkan.parity.compare=true}：与 baseline 逐像素比，
 *       阈值 0，不一致 exit(1)，baseline 缺失 exit(2)；</li>
 *   <li>都不给：只渲染并打印 {@code [parity] checksum=...}（场景自检）。</li>
 * </ul>
 *
 * <p>运行：</p>
 * <pre>{@code
 * .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanParityTest" `
 *   "-Djme3.vulkan.parity.record=true"  "-Djme3.vulkan.demo.frames=60"
 * .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanParityTest" `
 *   "-Djme3.vulkan.parity.compare=true" "-Djme3.vulkan.demo.frames=60"
 * }</pre>
 *
 * <p>注意：baseline 是<b>同机同驱动</b>产物（不同 GPU 的舍入/过滤不同）。改动后先跑一次
 * record 到临时文件自比证明确定性，再用入库 baseline 做 compare（phase1 §6.3）。</p>
 */
public class VulkanParityTest extends LegacyApplication {

    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final int RTT_SIZE = 512;
    private static final int TERRAIN_SIZE = 129;
    private static final int TERRAIN_PATCH = 65;

    private final int captureFrame = Integer.getInteger("jme3.vulkan.parity.frame", 40);
    private final boolean recordMode = Boolean.getBoolean("jme3.vulkan.parity.record");
    private final boolean compareMode = Boolean.getBoolean("jme3.vulkan.parity.compare");
    private final int autoExitFrames =
            Integer.getInteger("jme3.vulkan.demo.frames", captureFrame + 10);

    private final Node mainScene = new Node("MainScene");
    private final Node offscreenScene = new Node("OffscreenScene");
    private ViewPort offscreenView;
    private FilterPostProcessor fpp;
    private ByteBuffer pixels;
    private String baselinePath;

    private int frames;
    private boolean captured;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(VulkanContext.class);
        settings.setWidth(WIDTH);
        settings.setHeight(HEIGHT);
        settings.setVSync(false);
        settings.setTitle("Vulkan parity harness");
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanParityTest app = new VulkanParityTest();
        app.setSettings(settings);
        app.start();
    }

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        cam.setFrustumFar(500f);
        cam.setLocation(new Vector3f(0f, 7.5f, 17f));
        cam.lookAt(new Vector3f(0f, 2.2f, 0f), Vector3f.UNIT_Y);

        ViewPort mainView = renderManager.createMainView("Main", cam);
        mainView.setClearFlags(true, true, true);
        mainView.setBackgroundColor(new ColorRGBA(0.12f, 0.16f, 0.22f, 1f));
        mainView.attachScene(mainScene);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-0.6f, -1.2f, -0.9f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(1.35f));
        mainScene.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(new ColorRGBA(0.22f, 0.24f, 0.28f, 1f));
        mainScene.addLight(ambient);

        // (1a) Lighting.j3md —— push-constant per-object 路径
        Material lit = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        lit.setColor("Diffuse", ColorRGBA.Orange);
        lit.setColor("Ambient", new ColorRGBA(0.2f, 0.1f, 0.05f, 1f));
        lit.setColor("Specular", ColorRGBA.White);
        lit.setFloat("Shininess", 48f);
        lit.setBoolean("UseMaterialColors", true);
        lit.setTexture("DiffuseMap", DemoTextures.checker());
        Geometry litBox = new Geometry("LitBox", new Box(1.3f, 1.3f, 1.3f));
        litBox.setMaterial(lit);
        litBox.setLocalTranslation(-4.6f, 1.6f, 0f);
        mainScene.attachChild(litBox);

        // (1b) PBRLighting.j3md —— union UBO 路径（含法线贴图 + 自发光）
        Material pbr = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        pbr.setColor("BaseColor", ColorRGBA.Cyan);
        pbr.setFloat("Metallic", 0.65f);
        pbr.setFloat("Roughness", 0.3f);
        pbr.setTexture("BaseColorMap", DemoTextures.checker());
        pbr.setTexture("NormalMap", DemoTextures.flatNormal());
        pbr.setColor("Emissive", new ColorRGBA(0.05f, 0.4f, 0.5f, 1f));
        pbr.setFloat("EmissivePower", 2f);
        Geometry pbrSphere = new Geometry("PbrSphere", new Sphere(24, 32, 1.15f));
        pbrSphere.setMaterial(pbr);
        pbrSphere.setLocalTranslation(4.4f, 2.1f, 0f);
        mainScene.attachChild(pbrSphere);

        // (2) TerrainQuad + Terrain.j3md —— 固定相机下 LOD 在最初几帧收敛后，
        //     patch 索引缓冲稳定（覆盖 indexChanged → IBO 重建路径）。
        TerrainQuad terrain = new TerrainQuad("Terrain", TERRAIN_PATCH, TERRAIN_SIZE,
                buildHeightmap());
        terrain.setLocalScale(3.5f, 1.3f, 3.5f);
        terrain.setLocalTranslation(-((TERRAIN_SIZE - 1) * 3.5f) / 2f, 0f,
                -((TERRAIN_SIZE - 1) * 3.5f) / 2f);
        terrain.setMaterial(buildTerrainMaterial());
        TerrainLodControl lodControl = new TerrainLodControl(terrain, cam);
        lodControl.setLodCalculator(
                new com.jme3.terrain.geomipmap.lodcalc.DistanceLodCalculator(TERRAIN_PATCH, 0.2f));
        terrain.addControl(lodControl);
        mainScene.attachChild(terrain);

        // (3) BitmapText —— 字体图集动态纹理（setImage 1×1→1024²）+ 空 page mesh 跳过
        BitmapFont font = assetManager.loadFont("Interface/Fonts/Default.fnt");
        BitmapText label = new BitmapText(font);
        label.setSize(font.getCharSet().getRenderedSize() * 1.4f);
        label.setColor(new ColorRGBA(1f, 0.95f, 0.4f, 1f));
        label.setText("PARITY 0123 abc XYZ");
        label.setLocalTranslation(-5.4f, 5.6f, 6.5f);
        mainScene.attachChild(label);

        // (4) 离屏 FBO（静态内容）+ 主场景四边形采样其颜色纹理 —— RTT 布局转换
        Texture2D rttTex = new Texture2D(RTT_SIZE, RTT_SIZE, Image.Format.RGBA8);
        rttTex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        rttTex.setMagFilter(Texture.MagFilter.Bilinear);
        rttTex.setWrap(Texture.WrapMode.EdgeClamp);
        FrameBuffer fbo = new FrameBuffer(RTT_SIZE, RTT_SIZE, 1);
        fbo.setColorTexture(rttTex);
        fbo.setDepthBuffer(Image.Format.Depth24);

        Camera offCam = new Camera(RTT_SIZE, RTT_SIZE);
        offCam.setLocation(new Vector3f(0f, 0f, 8f));
        offCam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        offscreenView = renderManager.createPreView("RttView", offCam);
        offscreenView.setClearFlags(true, true, true);
        offscreenView.setBackgroundColor(new ColorRGBA(0.05f, 0.15f, 0.35f, 1f));
        offscreenView.setOutputFrameBuffer(fbo);
        offscreenView.attachScene(offscreenScene);

        DirectionalLight offSun = new DirectionalLight();
        offSun.setDirection(new Vector3f(-1f, -1.5f, -2f).normalizeLocal());
        offSun.setColor(ColorRGBA.White.mult(1.1f));
        offscreenScene.addLight(offSun);
        offscreenScene.addLight(ambient.clone());

        Material offBoxMat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        offBoxMat.setColor("Diffuse", ColorRGBA.Red);
        offBoxMat.setBoolean("UseMaterialColors", true);
        Geometry offBox = new Geometry("OffBox", new Box(1.1f, 1.1f, 1.1f));
        offBox.setMaterial(offBoxMat);
        offscreenScene.attachChild(offBox);

        Material rttQuadMat = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        rttQuadMat.setTexture("ColorMap", rttTex);
        Geometry rttQuad = new Geometry("RttPreview", new Quad(3.4f, 3.4f));
        rttQuad.setMaterial(rttQuadMat);
        rttQuad.setLocalTranslation(1.4f, 3.6f, 6.5f);
        mainScene.attachChild(rttQuad);

        // (5) BloomFilter —— 多 pass 后处理 + copy
        fpp = new FilterPostProcessor(assetManager);
        BloomFilter bloom = new BloomFilter(BloomFilter.GlowMode.Scene);
        bloom.setBloomIntensity(0.42f);
        bloom.setBlurScale(2.0f);
        fpp.addFilter(bloom);
        mainView.addProcessor(fpp);

        pixels = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4);
        baselinePath = "src/test/resources/parity/main-" + WIDTH + "x" + HEIGHT + ".png";

        System.out.println("[parity] scene: lighting+pbr+terrain+bitmaptext+rtt+bloom"
                + " captureFrame=" + captureFrame
                + " mode=" + (recordMode ? "record" : compareMode ? "compare" : "checksum"));
    }

    private static float[] buildHeightmap() {
        float[] h = new float[TERRAIN_SIZE * TERRAIN_SIZE];
        for (int z = 0; z < TERRAIN_SIZE; z++) {
            for (int x = 0; x < TERRAIN_SIZE; x++) {
                float fx = (float) x / TERRAIN_SIZE;
                float fz = (float) z / TERRAIN_SIZE;
                h[z * TERRAIN_SIZE + x] = 3f
                        + (float) Math.sin(fx * Math.PI * 4f) * 1.6f
                        + (float) Math.cos(fz * Math.PI * 6f) * 1.2f
                        + (float) Math.sin((fx + fz) * Math.PI * 10f) * 0.5f;
            }
        }
        return h;
    }

    private Material buildTerrainMaterial() {
        Material mat = new Material(assetManager, "Common/MatDefs/Terrain/Terrain.j3md");
        mat.setTexture("Alpha", DemoTextures.white());
        mat.setTexture("Tex1", DemoTextures.checker());
        mat.setTexture("Tex2", DemoTextures.white());
        mat.setTexture("Tex3", DemoTextures.checker());
        mat.setFloat("Tex1Scale", 16f);
        mat.setFloat("Tex2Scale", 24f);
        mat.setFloat("Tex3Scale", 32f);
        return mat;
    }

    @Override
    public void update() {
        super.update();
        float tpf = timer.getTimePerFrame();

        if (!captured && frames == captureFrame) {
            capture();
        }
        if (captured && frames > captureFrame + 3) {
            stop();
            return;
        }

        // LegacyApplication 不自动渲染——必须显式调用；离屏 preView 由 renderManager 驱动。
        mainScene.updateGeometricState();
        offscreenScene.updateGeometricState();
        renderManager.render(tpf, true);
        frames++;
    }

    private void capture() {
        captured = true;
        Renderer renderer = renderManager.getRenderer();
        pixels.clear();
        // 主目标（swapchain 当前帧）回读；静态场景下读到的是上一帧已完成的呈现内容，
        // 两侧运行读同一状态 ⇒ 可比。
        renderer.readFrameBufferWithFormat(null, pixels, Image.Format.RGBA8);
        pixels.rewind();
        int[] argb = com.jme3.renderer.vulkan.ParityDiff.argbFromRgba8(pixels, WIDTH, HEIGHT);

        long checksum = 1469598103934665603L; // FNV-1a 64
        for (int p : argb) {
            checksum ^= (p & 0xFF); checksum *= 1099511628211L;
            checksum ^= (p >>> 8) & 0xFF; checksum *= 1099511628211L;
            checksum ^= (p >>> 16) & 0xFF; checksum *= 1099511628211L;
            checksum ^= (p >>> 24) & 0xFF; checksum *= 1099511628211L;
        }
        System.out.println(String.format(Locale.ROOT,
                "[parity] checksum=%016x pixels=%d frame=%d", checksum, WIDTH * HEIGHT, frames));

        if (recordMode) {
            recordBaseline(argb);
        } else if (compareMode) {
            compareBaseline(argb);
        }
    }

    private void recordBaseline(int[] argb) {
        File out = new File(baselinePath);
        try {
            File dir = out.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                throw new java.io.IOException("cannot create " + dir);
            }
            BufferedImage img = com.jme3.renderer.vulkan.ParityDiff.toImage(argb, WIDTH, HEIGHT);
            if (!ImageIO.write(img, "png", out)) {
                throw new java.io.IOException("no PNG writer available");
            }
            System.out.println("[parity] baseline recorded: " + out.getAbsolutePath()
                    + " (" + out.length() + " bytes)");
            stop();
        } catch (Exception e) {
            System.err.println("[parity] FAILED to write baseline: " + e);
            System.exit(3);
        }
    }

    private void compareBaseline(int[] actual) {
        File base = new File(baselinePath);
        if (!base.isFile()) {
            System.err.println("[parity] baseline missing: " + base.getAbsolutePath()
                    + " —— 先用 -Djme3.vulkan.parity.record=true 生成并入库");
            System.exit(2);
            return;
        }
        BufferedImage img;
        try {
            img = ImageIO.read(base);
        } catch (Exception e) {
            System.err.println("[parity] FAILED to read baseline: " + e);
            System.exit(2);
            return;
        }
        if (img == null || img.getWidth() != WIDTH || img.getHeight() != HEIGHT) {
            System.err.println("[parity] baseline size mismatch: "
                    + (img == null ? "unreadable" : img.getWidth() + "x" + img.getHeight())
                    + " expected " + WIDTH + "x" + HEIGHT);
            System.exit(2);
            return;
        }
        int[] expected = com.jme3.renderer.vulkan.ParityDiff.fromImage(img);
        com.jme3.renderer.vulkan.ParityDiff.Result r =
                com.jme3.renderer.vulkan.ParityDiff.compare(expected, actual, WIDTH, HEIGHT);
        System.out.println(r.describe());
        if (!r.identical()) {
            // 现场留档，方便肉眼定位（写 build/，不写 src/）。
            try {
                File dir = new File("build/parity");
                if (dir.mkdirs() || dir.isDirectory()) {
                    ImageIO.write(com.jme3.renderer.vulkan.ParityDiff.toImage(actual, WIDTH, HEIGHT),
                            "png", new File(dir, "actual.png"));
                    System.err.println("[parity] actual frame written to build/parity/actual.png");
                }
            } catch (Exception ignored) {
                // 留档失败不改变失败结论
            }
            System.exit(1);
        }
        stop();
    }
}

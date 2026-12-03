package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Node;
import com.jme3.system.AppSettings;
import com.jme3.terrain.geomipmap.TerrainLodControl;
import com.jme3.terrain.geomipmap.TerrainPatch;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.renderer.vulkan.resource.manager.VulkanMeshManager;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * 地形冒烟：{@code TerrainQuad}（多 LOD patch）+ {@code Common/MatDefs/Terrain/Terrain.j3md}
 * （Alpha splatting，3 张纹理）。
 *
 * <p>覆盖点：地形网格的多 LOD 索引路径、`Alpha`/`Tex1..3` 四个 sampler 同时绑定、
 * 大面积三角形与顶点色/纹理坐标混合。高度图与贴图全部程序化生成，不依赖外部素材。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanTerrainTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 开启校验层。</p>
 */
public class VulkanTerrainTest extends LegacyApplication {

    private static final int SIZE = 129;
    private static final int PATCH = 65;

    private final Node rootNode = new Node("Root");
    private TerrainQuad terrain;

    /** 收集地形叶子节点（TerrainPatch），用于检测 LOD 是否真的改写了索引缓冲。 */    private final java.util.List<TerrainPatch> patches = new java.util.ArrayList<>();
    /** 每个 patch 上一帧的索引 VertexBuffer；对象身份变化 = jME 重写了 LOD 索引。 */
    private final java.util.Map<TerrainPatch, VertexBuffer> lastIndexByPatch =
            new java.util.IdentityHashMap<>();
    private int lodIndexChanges;

    private float fpsTime = 0f;
    private int fpsFrames = 0;
    private float angle = 0f;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        ViewPort viewPort = renderManager.createMainView("Main", cam);
        viewPort.setBackgroundColor(new ColorRGBA(0.35f, 0.55f, 0.75f, 1f));
        viewPort.attachScene(rootNode);

        cam.setFrustumFar(2000f);
        cam.setLocation(new Vector3f(0f, 45f, 95f));
        cam.lookAt(new Vector3f(0f, 8f, 0f), Vector3f.UNIT_Y);

        terrain = new TerrainQuad("Terrain", PATCH, SIZE, buildHeightmap());
        terrain.setLocalScale(4f, 1.4f, 4f);
        terrain.setMaterial(buildMaterial());
        TerrainLodControl lodControl = new TerrainLodControl(terrain, cam);
        // 默认 DistanceLodCalculator 的阈值对这块小地形太大，LOD 永远不会变化。
        // 用更小的阈值让 demo 在近/远两种机位下真的切换 LOD（回归用）。
        lodControl.setLodCalculator(
                new com.jme3.terrain.geomipmap.lodcalc.DistanceLodCalculator(PATCH, 0.2f));
        terrain.addControl(lodControl);
        rootNode.attachChild(terrain);
        collectPatches(terrain);

        VulkanMeshManager.resetIndexUploadCount();
        for (TerrainPatch patch : patches) {
            lastIndexByPatch.put(patch, patch.getMesh().getBuffer(VertexBuffer.Type.Index));
        }

        System.out.println("[App] init done. size=" + SIZE + ", patch=" + PATCH
                + ", patches=" + patches.size()
                + ", lod=" + terrain.getControl(TerrainLodControl.class).getLodCalculator().getClass().getSimpleName());
    }

    private void collectPatches(Spatial spatial) {
        if (spatial instanceof TerrainPatch) {
            patches.add((TerrainPatch) spatial);
            return;
        }
        if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                collectPatches(child);
            }
        }
    }

    /** 多八度正弦地形，避免出现完全平面的退化情形。 */
    private static float[] buildHeightmap() {
        float[] heights = new float[SIZE * SIZE];
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                float fx = (float) x / SIZE;
                float fz = (float) z / SIZE;
                float h = FastMath.sin(fx * FastMath.TWO_PI * 2f) * 2.2f
                        + FastMath.cos(fz * FastMath.TWO_PI * 3f) * 1.7f
                        + FastMath.sin((fx + fz) * FastMath.TWO_PI * 5f) * 0.7f
                        + 3f;
                heights[z * SIZE + x] = h;
            }
        }
        return heights;
    }

    private Material buildMaterial() {
        Material mat = new Material(assetManager, "Common/MatDefs/Terrain/Terrain.j3md");
        mat.setTexture("Alpha", buildAlphaMap());
        mat.setTexture("Tex1", buildChecker(0.35f, 0.55f, 0.25f, 0.55f, 0.65f, 0.3f));
        mat.setTexture("Tex2", buildChecker(0.55f, 0.45f, 0.3f, 0.75f, 0.62f, 0.45f));
        mat.setTexture("Tex3", buildChecker(0.7f, 0.72f, 0.78f, 0.5f, 0.52f, 0.6f));
        mat.setFloat("Tex1Scale", 24f);
        mat.setFloat("Tex2Scale", 32f);
        mat.setFloat("Tex3Scale", 48f);
        return mat;
    }

    /** 128x128 的 splat 权重图：R/G/B 三个通道各控制一张贴图的混合权重。 */
    private static Texture2D buildAlphaMap() {
        int size = 128;
        ByteBuffer data = BufferUtils.createByteBuffer(size * size * 4);
        float cx = size / 2f;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                float dx = (x - cx) / cx;
                float dy = (y - cx) / cx;
                float d = FastMath.sqrt(dx * dx + dy * dy);
                float r = FastMath.clamp(1f - d * 1.6f, 0f, 1f);
                float g = FastMath.clamp(1f - FastMath.abs(d - 0.55f) * 3f, 0f, 1f);
                float b = FastMath.clamp(d * 1.2f - 0.25f, 0f, 1f);
                data.put((byte) (r * 255)).put((byte) (g * 255)).put((byte) (b * 255)).put((byte) 255);
            }
        }
        data.flip();

        Image img = new Image(Image.Format.RGBA8, size, size, data, null, ColorSpace.Linear);
        Texture2D tex = new Texture2D(img);
        tex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        tex.setMagFilter(Texture.MagFilter.Bilinear);
        tex.setWrap(Texture.WrapMode.Repeat);
        return tex;
    }

    private static Texture2D buildChecker(float ar, float ag, float ab,
            float br, float bg, float bb) {
        int size = 32;
        ByteBuffer data = BufferUtils.createByteBuffer(size * size * 4);
        int cell = 8;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean even = (((x / cell) + (y / cell)) & 1) == 0;
                float r = even ? ar : br;
                float g = even ? ag : bg;
                float b = even ? ab : bb;
                data.put((byte) (r * 255)).put((byte) (g * 255)).put((byte) (b * 255)).put((byte) 255);
            }
        }
        data.flip();

        Image img = new Image(Image.Format.RGBA8, size, size, data, null, ColorSpace.Linear);
        Texture2D tex = new Texture2D(img);
        tex.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        tex.setMagFilter(Texture.MagFilter.Nearest);
        tex.setWrap(Texture.WrapMode.Repeat);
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
                context.setTitle("Vulkan Terrain Test | FPS: " + fps);
            }
        }

        // 绕地形环绕，并在近/远两个距离之间切换，强制不同 patch 的 LOD 发生变化。
        // 近处 → 高 LOD（索引更密），远处 → 低 LOD（索引更稀）。
        angle += tpf * 0.25f;
        float radius = ((frames / 15) % 2 == 0) ? 60f : 170f;
        getCamera().setLocation(new Vector3f(
                FastMath.cos(angle) * radius, 45f, FastMath.sin(angle) * radius));
        getCamera().lookAt(new Vector3f(0f, 8f, 0f), Vector3f.UNIT_Y);

        rootNode.updateLogicalState(tpf);
        rootNode.updateGeometricState();

        if (context != null && context.isRenderable()) {
            renderManager.render(tpf, true);
            trackLodIndexChanges();
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            finishTerrainLodCheck();
        }
    }

    /**
     * 对比每个 patch 的索引 VertexBuffer 身份。
     *
     * <p>jME 的 {@code UpdatedTerrainPatch.updateAll()} 用
     * {@code clearBuffer(Index)} + {@code setBuffer(Index, ...)} 换掉整个 buffer，
     * 所以对象身份变化就是“LOD 重写了索引”的信号。</p>
     */
    private void trackLodIndexChanges() {
        for (TerrainPatch patch : patches) {
            VertexBuffer index = patch.getMesh().getBuffer(VertexBuffer.Type.Index);
            VertexBuffer previous = lastIndexByPatch.put(patch, index);
            if (previous != null && previous != index) {
                lodIndexChanges++;
            }
        }
    }

    private void finishTerrainLodCheck() {
        long uploads = VulkanMeshManager.indexUploadCount();
        System.out.println("[demo] terrain LOD check: indexChanges=" + lodIndexChanges
                + ", indexUploads=" + uploads);
        if (lodIndexChanges > 0 && uploads == 0) {
            // 用非零退出码让 gpuSmoke 失败（jME 会吞掉 update() 里的异常，只记日志）。
            System.err.println("[FAIL] Terrain LOD replaced the index buffer "
                    + lodIndexChanges + " time(s) but the Vulkan backend never re-uploaded an IBO. "
                    + "Patches would keep rendering with the first-frame LOD "
                    + "(visible seams/holes). Check MeshManager.refresh().");
            System.exit(1);
            return;
        }
        System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
        stop();
    }

    public static void main(String[] args) {
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan Terrain Test");
        s.setVSync(true);
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanTerrainTest app = new VulkanTerrainTest();
        app.setSettings(s);
        app.start();
    }
}

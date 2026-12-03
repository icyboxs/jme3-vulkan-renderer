package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeSystem;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.renderer.vulkan.VulkanSystemDelegate;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * C8 spike Q4a 采样场景（共享 Mesh 实例化）。两种模式：
 *
 * <p><b>shared（默认）</b>：一个 Box mesh + 一个 Unshaded material，N 个 Geometry
 * <b>共享同一份</b>——§8.4 身份谓词下唯一可合并的形态，用于谓词触发冒烟与
 * cap 切块/续块的 GPU 侧证据（N&gt;1024 时）。数量：{@code -Djme3.vulkan.merge.probe=N}
 * （默认 500）。</p>
 *
 * <p><b>rts 混合模式（{@code -Djme3.vulkan.merge.mode=rts}）</b>——真实场景的
 * repo 内采样面（权威源=真实 RTS 工程不存在，本 proxy 即门值链）。构成（总数固定
 * 1000，不吃 probe=N）：</p>
 * <ul>
 *   <li>4 舰型 archetype × 150 Geometry：同型共享 Mesh+Material（各型颜色不同——颜色
 *       不进 batchKey，只被谓词 6 区隔）⇒ 600 条理论可合并；</li>
 *   <li>200 unique-mesh 装饰：各自独立 Mesh、共享 A1 的 Material ⇒ 与 archetype 同
 *       pipelineKey 同 batchKey（同 sortKey 桶、稳定排序保留插入位置），但 meshGpu
 *       身份不同（谓词 5）⇒ 天然不合格；</li>
 *   <li>100 同 Mesh 不同材质：复用 archetype Mesh、每个 Material 挂一张唯一 1×1
 *       ColorMap ⇒ view 句柄不同 ⇒ materialBatchKey 不同（谓词 4）⇒ 各自孤立成 1 长桶；</li>
 *   <li>100 透明 billboard：additionalRenderState blend=Alpha（3.10 的 setTransparent 只是
 *       排序提示，不产生混合）⇒ 谓词 1 恒拒，进分母不进分子。</li>
 * </ul>
 * <p>碎片化旋钮 {@code -Djme3.vulkan.merge.fragment=K}：每 K 条同型 draw 后插入 1 条
 * 装饰打断连续块（K≤0 或未设置 = 乐观读数）。装饰池耗尽后余量整体追加。判定线挂在
 * 碎片化读数（spike 六轮评审问题 3②）：K=7 时 run 被打断为 ≤7 的段但仍 ≥minGroupSize(3)，
 * share 保持——真正的判别量是 eligibleRuns（乐观 ≈4/帧 vs 碎片化 ≈88/帧），证明计数环
 * 在断链处正确重算。</p>
 *
 * <p>运行（计数与 present regime 无关，离屏也能测）：</p>
 * <pre>{@code
 * .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanInstanceMergeProbeTest"
 *   （JAVA_TOOL_OPTIONS=-Djme3.vulkan.merge.mode=rts -Djme3.vulkan.merge.fragment=7
 *    -Djme3.vulkan.demo.frames=60 -Djme3.vulkan.debug.profiling=true -Djme3.vulkan.stats=true）
 * }</pre>
 *
 * <p>读 {@code [stats] instanceMerge: … share=…%}，并核对
 * {@code [stats] frame: n=} 帧数与 totalDraws = 1000 × n（shared 模式为 N × n）——
 * 对不上说明有几何体被视锥剔除（读数作废）。对照数：draw-scale bench 的 unique-mesh
 * 场景在同一谓词下 ≈0%（度量的是 jME 的 Mesh 所有权模型，不是本规则）。</p>
 *
 * <p><b>布局约束（五轮评审教训，勿改回）</b>：行必须沿 -Z 向相机前方铺、相机位置与
 * frustumFar 随 GEOMETRIES 适配。旧版沿 +Z 铺到相机背后，2500 几何体每帧实际只有 ≈492
 * 入队——视锥剔除了 80% 的样本，测出的「100%」只剩谓词冒烟意义，cap 续块路径根本没被
 * 走到。改布局前先跑一次 {@code probe=2500} 核对 {@code totalDraws = 2500 × 帧数}。</p>
 */
public class VulkanInstanceMergeProbeTest extends LegacyApplication {

    /**
     * 数量可配（仅 shared 模式）：-Djme3.vulkan.merge.probe=N（默认 500）。N&gt;maxInstances(1024)
     * 时专门覆盖 cap 切块续块路径——单测之外的 GPU 侧证据。
     */
    private static final int PROBE_COUNT = Integer.getInteger("jme3.vulkan.merge.probe", 500);
    /** rts = 门项采样面（固定 1000 构成）；其余值 = 默认 shared 探针。 */
    private static final boolean RTS_MODE = "rts".equals(System.getProperty("jme3.vulkan.merge.mode"));
    /** rts 碎片化旋钮：每 K 条同型插 1 条 unique-mesh 装饰；≤0 = 乐观读数。 */
    private static final int FRAGMENT_EVERY = Integer.getInteger("jme3.vulkan.merge.fragment", 0);
    private static final String MAT_DEF = "Common/MatDefs/Misc/Unshaded.j3md";

    // rts 混合模式构成常量（spike doc 定稿，勿改总数）。
    private static final int ARCHETYPES = 4;
    private static final int PER_ARCHETYPE = 150;
    private static final int DECORATIONS = 200;
    private static final int UNIQUE_MAT_DRAWS = 100;
    private static final int TRANSPARENT_BILLBOARDS = 100;

    private final Node rootNode = new Node("Root");
    private ViewPort viewPort;
    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);
    /**
     * C12 像素 A/B（§8.7「autoInstance 开与关各跑一遍」的合并专用闭合）：静态场景在
     * 第 N 帧回读主目标，打 FNV-1a 校验行。外部跑两次（autoInstance=false vs true，
     * 后者配合 verify），两条 {@code [probe-checksum]} 必须逐位相等——这才把
     * 「合并后的 GPU 像素 == 逐 draw 像素」直接钉死（parity 场景无可合并 run）。
     */
    private static final boolean CHECKSUM_MODE = Boolean.getBoolean("jme3.vulkan.merge.checksum");
    private final int checksumFrame = Integer.getInteger("jme3.vulkan.merge.checksum.frame", 40);
    private boolean checksummed;
    /** 本帧实际入队的几何体总数（= totalDraws / 帧数的期望值，rts=1000）。 */
    private int expectedDrawsPerFrame;

    @Override
    public void initialize() {
        super.initialize();
        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        viewPort = renderManager.createMainView("Main", getCamera());
        viewPort.setBackgroundColor(ColorRGBA.DarkGray);
        viewPort.attachScene(rootNode);

        if (RTS_MODE) {
            expectedDrawsPerFrame = ARCHETYPES * PER_ARCHETYPE + DECORATIONS
                    + UNIQUE_MAT_DRAWS + TRANSPARENT_BILLBOARDS;
            buildRtsScene();
            System.out.println("[probe] rts mixed scene: " + ARCHETYPES + "x" + PER_ARCHETYPE
                    + " shared-mesh archetypes + " + DECORATIONS + " unique-mesh decorations + "
                    + UNIQUE_MAT_DRAWS + " same-mesh unique-tex materials + "
                    + TRANSPARENT_BILLBOARDS + " transparent billboards = " + expectedDrawsPerFrame
                    + " geometries, fragment=" + FRAGMENT_EVERY);
        } else {
            expectedDrawsPerFrame = PROBE_COUNT;
            buildSharedScene();
            System.out.println("[probe] shared-mesh scene: " + PROBE_COUNT
                    + " geometries sharing one Mesh + one Material");
        }
    }

    /** 相机后移罩住整条纵深 + frustumFar 随数量适配（五轮教训：全部几何体必须每帧真实入队）。 */
    private void fitCamera(int geometryCount) {
        getCamera().setLocation(new com.jme3.math.Vector3f(0f, 0f, 60f + 4f * (geometryCount / 25 + 4)));
        getCamera().setFrustumFar(4f * (geometryCount / 25 + 8) + 600f);
    }

    /** 网格位置：行沿 -Z 向相机前方铺（五轮评审布局约束，勿改回 +Z）。 */
    private void place(Geometry g, int attachIndex) {
        float x = (attachIndex % 25) * 4f - 48f;
        float z = 48f - (attachIndex / 25) * 4f;
        g.setLocalTranslation(x, 0f, z);
    }

    /** 默认探针：一份 mesh + 一份 material，N 个 Geometry 共享——身份谓词下的可合并形态。 */
    private void buildSharedScene() {
        fitCamera(PROBE_COUNT);
        // Box 本身就是 Mesh（IndexedMesh），直接传给 Geometry 构造器即完成共享。
        Box box = new Box(1f, 1f, 1f);
        Material sharedMaterial = new Material(assetManager, MAT_DEF);
        sharedMaterial.setColor("Color", ColorRGBA.White); // Unshaded.j3md 的颜色参数是 Color（HAS_COLOR）
        for (int i = 0; i < PROBE_COUNT; i++) {
            Geometry g = new Geometry("SharedBox" + i, box);
            g.setMaterial(sharedMaterial);
            place(g, i);
            rootNode.attachChild(g);
        }
    }

    /** rts 混合模式门项采样面（构成与碎片化语义见类 javadoc）。 */
    private void buildRtsScene() {
        fitCamera(expectedDrawsPerFrame);
        ColorRGBA[] archColors = {ColorRGBA.Red, ColorRGBA.Green, ColorRGBA.Blue, ColorRGBA.Yellow};
        Material[] mats = new Material[ARCHETYPES];
        Box[] meshes = new Box[ARCHETYPES];
        for (int a = 0; a < ARCHETYPES; a++) {
            // 同型共享 Mesh+Material；尺寸略异 => 不同 Mesh 对象 => 不同 VkMeshGpu（谓词 5 分块）。
            meshes[a] = new Box(1f + a * 0.25f, 1f + a * 0.25f, 1f + a * 0.25f);
            mats[a] = new Material(assetManager, MAT_DEF);
            mats[a].setColor("Color", archColors[a]);
        }

        int attachIdx = 0;
        int decoUsed = 0;
        for (int a = 0; a < ARCHETYPES; a++) {
            int placed = 0;
            while (placed < PER_ARCHETYPE) {
                int take = FRAGMENT_EVERY > 0
                        ? Math.min(FRAGMENT_EVERY, PER_ARCHETYPE - placed)
                        : PER_ARCHETYPE - placed;
                for (int k = 0; k < take; k++, placed++) {
                    Geometry g = new Geometry("Arch" + a + "_" + placed, meshes[a]);
                    g.setMaterial(mats[a]);
                    place(g, attachIdx++);
                    rootNode.attachChild(g);
                }
                // 碎片化：每 K 条同型后插 1 条 unique-mesh 装饰（同 sortKey 桶，稳定排序保留
                // 插入位置 => meshGpu 身份差异在排序后的执行序上真实断链）。
                if (FRAGMENT_EVERY > 0 && placed < PER_ARCHETYPE && decoUsed < DECORATIONS) {
                    attachDecoration(attachIdx++, decoUsed++);
                }
            }
        }
        // 装饰池余量：整体追加在 archetype 块之后（同桶但互不相同的 meshGpu => 1 长 run，恒不合格）。
        for (; decoUsed < DECORATIONS; decoUsed++) {
            attachDecoration(attachIdx++, decoUsed);
        }

        // 同 Mesh 不同材质（谓词 4 采样面）：复用 archetype 网格，每材质挂唯一 1x1 ColorMap
        // => VkTexture.view 不同 => materialBatchKey 不同 => 各自孤立。
        for (int i = 0; i < UNIQUE_MAT_DRAWS; i++) {
            Material m = new Material(assetManager, MAT_DEF);
            m.setColor("Color", archColors[i % ARCHETYPES]);
            m.setTexture("ColorMap", uniqueTinyTexture(i));
            Geometry g = new Geometry("MatVar" + i, meshes[i % ARCHETYPES]);
            g.setMaterial(m);
            place(g, attachIdx++);
            rootNode.attachChild(g);
        }

        // 透明 billboard（谓词 1 恒拒，只进分母）。注意 jME 3.10 的 Material.setTransparent 是
        // 纯排序提示（只置 transparent 字段，不改 blendMode，javap 核实）——真正让管线键
        // 带非 Off blend 的是 additionalRenderState.setBlendMode。
        Material transparent = new Material(assetManager, MAT_DEF);
        transparent.setColor("Color", new ColorRGBA(0.4f, 0.6f, 1f, 0.5f));
        transparent.getAdditionalRenderState().setBlendMode(
                com.jme3.material.RenderState.BlendMode.Alpha); // => pipelineKey.blendMode=Alpha => 透明列表
        Box board = new Box(0.8f, 0.8f, 0.05f);
        for (int i = 0; i < TRANSPARENT_BILLBOARDS; i++) {
            Geometry g = new Geometry("Billboard" + i, board);
            g.setMaterial(transparent);
            place(g, attachIdx++);
            rootNode.attachChild(g);
        }

        if (attachIdx != expectedDrawsPerFrame) {
            throw new IllegalStateException("composition drift: attached " + attachIdx
                    + " expected " + expectedDrawsPerFrame);
        }
    }

    /** unique-mesh 装饰：独立 Box 对象 + 共享材质（同 sortKey 桶，仅 meshGpu 身份不同）。 */
    private void attachDecoration(int attachIdx, int decoIdx) {
        // 尺寸逐条不同 => 顶点数据不同 => 必为不同 Mesh 对象（也防布局折叠成同一 meshGpu）。
        Box deco = new Box(0.4f + (decoIdx % 7) * 0.1f, 0.4f, 0.4f);
        Geometry g = new Geometry("Deco" + decoIdx, deco);
        g.setMaterial(decorationMaterial());
        place(g, attachIdx);
        rootNode.attachChild(g);
    }

    private Material decorationMaterial;

    private Material decorationMaterial() {
        if (decorationMaterial == null) {
            // 与 A1 相同的 define 集合（仅 HAS_COLOR）=> 同一 Shader/variant => 同 batchKey。
            decorationMaterial = new Material(assetManager, MAT_DEF);
            decorationMaterial.setColor("Color", ColorRGBA.Red);
        }
        return decorationMaterial;
    }

    /** 每索引一张唯一的 1x1 RGBA8 纹理（像素随索引变化，杜绝任何内容去重折叠）。 */
    private Texture2D uniqueTinyTexture(int i) {
        ByteBuffer buf = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        buf.put((byte) (i & 0xFF)).put((byte) ((i >> 8) & 0xFF)).put((byte) 0xFF).put((byte) 0xFF);
        buf.rewind();
        Image img = new Image(Image.Format.RGBA8, 1, 1, buf);
        Texture2D tex = new Texture2D(img);
        tex.setName("probe-uniq-tex-" + i);
        return tex;
    }

    @Override
    public void update() {
        super.update();
        float tpf = timer.getTimePerFrame();
        rootNode.updateGeometricState();
        renderManager.render(timer.getTimePerFrame(), true);
        if (CHECKSUM_MODE && !checksummed && frames == checksumFrame) {
            checksummed = true;
            captureChecksum();
        }
        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }

    /** 静态场景第 checksumFrame 帧回读主目标（同 VulkanParityTest 的时序约定）。 */
    private void captureChecksum() {
        int width = getContext().getSettings().getWidth();
        int height = getContext().getSettings().getHeight();
        java.nio.ByteBuffer pixels = java.nio.ByteBuffer.allocateDirect(width * height * 4);
        renderManager.getRenderer().readFrameBufferWithFormat(null, pixels,
                com.jme3.texture.Image.Format.RGBA8);
        pixels.rewind();
        int[] argb = com.jme3.renderer.vulkan.ParityDiff.argbFromRgba8(pixels, width, height);
        long checksum = 1469598103934665603L; // FNV-1a 64，与 parity harness 同参数
        for (int p : argb) {
            checksum ^= (p & 0xFF); checksum *= 1099511628211L;
            checksum ^= (p >>> 8) & 0xFF; checksum *= 1099511628211L;
            checksum ^= (p >>> 16) & 0xFF; checksum *= 1099511628211L;
            checksum ^= (p >>> 24) & 0xFF; checksum *= 1099511628211L;
        }
        System.out.println(String.format(java.util.Locale.ROOT,
                "[probe-checksum] %016x pixels=%d frame=%d autoInstance=%s",
                checksum, width * height, frames,
                com.jme3.renderer.vulkan.VulkanRuntimeOptions.isAutoInstanceEnabled()));
    }

    public static void main(String[] args) {
        JmeSystem.setSystemDelegate(new VulkanSystemDelegate());
        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan instance-merge probe (Q4a)");
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));
        VulkanInstanceMergeProbeTest app = new VulkanInstanceMergeProbeTest();
        app.setSettings(s);
        app.start();
    }
}

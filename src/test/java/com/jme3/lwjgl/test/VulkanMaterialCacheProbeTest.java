package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;

import java.nio.ByteBuffer;

/**
 * C7b 回归探针（main() 入口，常驻 {@code gpuSmoke}）：<b>任何材质缓存键回退都会使本测试 exit 1。</b>
 *
 * <p><b>历史背景</b>（C4b / phase1 §7 坐实的 bug，2026-11-29 已修复）：{@code DrawCmdBuilder.MaterialEntry}
 * 曾以 {@code (Shader 身份, tex0, light, extra)} 为键——其中 tex0/light/extra 只是纹理单元
 * 0/1/2——但缓存的 {@code samplerSlots[]/samplerTextures[]} 覆盖 binding plan 的
 * <b>全部</b> sampler（可到 16 个单元），且只在材质首次绘制时解析一次。
 * jME 3.10 的 {@code TechniqueDef} 持有 {@code HashMap<DefineList, Shader>}：
 * 同 technique 同 defines 的两个 Material 共享同一 Shader 实例。于是构造：</p>
 *
 * <pre>
 * 盒 A（左）：Lighting.j3md，unit0/1/2 = 共享纹理实例，unit3(LightMap) = <b>纯红</b>
 * 盒 B（右）：Lighting.j3md，unit0/1/2 = 同一批共享实例，unit3(LightMap) = <b>纯绿</b>
 * </pre>
 *
 * <p>LightMap 与 diffuse 相乘 ⇒ 正确结果：左红右绿。若两侧同色（后画的那侧被前一侧的
 * 缓存 sampler 覆盖）⇒ <b>串材质坐实</b>。</p>
 *
 * <p>第二阶段（同材质换单元）：把盒 A 的 LightMap 从绿换成蓝（units 0/1/2 不变、defines
 * 不变 ⇒ Shader 身份与缓存键全部不变）。若 A 区域颜色不随之改变 ⇒
 * <b>材质存活期内的纹理替换被缓存吞掉</b>——即使跨材质不串，这条 staleness 也是真 bug。</p>
 *
 * <p>运行：</p>
 * <pre>{@code
 * .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanMaterialCacheProbeTest" `
 *   "-Djme3.vulkan.demo.frames=70"
 * }</pre>
 *
 * <p>退出码：0 = 两项均证伪（探针场景不触发）；1 = 任一项坐实（打印 {@code [probe] CONFIRMED}）。</p>
 */
public class VulkanMaterialCacheProbeTest extends LegacyApplication {

    private static final int WIDTH = 960;
    private static final int HEIGHT = 540;
    private static final int CAPTURE1 = 30;
    private static final int CAPTURE2 = 55;

    private final Node scene = new Node("Scene");
    private Camera camera;
    private Material matA;
    private Material matB;
    private ByteBuffer pixels;
    private boolean stage2Done;
    private int frames;
    private int exitCode;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(VulkanContext.class);
        settings.setWidth(WIDTH);
        settings.setHeight(HEIGHT);
        settings.setVSync(false);
        settings.setTitle("Vulkan material cache probe (C4b)");
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanMaterialCacheProbeTest app = new VulkanMaterialCacheProbeTest();
        app.setSettings(settings);
        app.start();
    }

    private static Texture2D solid(ColorRGBA c) {
        ByteBuffer data = com.jme3.util.BufferUtils.createByteBuffer(4);
        data.put((byte) (int) (c.getRed() * 255));
        data.put((byte) (int) (c.getGreen() * 255));
        data.put((byte) (int) (c.getBlue() * 255));
        data.put((byte) 255);
        data.flip();
        Texture2D t = new Texture2D(new Image(Image.Format.RGBA8, 1, 1, data, null,
                com.jme3.texture.image.ColorSpace.Linear));
        t.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        t.setMagFilter(Texture.MagFilter.Nearest);
        t.setWrap(Texture.WrapMode.EdgeClamp);
        return t;
    }

    @Override
    public void initialize() {
        super.initialize();
        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        camera = getCamera();
        camera.setLocation(new Vector3f(0f, 0f, 10f));
        camera.setFrustumPerspective(45f, (float) WIDTH / HEIGHT, 0.1f, 100f);
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);

        ViewPort view = renderManager.createMainView("Main", camera);
        view.setClearFlags(true, true, true);
        view.setBackgroundColor(ColorRGBA.Black);
        view.attachScene(scene);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-0.3f, -0.5f, -1f).normalizeLocal());
        sun.setColor(ColorRGBA.White);
        scene.addLight(sun);
        AmbientLight amb = new AmbientLight();
        amb.setColor(ColorRGBA.White.mult(0.65f));
        scene.addLight(amb);

        // ---- 两个共享 Shader（同 j3md 同 defines）的材质 ----
        // 插入顺序决定单元号：DiffuseMap=0, NormalMap=1, SpecularMap=2, LightMap=3。
        // unit 0/1/2 用同一批纹理实例（保证 key 的 tex0/light/extra 相等），
        // unit 3 用不同纯色 LightMap（key 不含它 —— 待证的漏洞维度）。
        Texture sharedDiffuse = solid(ColorRGBA.White);   // unit 0
        Texture sharedNormal = DemoTextures.flatNormal();  // unit 1
        Texture sharedSpec = solid(ColorRGBA.White);       // unit 2

        matA = makeLighting(sharedDiffuse, sharedNormal, sharedSpec, solid(ColorRGBA.Red));   // LightMap 红
        matB = makeLighting(sharedDiffuse, sharedNormal, sharedSpec, solid(ColorRGBA.Green));  // LightMap 绿

        Geometry a = new Geometry("A", new Box(1.4f, 1.4f, 1.4f));
        a.setMaterial(matA);
        a.setLocalTranslation(-3f, 0f, 0f);
        scene.attachChild(a);

        Geometry b = new Geometry("B", new Box(1.4f, 1.4f, 1.4f));
        b.setMaterial(matB);
        b.setLocalTranslation(3f, 0f, 0f);
        scene.attachChild(b);

        pixels = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4);
        System.out.println("[probe] scene: A(LightMap=red) @x-3, B(LightMap=green) @x+3"
                + "; shared units 0/1/2 = same texture instances");
    }

    private Material makeLighting(Texture diffuse, Texture normal, Texture spec, Texture lightMap) {
        Material m = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        // 插入顺序 = 单元号 0,1,2,3
        m.setTexture("DiffuseMap", diffuse);
        m.setTexture("NormalMap", normal);
        m.setTexture("SpecularMap", spec);
        m.setTexture("LightMap", lightMap);
        return m;
    }

    @Override
    public void update() {
        super.update();
        float tpf = timer.getTimePerFrame();
        scene.updateGeometricState();
        renderManager.render(tpf, true);
        frames++;

        if (frames == CAPTURE1) {
            int[] pa = sampleScreenOf(new Vector3f(-3f, 0f, 0f));
            int[] pb = sampleScreenOf(new Vector3f(3f, 0f, 0f));
            System.out.println("[probe] stage1 A=" + rgbString(pa) + " B=" + rgbString(pb));
            boolean aRed = pa[0] > pa[1] + 30 && pa[0] > pa[2] + 30;
            boolean bGreen = pb[1] > pb[0] + 30 && pb[1] > pb[2] + 30;
            if (aRed && bGreen) {
                System.out.println("[probe] stage1: correct (no cross-material aliasing in this scene)");
            } else {
                exitCode = 1;
                System.out.println("[probe] CONFIRMED cross-material staleness: expected A=red B=green, got"
                        + " A=" + rgbString(pa) + " B=" + rgbString(pb)
                        + " —— MaterialEntry 键 (shader,tex0,light,extra) 漏掉了 unit>=3 的纹理维度");
            }
        }

        if (frames == CAPTURE1 + 5 && !stage2Done) {
            stage2Done = true;
            // 同材质、同 defines、同 units 0..2，只换 unit 3 的纹理对象（红→蓝）。
            // jME 替换同名 param 时保留单元号；defines 不变 ⇒ Shader 对象不变。
            matA.setTexture("LightMap", solid(ColorRGBA.Blue));
            System.out.println("[probe] swapped A.LightMap red->blue (unit 3, shader identity preserved)");
        }

        if (frames == CAPTURE2) {
            int[] pa = sampleScreenOf(new Vector3f(-3f, 0f, 0f));
            System.out.println("[probe] stage2 A=" + rgbString(pa));
            boolean blue = pa[2] > pa[0] + 30 && pa[2] > pa[1] + 30;
            boolean stillRed = pa[0] > pa[1] + 30 && pa[0] > pa[2] + 30;
            if (blue) {
                System.out.println("[probe] stage2: correct (unit-3 swap reached the GPU)");
            } else {
                exitCode = 1;
                System.out.println("[probe] CONFIRMED in-material staleness: A stays " + rgbString(pa)
                        + (stillRed ? " (old red LightMap)" : "")
                        + " —— samplerTextures 缓存无纹理变更失效路径（deleteShader 之外）");
            }
            System.out.println("[probe] done exitCode=" + exitCode);
            assertNoDropsBeforeExit();
            System.exit(exitCode);
        }

        int limit = Integer.getInteger("jme3.vulkan.demo.frames", 0);
        if (limit > 0 && frames > limit) {
            assertNoDropsBeforeExit();
            System.exit(exitCode);
        }
    }

    /**
     * C7：本探针用 {@code System.exit} 早退，会跳过 jME shutdown 时的 [stats] 打印——
     * 于是 gpuSmoke 的 dropped/cachePressure 闸对它失明。这里在 exit 前自己断言四个
     * dropped 计数与两个 cachePressure 计数全零（非零 ⇒ exitCode=1），并原样打印
     * {@code stats.summary()}，让日志里出现真实的 {@code [stats] dropped:} 行供闸匹配。
     *
     * <p>覆盖边界：早退 demo 的 releaseFailures 只统计到 exit 为止——设备销毁期的延迟释放
     * 失败发生在那之后，本自检与 runner 锚定闸都看不见（如需完整覆盖须走正常 stop()）。</p>
     */
    private void assertNoDropsBeforeExit() {
        try {
            java.lang.reflect.Field f = renderManager.getClass().getDeclaredField("renderer");
            f.setAccessible(true);
            Renderer r = (Renderer) f.get(renderManager);
            if (!(r instanceof com.jme3.renderer.vulkan.VKRenderer)) {
                // 不静默返回：否则 runner 只会报笼统的「逃闸」，真因（取不到 VKRenderer）被掩盖。
                System.err.println("[probe] FAIL: renderer is not a VKRenderer ("
                        + (r == null ? "null" : r.getClass().getName()) + "), cannot self-check drop counters");
                exitCode = 1;
                return;
            }
            com.jme3.renderer.vulkan.runtime.VulkanRuntimeStats s =
                    ((com.jme3.renderer.vulkan.VKRenderer) r).getRuntime().getStats();
            if (s == null) {
                System.err.println("[probe] FAIL: runtime stats unavailable, cannot self-check drop counters");
                exitCode = 1;
                return;
            }
            System.out.print(s.summary());
            long dropped = s.drawsDroppedUboOverflow
                    + com.jme3.renderer.vulkan.render.DrawQueue.drawsDropped()
                    + com.jme3.renderer.vulkan.render.DrawQueue.copiesDropped()
                    + com.jme3.renderer.vulkan.resource.manager.VulkanDeferredReleaseQueue.failureCount();
            long pressure = s.materialEntryOverflow + s.samplerBindingOverflow;
            if (dropped != 0 || pressure != 0) {
                exitCode = 1;
                System.out.println("[probe] FAIL: non-zero dropped/cachePressure counters"
                        + " (dropped=" + dropped + ", cachePressure=" + pressure + ")");
            }
        } catch (Throwable t) {
            exitCode = 1;
            System.err.println("[probe] drop-counter self-check failed: " + t);
        }
    }

    /** 用 VP 矩阵把世界坐标投影到屏幕（jME 3.10 core 没有 Camera.project）。 */
    private int[] sampleScreenOf(Vector3f world) {
        com.jme3.math.Vector4f clip = camera.getViewProjectionMatrix().mult(
                new com.jme3.math.Vector4f(world.x, world.y, world.z, 1f));
        float w = clip.w != 0f ? clip.w : 1f;
        float ndcX = clip.x / w;
        float ndcY = clip.y / w;
        int x = Math.max(0, Math.min(WIDTH - 1, Math.round((ndcX * 0.5f + 0.5f) * WIDTH)));
        // y 用"自底向上"的屏幕系；回读数组的垂直方向未知，下面两侧各采一次。
        int yFromBottom = Math.max(0, Math.min(HEIGHT - 1, Math.round((ndcY * 0.5f + 0.5f) * HEIGHT)));
        // 回读数组的垂直方向未知（row0 可能顶/底）：两侧各采一次，取非背景的那个。
        int[] first = readPixel(x, yFromBottom);
        int[] second = readPixel(x, HEIGHT - 1 - yFromBottom);
        return isBackground(first) ? second : first;
    }

    private boolean isBackground(int[] rgb) {
        return rgb[0] < 12 && rgb[1] < 12 && rgb[2] < 12;
    }

    private int[] readPixel(int x, int y) {
        Renderer renderer = renderManager.getRenderer();
        pixels.clear();
        renderer.readFrameBufferWithFormat(null, pixels, Image.Format.RGBA8);
        pixels.rewind();
        int i = (y * WIDTH + x) * 4;
        return new int[]{pixels.get(i) & 0xFF, pixels.get(i + 1) & 0xFF, pixels.get(i + 2) & 0xFF};
    }

    private static String rgbString(int[] rgb) {
        return "(" + rgb[0] + "," + rgb[1] + "," + rgb[2] + ")";
    }
}

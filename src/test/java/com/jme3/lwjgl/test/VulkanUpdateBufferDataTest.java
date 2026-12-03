package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.input.FlyByCamera;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeSystem;
import com.jme3.renderer.vulkan.VulkanSystemDelegate;
import com.jme3.renderer.vulkan.resource.manager.VulkanMeshManager;

import java.lang.reflect.Field;
import java.nio.FloatBuffer;

public class VulkanUpdateBufferDataTest extends LegacyApplication {

    private static final String MAT_DEF = "Common/MatDefs/Misc/Unshaded.j3md";

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    private final Node rootNode = new Node("Root");
    private ViewPort viewPort;
    private Camera cam;
    private FlyByCamera flyCam;

    private Geometry geom;
    private Mesh mesh;
    private VertexBuffer posVb;
    private float[] basePos;

    private Renderer lowLevelRenderer;

    private float elapsed = 0f;
    private float deformAccum = 0f;
    private int updateCalls = 0;

    /** C6 证据链：同帧双换（Position + Index 同时换成新 VertexBuffer 对象）的次数。 */
    private int swapFrames = 0;
    private int frameCounter = 0;
    private int[] baseIndex;
    private VertexBuffer.Format indexFormatBefore;
    private boolean printedAfterFormat = false;

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");
        assetManager.registerLoader(BinaryImporter.class, "j3o");

        cam = getCamera();
        viewPort = renderManager.createMainView("Main", cam);
        viewPort.setBackgroundColor(ColorRGBA.DarkGray);
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 10f));
        cam.setFrustumFar(1000f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(20f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        mesh = new Box(2f, 2f, 2f);
        geom = new Geometry("Box", mesh);
        geom.setMaterial(new Material(assetManager, MAT_DEF));
        rootNode.attachChild(geom);

        posVb = mesh.getBuffer(VertexBuffer.Type.Position);
        basePos = snapshotPositions(posVb);
        baseIndex = snapshotIndices(mesh);
        com.jme3.scene.mesh.IndexBuffer ib0 = mesh.getIndexBuffer();
        indexFormatBefore = (ib0 != null) ? ib0.getFormat() : null;

        lowLevelRenderer = extractRenderer();
        // 计数基线：复位全部 mesh 诊断计数（C7 起含 FULL_REBUILD/EVICTED），
        // 退出断言因此是「本 demo 增量」而非进程绝对值——将来挂上 HUD/其它网格也不会误触发。
        VulkanMeshManager.resetMeshCounters();
        System.out.println("[Test] renderer=" + (lowLevelRenderer != null ? lowLevelRenderer.getClass().getName() : "null")
                + " indexFormatBefore=" + indexFormatBefore);
        System.out.println("[Test] init done");
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        elapsed += tpf;
        deformAccum += tpf;

        geom.rotate(0f, tpf * 0.6f, 0f);

        // 低频触发 updateBufferData，避免每帧重建导致过�?
        frameCounter++;
        if (lowLevelRenderer != null && frameCounter % 8 == 0) {
            // C6 证据链：同帧双换——Position 与 Index 同时换成新的 VertexBuffer 对象。
            // refresh 必须走 REUPLOAD_VBOS + 同帧 IBO 兜底（indexUploadCount++），
            // 而不是悄悄降级为整网格重建（meshFullRebuildCount 会 ++）。
            // 闸的机理：新 VB 不在 vbToMeshes 反向索引里（reupload 尾部才登记），所以
            // refresh 第 1 步对它们只清标记、不可能上传；INDEX_UPLOADS 只剩 refreshIndex
            // 一个来源 ⇒ indexUploadCount==swapFrames 唯一证明兜底路径被执行。
            doDoubleSwap();
        } else if (lowLevelRenderer != null && deformAccum >= 0.25f) {
            deformAccum = 0f;
            applyWaveDeform(elapsed);
            lowLevelRenderer.updateBufferData(posVb);
            updateCalls++;
            System.out.println("[Test] updateBufferData call #" + updateCalls);
        }

        if (context != null) {
            context.setTitle("Vulkan updateBufferData Test | calls=" + updateCalls);
        }

        rootNode.updateLogicalState(tpf);
        rootNode.updateGeometricState();

        if (context != null && context.isRenderable()) {
            renderManager.render(tpf, true);
        }

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            // C6 证据链断言：每次同帧双换都必须原地重建 IBO（兜底生效），
            // 且全程不得降级为整网格重建。两个计数都是 public static，直接可读。
            long idxUploads = VulkanMeshManager.indexUploadCount();
            long fullRebuilds = VulkanMeshManager.meshFullRebuildCount();
            System.out.println("[Test] double-swap frames=" + swapFrames
                    + " indexUploadCount=" + idxUploads
                    + " meshFullRebuildCount=" + fullRebuilds);
            if (swapFrames > 0 && (idxUploads < swapFrames || fullRebuilds != 0)) {
                System.err.println("[Test] FAIL: same-frame double-swap must rebuild the IBO in place"
                        + " (indexUploadCount>=" + swapFrames + ", meshFullRebuildCount==0)");
                System.exit(1);
            }
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }

    /**
     * 同帧双换：Position 与 Index 同时换成新的 VertexBuffer 对象。
     * Position 布局不变（vec3 float）；索引经 {@code setBuffer(Type, int, int[])} 强制
     * UnsignedInt，而 Box 原始索引是 UnsignedShort——所以本用例<b>同时覆盖索引类型切换</b>
     * （refreshIndex 会把 vkIndexType 从 UINT16 切到 UINT32），比单纯换数据更强。
     */
    private void doDoubleSwap() {
        int vCount = basePos.length / 3;
        float[] newPos = new float[basePos.length];
        for (int i = 0; i < vCount; i++) {
            float x = basePos[i * 3];
            float y = basePos[i * 3 + 1];
            float z = basePos[i * 3 + 2];
            float dz = FastMath.sin(elapsed * 2.0f + x * 1.3f + y * 0.5f) * 0.2f;
            newPos[i * 3] = x;
            newPos[i * 3 + 1] = y;
            newPos[i * 3 + 2] = z + dz;
        }
        mesh.clearBuffer(VertexBuffer.Type.Position);
        mesh.setBuffer(VertexBuffer.Type.Position, 3, newPos);

        mesh.clearBuffer(VertexBuffer.Type.Index);
        mesh.setBuffer(VertexBuffer.Type.Index, 3, baseIndex.clone());

        if (!printedAfterFormat) {
            printedAfterFormat = true;
            com.jme3.scene.mesh.IndexBuffer ib1 = mesh.getIndexBuffer();
            System.out.println("[Test] indexFormat after=" + (ib1 != null ? ib1.getFormat() : null));
        }

        // 后续的原地变形必须瞄准新对象，否则 updateData 打在已脱离的旧缓冲上。
        posVb = mesh.getBuffer(VertexBuffer.Type.Position);
        swapFrames++;
    }

    private static int[] snapshotIndices(Mesh mesh) {
        com.jme3.scene.mesh.IndexBuffer ib = mesh.getIndexBuffer();
        if (ib == null || ib.getBuffer() == null) {
            return new int[0];
        }
        java.nio.Buffer b = ib.getBuffer();
        int n = ib.size();
        int[] out = new int[n];
        if (b instanceof java.nio.ShortBuffer) {
            java.nio.ShortBuffer sb = ((java.nio.ShortBuffer) b).duplicate();
            sb.rewind();
            for (int i = 0; i < n; i++) {
                out[i] = sb.get() & 0xffff;
            }
        } else if (b instanceof java.nio.IntBuffer) {
            java.nio.IntBuffer ibuf = ((java.nio.IntBuffer) b).duplicate();
            ibuf.rewind();
            for (int i = 0; i < n; i++) {
                out[i] = ibuf.get();
            }
        }
        return out;
    }

    private void applyWaveDeform(float time) {
        FloatBuffer fb = (FloatBuffer) posVb.getData();
        fb.rewind();

        int vCount = basePos.length / 3;
        float amp = 0.2f;
        float freq = 1.3f;

        for (int i = 0; i < vCount; i++) {
            float x = basePos[i * 3];
            float y = basePos[i * 3 + 1];
            float z = basePos[i * 3 + 2];

            float dz = FastMath.sin(time * 2.0f + x * freq + y * 0.5f) * amp;
            fb.put(x).put(y).put(z + dz);
        }

        fb.flip();
        posVb.updateData(fb);
        mesh.updateBound();
    }

    private static float[] snapshotPositions(VertexBuffer positionVb) {
        FloatBuffer fb = (FloatBuffer) positionVb.getData();
        FloatBuffer dup = fb.duplicate();
        dup.rewind();
        float[] arr = new float[dup.remaining()];
        dup.get(arr);
        return arr;
    }

    private Renderer extractRenderer() {
        try {
            Field f = renderManager.getClass().getDeclaredField("renderer");
            f.setAccessible(true);
            return (Renderer) f.get(renderManager);
        } catch (Throwable t) {
            System.err.println("[Test] extractRenderer failed: " + t.getMessage());
            return null;
        }
    }

    public static void main(String[] args) {
        JmeSystem.setSystemDelegate(new VulkanSystemDelegate());

        AppSettings s = new AppSettings(true);
        s.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        s.setWidth(1280);
        s.setHeight(720);
        s.setTitle("Vulkan updateBufferData Test");
        s.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanUpdateBufferDataTest app = new VulkanUpdateBufferDataTest();
        app.setSettings(s);
        app.start();
    }
}

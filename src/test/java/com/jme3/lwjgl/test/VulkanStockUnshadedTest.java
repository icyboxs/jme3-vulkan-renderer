package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.input.FlyByCamera;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;

/**
 * 使用 <b>标准</b> {@code Common/MatDefs/Misc/Unshaded.j3md} 的演示（不依赖任何 {@code VK*} 材质）。
 *
 * <p>覆盖：ColorMap、LightMap（多纹理单元）、Color、VertexColor、AlphaDiscard、透明混合。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanStockUnshadedTest"}</p>
 * <p>如需自动退出（冒烟用）：追加 {@code -Djme3.vulkan.demo.frames=120}。</p>
 */
public class VulkanStockUnshadedTest extends LegacyApplication {

    private static final String MAT_DEF = "Common/MatDefs/Misc/Unshaded.j3md";

    private final Node rootNode = new Node("Root");
    private ViewPort viewPort;
    private FlyByCamera flyCam;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        viewPort = renderManager.createMainView("Main", cam);
        viewPort.setBackgroundColor(ColorRGBA.DarkGray);
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 12f));
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        Texture2D checker = DemoTextures.checker();
        // 该纹理只有第 0 级数据：验证后端会用 vkCmdBlitImage 生成完整 mip 链。
        checker.setMinFilter(Texture.MinFilter.Trilinear);

        // 1) ColorMap + Color
        Material colorMap = new Material(assetManager, MAT_DEF);
        colorMap.setTexture("ColorMap", checker);
        colorMap.setColor("Color", ColorRGBA.White);
        add(new Quad(2f, 2f), colorMap, -3.6f, 1.4f, false);

        // 2) ColorMap + LightMap：验证两个独立纹理单元都能正确绑定
        Material multiTexture = new Material(assetManager, MAT_DEF);
        multiTexture.setTexture("ColorMap", checker);
        multiTexture.setTexture("LightMap", DemoTextures.white());
        add(new Quad(2f, 2f), multiTexture, -1.2f, 1.4f, false);

        // 3) VertexColor：给 Quad 增加颜色缓冲
        Mesh vertexColored = new Quad(2f, 2f);
        vertexColored.setBuffer(VertexBuffer.Type.Color, 4, new float[] {
                1f, 0f, 0f, 1f,
                0f, 1f, 0f, 1f,
                0f, 0f, 1f, 1f,
                1f, 1f, 0f, 1f
        });
        Material vertexColor = new Material(assetManager, MAT_DEF);
        vertexColor.setBoolean("VertexColor", true);
        add(vertexColored, vertexColor, 1.2f, 1.4f, false);

        // 4) AlphaDiscard
        Material alphaDiscard = new Material(assetManager, MAT_DEF);
        alphaDiscard.setTexture("ColorMap", checker);
        alphaDiscard.setFloat("AlphaDiscardThreshold", 0.5f);
        add(new Quad(2f, 2f), alphaDiscard, 3.6f, 1.4f, false);

        // 5) 透明混合（RenderState.Alpha）
        Material transparent = new Material(assetManager, MAT_DEF);
        transparent.setTexture("ColorMap", checker);
        transparent.setColor("Color", new ColorRGBA(1f, 1f, 1f, 0.45f));
        transparent.getAdditionalRenderState().setBlendMode(RenderState.BlendMode.Alpha);
        transparent.getAdditionalRenderState().setDepthWrite(false);
        add(new Quad(3f, 3f), transparent, 0f, -1.8f, true);

        System.out.println("[App] stock Unshaded materials ready, children=" + rootNode.getQuantity());
    }

    private void add(Mesh mesh, Material material, float x, float y, boolean transparent) {
        Geometry geometry = new Geometry("StockUnshaded", mesh);
        geometry.setMaterial(material);
        geometry.setLocalTranslation(x, y, 0f);
        if (transparent) {
            geometry.setQueueBucket(RenderQueue.Bucket.Transparent);
        }
        rootNode.attachChild(geometry);
    }

    @Override
    public void update() {
        super.update();
        // LegacyApplication 不会自动渲染：必须显式驱动 RenderManager，
        // 否则 Vulkan 运行时只是清屏 + present（空帧）。
        rootNode.updateGeometricState();
        renderManager.render(timer.getTimePerFrame(), true);
        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            stop();
        }
    }

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setTitle("Vulkan Stock Unshaded Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanStockUnshadedTest app = new VulkanStockUnshadedTest();
        app.setSettings(settings);
        app.start();
    }
}

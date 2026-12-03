package com.jme3.lwjgl.test;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.input.FlyByCamera;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.system.AppSettings;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 应用级 UBO 演示（阶段 4）：{@code Renderer.setUniformBufferObject} /
 * {@code updateUniformBufferObjectData}。
 *
 * <p>自定义原生 Vulkan 材质在 {@code set=0, binding=1} 声明独立 UBO 块，
 * 由 jME {@link BufferObject} 提供数据；每帧通过
 * {@code updateUniformBufferObjectData} 修改 tint 颜色。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanUboTest"}</p>
 */
public class VulkanUboTest extends LegacyApplication {

    private static final String MAT_DEF = "TestJ3md/UboBuffer.j3md";

    private final Node rootNode = new Node("Root");
    private ViewPort viewPort;
    private FlyByCamera flyCam;
    private BufferObject tintBuffer;
    private float time;

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    @Override
    public void initialize() {
        super.initialize();

        assetManager.registerLocator("/", ClasspathLocator.class);
        assetManager.registerLoader(J3MLoader.class, "j3md", "j3m");

        Camera cam = getCamera();
        viewPort = renderManager.createMainView("Main", cam);
        viewPort.setClearFlags(true, true, true);
        viewPort.setBackgroundColor(ColorRGBA.DarkGray);
        viewPort.attachScene(rootNode);

        cam.setLocation(new Vector3f(0f, 0f, 8f));
        cam.setFrustumFar(200f);

        flyCam = new FlyByCamera(cam);
        flyCam.setMoveSpeed(10f);
        flyCam.setDragToRotate(true);
        flyCam.registerWithInput(inputManager);

        Material material = new Material(assetManager, MAT_DEF);
        material.setTexture("Map", DemoTextures.checker());

        Geometry quad = new Geometry("UboQuad", new Quad(5f, 5f));
        quad.setMaterial(material);
        quad.setLocalTranslation(-2.5f, -2.5f, 0f);
        rootNode.attachChild(quad);

        // 应用级 UBO：vec4 m_Tint，位于 set=0/binding=1。
        tintBuffer = new BufferObject();
        tintBuffer.initializeEmpty(16);
        tintBuffer.setBinding(1);
        writeTint(1f, 1f, 1f);

        renderer.setUniformBufferObject(1, tintBuffer);
        renderer.updateUniformBufferObjectData(tintBuffer);

        System.out.println("[App] app UBO demo ready, binding=" + tintBuffer.getBinding());
    }

    private void writeTint(float r, float g, float b) {
        ByteBuffer data = tintBuffer.getData();
        data.order(ByteOrder.nativeOrder());
        data.clear();
        data.asFloatBuffer().put(new float[]{r, g, b, 1f});
        data.position(0);
        tintBuffer.setUpdateNeeded();
    }

    @Override
    public void update() {
        super.update();

        float tpf = timer.getTimePerFrame();
        time += tpf;
        float phase = (float) (0.5 + 0.5 * Math.sin(time * 1.5f));
        writeTint(1f, 0.2f + 0.8f * phase, 0.2f);
        renderer.updateUniformBufferObjectData(tintBuffer);

        if (autoExitFrames > 0 && ++frames > autoExitFrames) {
            stop();
        }
        rootNode.updateGeometricState();
        renderManager.render(timer.getTimePerFrame(), true);
    }

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setTitle("Vulkan UBO BufferObject Test");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanUboTest app = new VulkanUboTest();
        app.setSettings(settings);
        app.start();
    }
}

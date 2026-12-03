package com.jme3.lwjgl.test;

import com.jme3.app.SimpleApplication;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;

/**
 * 标准 jME 应用冒烟：继承 {@link SimpleApplication}，<b>不写任何渲染代码</b>，
 * 由引擎自己在 {@code update()} 里完成场景图更新与 {@code renderManager.render()}。
 *
 * <p>与其它 demo 的区别（也是本用例存在的意义）：其余 32 个 demo 都继承
 * {@code LegacyApplication} 并手动驱动渲染，无法证明"普通 jME 应用能否直接用这个后端启动"。
 * 这里同时覆盖了默认的 {@code FlyCamAppState} 与 {@code StatsAppState}
 * （后者包含 BitmapText/字体纹理，属于 GUI 材质路径）。</p>
 *
 * <p>运行：{@code .\gradlew runVulkan "-Pexample=com.jme3.lwjgl.test.VulkanHelloTest"}</p>
 *
 * <p>追加 {@code -Djme3.vulkan.demo.frames=N} 自动退出；
 * 追加 {@code -Djme3.vulkan.demo.validation=true} 开启校验层。</p>
 */
public class VulkanHelloTest extends SimpleApplication {

    private int frames;
    private final int autoExitFrames = Integer.getInteger("jme3.vulkan.demo.frames", 0);

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setCustomRenderer(com.jme3.renderer.vulkan.window.VulkanContext.class);
        settings.setWidth(1280);
        settings.setHeight(720);
        settings.setTitle("Vulkan Hello (SimpleApplication)");
        settings.setVSync(true);
        settings.setGraphicsDebug(Boolean.getBoolean("jme3.vulkan.demo.validation"));

        VulkanHelloTest app = new VulkanHelloTest();
        app.setSettings(settings);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        flyCam.setMoveSpeed(8f);

        // 详细分析器：会创建大量 BitmapText（含空字符串的页），
        // 顺带覆盖"0 字节顶点缓冲"这条曾经的崩溃路径（见 VkBufferFactory 的兜底）。
        stateManager.attach(new com.jme3.app.DetailedProfilerState());

        Box box = new Box(1f, 1f, 1f);
        Geometry geom = new Geometry("Box", box);
        Material mat = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
        mat.setBoolean("UseMaterialColors", true);
        mat.setColor("Diffuse", new ColorRGBA(0.85f, 0.45f, 0.25f, 1f));
        mat.setColor("Ambient", new ColorRGBA(0.25f, 0.25f, 0.3f, 1f));
        mat.setColor("Specular", ColorRGBA.White);
        mat.setFloat("Shininess", 32f);
        geom.setMaterial(mat);
        rootNode.attachChild(geom);

        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-1f, -2f, -1f).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(0.9f));
        rootNode.addLight(sun);

        AmbientLight ambient = new AmbientLight();
        ambient.setColor(ColorRGBA.White.mult(0.25f));
        rootNode.addLight(ambient);

        cam.setLocation(new Vector3f(3f, 2.5f, 5f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);

        System.out.println("[App] simpleInitApp done. children=" + rootNode.getQuantity()
                + ", statsAppState=" + (stateManager.getState(com.jme3.app.StatsAppState.class) != null)
                + ", flyCam=" + (flyCam != null)
                + ", renderCodeInApp=false");
    }

    @Override
    public void update() {
        // 唯一的 override 目的就是自动退出；场景更新与渲染由 SimpleApplication 自己完成
        super.update();

        if (autoExitFrames > 0 && ++frames >= autoExitFrames) {
            System.out.println("[demo] auto-exit after " + autoExitFrames + " frames");
            stop();
        }
    }
}

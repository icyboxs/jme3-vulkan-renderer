package com.jme3.renderer.vulkan.state;

import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.renderer.vulkan.cmd.RendererStateSnapshot;
import com.jme3.shader.Shader;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Texture;
import com.jme3.texture.TextureImage;

import java.util.Arrays;

public final class FrontendStateTracker {

    public static final int MAX_TEXTURE_UNITS = 16;
    public static final int UNIT_TEX0 = 0;
    public static final int UNIT_LIGHT = 1;
    public static final int UNIT_EXTRA = 2;

    private final Texture[] currentTextures = new Texture[MAX_TEXTURE_UNITS];
    private final BufferObject[] currentSsbos = new BufferObject[16];
    private final BufferObject[] currentUbos = new BufferObject[16];
    private final TextureImage[] currentImages = new TextureImage[16];

    private final ColorRGBA background = ColorRGBA.Black.clone();
    private boolean clearColor = true;
    private boolean clearDepth = true;
    private boolean clearStencil = false;

    private int vpX = 0, vpY = 0, vpW = -1, vpH = -1;
    private boolean clipEnabled = false;
    private int clipX = 0, clipY = 0, clipW = 0, clipH = 0;

    private Shader currentShader;
    private RenderState currentRenderState;
    private Material currentMaterial;
    private FrameBuffer currentFb;
    /** 当前 FBO 颜色附件 0 / 深度附件的子资源（mip + array-layer）。 */
    private int fbColorLayer = 0;
    private int fbColorLevel = 0;
    private int fbDepthLayer = 0;
    private int fbDepthLevel = 0;

    /** 主帧缓冲替代目标（null = swapchain）。 */
    private FrameBuffer mainFrameBufferOverride;
    private final Matrix4f currentViewProj = new Matrix4f();

    private boolean alphaToCoverage = false;
    private float depthRangeStart = 0f;
    private float depthRangeEnd = 1f;

    /**
     * 状态版本号：任一"快照可见"的字段真正变化时自增。
     * {@link #createSnapshot(RendererStateSnapshot)} 据此跳过快照复制。
     */
    private long stateVersion = 1L;
    private long lastSnapshotVersion = -1L;
    private RendererStateSnapshot lastSnapshotTarget;

    public void setDepthRange(float start, float end) {
        if (start != depthRangeStart || end != depthRangeEnd) {
            this.depthRangeStart = start;
            this.depthRangeEnd = end;
            stateVersion++;
        }
    }

    public float getDepthRangeStart() {
        return depthRangeStart;
    }

    public float getDepthRangeEnd() {
        return depthRangeEnd;
    }

    public void setAlphaToCoverage(boolean value) {
        if (alphaToCoverage != value) {
            this.alphaToCoverage = value;
            stateVersion++;
        }
    }

    public boolean getAlphaToCoverage() {
        return alphaToCoverage;
    }

    public void reset() {
        vpX = 0;
        vpY = 0;
        vpW = -1;
        vpH = -1;
        clipEnabled = false;
        clipX = 0;
        clipY = 0;
        clipW = 0;
        clipH = 0;

        clearTextureUnits();
        Arrays.fill(currentSsbos, null);
        Arrays.fill(currentImages, null);

        currentShader = null;
        currentRenderState = null;
        currentMaterial = null;
        currentFb = null;
        fbColorLayer = 0;
        fbColorLevel = 0;
        fbDepthLayer = 0;
        fbDepthLevel = 0;
        alphaToCoverage = false;
        depthRangeStart = 0f;
        depthRangeEnd = 1f;
        stateVersion++;
    }

    public void setViewPort(int x, int y, int width, int height) {
        if (x != vpX || y != vpY || width != vpW || height != vpH) {
            this.vpX = x;
            this.vpY = y;
            this.vpW = width;
            this.vpH = height;
            stateVersion++;
        }
    }

    public void setClipRect(int x, int y, int width, int height) {
        if (width <= 0 || height <= 0) {
            if (clipEnabled || clipX != 0 || clipY != 0 || clipW != 0 || clipH != 0) {
                this.clipEnabled = false;
                this.clipX = this.clipY = this.clipW = this.clipH = 0;
                stateVersion++;
            }
            return;
        }
        if (!clipEnabled || x != clipX || y != clipY || width != clipW || height != clipH) {
            this.clipEnabled = true;
            this.clipX = x;
            this.clipY = y;
            this.clipW = width;
            this.clipH = height;
            stateVersion++;
        }
    }

    public void clearClipRect() {
        if (clipEnabled) {
            this.clipEnabled = false;
            stateVersion++;
        }
    }

    public void setClearBuffers(boolean color, boolean depth, boolean stencil) {
        if (clearColor != color || clearDepth != depth || clearStencil != stencil) {
            this.clearColor = color;
            this.clearDepth = depth;
            this.clearStencil = stencil;
            stateVersion++;
        }
    }

    public void setBackgroundColor(ColorRGBA color) {
        if (color != null && !background.equals(color)) {
            background.set(color);
            stateVersion++;
        }
    }

    public void applyRenderState(RenderState state) {
        if (currentRenderState != state) {
            this.currentRenderState = state;
            stateVersion++;
        }
    }

    public void setShader(Shader shader) {
        if (currentShader != shader) {
            this.currentShader = shader;
            stateVersion++;
        }
    }

    public void setTexture(int unit, Texture tex) {
        if (unit >= 0 && unit < MAX_TEXTURE_UNITS && currentTextures[unit] != tex) {
            currentTextures[unit] = tex;
            stateVersion++;
        }
    }

    public void setExtraTexture(Texture tex) {
        if (currentTextures[UNIT_EXTRA] != tex) {
            currentTextures[UNIT_EXTRA] = tex;
            stateVersion++;
        }
    }

    public void clearTextureUnits() {
        boolean changed = false;
        for (int i = 0; i < MAX_TEXTURE_UNITS; i++) {
            if (currentTextures[i] != null) {
                currentTextures[i] = null;
                changed = true;
            }
        }
        if (changed) {
            stateVersion++;
        }
    }

    public void setFrameBuffer(FrameBuffer fb) {
        // null 表示“主帧缓冲”：如果应用设置了 override，则渲染到该离屏目标。
        FrameBuffer target = fb != null ? fb : mainFrameBufferOverride;
        int colorLayer = 0;
        int colorLevel = 0;
        int depthLayer = 0;
        int depthLevel = 0;
        if (target != null) {
            FrameBuffer.RenderBuffer color = target.getNumColorBuffers() > 0
                    ? target.getColorBuffer(0) : null;
            colorLayer = subresourceLayer(color);
            colorLevel = color != null ? Math.max(0, color.getLevel()) : 0;
            FrameBuffer.RenderBuffer depth = target.getDepthBuffer();
            depthLayer = subresourceLayer(depth);
            depthLevel = depth != null ? Math.max(0, depth.getLevel()) : 0;
        }
        if (currentFb != target
                || fbColorLayer != colorLayer || fbColorLevel != colorLevel
                || fbDepthLayer != depthLayer || fbDepthLevel != depthLevel) {
            this.currentFb = target;
            this.fbColorLayer = colorLayer;
            this.fbColorLevel = colorLevel;
            this.fbDepthLayer = depthLayer;
            this.fbDepthLevel = depthLevel;
            stateVersion++;
        }
    }

    /**
     * 解析 {@link FrameBuffer.RenderBuffer} 的数组层：cube face 与 2D array 的
     * slice 在 Vulkan 里都对应 image 的 array layer。
     */
    private static int subresourceLayer(FrameBuffer.RenderBuffer rb) {
        if (rb == null) {
            return 0;
        }
        com.jme3.texture.Texture tex = rb.getTexture();
        if (tex != null && tex.getType() == com.jme3.texture.Texture.Type.CubeMap) {
            return Math.max(0, rb.getFace());
        }
        return Math.max(0, rb.getLayer());
    }

    /**
     * 设置“主帧缓冲”的替代目标（{@code Renderer.setMainFrameBufferOverride}）。
     *
     * <p>用于把原本渲染到 swapchain 的内容重定向到离屏 {@link FrameBuffer}
     * （离屏应用 / 自定义合成）。传 null 恢复正常行为。</p>
     */
    public void setMainFrameBufferOverride(FrameBuffer fb) {
        if (mainFrameBufferOverride != fb) {
            this.mainFrameBufferOverride = fb;
            stateVersion++;
        }
    }

    public FrameBuffer getMainFrameBufferOverride() {
        return mainFrameBufferOverride;
    }

    public void setCurrentMaterial(Material material) {
        if (currentMaterial != material) {
            this.currentMaterial = material;
            stateVersion++;
        }
    }

    public void setViewProjectionMatrices(Matrix4f viewMatrix, Matrix4f projMatrix) {
        if (viewMatrix != null && projMatrix != null) {
            projMatrix.mult(viewMatrix, currentViewProj);
        }
    }

    public void setShaderStorageBufferObject(int bindingPoint, BufferObject bo) {
        if (bindingPoint >= 0 && bindingPoint < 16 && currentSsbos[bindingPoint] != bo) {
            currentSsbos[bindingPoint] = bo;
            stateVersion++;
        }
    }

    /**
     * 绑定应用级 UBO（{@code Renderer.setUniformBufferObject}）。
     */
    public void setUniformBufferObject(int bindingPoint, BufferObject bo) {
        if (bindingPoint >= 0 && bindingPoint < 16 && currentUbos[bindingPoint] != bo) {
            currentUbos[bindingPoint] = bo;
            stateVersion++;
        }
    }

    public void setTextureImage(int unit, TextureImage tex) {
        if (unit >= 0 && unit < 16 && currentImages[unit] != tex) {
            currentImages[unit] = tex;
            stateVersion++;
        }
    }

    public ColorRGBA getBackground() {
        return background;
    }

    public Shader getCurrentShader() {
        return currentShader;
    }

    public int getVpX() {
        return vpX;
    }

    public int getVpY() {
        return vpY;
    }

    public int getVpW() {
        return vpW;
    }

    public int getVpH() {
        return vpH;
    }

    public boolean isClipEnabled() {
        return clipEnabled;
    }

    public int getClipX() {
        return clipX;
    }

    public int getClipY() {
        return clipY;
    }

    public int getClipW() {
        return clipW;
    }

    public int getClipH() {
        return clipH;
    }

    public FrameBuffer getCurrentFb() {
        return currentFb;
    }

    public RendererStateSnapshot createSnapshot() {
        return createSnapshot(new RendererStateSnapshot());
    }

    /**
     * 把当前状态写入调用方提供的快照对象并返回。
     *
     * <p>用于热路径（每个 draw 一次）：{@code DrawCmdBuilder} 会立刻把字段拷进
     * {@code DrawCmd}，不保留快照引用，因此可以安全复用同一个实例。</p>
     */
    public RendererStateSnapshot createSnapshot(RendererStateSnapshot s) {
        // 状态没变：直接复用上一次填好的快照（每 draw 调用，省掉 ~20 个字段 + 3 次 arraycopy）
        if (s == lastSnapshotTarget && stateVersion == lastSnapshotVersion) {
            return s;
        }
        s.shader = currentShader;
        s.renderState = currentRenderState;
        s.tex0 = currentTextures[UNIT_TEX0];
        s.light = currentTextures[UNIT_LIGHT];
        s.extra = currentTextures[UNIT_EXTRA];
        System.arraycopy(currentTextures, 0, s.textures, 0, MAX_TEXTURE_UNITS);
        // 单元 3..15 的指纹：MaterialEntry 键的第 4 个维度（C7b，防串材质）。
        s.texFingerprint = com.jme3.renderer.vulkan.cmd.TextureFingerprint.fingerprint(s.textures);
        s.frameBuffer = currentFb;
        s.fbColorLayer = fbColorLayer;
        s.fbColorLevel = fbColorLevel;
        s.fbDepthLayer = fbDepthLayer;
        s.fbDepthLevel = fbDepthLevel;
        s.clearColor = clearColor;
        s.clearDepth = clearDepth;
        s.clearStencil = clearStencil;
        s.backgroundColor.set(background);
        s.material = currentMaterial;
        s.alphaToCoverage = alphaToCoverage;
        s.vpX = vpX;
        s.vpY = vpY;
        s.vpW = vpW;
        s.vpH = vpH;
        s.clipEnabled = clipEnabled;
        s.clipX = clipX;
        s.clipY = clipY;
        s.clipW = clipW;
        s.clipH = clipH;
        s.depthRangeStart = depthRangeStart;
        s.depthRangeEnd = depthRangeEnd;

        System.arraycopy(currentSsbos, 0, s.ssbos, 0, 16);
        System.arraycopy(currentUbos, 0, s.ubos, 0, 16);
        System.arraycopy(currentImages, 0, s.images, 0, 16);
        lastSnapshotTarget = s;
        lastSnapshotVersion = stateVersion;
        return s;
    }
}

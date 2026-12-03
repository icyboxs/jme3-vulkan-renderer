package com.jme3.renderer.vulkan.cmd;

import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.shader.Shader;
import com.jme3.texture.Texture;

public final class RendererStateSnapshot {
    public Shader shader;
    public RenderState renderState;
    public Texture tex0;
    public Texture light;
    public Texture extra;
    /** 全部纹理单元快照（jME3 Material 会把 sampler uniform 设为单元号）。 */
    public final Texture[] textures = new Texture[16];
    /** 纹理单元 3..15 的指纹（{@link TextureFingerprint}），材质缓存键的第 4 个维度。 */
    public long texFingerprint;
    /** 当前渲染目标（null = 主帧缓冲 / Swapchain）。 */
    public com.jme3.texture.FrameBuffer frameBuffer;
    /** 颜色附件 0 的 mip / array-layer（cube face 也编码在 layer 里）。 */
    public int fbColorLayer;
    public int fbColorLevel;
    /** 深度附件的 mip / array-layer。 */
    public int fbDepthLayer;
    public int fbDepthLevel;
    public boolean clearColor;
    public boolean clearDepth;
    public boolean clearStencil;
    public ColorRGBA backgroundColor = new ColorRGBA();
    public Matrix4f wvp;
    public ColorRGBA color;
    public Material material;

    public final com.jme3.shader.bufferobject.BufferObject[] ssbos = new com.jme3.shader.bufferobject.BufferObject[16];
    /** 应用级 UBO（{@code Renderer.setUniformBufferObject}），索引为 binding point。 */
    public final com.jme3.shader.bufferobject.BufferObject[] ubos = new com.jme3.shader.bufferobject.BufferObject[16];
    public final com.jme3.texture.TextureImage[] images = new com.jme3.texture.TextureImage[16];

    public boolean alphaToCoverage;
    public int vpX, vpY, vpW, vpH;
    public boolean clipEnabled;
    public int clipX, clipY, clipW, clipH;
    public float depthRangeStart;
    public float depthRangeEnd;
    
    public RendererStateSnapshot() {}
}
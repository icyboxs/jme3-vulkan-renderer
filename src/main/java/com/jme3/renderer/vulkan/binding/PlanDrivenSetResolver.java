package com.jme3.renderer.vulkan.binding;

import com.jme3.renderer.vulkan.VulkanRuntime;
import com.jme3.renderer.vulkan.cmd.DrawCmd;
import com.jme3.renderer.vulkan.reflection.BindingPlanEntry;
import com.jme3.renderer.vulkan.reflection.CacheClass;
import com.jme3.renderer.vulkan.reflection.SetBindingPlan;
import com.jme3.renderer.vulkan.resource.VkTexture;
import com.jme3.texture.Texture;

import java.util.HashMap;
import java.util.Map;

/**
 * 计划驱动的描述符集解析器。
 *
 * <p>根据绑定计划中的缓存分类（MATERIAL/PER_FRAME/NONE），
 * 按帧隔离地分配和缓存描述符集，避免跨帧的野指针问题。
 *
 * <p>核心流程：{@link #resolveAndWriteSet} 根据 setPlan 的缓存级别决定
 * 是从缓存中复用已有描述符集，还是分配新的并写入内容。
 */
public final class PlanDrivenSetResolver {

    private final VulkanRuntime runtime;

    // 将原本全局的 materialCache 改为按帧隔离的 materialCacheByFrame
    // 彻底杜绝 Vulkan 底层 Frame Pool 重置后，上层读到野指针的问题
    private final Map<Integer, HashMap<MaterialSetKey, Long>> materialCacheByFrame = new HashMap<>();
    private final Map<Integer, HashMap<FrameSetKey, Long>> frameCache = new HashMap<>();

    public PlanDrivenSetResolver(VulkanRuntime runtime) {
        if (runtime == null) {
            throw new IllegalArgumentException("runtime is null");
        }
        this.runtime = runtime;
    }

    public void beginFrame(int frameIndex) {
        // 1. 强制清空当前帧的旧句柄（因为底层的 Pool 刚被清空，旧句柄全部变成了致死的野指针）
        HashMap<MaterialSetKey, Long> matMap = materialCacheByFrame.get(frameIndex);
        if (matMap != null) matMap.clear();

        HashMap<FrameSetKey, Long> frameMap = frameCache.get(frameIndex);
        if (frameMap != null) frameMap.clear();

        // 2. 清理历史冗余数据，防止改变 MAX_FRAMES_IN_FLIGHT 时发生内存泄漏
        int frames = com.jme3.renderer.vulkan.render.VulkanFrameDriver.MAX_FRAMES_IN_FLIGHT;
        int prev = (frameIndex + frames - 1) % frames;

        materialCacheByFrame.keySet().removeIf(fi -> fi != frameIndex && fi != prev);
        frameCache.keySet().removeIf(fi -> fi != frameIndex && fi != prev);
    }

    public void cleanup() {
        materialCacheByFrame.clear();
        frameCache.clear();
    }

    public long resolveAndWriteSet(DescriptorBindRequest req, SetBindingPlan setPlan, long setLayout) {
        if (req == null || setPlan == null || setLayout == 0L) {
            throw new IllegalArgumentException();
        }

        // 应用级 UBO 的缓冲句柄可能随调用变化，不能复用描述符集缓存。
        if (hasAppUbo(req, setPlan)) {
            return allocAndWrite(req, setPlan, setLayout);
        }

        CacheClass cc = (setPlan.cacheClass != null) ? setPlan.cacheClass : CacheClass.NONE;

        if (cc == CacheClass.MATERIAL) {
            MaterialSetKey k = buildMaterialKey(req, setPlan, setLayout);
            // 改为从按帧隔离的 Map 中获取
            HashMap<MaterialSetKey, Long> m = materialCacheByFrame.computeIfAbsent(req.frameIndex, x -> new HashMap<>());
            Long hit = m.get(k);
            if (hit != null && hit != 0L) {
                return hit;
            }

            long set = allocAndWrite(req, setPlan, setLayout);
            m.put(k, set);
            return set;
        }

        if (cc == CacheClass.PER_FRAME) {
            FrameSetKey k = buildFrameKey(req, setPlan, setLayout);
            HashMap<FrameSetKey, Long> m = frameCache.computeIfAbsent(req.frameIndex, x -> new HashMap<>());
            Long hit = m.get(k);
            if (hit != null && hit != 0L) {
                return hit;
            }

            long set = allocAndWrite(req, setPlan, setLayout);
            m.put(k, set);
            return set;
        }

        return allocAndWrite(req, setPlan, setLayout);
    }

    private long allocAndWrite(DescriptorBindRequest req, SetBindingPlan setPlan, long setLayout) {
        long set = runtime.allocDescriptorSetByLayout(req.frameIndex, setLayout);
        if (set == 0L) {
            throw new IllegalStateException("allocDescriptorSetByLayout returned 0");
        }

        if (setPlan.bindings == null || setPlan.bindings.isEmpty()) {
            return set;
        }

        for (int li = 0, n = setPlan.bindings.size(); li < n; li++) { BindingPlanEntry e = setPlan.bindings.get(li);
            if (e == null) {
                continue;
            }
            // 反射阶段已把 descriptorType 解析成枚举，这里只做整数跳转
            switch (e.kind) {
                case SAMPLER:
                    writeSamplerBinding(req, set, setPlan, e);
                    break;
                case UNIFORM_BUFFER:
                    writeBufferBinding(req, set, setPlan, e);
                    break;
                case STORAGE_BUFFER:
                    writeStorageBufferBinding(req, set, e);
                    break;
                case STORAGE_IMAGE:
                    writeStorageImageBinding(req, set, e);
                    break;
                default:
                    throw new IllegalStateException("Unsupported descriptorType: " + e.descriptorType);
            }
        }
        return set;
    }

    private static boolean hasAppUbo(DescriptorBindRequest req, SetBindingPlan setPlan) {
        if (req == null || req.drawCmd == null || setPlan == null) {
            return false;
        }
        // 只有 uniform buffer 绑定才可能被应用级 UBO 顶替，反射阶段已预计算好这些 binding
        int[] uboBindings = setPlan.uniformBufferBindings;
        DrawCmd dc = req.drawCmd;
        for (int i = 0, n = uboBindings.length; i < n; i++) {
            int binding = uboBindings[i];
            if (binding >= 0 && binding < 16 && dc.ubos[binding] != null) {
                return true;
            }
        }
        return false;
    }

    private void writeStorageBufferBinding(DescriptorBindRequest req, long dstSet, BindingPlanEntry e) {
        com.jme3.shader.bufferobject.BufferObject bo = null;
        if (req.computeCmd != null && e.binding < 16) {
            bo = req.computeCmd.ssbos[e.binding];
        } else if (req.drawCmd != null && e.binding < 16) {
            bo = req.drawCmd.ssbos[e.binding];
        }

        if (bo != null) {
            com.jme3.renderer.vulkan.resource.VkBuffer vkBuf = runtime.getOrCreateBufferObject(bo);
            if (vkBuf != null && vkBuf.handle != 0L) {
                runtime.writeStorageBufferToSet(dstSet, e.binding, vkBuf.handle, 0L, vkBuf.capacity);
            }
            return;
        }

        // C12（设计定稿项 3/4）：动态 storage 且无应用级 BufferObject ⇒ 这条 (0,0)
        // 只能是实例 SSBO union——写 per-draw 环，offset 0、range 整环（VK_WHOLE_SIZE）。
        // 跨 run 描述符内容恒定 ⇒ frame-cache 键无需 buffer/range 维度（不变式在此钉死，
        // 若未来允许应用 SSBO 走动态形态，必须先把 buffer/range 加进缓存键）。
        if (e.dynamic && req.drawCmd != null && req.perDrawUboHandle != 0L) {
            runtime.writeStorageBufferDynamicToSet(dstSet, e.binding, req.perDrawUboHandle,
                    com.jme3.renderer.vulkan.render.VulkanDescriptors.INSTANCE_VIEW_BYTES);
        }
    }

    private void writeStorageImageBinding(DescriptorBindRequest req, long dstSet, BindingPlanEntry e) {
        com.jme3.texture.TextureImage ti = null;
        if (req.computeCmd != null && e.binding < 16) {
            ti = req.computeCmd.images[e.binding];
        } else if (req.drawCmd != null && e.binding < 16) {
            ti = req.drawCmd.images[e.binding];
        }

        if (ti != null) {
            Texture tex = extractTexture(ti);
            if (tex != null) {
                VkTexture vkTex = runtime.getOrCreateVkTexture(tex);
                if (vkTex != null && vkTex.view != 0L) {
                    runtime.writeStorageImageToSet(dstSet, e.binding, vkTex);
                }
            }
        }
    }

    private Texture extractTexture(Object ti) {
        if (ti == null) {
            return null;
        }
        if (ti instanceof Texture) {
            return (Texture) ti;
        }
        try {
            return (Texture) ti.getClass().getMethod("getTexture").invoke(ti);
        } catch (Exception e) {
            return null;
        }
    }

    private void writeSamplerBinding(DescriptorBindRequest req, long dstSet, SetBindingPlan setPlan, BindingPlanEntry e) {
        Texture texJme = pickTexture(req, setPlan.setIndex, e.binding);
        if (texJme == null && req.computeCmd != null && e.binding < 16) {
            texJme = extractTexture(req.computeCmd.images[e.binding]);
        }

        VkTexture texVk;
        long sampler;

        if (texJme != null) {
            texVk = runtime.getOrCreateVkTexture(texJme);
            sampler = runtime.getOrCreateSampler(texJme);
        } else {
            // 使用与 sampler 维度匹配的白色占位纹理（cube/3D/array 不能绑 2D 视图）
            texVk = runtime.getWhiteTexture(e.imageViewType);
            sampler = (texVk != null) ? texVk.sampler : 0L;
        }

        if (texVk == null || texVk.view == 0L || sampler == 0L) {
            throw new IllegalStateException("Invalid sampler resource for binding=" + e.binding);
        }

        int count = Math.max(1, e.descriptorCount);
        if (count > 1) {
            writeSamplerArrayBinding(req, dstSet, setPlan, e, texVk, count);
            return;
        }
        runtime.writeSingleImageToSet(dstSet, e.binding, texVk, sampler);
    }

    /**
     * 采样器数组：元素 0 用材质纹理，其余用与视图类型匹配的白色占位纹理，
     * 保证描述符集里每个数组槽位都是有效描述符。
     */
    private void writeSamplerArrayBinding(DescriptorBindRequest req, long dstSet,
            SetBindingPlan setPlan, BindingPlanEntry e, VkTexture first, int count) {
        VkTexture[] textures = new VkTexture[count];
        textures[0] = first;
        VkTexture white = null;
        for (int i = 1; i < count; i++) {
            if (white == null) {
                white = runtime.getWhiteTexture(e.imageViewType);
            }
            textures[i] = (white != null) ? white : first;
        }
        runtime.writeSampledImageArray(dstSet, e.binding, textures);
    }

    private void writeBufferBinding(DescriptorBindRequest req, long dstSet, SetBindingPlan setPlan, BindingPlanEntry e) {
        // 应用级 UBO（Renderer.setUniformBufferObject）：直接绑定 BufferObject 的缓冲。
        if (req.drawCmd != null && e.binding >= 0 && e.binding < 16
                && req.drawCmd.ubos[e.binding] != null) {
            com.jme3.shader.bufferobject.BufferObject bo = req.drawCmd.ubos[e.binding];
            com.jme3.renderer.vulkan.resource.VkBuffer vkBuf = runtime.getOrCreateBufferObject(bo);
            if (vkBuf != null && vkBuf.handle != 0L) {
                runtime.writeSingleBufferToSet(dstSet, e.binding, vkBuf.handle,
                        0L, vkBuf.capacity, e.dynamic);
                return;
            }
        }

        if (req.perDrawUboHandle == 0L) {
            throw new IllegalStateException("perDrawUboHandle == 0");
        }

        long baseOffset;
        long range;
        if (req.uboLayout != null) {
            long sbKey = ((long) setPlan.setIndex << 32) | (e.binding & 0xFFFFFFFFL);
            baseOffset = req.uboLayout.bindingBaseOffsets.getOrDefault(sbKey, 0);
            range = req.uboLayout.bindingAlignedSizes.getOrDefault(sbKey, 256);
        } else {
            baseOffset = 0L;
            range = 256L;
        }

        runtime.writeSingleBufferToSet(dstSet, e.binding, req.perDrawUboHandle, baseOffset, range, e.dynamic);
    }

    private static Texture pickTexture(DescriptorBindRequest req, int setIndex, int bindingIndex) {
        if (req == null || req.drawCmd == null) {
            return null;
        }
        DrawCmd cmd = req.drawCmd;

        for (int i = 0; i < cmd.customImageCount; i++) {
            com.jme3.renderer.vulkan.reflection.ParamBindingPlan.BindingSlot slot = cmd.customImageSlots[i];
            if (slot != null && slot.set == setIndex && slot.binding == bindingIndex) {
                // 命中插槽即以插槽为准：即使纹理为 null 也不能回退到 tex0，
                // 否则 NormalMap/SpecularMap 等会错误地绑定到 diffuse 贴图。
                return cmd.customImageTextures[i];
            }
        }

        if (!cmd.useWhiteTex0 && cmd.jmeTex0Snapshot != null) {
            return cmd.jmeTex0Snapshot;
        }
        return null;
    }

    /** 复用 DrawCmd 里已解析好的 sampler 句柄，避免每 draw 新建 VkSamplerKey 查表。 */
    private long samplerFor(DescriptorBindRequest req, com.jme3.texture.Texture t) {
        com.jme3.renderer.vulkan.cmd.DrawCmd cmd = req.drawCmd;
        if (cmd != null) {
            if (t == cmd.jmeTex0Snapshot && cmd.tex0SamplerSnapshot != 0L) {
                return cmd.tex0SamplerSnapshot;
            }
            if (t == cmd.jmeLightSnapshot && cmd.lightSamplerSnapshot != 0L) {
                return cmd.lightSamplerSnapshot;
            }
            if (t == cmd.jmeExtraSnapshot && cmd.extraSamplerSnapshot != 0L) {
                return cmd.extraSamplerSnapshot;
            }
        }
        return runtime.getOrCreateSampler(t);
    }

    private MaterialSetKey buildMaterialKey(DescriptorBindRequest req, SetBindingPlan setPlan, long setLayout) {
        int[] samplerBindings = setPlan.samplerBindings;
        int samplerCount = samplerBindings.length;

        if (samplerCount == 0) {
            return new MaterialSetKey(setLayout, req.pipelineHash, EMPTY_LONGS, EMPTY_LONGS);
        }

        long[] views = new long[samplerCount];
        long[] samplers = new long[samplerCount];
        int[] viewTypes = setPlan.samplerImageViewTypes;
        int setIndex = setPlan.setIndex;

        for (int idx = 0; idx < samplerCount; idx++) {
            int binding = samplerBindings[idx];
            Texture t = pickTexture(req, setIndex, binding);
            if (t == null && req.computeCmd != null && binding < 16) {
                t = extractTexture(req.computeCmd.images[binding]);
            }

            VkTexture vk = runtime.getOrCreateVkTexture(t);

            long view = 0L;
            long samp = 0L;

            if (vk != null) {
                view = vk.view;
                samp = (t != null) ? samplerFor(req, t) : vk.sampler;
            } else {
                vk = runtime.getWhiteTexture(viewTypes[idx]);
                if (vk != null) {
                    view = vk.view;
                    samp = vk.sampler;
                }
            }

            views[idx] = view;
            samplers[idx] = samp;
        }

        return new MaterialSetKey(setLayout, req.pipelineHash, views, samplers);
    }

    private static final long[] EMPTY_LONGS = new long[0];

    private FrameSetKey buildFrameKey(DescriptorBindRequest req, SetBindingPlan setPlan, long setLayout) {
        boolean onlyDynamicUbo = true;
        if (setPlan.bindings != null) {
            for (int li = 0, n = setPlan.bindings.size(); li < n; li++) { com.jme3.renderer.vulkan.reflection.BindingPlanEntry e = setPlan.bindings.get(li);
                // 如果存在非 Dynamic 绑定的内容 (比如 SSBO)，则不能全局共享
                if (!e.dynamic) {
                    onlyDynamicUbo = false;
                    break;
                }
            }
        }

        int objId = onlyDynamicUbo ? 0 : req.objectId;
        int texExt = onlyDynamicUbo ? 0 : req.extraTexId;

        return new FrameSetKey(req.frameIndex, setLayout, req.pipelineHash, objId, texExt);
    }

}
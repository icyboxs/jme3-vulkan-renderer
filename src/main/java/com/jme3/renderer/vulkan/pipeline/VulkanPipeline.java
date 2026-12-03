package com.jme3.renderer.vulkan.pipeline;

import com.jme3.material.RenderState;
import com.jme3.renderer.vulkan.resource.VkFormats;
import com.jme3.renderer.vulkan.shader.VulkanShaders;
import com.jme3.renderer.vulkan.context.VkContext;
import com.jme3.scene.Mesh;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.io.IOException;
import java.nio.LongBuffer;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.VK10.*;

public final class VulkanPipeline {

    private static final Logger LOGGER = Logger.getLogger(VulkanPipeline.class.getName());

    private final VkContext vk;
    private final VulkanShaders shaders;
    private final VkPipelineKey key;

    private long pipelineLayout;
    private long graphicsPipeline;
    private long computePipeline;

    private final String compGlsl;
    private final com.jme3.renderer.vulkan.shader.ShaderStageSet shaderStages;
    private final int pushConstantStageFlags;

    private final long[] descriptorSetLayouts;

    public VulkanPipeline(VkContext vk, VulkanShaders shaders, long[] descriptorSetLayouts, VkPipelineKey key, long sharedPipelineLayout, com.jme3.renderer.vulkan.shader.ShaderStageSet shaderStages, int pushConstantStageFlags) {
        this.vk = vk;
        this.shaders = shaders;
        this.key = key;
        this.pipelineLayout = sharedPipelineLayout;
        this.shaderStages = shaderStages;
        this.pushConstantStageFlags = pushConstantStageFlags;
        this.compGlsl = null;
        this.descriptorSetLayouts = (descriptorSetLayouts != null && descriptorSetLayouts.length > 0) ? descriptorSetLayouts.clone() : new long[0];
    }

    public VulkanPipeline(VkContext vk, VulkanShaders shaders, long[] descriptorSetLayouts, long sharedPipelineLayout, String compGlsl) {
        this.vk = vk;
        this.shaders = shaders;
        this.key = null;
        this.pipelineLayout = sharedPipelineLayout;
        this.shaderStages = null;
        this.pushConstantStageFlags = 0;
        this.compGlsl = compGlsl;
        this.descriptorSetLayouts = (descriptorSetLayouts != null && descriptorSetLayouts.length > 0) ? descriptorSetLayouts.clone() : new long[0];
    }

    public int getPushConstantStageFlags() {
        return pushConstantStageFlags;
    }

    public void init() throws IOException {
        if (pipelineLayout == 0L) {
            pipelineLayout = createPipelineLayout();
        }
        if (shaderStages != null && shaderStages.hasVertex() && shaderStages.hasFragment()) {
            graphicsPipeline = createGraphicsPipeline();
        }
    }

    public void initCompute() throws IOException {
        if (pipelineLayout == 0L) {
            pipelineLayout = createPipelineLayout();
        }
        if (compGlsl != null) {
            computePipeline = createComputePipeline();
        }
    }

    public long getPipelineLayout() {
        return pipelineLayout;
    }

    public long getGraphicsPipeline() {
        return graphicsPipeline;
    }

    public long getComputePipeline() {
        return computePipeline;
    }

    public void destroy(boolean destroyShared) {
        if (graphicsPipeline != 0L) {
            vkDestroyPipeline(vk.device(), graphicsPipeline, null);
            graphicsPipeline = 0L;
        }
        if (computePipeline != 0L) {
            vkDestroyPipeline(vk.device(), computePipeline, null);
            computePipeline = 0L;
        }
        if (destroyShared && pipelineLayout != 0L) {
            vkDestroyPipelineLayout(vk.device(), pipelineLayout, null);
            pipelineLayout = 0L;
        }
    }

    private long createPipelineLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer setLayoutsBuf = stack.mallocLong(descriptorSetLayouts.length);
            for (long l : descriptorSetLayouts) {
                setLayoutsBuf.put(l);
            }
            setLayoutsBuf.flip();

            VkPipelineLayoutCreateInfo ci = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType$Default().pSetLayouts(setLayoutsBuf);

            LongBuffer p = stack.mallocLong(1);
            if (vkCreatePipelineLayout(vk.device(), ci, null, p) != VK_SUCCESS) {
                throw new RuntimeException("vkCreatePipelineLayout failed");
            }
            return p.get(0);
        }
    }

    private int addStage(VkPipelineShaderStageCreateInfo.Buffer stages, int index,
            String glsl, int stageBit, String debugName, MemoryStack stack) {
        if (glsl == null) {
            return index;
        }
        long module = shaders.getOrCreateModuleFromRawGlsl(glsl, stageBit, debugName);
        stages.get(index).sType$Default()
                .stage(stageBit)
                .module(module)
                .pName(stack.UTF8("main"));
        return index + 1;
    }

    private long createComputePipeline() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long compMod = shaders.getOrCreateModuleFromRawGlsl(compGlsl, VK_SHADER_STAGE_COMPUTE_BIT, "pm-comp");

            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(1, stack);
            stages.get(0).sType$Default()
                    .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(compMod)
                    .pName(stack.UTF8("main"));

            VkComputePipelineCreateInfo.Buffer pCI = VkComputePipelineCreateInfo.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
                    .stage(stages.get(0))
                    .layout(pipelineLayout);

            LongBuffer p = stack.mallocLong(1);
            if (vkCreateComputePipelines(vk.device(), vk.pipelineCache(), pCI, null, p) != VK_SUCCESS) {
                throw new RuntimeException("vkCreateComputePipelines failed");
            }
            return p.get(0);
        }
    }

    private long createGraphicsPipeline() throws IOException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (shaderStages == null || !shaderStages.hasVertex() || !shaderStages.hasFragment()) {
                throw new IllegalStateException("Pipeline missing vertex/fragment GLSL sources");
            }
            if (shaderStages.hasTessellation()
                    && (shaderStages.tesc == null || shaderStages.tese == null)) {
                throw new IllegalStateException(
                        "Tessellation requires both TessellationControl and TessellationEvaluation shaders");
            }
            if (key == null || key.passKey == null) {
                throw new IllegalStateException("PipelineKey/passKey is null");
            }
            if (shaderStages.hasTessellation() && key.topology != Mesh.Mode.Patch) {
                throw new IllegalStateException(
                        "Material uses tessellation shaders but mesh mode is "
                                + key.topology + "; use Mesh.Mode.Patch and setPatchVertexCount(...)");
            }
            if (key.topology == Mesh.Mode.Patch && !shaderStages.hasTessellation()) {
                throw new IllegalStateException(
                        "Mesh.Mode.Patch requires TessellationControl/TessellationEvaluation shaders");
            }

            java.nio.IntBuffer colorFormats = null;
            if (key.passKey.colorCount > 0) {
                colorFormats = stack.mallocInt(key.passKey.colorCount);
                for (int i = 0; i < key.passKey.colorCount; i++) {
                    colorFormats.put(i, key.passKey.getColorFormat(i));
                }
            }

            org.lwjgl.vulkan.VkPipelineRenderingCreateInfoKHR renderingCI = org.lwjgl.vulkan.VkPipelineRenderingCreateInfoKHR.calloc(stack)
                    .sType(org.lwjgl.vulkan.KHRDynamicRendering.VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO_KHR)
                    .colorAttachmentCount(key.passKey.colorCount)
                    .pColorAttachmentFormats(colorFormats)
                    .depthAttachmentFormat(key.passKey.depthFormat)
                    .stencilAttachmentFormat(
                            VkFormats.hasStencil(key.passKey.depthFormat)
                                    ? key.passKey.depthFormat
                                    : VK_FORMAT_UNDEFINED);

            int stageCount = shaderStages.stageCount();
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(stageCount, stack);
            int stageIndex = 0;
            stageIndex = addStage(stages, stageIndex, shaderStages.vert,
                    VK_SHADER_STAGE_VERTEX_BIT, "vert", stack);
            stageIndex = addStage(stages, stageIndex, shaderStages.tesc,
                    VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT, "tesc", stack);
            stageIndex = addStage(stages, stageIndex, shaderStages.tese,
                    VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT, "tese", stack);
            stageIndex = addStage(stages, stageIndex, shaderStages.geom,
                    VK_SHADER_STAGE_GEOMETRY_BIT, "geom", stack);
            addStage(stages, stageIndex, shaderStages.frag,
                    VK_SHADER_STAGE_FRAGMENT_BIT, "frag", stack);

            VkPipelineVertexInputStateCreateInfo vi = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default();

            int[] activeTypes = key.activeTypes();
            int attrCount = activeTypes.length;

            if (attrCount > 0) {
                // mat4 之类 > vec4 的属性需要拆成多条 attribute description
                // （同一个 binding，连续 location，offset 以 16 字节递增）。
                int descCount = 0;
                for (int i = 0; i < attrCount; i++) {
                    descCount += Math.max(1, (key.getComponentCount(activeTypes[i]) + 3) / 4);
                }

                VkVertexInputBindingDescription.Buffer bind =
                        VkVertexInputBindingDescription.calloc(attrCount, stack);
                VkVertexInputAttributeDescription.Buffer attr =
                        VkVertexInputAttributeDescription.calloc(descCount, stack);

                int desc = 0;
                for (int i = 0; i < attrCount; i++) {
                    int typeOrdinal = activeTypes[i];
                    int components = key.getComponentCount(typeOrdinal);
                    int location = key.getLocation(typeOrdinal);
                    boolean bound = key.isBound(typeOrdinal);
                    boolean instanced = bound
                            && typeOrdinal == com.jme3.scene.VertexBuffer.Type.InstanceData.ordinal();

                    // 顶点数据统一由 VertexDataConverter 上传为紧密 float32。
                    // 未由 mesh 提供的属性使用 stride = 0 的常量绑定（默认 (0,0,0,1)），
                    // 满足 Vulkan “每个 shader input location 都必须有描述”的规则。
                    int stride = bound ? components * 4 : 0;
                    bind.get(i).binding(i).stride(stride)
                            .inputRate(instanced
                                    ? VK_VERTEX_INPUT_RATE_INSTANCE
                                    : VK_VERTEX_INPUT_RATE_VERTEX);

                    int vecCount = Math.max(1, (components + 3) / 4);
                    for (int v = 0; v < vecCount; v++) {
                        int remaining = components - v * 4;
                        int format;
                        if (vecCount == 1) {
                            switch (components) {
                                case 1:
                                    format = VK_FORMAT_R32_SFLOAT;
                                    break;
                                case 2:
                                    format = VK_FORMAT_R32G32_SFLOAT;
                                    break;
                                case 3:
                                    format = VK_FORMAT_R32G32B32_SFLOAT;
                                    break;
                                default:
                                    format = VK_FORMAT_R32G32B32A32_SFLOAT;
                                    break;
                            }
                        } else if (remaining <= 1) {
                            format = VK_FORMAT_R32_SFLOAT;
                        } else if (remaining == 2) {
                            format = VK_FORMAT_R32G32_SFLOAT;
                        } else if (remaining == 3) {
                            format = VK_FORMAT_R32G32B32_SFLOAT;
                        } else {
                            format = VK_FORMAT_R32G32B32A32_SFLOAT;
                        }

                        attr.get(desc)
                                .location(location + v)
                                .binding(i)
                                .format(format)
                                .offset(v * 16);
                        desc++;
                    }
                }
                vi.pVertexBindingDescriptions(bind).pVertexAttributeDescriptions(attr);
            }

            int topology = mapTopology(key.topology);
            // Metal 的 primitive restart 恒开且无法关闭，MoltenVK 对 strip/fan 且声明为
            // VK_FALSE 的管线会打 [mvk-warn]。对 strip/fan 声明 true 与 Metal 行为一致；
            // list 拓扑在缺少 primitiveTopologyListRestart 特性时声明 true 会触发
            // VK-VALIDATION 错误，因此仍保持 false。
            boolean primitiveRestart = topology == VK_PRIMITIVE_TOPOLOGY_LINE_STRIP
                    || topology == VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP
                    || topology == VK_PRIMITIVE_TOPOLOGY_TRIANGLE_FAN;
            VkPipelineInputAssemblyStateCreateInfo ia = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                    .sType$Default().topology(topology)
                    .primitiveRestartEnable(primitiveRestart);

            VkPipelineTessellationStateCreateInfo tessState = null;
            if (shaderStages.hasTessellation()) {
                int patchControlPoints = key.patchControlPoints > 0 ? key.patchControlPoints : 3;
                tessState = VkPipelineTessellationStateCreateInfo.calloc(stack)
                        .sType$Default()
                        .patchControlPoints(patchControlPoints);
            }

            VkPipelineViewportStateCreateInfo vp = VkPipelineViewportStateCreateInfo.calloc(stack)
                    .sType$Default().viewportCount(1).scissorCount(1);

            boolean wireframe = key.wireframe && vk.isFillModeNonSolidEnabled();
            float lineWidth = key.lineWidth;
            if (!vk.isWideLinesEnabled()) {
                lineWidth = 1.0f;
            } else if (lineWidth < 1.0f) {
                lineWidth = 1.0f;
            }

            VkPipelineRasterizationStateCreateInfo rs = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType$Default()
                    .lineWidth(lineWidth)
                    .cullMode(key.cullMode)
                    .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE)
                    .depthClampEnable(false)
                    .rasterizerDiscardEnable(false)
                    .polygonMode(wireframe ? VK_POLYGON_MODE_LINE : VK_POLYGON_MODE_FILL)
                    .depthBiasEnable(key.polyOffsetEnabled)
                    .depthBiasConstantFactor(key.polyOffsetEnabled ? key.polyOffsetUnits : 0f)
                    .depthBiasSlopeFactor(key.polyOffsetEnabled ? key.polyOffsetFactor : 0f)
                    .depthBiasClamp(0f);

            VkPipelineMultisampleStateCreateInfo ms = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType$Default()
                    .rasterizationSamples(key.passKey.samples)
                    .alphaToCoverageEnable(key.alphaToCoverage);

            boolean hasDepthAttachment = key.passKey.depthFormat != VK_FORMAT_UNDEFINED;
            boolean depthTest = hasDepthAttachment && key.depthTest;
            boolean depthWrite = hasDepthAttachment && key.depthWrite;

            VkPipelineKey.StencilState stencil = key.stencil;
            boolean stencilEnabled = hasDepthAttachment
                    && stencil.enabled
                    && VkFormats.hasStencil(key.passKey.depthFormat);

            VkPipelineDepthStencilStateCreateInfo ds = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType$Default()
                    .depthTestEnable(depthTest)
                    .depthWriteEnable(depthWrite)
                    .depthCompareOp(key.depthCompareOp)
                    .depthBoundsTestEnable(false)
                    .stencilTestEnable(stencilEnabled)
                    .minDepthBounds(0f)
                    .maxDepthBounds(1f);

            if (stencilEnabled) {
                fillStencilOp(ds.front(), stencil, true);
                fillStencilOp(ds.back(), stencil, false);
            }

            int blendAttachmentCount = Math.max(0, key.passKey.colorCount);
            VkPipelineColorBlendAttachmentState.Buffer cba = (blendAttachmentCount > 0)
                    ? VkPipelineColorBlendAttachmentState.calloc(blendAttachmentCount, stack)
                    : null;
            if (cba != null) {
                int writeMask = key.colorWrite
                        ? (VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                                | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT)
                        : 0;
                int colorOp = mapBlendEquation(key.blendEquation, VK_BLEND_OP_ADD);
                int alphaOp = mapBlendEquationAlpha(key.blendEquationAlpha, colorOp);
                boolean blendEnabled = key.blendMode != RenderState.BlendMode.Off;
                int srcColor = mapBlendFactor(key.blendSrcRgb, VK_BLEND_FACTOR_ONE);
                int dstColor = mapBlendFactor(key.blendDstRgb, VK_BLEND_FACTOR_ZERO);
                int srcAlpha = mapBlendFactor(key.blendSrcAlpha, VK_BLEND_FACTOR_ONE);
                int dstAlpha = mapBlendFactor(key.blendDstAlpha, VK_BLEND_FACTOR_ZERO);
                for (int i = 0; i < blendAttachmentCount; i++) {
                    VkPipelineColorBlendAttachmentState s = cba.get(i);
                    s.colorWriteMask(writeMask);
                    if (!blendEnabled) {
                        s.blendEnable(false);
                    } else {
                        s.blendEnable(true)
                                .srcColorBlendFactor(srcColor)
                                .dstColorBlendFactor(dstColor)
                                .colorBlendOp(colorOp)
                                .srcAlphaBlendFactor(srcAlpha)
                                .dstAlphaBlendFactor(dstAlpha)
                                .alphaBlendOp(alphaOp);
                    }
                }
            }

            VkPipelineColorBlendStateCreateInfo cb = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType$Default().pAttachments(cba);

            VkPipelineDynamicStateCreateInfo dy = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType$Default()
                    .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));

            VkGraphicsPipelineCreateInfo.Buffer pCI = VkGraphicsPipelineCreateInfo.calloc(1, stack)
                    .sType$Default().pNext(renderingCI.address()).pStages(stages).pVertexInputState(vi).pInputAssemblyState(ia)
                    .pViewportState(vp).pRasterizationState(rs).pMultisampleState(ms).pDepthStencilState(ds).pColorBlendState(cb).pDynamicState(dy)
                    .pTessellationState(tessState)
                    .layout(pipelineLayout).renderPass(VK_NULL_HANDLE).subpass(0);

            LongBuffer pP = stack.mallocLong(1);
            if (vkCreateGraphicsPipelines(vk.device(), vk.pipelineCache(), pCI, null, pP) != VK_SUCCESS) {
                throw new RuntimeException("vkCreateGraphicsPipelines failed");
            }
            return pP.get(0);
        }
    }

    public int getDescriptorSetLayoutCount() {
        return descriptorSetLayouts != null ? descriptorSetLayouts.length : 0;
    }

    public long getDescriptorSetLayoutAt(int setIndex) {
        if (descriptorSetLayouts == null || setIndex < 0 || setIndex >= descriptorSetLayouts.length) {
            return 0L;
        }
        return descriptorSetLayouts[setIndex];
    }

    // ==================================================================
    // RenderState → Vulkan 状态映射
    // ==================================================================

    private static final java.util.Set<Mesh.Mode> WARNED_TOPOLOGIES =
            java.util.Collections.synchronizedSet(java.util.EnumSet.noneOf(Mesh.Mode.class));

    private static int mapTopology(Mesh.Mode mode) {
        if (mode == null) {
            return VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
        }
        switch (mode) {
            case Points:
                return VK_PRIMITIVE_TOPOLOGY_POINT_LIST;
            case Lines:
                return VK_PRIMITIVE_TOPOLOGY_LINE_LIST;
            case LineStrip:
            case LineLoop:
                return VK_PRIMITIVE_TOPOLOGY_LINE_STRIP;
            case Triangles:
                return VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
            case TriangleStrip:
                return VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
            case Patch:
                return VK_PRIMITIVE_TOPOLOGY_PATCH_LIST;
            default:
                if (WARNED_TOPOLOGIES.add(mode)) {
                    LOGGER.warning("Mesh.Mode." + mode
                            + " is not supported by the Vulkan backend, falling back to TRIANGLE_LIST");
                }
                return VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
        }
    }

    private static void fillStencilOp(VkStencilOpState state,
            VkPipelineKey.StencilState stencil, boolean front) {
        state.failOp(mapStencilOp(front ? stencil.frontFail : stencil.backFail))
                .passOp(mapStencilOp(front ? stencil.frontPass : stencil.backPass))
                .depthFailOp(mapStencilOp(front ? stencil.frontDepthFail : stencil.backDepthFail))
                .compareOp(mapTestFunction(front ? stencil.frontFunc : stencil.backFunc))
                .compareMask(front ? stencil.frontMask : stencil.backMask)
                .writeMask(front ? stencil.frontMask : stencil.backMask)
                .reference(front ? stencil.frontRef : stencil.backRef);
    }

    private static int mapStencilOp(RenderState.StencilOperation op) {
        if (op == null) {
            return VK_STENCIL_OP_KEEP;
        }
        switch (op) {
            case Zero:
                return VK_STENCIL_OP_ZERO;
            case Replace:
                return VK_STENCIL_OP_REPLACE;
            case Increment:
                return VK_STENCIL_OP_INCREMENT_AND_CLAMP;
            case IncrementWrap:
                return VK_STENCIL_OP_INCREMENT_AND_WRAP;
            case Decrement:
                return VK_STENCIL_OP_DECREMENT_AND_CLAMP;
            case DecrementWrap:
                return VK_STENCIL_OP_DECREMENT_AND_WRAP;
            case Invert:
                return VK_STENCIL_OP_INVERT;
            case Keep:
            default:
                return VK_STENCIL_OP_KEEP;
        }
    }

    private static int mapTestFunction(RenderState.TestFunction func) {
        if (func == null) {
            return VK_COMPARE_OP_ALWAYS;
        }
        switch (func) {
            case Never:
                return VK_COMPARE_OP_NEVER;
            case Less:
                return VK_COMPARE_OP_LESS;
            case Equal:
                return VK_COMPARE_OP_EQUAL;
            case LessOrEqual:
                return VK_COMPARE_OP_LESS_OR_EQUAL;
            case Greater:
                return VK_COMPARE_OP_GREATER;
            case GreaterOrEqual:
                return VK_COMPARE_OP_GREATER_OR_EQUAL;
            case NotEqual:
                return VK_COMPARE_OP_NOT_EQUAL;
            case Always:
            default:
                return VK_COMPARE_OP_ALWAYS;
        }
    }

    private static int mapBlendFactor(RenderState.BlendFunc factor, int fallback) {
        if (factor == null) {
            return fallback;
        }
        switch (factor) {
            case Zero:
                return VK_BLEND_FACTOR_ZERO;
            case One:
                return VK_BLEND_FACTOR_ONE;
            case Src_Color:
                return VK_BLEND_FACTOR_SRC_COLOR;
            case One_Minus_Src_Color:
                return VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
            case Dst_Color:
                return VK_BLEND_FACTOR_DST_COLOR;
            case One_Minus_Dst_Color:
                return VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
            case Src_Alpha:
                return VK_BLEND_FACTOR_SRC_ALPHA;
            case One_Minus_Src_Alpha:
                return VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            case Dst_Alpha:
                return VK_BLEND_FACTOR_DST_ALPHA;
            case One_Minus_Dst_Alpha:
                return VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
            case Src_Alpha_Saturate:
                return VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
            default:
                return fallback;
        }
    }

    private static int mapBlendEquation(RenderState.BlendEquation equation, int fallback) {
        if (equation == null) {
            return fallback;
        }
        switch (equation) {
            case Subtract:
                return VK_BLEND_OP_SUBTRACT;
            case ReverseSubtract:
                return VK_BLEND_OP_REVERSE_SUBTRACT;
            case Min:
                return VK_BLEND_OP_MIN;
            case Max:
                return VK_BLEND_OP_MAX;
            case Add:
            default:
                return VK_BLEND_OP_ADD;
        }
    }

    private static int mapBlendEquationAlpha(RenderState.BlendEquationAlpha equation, int inheritColorOp) {
        if (equation == null || equation == RenderState.BlendEquationAlpha.InheritColor) {
            return inheritColorOp;
        }
        switch (equation) {
            case Subtract:
                return VK_BLEND_OP_SUBTRACT;
            case ReverseSubtract:
                return VK_BLEND_OP_REVERSE_SUBTRACT;
            case Min:
                return VK_BLEND_OP_MIN;
            case Max:
                return VK_BLEND_OP_MAX;
            case Add:
            default:
                return VK_BLEND_OP_ADD;
        }
    }
}

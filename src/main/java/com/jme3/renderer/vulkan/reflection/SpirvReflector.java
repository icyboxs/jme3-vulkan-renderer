package com.jme3.renderer.vulkan.reflection;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_COMPUTE_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_GEOMETRY_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * SPIR-V 着色器反射器。
 *
 * <p>负责解析顶点、片段和计算着色器的 SPIR-V 字节码，提取描述符绑定、UBO 成员、
 * 阶段输入和 Push Constant 等反射信息，并合并为统一的 {@link VkReflectionResult}。
 */
public final class SpirvReflector {

    private static final Logger LOGGER = Logger.getLogger(SpirvReflector.class.getName());

    /**
     * 对顶点+片段着色器进行 SPIR-V 反射，合并两阶段的描述符绑定与 Push Constant 信息。
     *
     * @param vertSpv  顶点着色器的 SPIR-V 字节码，可为 null
     * @param fragSpv  片段着色器的 SPIR-V 字节码，可为 null
     * @param vertHash 顶点着色器的哈希值
     * @param fragHash 片段着色器的哈希值
     * @return 合并后的反射结果；若反射失败则返回空结果
     */
    public VkReflectionResult reflect(ByteBuffer vertSpv, ByteBuffer fragSpv,
            int vertHash, int fragHash) {
        return reflect(vertSpv, null, null, null, fragSpv,
                vertHash, 0, 0, 0, fragHash);
    }

    /**
     * 对五个图形阶段进行 SPIR-V 反射，合并所有阶段的描述符、UBO、
     * push constant 与阶段输入信息。
     */
    public VkReflectionResult reflect(ByteBuffer vertSpv, ByteBuffer tescSpv,
            ByteBuffer teseSpv, ByteBuffer geomSpv, ByteBuffer fragSpv,
            int vertHash, int tescHash, int teseHash, int geomHash, int fragHash) {
        try {
            List<VkReflectionResult.DescriptorBinding> allBindings = new ArrayList<>();
            List<VkReflectionResult.UboMember> allUboMembers = new ArrayList<>();
            List<VkReflectionResult.UboMember> allSsboMembers = new ArrayList<>();
            List<VkReflectionResult.UboMember> allPcMembers = new ArrayList<>();
            List<VkReflectionResult.StageInput> allStageInputs = new ArrayList<>();

            int pcSize = 0;
            int stageFlags = 0;

            if (vertSpv != null && vertSpv.remaining() > 0) {
                SpirvStageParser.StageResult r = SpirvStageParser.reflectStage(vertSpv, VK_SHADER_STAGE_VERTEX_BIT);
                allBindings.addAll(r.bindings);
                allUboMembers.addAll(r.uboMembers);
                allSsboMembers.addAll(r.ssboMembers);
                allPcMembers.addAll(r.pushConstantMembers);
                allStageInputs.addAll(r.stageInputs);
                pcSize = Math.max(pcSize, r.pushConstantSize);
                stageFlags |= VK_SHADER_STAGE_VERTEX_BIT;
            }
            if (tescSpv != null && tescSpv.remaining() > 0) {
                SpirvStageParser.StageResult r = SpirvStageParser.reflectStage(tescSpv,
                        VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT);
                allBindings.addAll(r.bindings);
                allUboMembers.addAll(r.uboMembers);
                allSsboMembers.addAll(r.ssboMembers);
                allPcMembers.addAll(r.pushConstantMembers);
                pcSize = Math.max(pcSize, r.pushConstantSize);
                stageFlags |= VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT;
            }
            if (teseSpv != null && teseSpv.remaining() > 0) {
                SpirvStageParser.StageResult r = SpirvStageParser.reflectStage(teseSpv,
                        VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT);
                allBindings.addAll(r.bindings);
                allUboMembers.addAll(r.uboMembers);
                allSsboMembers.addAll(r.ssboMembers);
                allPcMembers.addAll(r.pushConstantMembers);
                pcSize = Math.max(pcSize, r.pushConstantSize);
                stageFlags |= VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
            }
            if (geomSpv != null && geomSpv.remaining() > 0) {
                SpirvStageParser.StageResult r = SpirvStageParser.reflectStage(geomSpv,
                        VK_SHADER_STAGE_GEOMETRY_BIT);
                allBindings.addAll(r.bindings);
                allUboMembers.addAll(r.uboMembers);
                allSsboMembers.addAll(r.ssboMembers);
                allPcMembers.addAll(r.pushConstantMembers);
                pcSize = Math.max(pcSize, r.pushConstantSize);
                stageFlags |= VK_SHADER_STAGE_GEOMETRY_BIT;
            }
            if (fragSpv != null && fragSpv.remaining() > 0) {
                SpirvStageParser.StageResult r = SpirvStageParser.reflectStage(fragSpv, VK_SHADER_STAGE_FRAGMENT_BIT);
                allBindings.addAll(r.bindings);
                allUboMembers.addAll(r.uboMembers);
                allSsboMembers.addAll(r.ssboMembers);
                allPcMembers.addAll(r.pushConstantMembers);
                pcSize = Math.max(pcSize, r.pushConstantSize);
                stageFlags |= VK_SHADER_STAGE_FRAGMENT_BIT;
            }

            if (allBindings.isEmpty() && allStageInputs.isEmpty()) {
                return VkReflectionResult.empty(vertHash, fragHash);
            }

            List<VkReflectionResult.DescriptorBinding> mergedBindings = BindingMerger.mergeBindings(allBindings);
            List<VkReflectionResult.UboMember> mergedUboMembers = BindingMerger.dedupUboMembers(allUboMembers);
            List<VkReflectionResult.UboMember> mergedSsboMembers = BindingMerger.dedupUboMembers(allSsboMembers);
            List<VkReflectionResult.UboMember> mergedPcMembers = BindingMerger.dedupUboMembers(allPcMembers);
            if (Boolean.getBoolean("jme3.vulkan.debugPushConstants")) {
                System.out.println("[pc-reflect] vert=" + vertHash + " tesc=" + tescHash
                        + " tese=" + teseHash + " geom=" + geomHash + " frag=" + fragHash
                        + " members=" + mergedPcMembers.size()
                        + " size=" + pcSize);
                for (VkReflectionResult.UboMember m : mergedPcMembers) {
                    System.out.println("   pc " + m.memberName + " off=" + m.offset + " size=" + m.size);
                }
            }

            if (pcSize <= 0) {
                pcSize = 16;
            }
            pcSize = align4(Math.max(16, pcSize));

            List<VkPushConstantRangeInfo> pcs = Collections.singletonList(
                    new VkPushConstantRangeInfo(0, pcSize, stageFlags)
            );

            return new VkReflectionResult(vertHash, tescHash, teseHash, geomHash,
                    fragHash, 0,
                    mergedBindings, mergedUboMembers, mergedSsboMembers, pcs, allStageInputs, mergedPcMembers);
        } catch (Throwable t) {
            LOGGER.log(Level.SEVERE, "[SpirvReflector] real reflection failed.", t);
            return VkReflectionResult.empty(vertHash, fragHash);
        }
    }

    /**
     * 对计算着色器进行 SPIR-V 反射，提取描述符绑定和 Push Constant 信息。
     *
     * @param compSpv  计算着色器的 SPIR-V 字节码，可为 null
     * @param compHash 计算着色器的哈希值
     * @return 反射结果；若反射失败则返回空结果
     */
    public VkReflectionResult reflectCompute(ByteBuffer compSpv, int compHash) {
        try {
            List<VkReflectionResult.DescriptorBinding> allBindings = new ArrayList<>();
            List<VkReflectionResult.UboMember> allUboMembers = new ArrayList<>();
            List<VkReflectionResult.UboMember> allSsboMembers = new ArrayList<>();
            int pcSize = 0;

            if (compSpv != null && compSpv.remaining() > 0) {
                SpirvStageParser.StageResult r = SpirvStageParser.reflectStage(compSpv, VK_SHADER_STAGE_COMPUTE_BIT);
                allBindings.addAll(r.bindings);
                allUboMembers.addAll(r.uboMembers);
                allSsboMembers.addAll(r.ssboMembers);
                pcSize = r.pushConstantSize;
            }

            if (allBindings.isEmpty()) {
                return new VkReflectionResult(0, 0, compHash,
                        Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
            }

            List<VkReflectionResult.DescriptorBinding> mergedBindings = BindingMerger.mergeBindings(allBindings);
            List<VkReflectionResult.UboMember> mergedUboMembers = BindingMerger.dedupUboMembers(allUboMembers);

            pcSize = align4(Math.max(16, pcSize));

            List<VkPushConstantRangeInfo> pcs = Collections.singletonList(
                    new VkPushConstantRangeInfo(0, pcSize, VK_SHADER_STAGE_COMPUTE_BIT)
            );

            return new VkReflectionResult(0, 0, 0, 0, 0, compHash,
                    mergedBindings, mergedUboMembers, BindingMerger.dedupUboMembers(allSsboMembers),
                    pcs, Collections.emptyList(), Collections.emptyList());
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "[SpirvReflector] compute reflection failed.", t);
            return new VkReflectionResult(0, 0, compHash,
                    Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        }
    }

    /**
     * 仅对顶点着色器进行 SPIR-V 反射，只提取阶段输入（顶点属性）信息。
     *
     * @param vertSpv  顶点着色器的 SPIR-V 字节码，可为 null
     * @param vertHash 顶点着色器的哈希值
     * @return 仅包含阶段输入信息的反射结果；若反射失败则返回空结果
     */
    public VkReflectionResult reflectVertexOnly(ByteBuffer vertSpv, int vertHash) {
        try {
            List<VkReflectionResult.StageInput> stageInputs = new ArrayList<>();

            if (vertSpv != null && vertSpv.remaining() > 0) {
                SpirvStageParser.StageResult r = SpirvStageParser.reflectStage(vertSpv, VK_SHADER_STAGE_VERTEX_BIT);
                stageInputs.addAll(r.stageInputs);
            }

            return new VkReflectionResult(vertHash, 0, 0,
                    Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), stageInputs);
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "[SpirvReflector] vertex-only reflection failed.", t);
            return new VkReflectionResult(vertHash, 0, 0,
                    Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), Collections.emptyList());
        }
    }

    /**
     * 将数值向上对齐到 4 的倍数。
     */
    private static int align4(int v) {
        return (v + 3) & ~3;
    }
}

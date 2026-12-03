package com.jme3.renderer.vulkan.reflection;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.spvc.Spv;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * 单阶段 SPIR-V 反射解析器
 *
 * <p>从 {@link SpirvReflector} 中抽取，负责对单个着色器阶段（顶点/片元/计算）的 SPIR-V 二进制进行反射解析。
 * 提取 Descriptor 绑定、UBO 成员布局、Push Constant 大小以及顶点输入属性。
 *
 * <p>本类为包级私有，仅由 {@link SpirvReflector} 调用。
 */
final class SpirvStageParser {

    private static final Logger LOGGER = Logger.getLogger(SpirvStageParser.class.getName());

    private SpirvStageParser() {
    }

    /**
     * 对单个着色器阶段的 SPIR-V 二进制进行反射解析。
     *
     * @param spv SPIR-V 字节码
     * @param stageFlag 着色器阶段标志（VK_SHADER_STAGE_VERTEX_BIT 等）
     * @return 解析结果，包含绑定、UBO 成员、Push Constant 大小和阶段输入
     */
    static StageResult reflectStage(ByteBuffer spv, int stageFlag) {
        List<VkReflectionResult.DescriptorBinding> bindings = new ArrayList<>();
        List<VkReflectionResult.UboMember> uboMembers = new ArrayList<>();
        List<VkReflectionResult.UboMember> ssboMembers = new ArrayList<>();
        List<VkReflectionResult.UboMember> pushConstantMembers = new ArrayList<>();
        List<VkReflectionResult.StageInput> stageInputs = new ArrayList<>();
        int pushConstantSize = 0;

        ByteBuffer src = spv.duplicate();
        src.position(0);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            // 【创建 SPIRV-Cross 上下文】
            PointerBuffer pContext = stack.mallocPointer(1);
            check(Spvc.spvc_context_create(pContext), "spvc_context_create");
            long context = pContext.get(0);

            try {
                // 【解析 SPIR-V 字节码为 IR】
                PointerBuffer pIr = stack.mallocPointer(1);
                check(Spvc.spvc_context_parse_spirv(
                        context,
                        src.asIntBuffer(),
                        src.remaining() / 4,
                        pIr),
                        "spvc_context_parse_spirv");
                long ir = pIr.get(0);

                // 【创建编译器实例，BACKEND_NONE 表示仅用于反射】
                PointerBuffer pCompiler = stack.mallocPointer(1);
                check(Spvc.spvc_context_create_compiler(
                        context,
                        Spvc.SPVC_BACKEND_NONE,
                        ir,
                        Spvc.SPVC_CAPTURE_MODE_TAKE_OWNERSHIP,
                        pCompiler),
                        "spvc_context_create_compiler");
                long compiler = pCompiler.get(0);

                // 【提取着色器资源列表】
                PointerBuffer pResources = stack.mallocPointer(1);
                check(Spvc.spvc_compiler_create_shader_resources(compiler, pResources),
                        "spvc_compiler_create_shader_resources");
                long resources = pResources.get(0);

                reflectResourceList(compiler, resources,
                        Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER,
                        "UNIFORM_BUFFER_DYNAMIC", stageFlag, bindings);

                reflectResourceList(compiler, resources,
                        Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE,
                        "COMBINED_IMAGE_SAMPLER", stageFlag, bindings);

                reflectResourceList(compiler, resources,
                        Spvc.SPVC_RESOURCE_TYPE_SEPARATE_IMAGE,
                        "COMBINED_IMAGE_SAMPLER", stageFlag, bindings);

                reflectResourceList(compiler, resources,
                        Spvc.SPVC_RESOURCE_TYPE_STORAGE_BUFFER,
                        "STORAGE_BUFFER", stageFlag, bindings);

                reflectResourceList(compiler, resources,
                        Spvc.SPVC_RESOURCE_TYPE_STORAGE_IMAGE,
                        "STORAGE_IMAGE", stageFlag, bindings);

                pushConstantSize = reflectPushConstantMembers(compiler, resources, pushConstantMembers);
                // C9：UBO 与 SSBO 的成员/偏移枚举走同一条 std140 提取路径，但落在两个列表——
                // ssboMembers 不得混入 uboMembers（VkUboLayout.fromReflection 只吃后者，
                // 现有布局/打包输出必须逐字节不变（ShaderPipelineTest 的 std140 翻转用例钉住）。
                reflectBlockMembers(compiler, resources, Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER,
                        "UBO", uboMembers);
                reflectBlockMembers(compiler, resources, Spvc.SPVC_RESOURCE_TYPE_STORAGE_BUFFER,
                        "SSBO", ssboMembers);

                if (stageFlag == VK_SHADER_STAGE_VERTEX_BIT) {
                    reflectStageInputs(compiler, resources, stageInputs);
                }
            } finally {
                Spvc.spvc_context_destroy(context);
            }
        }

        return new StageResult(bindings, uboMembers, ssboMembers, pushConstantMembers,
                pushConstantSize, stageInputs);
    }

    /**
     * 提取 push constant 块内每个成员的内存布局。
     *
     * <p>生成的 {@link VkReflectionResult.UboMember} 使用 {@code set = -1}、{@code binding = -1}
     * 表示它不属于任何描述符集。</p>
     */
    private static int reflectPushConstantMembers(long compiler, long resources,
            List<VkReflectionResult.UboMember> out) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pList = stack.mallocPointer(1);
            PointerBuffer pCount = stack.mallocPointer(1);

            int rc = Spvc.spvc_resources_get_resource_list_for_type(
                    resources, Spvc.SPVC_RESOURCE_TYPE_PUSH_CONSTANT, pList, pCount);
            if (rc != Spvc.SPVC_SUCCESS) {
                return 0;
            }

            int count = (int) pCount.get(0);
            if (count <= 0) {
                return 0;
            }

            SpvcReflectedResource.Buffer list = SpvcReflectedResource.create(pList.get(0), count);
            int maxEnd = 0;
            for (int rIdx = 0; rIdx < count; rIdx++) {
                SpvcReflectedResource r = list.get(rIdx);
                int structTypeId = resolveStructTypeId(compiler, r);
                if (structTypeId == 0) {
                    continue;
                }
                long typeHandle = Spvc.spvc_compiler_get_type_handle(compiler, structTypeId);
                if (typeHandle == 0L) {
                    continue;
                }
                String blockName = r.nameString();
                if (blockName == null || blockName.isEmpty()) {
                    blockName = "PushConstant";
                }

                int memberCount = Spvc.spvc_type_get_num_member_types(typeHandle);
                for (int i = 0; i < memberCount; i++) {
                    String memberName;
                    try {
                        memberName = Spvc.spvc_compiler_get_member_name(compiler, structTypeId, i);
                        if (memberName == null || memberName.isEmpty()) {
                            memberName = "member_" + i;
                        }
                    } catch (Throwable t) {
                        memberName = "member_" + i;
                    }

                    IntBuffer pOff = stack.mallocInt(1);
                    if (Spvc.spvc_compiler_type_struct_member_offset(compiler, typeHandle, i, pOff)
                            != Spvc.SPVC_SUCCESS) {
                        continue;
                    }

                    int size = -1;
                    try {
                        PointerBuffer pSize = stack.mallocPointer(1);
                        if (Spvc.spvc_compiler_get_declared_struct_member_size(
                                compiler, typeHandle, i, pSize) == Spvc.SPVC_SUCCESS) {
                            long sz = pSize.get(0);
                            size = (int) Math.min(sz, Integer.MAX_VALUE);
                        }
                    } catch (Throwable ignored) {
                        // 保留 size = -1
                    }

                    int memberBaseType = 0;
                    int memberVecSize = 1;
                    int memberColumns = 1;
                    int memberArraySize = 1;
                    int memberArrayStride = 0;
                    try {
                        int memberTypeId = Spvc.spvc_type_get_member_type(typeHandle, i);
                        long memberType = Spvc.spvc_compiler_get_type_handle(compiler, memberTypeId);
                        if (memberType != 0L) {
                            int dims = Spvc.spvc_type_get_num_array_dimensions(memberType);
                            if (dims > 0) {
                                memberArraySize = Math.max(1,
                                        Spvc.spvc_type_get_array_dimension(memberType, 0));
                                IntBuffer pStride = stack.mallocInt(1);
                                if (Spvc.spvc_compiler_type_struct_member_array_stride(
                                        compiler, typeHandle, i, pStride) == Spvc.SPVC_SUCCESS) {
                                    memberArrayStride = pStride.get(0);
                                }
                            }
                            long elementType = Spvc.spvc_compiler_get_type_handle(
                                    compiler, Spvc.spvc_type_get_base_type_id(memberType));
                            if (elementType != 0L) {
                                memberBaseType = Spvc.spvc_type_get_basetype(elementType);
                                memberVecSize = Math.max(1, Spvc.spvc_type_get_vector_size(elementType));
                                memberColumns = Math.max(1, Spvc.spvc_type_get_columns(elementType));
                            }
                        }
                    } catch (Throwable ignored) {
                        // 退化为紧密 float 拷贝
                    }

                    int offset = pOff.get(0);
                    if (size > 0 && offset + size > maxEnd) {
                        maxEnd = offset + size;
                    }
                    out.add(new VkReflectionResult.UboMember(blockName, memberName,
                            offset, size, -1, -1,
                            memberBaseType, memberVecSize, memberColumns,
                            memberArraySize, memberArrayStride));
                }
            }
            return maxEnd;
        } catch (Throwable t) {
            LOGGER.log(Level.FINE, "[SpirvStageParser] reflectPushConstantMembers failed", t);
            return 0;
        }
    }

    /**
     * 解析 push constant 资源的 struct 类型 id。
     *
     * <p>无名块（{@code layout(push_constant) uniform { ... };}）在部分 SPIRV-Cross
     * 版本里 {@code base_type_id} 不可靠，因此这里先验证句柄确实是带成员的 struct，
     * 失败再从指针类型取 pointee。取不到就返回 0，调用方跳过——绝不把无效 id
     * 传给 {@code spvc_compiler_*}（会直接段错误）。</p>
     */
    private static int resolveStructTypeId(long compiler, SpvcReflectedResource r) {
        int baseTypeId = r.base_type_id();
        if (baseTypeId != 0) {
            long handle = Spvc.spvc_compiler_get_type_handle(compiler, baseTypeId);
            if (handle != 0L && Spvc.spvc_type_get_num_member_types(handle) > 0) {
                return baseTypeId;
            }
        }
        long ptrHandle = Spvc.spvc_compiler_get_type_handle(compiler, r.type_id());
        if (ptrHandle != 0L) {
            int pointeeId = Spvc.spvc_type_get_base_type_id(ptrHandle);
            if (pointeeId != 0) {
                long handle = Spvc.spvc_compiler_get_type_handle(compiler, pointeeId);
                if (handle != 0L && Spvc.spvc_type_get_num_member_types(handle) > 0) {
                    return pointeeId;
                }
            }
        }
        return 0;
    }

    private static void reflectResourceList(long compiler, long resources,
            int resourceType, String mappedType, int stageFlag,
            List<VkReflectionResult.DescriptorBinding> out) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pList = stack.mallocPointer(1);
            PointerBuffer pCount = stack.mallocPointer(1);

            check(Spvc.spvc_resources_get_resource_list_for_type(
                    resources, resourceType, pList, pCount),
                    "spvc_resources_get_resource_list_for_type");

            int count = (int) pCount.get(0);
            if (count <= 0) {
                return;
            }

            SpvcReflectedResource.Buffer list = SpvcReflectedResource.create(pList.get(0), count);
            for (int i = 0; i < count; i++) {
                SpvcReflectedResource r = list.get(i);
                int id = r.id();
                int set = Spvc.spvc_compiler_get_decoration(compiler, id, Spv.SpvDecorationDescriptorSet);
                int binding = Spvc.spvc_compiler_get_decoration(compiler, id, Spv.SpvDecorationBinding);
                String name = r.nameString();
                if (name == null || name.isEmpty()) {
                    name = "set" + set + "_binding" + binding;
                }

                int imageViewType = org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D;
                boolean depthCompare = false;
                int descriptorCount = 1;
                try {
                    long typeHandle = Spvc.spvc_compiler_get_type_handle(compiler, r.type_id());
                    if (typeHandle != 0L) {
                        // 采样器数组（uniform sampler2D m_Tex[4]）在 SPIR-V 里是数组类型，
                        // 一个 binding 对应 descriptorCount = N 个描述符。
                        int dims = Spvc.spvc_type_get_num_array_dimensions(typeHandle);
                        if (dims > 0) {
                            int size = Spvc.spvc_type_get_array_dimension(typeHandle, 0);
                            if (size > 0) {
                                descriptorCount = size;
                            }
                            long baseType = Spvc.spvc_compiler_get_type_handle(compiler,
                                    Spvc.spvc_type_get_base_type_id(typeHandle));
                            if (baseType != 0L) {
                                typeHandle = baseType;
                            }
                        }
                        if (mappedType.contains("IMAGE")) {
                            imageViewType = toImageViewType(Spvc.spvc_type_get_image_dimension(typeHandle));
                            depthCompare = Spvc.spvc_type_get_image_is_depth(typeHandle);
                        }
                    }
                } catch (Throwable ignored) {
                    // 反射图像维度/数组维度失败时退回 2D + 单描述符
                }

                // C12（设计定稿项 3）：normalizer 发射的实例块（名字 = VkPerDrawInst）
                // 走 STORAGE_BUFFER_DYNAMIC——保住 binder 的就地 dynamicOffset 改写快路径，
                // 合并 run 用 [base, base+N×stride)，逐 draw 用 [base, base+stride)。
                // 其余 SSBO（应用 BufferObject、compute 存储缓冲）保持静态 STORAGE_BUFFER。
                String mapped = mappedType;
                if (Spvc.SPVC_RESOURCE_TYPE_STORAGE_BUFFER == resourceType
                        && isInstanceSsboName(name)) {
                    mapped = "STORAGE_BUFFER_DYNAMIC";
                }

                out.add(new VkReflectionResult.DescriptorBinding(set, binding, mapped, stageFlag, name,
                        imageViewType, depthCompare, descriptorCount));
            }
        }
    }

    /**
     * 将 SPIRV-Cross 的 {@code spvc_image_dimension} 映射为 Vulkan 视图类型。
     *
     * <p>SPIRV-Cross 的枚举顺序为 1D=0, 2D=1, 3D=2, CUBE=3, 2D_ARRAY=4, CUBE_ARRAY=5。</p>
     */
    private static int toImageViewType(int spvcDim) {
        switch (spvcDim) {
            case 0:
                return org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_1D;
            case 2:
                return org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_3D;
            case 3:
                return org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE;
            case 4:
                return org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D_ARRAY;
            case 5:
                return org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE_ARRAY;
            default:
                return org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D;
        }
    }

    /**
     * 提取块（uniform 或 buffer）内每个成员变量的内存布局（名称、绝对偏移量、大小）。
     *
     * <p>C9 起由 {@code reflectUboMembers} 泛化而来：同一套提取逻辑按 {@code resourceType}
     * 分别喂给 {@code SPVC_RESOURCE_TYPE_UNIFORM_BUFFER}（union UBO，行为与历史逐字节一致）
     * 和 {@code SPVC_RESOURCE_TYPE_STORAGE_BUFFER}（Layer 3 实例 SSBO 的成员枚举，见
     * {@code ShaderPipelineTest} 的 std140 翻转用例）。显式 {@code layout(std140)} 的 buffer 块
     * 反射出的偏移表与 uniform 块<b>完全相等</b>（{@code ShaderPipelineTest} 的翻转用例钉住）；
     * 缺省 buffer 布局是 std430，步长不同——normalizer 发射 SSBO 时必须写显式 std140。</p>
     */
    private static void reflectBlockMembers(long compiler, long resources,
            int resourceType, String fallbackBlockName,
            List<VkReflectionResult.UboMember> out) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pList = stack.mallocPointer(1);
            PointerBuffer pCount = stack.mallocPointer(1);

            int rc = Spvc.spvc_resources_get_resource_list_for_type(
                    resources, resourceType, pList, pCount);
            if (rc != Spvc.SPVC_SUCCESS) {
                return;
            }

            int count = (int) pCount.get(0);
            if (count <= 0) {
                return;
            }

            SpvcReflectedResource.Buffer list = SpvcReflectedResource.create(pList.get(0), count);
            for (int rIdx = 0; rIdx < count; rIdx++) {
                SpvcReflectedResource r = list.get(rIdx);
                int id = r.id();
                int set = Spvc.spvc_compiler_get_decoration(compiler, id, Spv.SpvDecorationDescriptorSet);
                int binding = Spvc.spvc_compiler_get_decoration(compiler, id, Spv.SpvDecorationBinding);

                int baseTypeId = r.base_type_id();
                String blockName = r.nameString();
                if (blockName == null || blockName.isEmpty()) {
                    blockName = fallbackBlockName;
                }

                long typeHandle = Spvc.spvc_compiler_get_type_handle(compiler, baseTypeId);
                if (typeHandle == 0L) {
                    continue;
                }

                int memberCount = Spvc.spvc_type_get_num_member_types(typeHandle);
                if (memberCount <= 0) {
                    continue;
                }

                // C10 下探（一层，非递归，且<b>仅对 STORAGE_BUFFER</b>，远端审阅修正）：
                // 实例 SSBO 的发射形态是 buffer VkPerDrawInst { VkPerDrawInstData vkInstData[]; }。
                // 块只有一个成员、且它是“带成员的 struct 的数组”时，摊平成元素 struct 的字段表
                // ——偏移即 per-instance 偏移。UNIFORM_BUFFER 绝不下探：一个
                // “uniform Blk { Data arr[2]; }”形态的应用 UBO 若被摊平，uboMembers 会变，
                // 破坏“现有输出逐字节不变”的承诺（下探前该路径平铺报告唯一成员 arr@0）。
                if (memberCount == 1 && resourceType == Spvc.SPVC_RESOURCE_TYPE_STORAGE_BUFFER) {
                    int mTypeId = Spvc.spvc_type_get_member_type(typeHandle, 0);
                    long mHandle = mTypeId != 0
                            ? Spvc.spvc_compiler_get_type_handle(compiler, mTypeId) : 0L;
                    if (mHandle != 0L && Spvc.spvc_type_get_num_array_dimensions(mHandle) > 0) {
                        int elemTypeId = Spvc.spvc_type_get_base_type_id(mHandle);
                        long elemHandle = elemTypeId != 0
                                ? Spvc.spvc_compiler_get_type_handle(compiler, elemTypeId) : 0L;
                        if (elemHandle != 0L
                                && Spvc.spvc_type_get_num_member_types(elemHandle) > 0) {
                            reflectMembersOf(compiler, elemTypeId, elemHandle,
                                    blockName, set, binding, stack, out);
                            continue;
                        }
                    }
                }

                reflectMembersOf(compiler, baseTypeId, typeHandle, blockName, set, binding,
                        stack, out);
            }
        } catch (Throwable t) {
        }
    }

    /** 枚举一个 struct（块本体或下探后的元素类型）的全部成员布局。 */
    private static void reflectMembersOf(long compiler, int structTypeId, long structTypeHandle,
            String blockName, int set, int binding, MemoryStack stack,
            List<VkReflectionResult.UboMember> out) {
        int memberCount = Spvc.spvc_type_get_num_member_types(structTypeHandle);
        for (int i = 0; i < memberCount; i++) {
            String memberName;
            try {
                memberName = Spvc.spvc_compiler_get_member_name(compiler, structTypeId, i);
                if (memberName == null || memberName.isEmpty()) {
                    memberName = "member_" + i;
                }
            } catch (Throwable t) {
                memberName = "member_" + i;
            }

            IntBuffer pOff = stack.mallocInt(1);
            int rcOff = Spvc.spvc_compiler_type_struct_member_offset(
                    compiler, structTypeHandle, i, pOff);
            if (rcOff != Spvc.SPVC_SUCCESS) {
                continue;
            }

            int rawOffset = pOff.get(0);
            int size = -1;
            try {
                PointerBuffer pSize = stack.mallocPointer(1);
                int rcSize = Spvc.spvc_compiler_get_declared_struct_member_size(
                        compiler, structTypeHandle, i, pSize);
                if (rcSize == Spvc.SPVC_SUCCESS) {
                    long sz = pSize.get(0);
                    if (sz > Integer.MAX_VALUE) {
                        sz = Integer.MAX_VALUE;
                    }
                    size = (int) sz;
                }
            } catch (Throwable ignored) {
            }

            int memberBaseType = 0;
            int memberVecSize = 1;
            int memberColumns = 1;
            int memberArraySize = 1;
            int memberArrayStride = 0;
            try {
                int memberTypeId = Spvc.spvc_type_get_member_type(structTypeHandle, i);
                long memberType = Spvc.spvc_compiler_get_type_handle(compiler, memberTypeId);
                if (memberType != 0L) {
                    int dims = Spvc.spvc_type_get_num_array_dimensions(memberType);
                    if (dims > 0) {
                        memberArraySize = Math.max(1, Spvc.spvc_type_get_array_dimension(memberType, 0));
                        IntBuffer pStride = stack.mallocInt(1);
                        if (Spvc.spvc_compiler_type_struct_member_array_stride(
                                compiler, structTypeHandle, i, pStride) == Spvc.SPVC_SUCCESS) {
                            memberArrayStride = pStride.get(0);
                        }
                    }
                    int elementTypeId = Spvc.spvc_type_get_base_type_id(memberType);
                    long elementType = Spvc.spvc_compiler_get_type_handle(compiler, elementTypeId);
                    if (elementType != 0L) {
                        memberBaseType = Spvc.spvc_type_get_basetype(elementType);
                        memberVecSize = Math.max(1, Spvc.spvc_type_get_vector_size(elementType));
                        memberColumns = Math.max(1, Spvc.spvc_type_get_columns(elementType));
                    }
                }
            } catch (Throwable ignored) {
                // 反射元数据失败时退化为“紧密 float 拷贝”的旧行为
            }

            out.add(new VkReflectionResult.UboMember(blockName, memberName, rawOffset, size,
                    set, binding,
                    memberBaseType, memberVecSize, memberColumns, memberArraySize, memberArrayStride));
        }
    }

    private static void reflectStageInputs(long compiler, long resources,
            List<VkReflectionResult.StageInput> out) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pList = stack.mallocPointer(1);
            PointerBuffer pCount = stack.mallocPointer(1);

            check(Spvc.spvc_resources_get_resource_list_for_type(
                    resources, Spvc.SPVC_RESOURCE_TYPE_STAGE_INPUT, pList, pCount),
                    "spvc_resources_get_resource_list_for_type(stage_input)");

            int count = (int) pCount.get(0);
            if (count <= 0) {
                return;
            }

            SpvcReflectedResource.Buffer list = SpvcReflectedResource.create(pList.get(0), count);
            for (int i = 0; i < count; i++) {
                SpvcReflectedResource r = list.get(i);
                int id = r.id();
                int location = Spvc.spvc_compiler_get_decoration(compiler, id, Spv.SpvDecorationLocation);
                String name = r.nameString();
                if (name == null || name.isEmpty()) {
                    name = "stageInput_" + location;
                }
                int typeId = r.type_id();
                int components = getVectorComponentCount(compiler, typeId);
                int baseType = getBaseType(compiler, typeId);
                out.add(new VkReflectionResult.StageInput(location, name, components, baseType));
            }
            out.sort((a, b) -> Integer.compare(a.location, b.location));
        } catch (Throwable t) {
            LOGGER.log(Level.FINE, "[SpirvStageParser] reflectStageInputs failed", t);
        }
    }

    private static int getVectorComponentCount(long compiler, int typeId) {
        try {
            long typeHandle = Spvc.spvc_compiler_get_type_handle(compiler, typeId);
            if (typeHandle == 0L) {
                return 1;
            }
            int columns = Spvc.spvc_type_get_columns(typeHandle);
            int vecSize = Spvc.spvc_type_get_vector_size(typeHandle);
            return columns * vecSize;
        } catch (Throwable t) {
            return 1;
        }
    }

    private static int getBaseType(long compiler, int typeId) {
        try {
            long typeHandle = Spvc.spvc_compiler_get_type_handle(compiler, typeId);
            if (typeHandle == 0L) {
                return 0;
            }
            return Spvc.spvc_type_get_basetype(typeHandle);
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * C12：识别实例 SSBO 的反射名。SPIRV-Cross 对 {@code buffer BlockName { ... } instName[];}
     * 报哪个名字（块名 / 实例名 / 类型名）不保证跨版本一致，故三个候选全匹配——
     * 它们都是本后端保留名（{@code VkPerDrawInst}/{@code vkInstData}/{@code VkPerDrawInstData}），
     * 应用 SSBO 不可能撞上。
     */
    private static boolean isInstanceSsboName(String name) {
        return com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.INSTANCE_SSBO_BLOCK_NAME.equals(name)
                || com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.INSTANCE_SSBO_VAR_NAME.equals(name)
                || com.jme3.renderer.vulkan.shader.VulkanShaderNormalizer.INSTANCE_SSBO_STRUCT_NAME.equals(name);
    }

    static void check(int result, String api) {
        if (result != Spvc.SPVC_SUCCESS) {
            throw new IllegalStateException(api + " failed, code=" + result);
        }
    }

    /**
     * 单阶段反射结果的中间承载结构。
     */
    static final class StageResult {
        final List<VkReflectionResult.DescriptorBinding> bindings;
        final List<VkReflectionResult.UboMember> uboMembers;
        /** C9：std140/默认布局 buffer 块的成员枚举（与 uboMembers 严格分列表）。 */
        final List<VkReflectionResult.UboMember> ssboMembers;
        final List<VkReflectionResult.UboMember> pushConstantMembers;
        final int pushConstantSize;
        final List<VkReflectionResult.StageInput> stageInputs;

        StageResult(List<VkReflectionResult.DescriptorBinding> bindings,
                List<VkReflectionResult.UboMember> uboMembers,
                List<VkReflectionResult.UboMember> ssboMembers,
                List<VkReflectionResult.UboMember> pushConstantMembers,
                int pushConstantSize,
                List<VkReflectionResult.StageInput> stageInputs) {
            this.bindings = bindings;
            this.uboMembers = uboMembers;
            this.ssboMembers = ssboMembers;
            this.pushConstantMembers = pushConstantMembers;
            this.pushConstantSize = pushConstantSize;
            this.stageInputs = stageInputs;
        }
    }
}

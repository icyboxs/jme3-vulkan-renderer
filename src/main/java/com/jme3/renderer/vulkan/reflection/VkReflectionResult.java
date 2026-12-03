package com.jme3.renderer.vulkan.reflection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Vulkan 着色器反射结果封装类。
 * * <p>本类作为一个不可变的元数据容器，承载了从 SPIR-V 二进制数据中提取的全部布局信息。
 * 引擎通过这些信息来动态创建 VkDescriptorSetLayout、VkPipelineLayout，
 * 以及在运行时正确填充 UBO（Uniform Buffer Object）的内存数据。</p>
 */
public final class VkReflectionResult {

    /** 顶点着色器（Vertex Shader）的源码/字节码哈希值 */
    public final int vertSpvHash;
    /** 细分控制着色器（Tessellation Control）的哈希值 */
    public final int tescSpvHash;
    /** 细分求值着色器（Tessellation Evaluation）的哈希值 */
    public final int teseSpvHash;
    /** 几何着色器（Geometry Shader）的哈希值 */
    public final int geomSpvHash;
    /** 片元着色器（Fragment Shader）的源码/字节码哈希值 */
    public final int fragSpvHash;
    /** 计算着色器（Compute Shader）的源码/字节码哈希值 */
    public final int compSpvHash;

    /** 解析出的所有 Descriptor 绑定项列表（如 UBO, Sampler, SSBO 等） */
    public final List<DescriptorBinding> descriptorBindings;
    /** 解析出的 Push Constant 范围信息列表 */
    public final List<VkPushConstantRangeInfo> pushConstantRanges;
    /** 解析出的所有 UBO 内部成员变量的内存布局列表 */
    public final List<UboMember> uboMembers;

    /**
     * 解析出的 SSBO（{@code buffer} 块）成员布局列表（C9）。
     *
     * <p>与 {@link #uboMembers} 严格分离：{@code VkUboLayout.fromReflection} 只吃
     * {@code uboMembers}，现有布局推导/打包输出因此逐字节不变。Layer 3 的实例 SSBO
     * 变体（C10 的 {@code #define VULKAN_INSTANCE_SSBO} 门控）从这里取成员表，
     * {@code layout(std140)} buffer 块的偏移与 uniform 表逐字节相等
     * （{@code ShaderPipelineTest} 的翻转用例钉住）。</p>
     */
    public final List<UboMember> ssboMembers;

    /** 解析出的 push constant 块成员布局（{@code set}/{@code binding} 恒为 -1）。 */
    public final List<UboMember> pushConstantMembers;

    /** 解析出的顶点着色器 Stage Input（顶点输入属性）列表 */
    public final List<StageInput> stageInputs;

    /**
     * 全参构造方法
     */
    public VkReflectionResult(int vertSpvHash,
            int fragSpvHash,
            int compSpvHash,
            List<DescriptorBinding> descriptorBindings,
            List<UboMember> uboMembers,
            List<VkPushConstantRangeInfo> pushConstantRanges) {
        this(vertSpvHash, fragSpvHash, compSpvHash, descriptorBindings, uboMembers, pushConstantRanges, Collections.emptyList());
    }

    /**
     * 全参构造方法（包含 stageInputs）
     */
    public VkReflectionResult(int vertSpvHash,
            int fragSpvHash,
            int compSpvHash,
            List<DescriptorBinding> descriptorBindings,
            List<UboMember> uboMembers,
            List<VkPushConstantRangeInfo> pushConstantRanges,
            List<StageInput> stageInputs) {
        this(vertSpvHash, fragSpvHash, compSpvHash, descriptorBindings, uboMembers,
                pushConstantRanges, stageInputs, Collections.emptyList());
    }

    /**
     * 全参构造方法（包含 push constant 成员布局）。
     */
    public VkReflectionResult(int vertSpvHash,
            int fragSpvHash,
            int compSpvHash,
            List<DescriptorBinding> descriptorBindings,
            List<UboMember> uboMembers,
            List<VkPushConstantRangeInfo> pushConstantRanges,
            List<StageInput> stageInputs,
            List<UboMember> pushConstantMembers) {
        this(vertSpvHash, 0, 0, 0, fragSpvHash, compSpvHash,
                descriptorBindings, uboMembers, pushConstantRanges,
                stageInputs, pushConstantMembers);
    }

    /**
     * 全参构造方法（包含五阶段图形 hash）。
     */
    public VkReflectionResult(int vertSpvHash,
            int tescSpvHash,
            int teseSpvHash,
            int geomSpvHash,
            int fragSpvHash,
            int compSpvHash,
            List<DescriptorBinding> descriptorBindings,
            List<UboMember> uboMembers,
            List<VkPushConstantRangeInfo> pushConstantRanges,
            List<StageInput> stageInputs,
            List<UboMember> pushConstantMembers) {
        this(vertSpvHash, tescSpvHash, teseSpvHash, geomSpvHash, fragSpvHash, compSpvHash,
                descriptorBindings, uboMembers, Collections.emptyList(),
                pushConstantRanges, stageInputs, pushConstantMembers);
    }

    /**
     * 全参构造方法（含 C9 的 SSBO 成员表）。
     */
    public VkReflectionResult(int vertSpvHash,
            int tescSpvHash,
            int teseSpvHash,
            int geomSpvHash,
            int fragSpvHash,
            int compSpvHash,
            List<DescriptorBinding> descriptorBindings,
            List<UboMember> uboMembers,
            List<UboMember> ssboMembers,
            List<VkPushConstantRangeInfo> pushConstantRanges,
            List<StageInput> stageInputs,
            List<UboMember> pushConstantMembers) {
        this.vertSpvHash = vertSpvHash;
        this.tescSpvHash = tescSpvHash;
        this.teseSpvHash = teseSpvHash;
        this.geomSpvHash = geomSpvHash;
        this.fragSpvHash = fragSpvHash;
        this.compSpvHash = compSpvHash;
        // 进行防御性拷贝，确保上层拿到的结果集是严格只读且线程安全的
        this.descriptorBindings = immutableCopy(descriptorBindings);
        this.uboMembers = immutableCopy(uboMembers);
        this.ssboMembers = immutableCopy(ssboMembers);
        this.pushConstantRanges = immutableCopy(pushConstantRanges);
        this.stageInputs = immutableCopy(stageInputs);
        this.pushConstantMembers = immutableCopy(pushConstantMembers);
    }

    /**
     * 工厂方法：创建一个空的反射结果对象。
     * 常用于着色器内部没有任何外部资源绑定，或者反射过程发生异常时的降级 Fallback。
     */
    public static VkReflectionResult empty(int vertSpvHash, int fragSpvHash) {
        return new VkReflectionResult(
                vertSpvHash,
                fragSpvHash,
                0,
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList()
        );
    }

    /**
     * 内部辅助方法：将传入的列表转换为一个不可修改的（Unmodifiable）独立新列表
     */
    private static <T> List<T> immutableCopy(List<T> in) {
        if (in == null || in.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<>(in));
    }

    /**
     * 内部静态类：描述一个 Descriptor 绑定项。
     * 对应 GLSL 中的 `layout(set = X, binding = Y) uniform ...`
     */
    public static final class DescriptorBinding {

        /** 所属的 Descriptor Set 索引（即第几个大组） */
        public final int set;
        /** 在当前 Set 内部的 Binding 槽位编号（即组内第几个通道） */
        public final int binding;
        /** 映射到引擎层面的资源类型字符串标识（如 "UNIFORM_BUFFER_DYNAMIC", "COMBINED_IMAGE_SAMPLER"） */
        public final String type;
        /** 作用的着色器阶段掩码（Bitmask），如 VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT */
        public final int stageFlags;
        /** 变量在着色器源码中的原始名称（若无则自动转换为 setX_bindingY 形式） */
        public final String name;
        /** 图像视图类型（VK_IMAGE_VIEW_TYPE_*），用于选择正确的占位纹理/创建视图 */
        public final int imageViewType;
        /** 是否为深度比较采样器（sampler2DShadow 等） */
        public final boolean depthCompare;
        /**
         * 描述符数量：{@code uniform sampler2D m_Tex[4]} 为 4，普通绑定为 1。
         * 对应 {@code VkDescriptorSetLayoutBinding.descriptorCount}。
         */
        public final int descriptorCount;

        public DescriptorBinding(int set, int binding, String type, int stageFlags, String name) {
            this(set, binding, type, stageFlags, name,
                    org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D, false, 1);
        }

        public DescriptorBinding(int set, int binding, String type, int stageFlags, String name,
                int imageViewType, boolean depthCompare) {
            this(set, binding, type, stageFlags, name, imageViewType, depthCompare, 1);
        }

        public DescriptorBinding(int set, int binding, String type, int stageFlags, String name,
                int imageViewType, boolean depthCompare, int descriptorCount) {
            this.set = set;
            this.binding = binding;
            this.type = type;
            this.stageFlags = stageFlags;
            this.name = name;
            this.imageViewType = imageViewType;
            this.depthCompare = depthCompare;
            this.descriptorCount = Math.max(1, descriptorCount);
        }

        @Override
        public String toString() {
            return "DescriptorBinding{set=" + set
                    + ", binding=" + binding
                    + ", type='" + type + '\''
                    + ", stageFlags=" + stageFlags
                    + ", name='" + name + '\''
                    + ", descriptorCount=" + descriptorCount + '}';
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof DescriptorBinding)) {
                return false;
            }
            DescriptorBinding that = (DescriptorBinding) o;
            return set == that.set
                    && binding == that.binding
                    && stageFlags == that.stageFlags
                    && imageViewType == that.imageViewType
                    && depthCompare == that.depthCompare
                    && descriptorCount == that.descriptorCount
                    && Objects.equals(type, that.type)
                    && Objects.equals(name, that.name);
        }

        @Override
        public int hashCode() {
            return Objects.hash(set, binding, type, stageFlags, name, imageViewType,
                    depthCompare, descriptorCount);
        }
    }

    /**
     * 内部静态类：描述 UBO（Uniform Buffer）内的单个成员变量。
     * 用来指引 CPU 端的数据应该写入到缓冲区的什么物理位置。
     */
    public static final class UboMember {

        public final String blockName;
        public final String memberName;
        public final int offset;
        public final int size;
        public final int set;
        public final int binding;
        /** SPIR-V 基础类型（{@code Spvc.SPVC_BASETYPE_*}）。 */
        public final int baseType;
        /** 向量分量数（标量为 1）。 */
        public final int vecSize;
        /** 矩阵列数（非矩阵为 1）。 */
        public final int columns;
        /** 数组元素个数（非数组为 1）。 */
        public final int arraySize;
        /** 数组元素字节步长（非数组为 0）。std140 下 vec3[]/float[] 通常为 16。 */
        public final int arrayStride;

        public UboMember(String blockName, String memberName, int offset, int size, int set, int binding) {
            this(blockName, memberName, offset, size, set, binding, 0, 1, 1, 1, 0);
        }

        public UboMember(String blockName, String memberName, int offset, int size, int set, int binding,
                int baseType, int vecSize, int columns, int arraySize, int arrayStride) {
            this.blockName = blockName;
            this.memberName = memberName;
            this.offset = offset;
            this.size = size;
            this.set = set;
            this.binding = binding;
            this.baseType = baseType;
            this.vecSize = Math.max(1, vecSize);
            this.columns = Math.max(1, columns);
            this.arraySize = Math.max(1, arraySize);
            this.arrayStride = Math.max(0, arrayStride);
        }

        /** 单个数组元素的 float 数（矩阵按列紧密存储，不含 std140 填充）。 */
        public int elementFloats() {
            return vecSize * columns;
        }

        @Override
        public String toString() {
            return "UboMember{block='" + blockName + '\''
                    + ", member='" + memberName + '\''
                    + ", offset=" + offset
                    + ", size=" + size
                    + ", set=" + set
                    + ", binding=" + binding
                    + ", baseType=" + baseType
                    + ", vecSize=" + vecSize
                    + ", columns=" + columns
                    + ", arraySize=" + arraySize
                    + ", arrayStride=" + arrayStride + "}";
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof UboMember)) {
                return false;
            }
            UboMember that = (UboMember) o;
            return offset == that.offset
                    && size == that.size
                    && set == that.set
                    && binding == that.binding
                    && baseType == that.baseType
                    && vecSize == that.vecSize
                    && columns == that.columns
                    && arraySize == that.arraySize
                    && arrayStride == that.arrayStride
                    && Objects.equals(blockName, that.blockName)
                    && Objects.equals(memberName, that.memberName);
        }

        @Override
        public int hashCode() {
            return Objects.hash(blockName, memberName, offset, size, set, binding,
                    baseType, vecSize, columns, arraySize, arrayStride);
        }
    }

    /**
     * 内部静态类：描述顶点着色器的 Stage Input（顶点输入属性）。
     * 对应 GLSL 中的 `layout(location = X) in TYPE NAME;`
     */
    public static final class StageInput {

        /** 着色器中的 location 值 */
        public final int location;
        /** 变量名称（如 "inPosition", "inTexCoord"） */
        public final String name;
        /** 向量分量数（如 vec3 = 3, vec4 = 4, mat4 = 16） */
        public final int components;
        /** 基础类型（float, int, uint 等） */
        public final int baseType;

        public StageInput(int location, String name, int components, int baseType) {
            this.location = location;
            this.name = name;
            this.components = components;
            this.baseType = baseType;
        }

        @Override
        public String toString() {
            return "StageInput{location=" + location
                    + ", name='" + name + '\''
                    + ", components=" + components
                    + ", baseType=" + baseType + '}';
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof StageInput)) return false;
            StageInput that = (StageInput) o;
            return location == that.location
                    && components == that.components
                    && baseType == that.baseType
                    && Objects.equals(name, that.name);
        }

        @Override
        public int hashCode() {
            return Objects.hash(location, name, components, baseType);
        }
    }

    @Override
    public String toString() {
        return "VkReflectionResult{vertSpvHash=" + vertSpvHash
                + ", fragSpvHash=" + fragSpvHash
                + ", compSpvHash=" + compSpvHash
                + ", descriptorBindings=" + descriptorBindings.size()
                + ", uboMembers=" + uboMembers.size()
                + ", pushConstantRanges=" + pushConstantRanges.size()
                + ", stageInputs=" + stageInputs.size()
                + '}';
    }
}
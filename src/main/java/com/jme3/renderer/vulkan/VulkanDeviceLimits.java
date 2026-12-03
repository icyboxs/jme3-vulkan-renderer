package com.jme3.renderer.vulkan;

/**
 * 不可变的物理设备能力快照，由 {@link com.jme3.renderer.vulkan.context.VkContext}
 * 在创建设备时从 {@code VkPhysicalDeviceProperties} 拷贝出来。
 *
 * <p>拷贝成纯 Java 对象的原因有两个：</p>
 * <ul>
 *   <li>{@code VkPhysicalDeviceProperties} 是本地内存，必须在 {@code vkGetPhysicalDeviceProperties}
 *       之后立刻读取并释放；</li>
 *   <li>{@link VulkanCaps} 要在无 GPU 的单元测试里验证映射逻辑，不能依赖 LWJGL 结构体。</li>
 * </ul>
 *
 * <p>字段值语义与 Vulkan 一一对应，只有 {@link #maxSupportedSampleCount()} 做了归并。</p>
 */
public final class VulkanDeviceLimits {

    /**
     * 保守默认值：等价于此前 {@code VulkanCaps} 里写死的数字。
     * 只用于拿不到设备（单元测试）的场景，真实路径一律用设备上报值。
     */
    private static final int DEFAULT_IMAGE_DIMENSION_2D = 16384;
    private static final int DEFAULT_IMAGE_DIMENSION_3D = 2048;
    private static final int DEFAULT_IMAGE_DIMENSION_CUBE = 16384;
    private static final int DEFAULT_ARRAY_LAYERS = 2048;
    private static final int DEFAULT_COLOR_ATTACHMENTS = 8;
    private static final int DEFAULT_FRAMEBUFFER_SIZE = 16384;
    private static final int DEFAULT_UNIFORM_BUFFER_RANGE = 65536;
    private static final int DEFAULT_STORAGE_BUFFER_RANGE = 1 << 20;
    private static final int DEFAULT_VERTEX_ATTRIBUTES = 16;
    private static final int DEFAULT_VERTEX_BINDINGS = 16;
    /** Vulkan 保证的最小值；Layer 3 的 flat-instance varying 预算判断对着这个真数。 */
    private static final int DEFAULT_VERTEX_OUTPUT_COMPONENTS = 64;
    private static final int DEFAULT_PER_STAGE_SAMPLERS = 16;
    private static final int DEFAULT_PER_STAGE_UNIFORM_BUFFERS = 16;
    private static final int DEFAULT_PER_STAGE_STORAGE_BUFFERS = 8;
    private static final int DEFAULT_PUSH_CONSTANT_SIZE = 128;
    private static final float DEFAULT_MAX_ANISOTROPY = 16f;
    private static final int DEFAULT_MIN_UBO_ALIGNMENT = 256;
    private static final int DEFAULT_MIN_SSBO_ALIGNMENT = 256;
    /** VK_SAMPLE_COUNT_1_BIT | 2 | 4，与旧版声明的 4x 上限一致。 */
    private static final int DEFAULT_SAMPLE_COUNTS = 0x1 | 0x2 | 0x4;

    public final String deviceName;
    public final int vendorId;
    public final int deviceId;
    public final int apiVersion;
    public final int driverVersion;

    public final int maxImageDimension2D;
    public final int maxImageDimension3D;
    public final int maxImageDimensionCube;
    public final int maxImageArrayLayers;

    public final int maxColorAttachments;
    public final int maxFramebufferWidth;
    public final int maxFramebufferHeight;

    public final int maxUniformBufferRange;
    public final int maxStorageBufferRange;

    public final int maxVertexInputAttributes;
    public final int maxVertexInputBindings;
    /** {@code VkPhysicalDeviceLimits.maxVertexOutputComponents}：VS 输出 varying 的分量预算。 */
    public final int maxVertexOutputComponents;

    public final int maxPerStageDescriptorSamplers;
    public final int maxPerStageDescriptorUniformBuffers;
    public final int maxPerStageDescriptorStorageBuffers;

    public final int maxPushConstantsSize;

    /** {@code VkSampleCountFlags} 原始位掩码（1/2/4/8/16/32/64）。 */
    public final int framebufferColorSampleCounts;
    /** {@code VkSampleCountFlags} 原始位掩码（1/2/4/8/16/32/64）。 */
    public final int framebufferDepthSampleCounts;

    public final float maxSamplerAnisotropy;

    public final int minUniformBufferOffsetAlignment;
    public final int minStorageBufferOffsetAlignment;

    /** 设备是否支持 tessellation shader 阶段。 */
    public final boolean tessellationShader;
    /** 设备是否支持 geometry shader 阶段。 */
    public final boolean geometryShader;
    /** {@code maxTessellationPatchSize}；不支持时仍保留保守值 32。 */
    public final int maxTessellationPatchSize;

    /** 时间戳计数器每 tick 的纳秒数（`VkPhysicalDeviceLimits.timestampPeriod`）。 */
    public final float timestampPeriod;
    /** 支持时间戳写入的位数；0 表示设备不支持 timestamp query。 */
    public final int timestampValidBits;

    private VulkanDeviceLimits(Builder b) {
        this.deviceName = b.deviceName;
        this.vendorId = b.vendorId;
        this.deviceId = b.deviceId;
        this.apiVersion = b.apiVersion;
        this.driverVersion = b.driverVersion;
        this.maxImageDimension2D = b.maxImageDimension2D;
        this.maxImageDimension3D = b.maxImageDimension3D;
        this.maxImageDimensionCube = b.maxImageDimensionCube;
        this.maxImageArrayLayers = b.maxImageArrayLayers;
        this.maxColorAttachments = b.maxColorAttachments;
        this.maxFramebufferWidth = b.maxFramebufferWidth;
        this.maxFramebufferHeight = b.maxFramebufferHeight;
        this.maxUniformBufferRange = b.maxUniformBufferRange;
        this.maxStorageBufferRange = b.maxStorageBufferRange;
        this.maxVertexInputAttributes = b.maxVertexInputAttributes;
        this.maxVertexInputBindings = b.maxVertexInputBindings;
        this.maxVertexOutputComponents = b.maxVertexOutputComponents;
        this.maxPerStageDescriptorSamplers = b.maxPerStageDescriptorSamplers;
        this.maxPerStageDescriptorUniformBuffers = b.maxPerStageDescriptorUniformBuffers;
        this.maxPerStageDescriptorStorageBuffers = b.maxPerStageDescriptorStorageBuffers;
        this.maxPushConstantsSize = b.maxPushConstantsSize;
        this.framebufferColorSampleCounts = b.framebufferColorSampleCounts;
        this.framebufferDepthSampleCounts = b.framebufferDepthSampleCounts;
        this.maxSamplerAnisotropy = b.maxSamplerAnisotropy;
        this.minUniformBufferOffsetAlignment = b.minUniformBufferOffsetAlignment;
        this.minStorageBufferOffsetAlignment = b.minStorageBufferOffsetAlignment;
        this.tessellationShader = b.tessellationShader;
        this.geometryShader = b.geometryShader;
        this.maxTessellationPatchSize = b.maxTessellationPatchSize;
        this.timestampPeriod = b.timestampPeriod;
        this.timestampValidBits = b.timestampValidBits;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * @return 无设备时可用的保守快照（数值与旧版硬编码一致）
     */
    public static VulkanDeviceLimits conservativeDefaults() {
        return builder().build();
    }

    /**
     * 颜色与深度附件都支持的采样数里最高的那个（2 的幂，最小 1）。
     * 渲染管线要求颜色/深度采样数一致，所以这里取交集而不是并集。
     *
     * @return 1、2、4、8、16、32 或 64
     */
    public int maxSupportedSampleCount() {
        int common = framebufferColorSampleCounts & framebufferDepthSampleCounts;
        for (int samples = 64; samples >= 2; samples >>= 1) {
            if ((common & samples) != 0) {
                return samples;
            }
        }
        return 1;
    }

    @Override
    public String toString() {
        return deviceName + " [vendor=0x" + Integer.toHexString(vendorId)
                + ", device=0x" + Integer.toHexString(deviceId)
                + ", maxImage2D=" + maxImageDimension2D
                + ", maxCube=" + maxImageDimensionCube
                + ", colorAttachments=" + maxColorAttachments
                + ", framebuffer=" + maxFramebufferWidth + "x" + maxFramebufferHeight
                + ", UBO=" + maxUniformBufferRange
                + ", SSBO=" + maxStorageBufferRange
                + ", vertOutComponents=" + maxVertexOutputComponents
                + ", samples=" + maxSupportedSampleCount()
                + ", anisotropy=" + maxSamplerAnisotropy
                + ", tessellation=" + tessellationShader
                + ", geometry=" + geometryShader
                + ", maxPatch=" + maxTessellationPatchSize + "]";
    }

    /**
     * 构造器：默认值即 {@link #conservativeDefaults()}，只覆盖真实上报的字段。
     */
    public static final class Builder {

        private String deviceName = "unknown";
        private int vendorId;
        private int deviceId;
        private int apiVersion;
        private int driverVersion;

        private int maxImageDimension2D = DEFAULT_IMAGE_DIMENSION_2D;
        private int maxImageDimension3D = DEFAULT_IMAGE_DIMENSION_3D;
        private int maxImageDimensionCube = DEFAULT_IMAGE_DIMENSION_CUBE;
        private int maxImageArrayLayers = DEFAULT_ARRAY_LAYERS;

        private int maxColorAttachments = DEFAULT_COLOR_ATTACHMENTS;
        private int maxFramebufferWidth = DEFAULT_FRAMEBUFFER_SIZE;
        private int maxFramebufferHeight = DEFAULT_FRAMEBUFFER_SIZE;

        private int maxUniformBufferRange = DEFAULT_UNIFORM_BUFFER_RANGE;
        private int maxStorageBufferRange = DEFAULT_STORAGE_BUFFER_RANGE;

        private int maxVertexInputAttributes = DEFAULT_VERTEX_ATTRIBUTES;
        private int maxVertexInputBindings = DEFAULT_VERTEX_BINDINGS;
        private int maxVertexOutputComponents = DEFAULT_VERTEX_OUTPUT_COMPONENTS;

        private int maxPerStageDescriptorSamplers = DEFAULT_PER_STAGE_SAMPLERS;
        private int maxPerStageDescriptorUniformBuffers = DEFAULT_PER_STAGE_UNIFORM_BUFFERS;
        private int maxPerStageDescriptorStorageBuffers = DEFAULT_PER_STAGE_STORAGE_BUFFERS;

        private int maxPushConstantsSize = DEFAULT_PUSH_CONSTANT_SIZE;

        private int framebufferColorSampleCounts = DEFAULT_SAMPLE_COUNTS;
        private int framebufferDepthSampleCounts = DEFAULT_SAMPLE_COUNTS;

        private float maxSamplerAnisotropy = DEFAULT_MAX_ANISOTROPY;

        private int minUniformBufferOffsetAlignment = DEFAULT_MIN_UBO_ALIGNMENT;
        private int minStorageBufferOffsetAlignment = DEFAULT_MIN_SSBO_ALIGNMENT;

        private float timestampPeriod = 1f;
        private int timestampValidBits;

        private boolean tessellationShader;
        private boolean geometryShader;
        private int maxTessellationPatchSize = 32;

        private Builder() {
        }

        public Builder device(String name, int vendor, int device, int api, int driver) {
            this.deviceName = name == null ? "unknown" : name;
            this.vendorId = vendor;
            this.deviceId = device;
            this.apiVersion = api;
            this.driverVersion = driver;
            return this;
        }

        public Builder imageDimensions(int dim2D, int dim3D, int cube) {
            this.maxImageDimension2D = dim2D;
            this.maxImageDimension3D = dim3D;
            this.maxImageDimensionCube = cube;
            return this;
        }

        public Builder maxImageArrayLayers(int layers) {
            this.maxImageArrayLayers = layers;
            return this;
        }

        public Builder maxColorAttachments(int attachments) {
            this.maxColorAttachments = attachments;
            return this;
        }

        public Builder maxFramebufferSize(int width, int height) {
            this.maxFramebufferWidth = width;
            this.maxFramebufferHeight = height;
            return this;
        }

        public Builder bufferRanges(int uniform, int storage) {
            this.maxUniformBufferRange = uniform;
            this.maxStorageBufferRange = storage;
            return this;
        }

        public Builder vertexInputs(int attributes, int bindings) {
            this.maxVertexInputAttributes = attributes;
            this.maxVertexInputBindings = bindings;
            return this;
        }

        public Builder maxVertexOutputComponents(int components) {
            this.maxVertexOutputComponents = components;
            return this;
        }

        public Builder descriptorsPerStage(int samplers, int uniformBuffers, int storageBuffers) {
            this.maxPerStageDescriptorSamplers = samplers;
            this.maxPerStageDescriptorUniformBuffers = uniformBuffers;
            this.maxPerStageDescriptorStorageBuffers = storageBuffers;
            return this;
        }

        public Builder maxPushConstantsSize(int size) {
            this.maxPushConstantsSize = size;
            return this;
        }

        /** 同时设置颜色与深度附件的 {@code VkSampleCountFlags} 位掩码。 */
        public Builder framebufferSampleCounts(int mask) {
            this.framebufferColorSampleCounts = mask;
            this.framebufferDepthSampleCounts = mask;
            return this;
        }

        /** 分别设置颜色/深度附件的 {@code VkSampleCountFlags} 位掩码。 */
        public Builder framebufferSampleCounts(int colorMask, int depthMask) {
            this.framebufferColorSampleCounts = colorMask;
            this.framebufferDepthSampleCounts = depthMask;
            return this;
        }

        public Builder maxSamplerAnisotropy(float anisotropy) {
            this.maxSamplerAnisotropy = anisotropy;
            return this;
        }

        public Builder minBufferOffsetAlignment(int uniform, int storage) {
            this.minUniformBufferOffsetAlignment = uniform;
            this.minStorageBufferOffsetAlignment = storage;
            return this;
        }

        /** 时间戳精度：每 tick 纳秒数与有效位数（0 表示不支持）。 */
        public Builder timestamps(float periodNanos, int validBits) {
            this.timestampPeriod = periodNanos;
            this.timestampValidBits = validBits;
            return this;
        }

        public Builder shaderStages(boolean tessellation, boolean geometry) {
            this.tessellationShader = tessellation;
            this.geometryShader = geometry;
            return this;
        }

        public Builder maxTessellationPatchSize(int size) {
            this.maxTessellationPatchSize = Math.max(1, size);
            return this;
        }

        public VulkanDeviceLimits build() {
            return new VulkanDeviceLimits(this);
        }
    }
}

package com.jme3.renderer.vulkan.pipeline;

import com.jme3.scene.VertexBuffer;

import java.util.Arrays;
import java.util.Objects;

import static org.lwjgl.vulkan.VK10.*;

public final class VkVertexInputInfo {

    public static final class Attribute {
        public final int location;
        public final VertexBuffer.Type jmeType;
        public final int components;
        public final int vkFormat;

        public Attribute(int location, VertexBuffer.Type jmeType, int components, int vkFormat) {
            this.location = location;
            this.jmeType = jmeType;
            this.components = components;
            this.vkFormat = vkFormat;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Attribute)) return false;
            Attribute that = (Attribute) o;
            return location == that.location && components == that.components
                    && vkFormat == that.vkFormat && jmeType == that.jmeType;
        }

        @Override
        public int hashCode() {
            return Objects.hash(location, jmeType, components, vkFormat);
        }

        @Override
        public String toString() {
            return "Attribute{location=" + location + ", jmeType=" + jmeType
                    + ", components=" + components + ", vkFormat=0x" + Integer.toHexString(vkFormat) + "}";
        }
    }

    public final Attribute[] attributes;
    public final boolean hasInputs;

    public VkVertexInputInfo(Attribute[] attributes) {
        this.attributes = attributes != null ? attributes.clone() : new Attribute[0];
        this.hasInputs = this.attributes.length > 0;
    }

    public static VkVertexInputInfo empty() {
        return new VkVertexInputInfo(new Attribute[0]);
    }

    public int getAttributeCount() {
        return attributes.length;
    }

    public Attribute getAttribute(int index) {
        return attributes[index];
    }

    public int getLocationForType(VertexBuffer.Type type) {
        if (type == null) return -1;
        for (Attribute attr : attributes) {
            if (attr.jmeType == type) {
                return attr.location;
            }
        }
        return -1;
    }

    public boolean hasType(VertexBuffer.Type type) {
        return getLocationForType(type) >= 0;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VkVertexInputInfo)) return false;
        VkVertexInputInfo that = (VkVertexInputInfo) o;
        return Arrays.equals(attributes, that.attributes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(attributes);
    }

    @Override
    public String toString() {
        return "VkVertexInputInfo{attributes=" + Arrays.toString(attributes) + "}";
    }
}

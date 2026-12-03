package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.JmeDesktopSystem;

import java.net.URL;

/**
 * System delegate that makes the Vulkan backend selectable at runtime without
 * patching jME3.
 *
 * <p>Install it before any other {@code JmeSystem} call:</p>
 * <pre>
 * JmeSystem.setSystemDelegate(new VulkanSystemDelegate());
 * </pre>
 */
public final class VulkanSystemDelegate extends JmeDesktopSystem {

    public static final String RENDERER_NAME = "icyboxs.Vulkan";

    public VulkanSystemDelegate() {
    }

    @Override
    public JmeContext newContext(AppSettings settings, JmeContext.Type contextType) {
        if (isVulkanSelected(settings)) {
            if (contextType != JmeContext.Type.Display) {
                throw new UnsupportedOperationException(
                        "Vulkan backend currently supports Display contexts only: " + contextType);
            }
            VulkanContext context = new VulkanContext();
            context.setSettings(settings);
            return context;
        }
        return super.newContext(settings, contextType);
    }

    @Override
    public URL getPlatformAssetConfigURL() {
        URL config = VulkanSystemDelegate.class.getResource("/com/jme3/asset/Vulkan.cfg");
        if (config != null) {
            return config;
        }
        return super.getPlatformAssetConfigURL();
    }

    private static boolean isVulkanSelected(AppSettings settings) {
        if (VulkanRuntimeOptions.isVulkanRequested()) {
            return true;
        }
        return settings != null && RENDERER_NAME.equalsIgnoreCase(settings.getRenderer());
    }
}

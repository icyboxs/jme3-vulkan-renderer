package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.window.VulkanContext;
import com.jme3.system.AppSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanRuntimeOptionsTest {

    private final String oldValue = System.getProperty(VulkanRuntimeOptions.RENDERER_PROPERTY);

    @AfterEach
    void restoreProperty() {
        if (oldValue == null) {
            System.clearProperty(VulkanRuntimeOptions.RENDERER_PROPERTY);
        } else {
            System.setProperty(VulkanRuntimeOptions.RENDERER_PROPERTY, oldValue);
        }
    }

    @Test
    void recognizesVulkanOption() {
        System.setProperty(VulkanRuntimeOptions.RENDERER_PROPERTY, "vulkan");
        assertTrue(VulkanRuntimeOptions.isVulkanRequested());
    }

    @Test
    void recognizesCustomVulkanContextOption() {
        System.setProperty(VulkanRuntimeOptions.RENDERER_PROPERTY,
                "CUSTOM" + VulkanContext.class.getName());
        assertTrue(VulkanRuntimeOptions.isVulkanRequested());
    }

    @Test
    void ignoresOtherRenderers() {
        System.setProperty(VulkanRuntimeOptions.RENDERER_PROPERTY, "LWJGL-OpenGL45");
        assertFalse(VulkanRuntimeOptions.isVulkanRequested());
    }

    @Test
    void validationIsOffByDefault() {
        System.clearProperty(VulkanRuntimeOptions.VALIDATION_PROPERTY);
        System.clearProperty(VulkanRuntimeOptions.REQUIRE_VALIDATION_PROPERTY);
        assertFalse(VulkanRuntimeOptions.isValidationRequested());
        assertFalse(VulkanRuntimeOptions.isValidationRequired());
    }

    @Test
    void validationSwitchesAreReadFromProperties() {
        System.setProperty(VulkanRuntimeOptions.VALIDATION_PROPERTY, "true");
        System.setProperty(VulkanRuntimeOptions.REQUIRE_VALIDATION_PROPERTY, "true");
        try {
            assertTrue(VulkanRuntimeOptions.isValidationRequested());
            assertTrue(VulkanRuntimeOptions.isValidationRequired());
        } finally {
            System.clearProperty(VulkanRuntimeOptions.VALIDATION_PROPERTY);
            System.clearProperty(VulkanRuntimeOptions.REQUIRE_VALIDATION_PROPERTY);
        }
    }

    @Test
    void validationSwitchesAcceptFalsyValues() {
        System.setProperty(VulkanRuntimeOptions.VALIDATION_PROPERTY, "off");
        try {
            assertFalse(VulkanRuntimeOptions.isValidationRequested());
        } finally {
            System.clearProperty(VulkanRuntimeOptions.VALIDATION_PROPERTY);
        }
    }

    @Test
    void passFormatCheckDefaultsToStrict() {
        System.clearProperty(VulkanRuntimeOptions.PASS_FORMAT_CHECK_PROPERTY);
        assertTrue(VulkanRuntimeOptions.isPassFormatCheckEnabled());
        assertTrue(VulkanRuntimeOptions.isPassFormatCheckStrict());
    }

    @Test
    void passFormatCheckModesAreParsed() {
        try {
            System.setProperty(VulkanRuntimeOptions.PASS_FORMAT_CHECK_PROPERTY, "warn");
            assertTrue(VulkanRuntimeOptions.isPassFormatCheckEnabled());
            assertFalse(VulkanRuntimeOptions.isPassFormatCheckStrict());

            System.setProperty(VulkanRuntimeOptions.PASS_FORMAT_CHECK_PROPERTY, "off");
            assertFalse(VulkanRuntimeOptions.isPassFormatCheckEnabled());

            System.setProperty(VulkanRuntimeOptions.PASS_FORMAT_CHECK_PROPERTY, "error");
            assertTrue(VulkanRuntimeOptions.isPassFormatCheckEnabled());
            assertTrue(VulkanRuntimeOptions.isPassFormatCheckStrict());
        } finally {
            System.clearProperty(VulkanRuntimeOptions.PASS_FORMAT_CHECK_PROPERTY);
        }
    }

    @Test
    void formatDebugIsOffByDefault() {
        System.clearProperty(VulkanRuntimeOptions.DEBUG_FORMATS_PROPERTY);
        assertFalse(VulkanRuntimeOptions.isFormatDebugEnabled());
    }

    @Test
    void vulkanLibraryOverrideIsReadFromProperty() {
        System.setProperty(VulkanRuntimeOptions.VULKAN_LIBRARY_PROPERTY, "/opt/homebrew/lib/libMoltenVK.dylib");
        try {
            assertEquals("/opt/homebrew/lib/libMoltenVK.dylib",
                    VulkanRuntimeOptions.vulkanLibraryPath());
        } finally {
            System.clearProperty(VulkanRuntimeOptions.VULKAN_LIBRARY_PROPERTY);
        }
    }

    @Test
    void vulkanDeviceOverrideIsReadFromProperty() {
        System.clearProperty(VulkanRuntimeOptions.DEVICE_PROPERTY);
        assertNull(VulkanRuntimeOptions.requestedDevice());
        try {
            System.setProperty(VulkanRuntimeOptions.DEVICE_PROPERTY, "RTX 3060");
            assertEquals("RTX 3060", VulkanRuntimeOptions.requestedDevice());
        } finally {
            System.clearProperty(VulkanRuntimeOptions.DEVICE_PROPERTY);
        }
    }

    @Test
    void appliesCustomRendererToSettings() {
        System.setProperty(VulkanRuntimeOptions.RENDERER_PROPERTY, "vulkan");
        AppSettings settings = new AppSettings(true);
        VulkanRuntimeOptions.apply(settings);
        assertEquals("CUSTOM" + VulkanContext.class.getName(), settings.getRenderer());
    }

    @Test
    void contextHasDisplayType() {
        VulkanContext context = new VulkanContext();
        assertNotNull(context);
        assertEquals(com.jme3.system.JmeContext.Type.Display, context.getType());
    }

    @Test
    void delegateCreatesVulkanContextWhenPropertyIsSet() {
        System.setProperty(VulkanRuntimeOptions.RENDERER_PROPERTY, "vulkan");
        VulkanSystemDelegate delegate = new VulkanSystemDelegate();
        com.jme3.system.JmeContext context = delegate.newContext(
                new AppSettings(true), com.jme3.system.JmeContext.Type.Display);
        assertTrue(context instanceof VulkanContext);
    }

    @Test
    void delegateFallsBackForOtherRenderers() {
        System.clearProperty(VulkanRuntimeOptions.RENDERER_PROPERTY);
        VulkanSystemDelegate delegate = new VulkanSystemDelegate();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer("NULL");
        com.jme3.system.JmeContext context = delegate.newContext(
                settings, com.jme3.system.JmeContext.Type.Headless);
        assertNotNull(context);
        assertFalse(context instanceof VulkanContext);
    }
}

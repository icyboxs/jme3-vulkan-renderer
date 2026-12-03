package com.jme3.renderer.vulkan;

import com.jme3.system.JmeSystem;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;

/**
 * Launches an existing jME3 application with the Vulkan backend selected,
 * without modifying the application itself.
 *
 * <pre>
 * java -Djme3.renderer=vulkan -cp ... \
 *      com.jme3.renderer.vulkan.VulkanLauncher jme3test.light.TestManyLights
 * </pre>
 */
public final class VulkanLauncher {

    private VulkanLauncher() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || "--help".equals(args[0]) || "-h".equals(args[0])) {
            System.out.println("Usage: VulkanLauncher <application main class> [application args...]");
            System.out.println("Example: VulkanLauncher jme3test.light.TestManyLights");
            return;
        }

        System.setProperty(VulkanRuntimeOptions.RENDERER_PROPERTY, VulkanRuntimeOptions.VULKAN);
        JmeSystem.setSystemDelegate(new VulkanSystemDelegate());

        String mainClassName = args[0];
        String[] applicationArgs = Arrays.copyOfRange(args, 1, args.length);

        Class<?> mainClass;
        try {
            mainClass = Class.forName(mainClassName);
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("Cannot find application main class: " + mainClassName, e);
        }

        Method main;
        try {
            main = mainClass.getMethod("main", String[].class);
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(
                    "Class " + mainClassName + " does not declare a public static void main(String[]) method", e);
        }

        try {
            main.invoke(null, (Object) applicationArgs);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw e;
        }
    }
}

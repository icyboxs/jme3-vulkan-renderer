package com.jme3.renderer.vulkan;

import com.jme3.material.RenderState;
import com.jme3.renderer.vulkan.pipeline.VkPipelineKey;
import com.jme3.scene.Mesh;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 jME3 {@link RenderState} → Vulkan 管线键的映射（与 GLRenderer.applyRenderState 对齐）。
 */
class VkPipelineKeyTest {

    private static VkPipelineKey keyFor(RenderState state) {
        return VkPipelineKey.fromHashes(0, 0, state, null, null, Mesh.Mode.Triangles,
                0L, 0L, new int[0], new int[0], false);
    }

    @Test
    void alphaBlendMatchesGlRenderer() {
        RenderState state = new RenderState();
        state.setBlendMode(RenderState.BlendMode.Alpha);

        VkPipelineKey key = keyFor(state);
        assertEquals(RenderState.BlendMode.Alpha, key.blendMode);
        assertEquals(RenderState.BlendFunc.Src_Alpha, key.blendSrcRgb);
        assertEquals(RenderState.BlendFunc.One_Minus_Src_Alpha, key.blendDstRgb);
        assertEquals(RenderState.BlendFunc.Src_Alpha, key.blendSrcAlpha);
        assertEquals(RenderState.BlendFunc.One_Minus_Src_Alpha, key.blendDstAlpha);
    }

    @Test
    void alphaSumAUsesOpaqueAlphaFactors() {
        RenderState state = new RenderState();
        state.setBlendMode(RenderState.BlendMode.AlphaSumA);

        VkPipelineKey key = keyFor(state);
        assertEquals(RenderState.BlendFunc.Src_Alpha, key.blendSrcRgb);
        assertEquals(RenderState.BlendFunc.One_Minus_Src_Alpha, key.blendDstRgb);
        assertEquals(RenderState.BlendFunc.One, key.blendSrcAlpha);
        assertEquals(RenderState.BlendFunc.One, key.blendDstAlpha);
    }

    @Test
    void modulateAndScreenMatchGlRenderer() {
        RenderState modulate = new RenderState();
        modulate.setBlendMode(RenderState.BlendMode.Modulate);
        VkPipelineKey m = keyFor(modulate);
        assertEquals(RenderState.BlendFunc.Dst_Color, m.blendSrcRgb);
        assertEquals(RenderState.BlendFunc.Zero, m.blendDstRgb);

        RenderState screen = new RenderState();
        screen.setBlendMode(RenderState.BlendMode.Screen);
        VkPipelineKey s = keyFor(screen);
        assertEquals(RenderState.BlendFunc.One, s.blendSrcRgb);
        assertEquals(RenderState.BlendFunc.One_Minus_Src_Color, s.blendDstRgb);
    }

    @Test
    void customBlendUsesProvidedFactors() {
        RenderState state = new RenderState();
        state.setBlendMode(RenderState.BlendMode.Custom);
        state.setCustomBlendFactors(RenderState.BlendFunc.Dst_Alpha, RenderState.BlendFunc.One,
                RenderState.BlendFunc.Zero, RenderState.BlendFunc.Src_Color);

        VkPipelineKey key = keyFor(state);
        assertEquals(RenderState.BlendFunc.Dst_Alpha, key.blendSrcRgb);
        assertEquals(RenderState.BlendFunc.One, key.blendDstRgb);
        assertEquals(RenderState.BlendFunc.Zero, key.blendSrcAlpha);
        assertEquals(RenderState.BlendFunc.Src_Color, key.blendDstAlpha);
    }

    @Test
    void transparentStateDoesNotDisableDepth() {
        RenderState state = new RenderState();
        state.setBlendMode(RenderState.BlendMode.Alpha);
        state.setDepthTest(true);
        state.setDepthWrite(false);

        VkPipelineKey key = keyFor(state);
        assertTrue(key.depthTest);
        assertFalse(key.depthWrite);
    }

    @Test
    void polygonOffsetAndColorWriteAreCaptured() {
        RenderState state = new RenderState();
        state.setPolyOffset(5f, 3f);
        state.setColorWrite(false);
        state.setWireframe(false);

        VkPipelineKey key = keyFor(state);
        assertTrue(key.polyOffsetEnabled);
        assertEquals(5f, key.polyOffsetFactor);
        assertEquals(3f, key.polyOffsetUnits);
        assertFalse(key.colorWrite);
    }

    @Test
    void stencilAndWireframeAreCaptured() {
        RenderState state = new RenderState();
        state.setStencil(true,
                RenderState.StencilOperation.Replace,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Replace,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.StencilOperation.Keep,
                RenderState.TestFunction.Equal,
                RenderState.TestFunction.Always);
        state.setFrontStencilReference(3);
        state.setBackStencilReference(7);
        state.setFrontStencilMask(0xFF);
        state.setBackStencilMask(0x0F);
        state.setWireframe(true);
        state.setLineWidth(2.5f);

        VkPipelineKey key = keyFor(state);

        assertTrue(key.stencil.enabled);
        assertEquals(RenderState.StencilOperation.Replace, key.stencil.frontFail);
        assertEquals(RenderState.StencilOperation.Keep, key.stencil.frontDepthFail);
        assertEquals(RenderState.StencilOperation.Replace, key.stencil.frontPass);
        assertEquals(RenderState.TestFunction.Equal, key.stencil.frontFunc);
        assertEquals(3, key.stencil.frontRef);
        assertEquals(7, key.stencil.backRef);
        assertEquals(0x0F, key.stencil.backMask);
        assertTrue(key.wireframe);
        assertEquals(2.5f, key.lineWidth);
    }

    @Test
    void meshTopologyIsPartOfTheKey() {
        RenderState state = new RenderState();
        VkPipelineKey triangles = VkPipelineKey.fromHashes(0, 0, state, null, null,
                Mesh.Mode.Triangles, 0L, 0L, new int[0], new int[0], false);
        VkPipelineKey lines = VkPipelineKey.fromHashes(0, 0, state, null, null,
                Mesh.Mode.Lines, 0L, 0L, new int[0], new int[0], false);

        assertEquals(Mesh.Mode.Triangles, triangles.topology);
        assertEquals(Mesh.Mode.Lines, lines.topology);
        assertFalse(triangles.equals(lines));
    }

    @Test
    void patchControlPointsArePartOfTheKey() {
        RenderState state = new RenderState();
        VkPipelineKey three = VkPipelineKey.fromHashes(
                0, 0, 0, 0, 0, state, null, null, Mesh.Mode.Patch,
                0L, 0L, new int[0], new int[0], false, 3);
        VkPipelineKey four = VkPipelineKey.fromHashes(
                0, 0, 0, 0, 0, state, null, null, Mesh.Mode.Patch,
                0L, 0L, new int[0], new int[0], false, 4);

        assertEquals(3, three.patchControlPoints);
        assertEquals(4, four.patchControlPoints);
        assertFalse(three.equals(four));
        assertNotEquals(three.hashCode(), four.hashCode());
    }
}

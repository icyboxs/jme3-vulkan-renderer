package com.jme3.renderer.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.jme3.renderer.vulkan.cmd.TextureFingerprint;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import org.junit.jupiter.api.Test;

/**
 * C7b：纹理单元 3..15 指纹的纯 CPU 单测（材质缓存键的第 4 个维度）。
 */
public class TextureFingerprintTest {

    private static Texture2D tex() {
        return new Texture2D(16, 16, Image.Format.RGBA8);
    }

    @Test
    public void unitsBelowThreeDoNotAffectFingerprint() {
        com.jme3.texture.Texture[] a = new com.jme3.texture.Texture[16];
        com.jme3.texture.Texture[] b = new com.jme3.texture.Texture[16];
        // 单元 0/1/2 不同（tex0/light/extra 是键里另外的三个引用维度）
        a[0] = tex();
        b[0] = tex();
        a[1] = tex();
        b[2] = tex();
        // 单元 3..15 全 null
        assertEquals(TextureFingerprint.fingerprint(a), TextureFingerprint.fingerprint(b));
    }

    @Test
    public void unitThreeChangeMustChangeFingerprint() {
        com.jme3.texture.Texture[] a = new com.jme3.texture.Texture[16];
        com.jme3.texture.Texture[] b = new com.jme3.texture.Texture[16];
        a[3] = tex();
        b[3] = tex(); // 不同实例
        assertNotEquals(TextureFingerprint.fingerprint(a), TextureFingerprint.fingerprint(b));

        // null ↔ 非 null 也必须变（症状 b：存活材质换 unit-3 纹理）
        com.jme3.texture.Texture[] c = new com.jme3.texture.Texture[16];
        assertNotEquals(TextureFingerprint.fingerprint(a), TextureFingerprint.fingerprint(c));
    }

    @Test
    public void positionMatters() {
        com.jme3.texture.Texture t3 = tex();
        com.jme3.texture.Texture t4 = tex();
        com.jme3.texture.Texture[] a = new com.jme3.texture.Texture[16];
        com.jme3.texture.Texture[] b = new com.jme3.texture.Texture[16];
        a[3] = t3;
        a[4] = t4;
        b[3] = t4; // 交换位置
        b[4] = t3;
        assertNotEquals(TextureFingerprint.fingerprint(a), TextureFingerprint.fingerprint(b));
    }

    @Test
    public void allNullIsConstant() {
        com.jme3.texture.Texture[] a = new com.jme3.texture.Texture[16];
        com.jme3.texture.Texture[] b = new com.jme3.texture.Texture[16];
        long first = TextureFingerprint.fingerprint(a);
        assertEquals(first, TextureFingerprint.fingerprint(b));
        assertEquals(first, TextureFingerprint.fingerprint(new com.jme3.texture.Texture[16]));
    }

    @Test
    public void identicalSequencesHaveEqualFingerprints() {
        com.jme3.texture.Texture t3 = tex();
        com.jme3.texture.Texture t7 = tex();
        com.jme3.texture.Texture[] a = new com.jme3.texture.Texture[16];
        com.jme3.texture.Texture[] b = new com.jme3.texture.Texture[16];
        a[3] = t3;
        a[7] = t7;
        System.arraycopy(a, 0, b, 0, 16); // 同一批引用、同样的位置
        assertEquals(TextureFingerprint.fingerprint(a), TextureFingerprint.fingerprint(b));
    }

    @Test
    public void degenerateInputsReturnSeed() {
        assertEquals(TextureFingerprint.SEED, TextureFingerprint.fingerprint(null));
        assertEquals(TextureFingerprint.SEED, TextureFingerprint.fingerprint(new com.jme3.texture.Texture[0]));
        assertEquals(TextureFingerprint.SEED, TextureFingerprint.fingerprint(new com.jme3.texture.Texture[2]));
    }
}

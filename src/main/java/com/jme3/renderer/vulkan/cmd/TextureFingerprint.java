package com.jme3.renderer.vulkan.cmd;

import com.jme3.texture.Texture;

/**
 * 纹理单元 3..15 的 64 位指纹，作为 {@code DrawCmdBuilder.MaterialEntry} 缓存键的第 4 个维度。
 *
 * <p>背景（C7b，2026-11-29 探针坐实的正确性 bug）：jME 3.10 的 {@code TechniqueDef}
 * 按 defines 共享 {@link com.jme3.shader.Shader} 实例，而材质缓存键原先只有
 * (Shader 身份, tex0, light, extra) = 纹理单元 0/1/2。首绘时解析出的 sampler 槽位覆盖
 * binding plan 的<b>全部</b>单元（可到 16），于是只在第 4+ 个单元上不同的两个材质会串纹理，
 * 存活材质换 unit≥3 纹理也不生效。</p>
 *
 * <p>指纹只哈希单元 3..15：0/1/2 已由键里的三个引用身份覆盖。混合方式是
 * {@link System#identityHashCode} + 位置盐 + 旋转，确定性、无分配；碰撞概率与
 * identity hash 本身同级（进程内可忽略）。null 用哨兵值 {@code Integer.MIN_VALUE}
 * 参与混合；真实对象若 identity hash 恰为 MIN_VALUE 则改映射到 0——两种混淆
 * （null↔对象、对象↔对象）各自需要 ~2⁻³²，同时发生 ~2⁻⁶⁴。</p>
 */
public final class TextureFingerprint {

    /** 单元 0..2 已在 MaterialEntry 键里（tex0/light/extra），从 3 开始哈希。 */
    static final int FIRST_HASHED_UNIT = 3;
    public static final long SEED = 0x9E3779B97F4A7C15L;

    private TextureFingerprint() {
    }

    /**
     * @param textures 全部纹理单元快照（长度 16）；null / 过短返回 {@link #SEED}
     */
    public static long fingerprint(Texture[] textures) {
        if (textures == null || textures.length <= FIRST_HASHED_UNIT) {
            return SEED;
        }
        long h = SEED;
        for (int i = FIRST_HASHED_UNIT; i < textures.length; i++) {
            Texture t = textures[i];
            int idc;
            if (t == null) {
                idc = Integer.MIN_VALUE; // null 哨兵
            } else {
                idc = System.identityHashCode(t);
                if (idc == Integer.MIN_VALUE) {
                    idc = 0; // 不与哨兵混淆（二次碰撞概率 ~2^-64，进程内可忽略）
                }
            }
            h ^= ((long) idc * 0x9E3779B9L) ^ (((long) i) << 32);
            h = (h << 13) | (h >>> 51);
        }
        return h;
    }
}

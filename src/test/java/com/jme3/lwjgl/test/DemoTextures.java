package com.jme3.lwjgl.test;

import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;

import java.nio.ByteBuffer;

/**
 * 演示用程序化纹理：避免依赖外部资源文件，同时覆盖 sRGB/线性与多贴图绑定路径。
 */
final class DemoTextures {

    private DemoTextures() {
    }

    static Texture2D checker() {
        final int size = 64;
        ByteBuffer data = BufferUtils.createByteBuffer(size * size * 4);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean dark = ((x / 8) + (y / 8)) % 2 == 0;
                int r = dark ? 40 : 220;
                int g = dark ? 120 : 200;
                int b = dark ? 200 : 60;
                int a = 160 + ((x * 95) / size);
                data.put((byte) r).put((byte) g).put((byte) b).put((byte) a);
            }
        }
        data.flip();
        return texture(new Image(Image.Format.RGBA8, size, size, data, null, ColorSpace.Linear));
    }

    static Texture2D flatNormal() {
        final int size = 4;
        ByteBuffer data = BufferUtils.createByteBuffer(size * size * 4);
        for (int i = 0; i < size * size; i++) {
            data.put((byte) 128).put((byte) 128).put((byte) 255).put((byte) 255);
        }
        data.flip();
        return texture(new Image(Image.Format.RGBA8, size, size, data, null, ColorSpace.Linear));
    }

    static Texture2D white() {
        final int size = 4;
        ByteBuffer data = BufferUtils.createByteBuffer(size * size * 4);
        for (int i = 0; i < size * size; i++) {
            data.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255);
        }
        data.flip();
        return texture(new Image(Image.Format.RGBA8, size, size, data, null, ColorSpace.Linear));
    }

    /**
     * 程序化立方体贴图（6 个面），用于验证 cube map 上传与 samplerCube 绑定。
     */
    static com.jme3.texture.TextureCubeMap cubeMap(int size) {
        java.util.ArrayList<ByteBuffer> faces = new java.util.ArrayList<>(6);
        for (int face = 0; face < 6; face++) {
            ByteBuffer data = BufferUtils.createByteBuffer(size * size * 4);
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    float u = (x + 0.5f) / size;
                    float v = (y + 0.5f) / size;
                    int r = clamp255((int) (255f * (face % 2 == 0 ? u : 1f - u)));
                    int g = clamp255((int) (255f * v));
                    int b = clamp255((int) (60f + 150f * ((face + 1) / 6f)));
                    data.put((byte) r).put((byte) g).put((byte) b).put((byte) 255);
                }
            }
            data.flip();
            faces.add(data);
        }
        Image image = new Image(Image.Format.RGBA8, size, size, 1, faces, ColorSpace.Linear);
        com.jme3.texture.TextureCubeMap cube = new com.jme3.texture.TextureCubeMap(image);
        cube.setMinFilter(Texture.MinFilter.Trilinear);
        cube.setMagFilter(Texture.MagFilter.Bilinear);
        cube.setWrap(Texture.WrapMode.EdgeClamp);
        return cube;
    }

    private static int clamp255(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static Texture2D texture(Image image) {
        Texture2D texture = new Texture2D(image);
        texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        texture.setWrap(Texture.WrapMode.Repeat);
        return texture;
    }
}

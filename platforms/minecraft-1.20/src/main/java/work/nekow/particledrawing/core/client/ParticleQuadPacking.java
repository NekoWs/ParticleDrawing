package work.nekow.particledrawing.core.client;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 1.20 的 PARTICLE 格式依次存储位置、UV、RGBA 和两路光照。 */
public final class ParticleQuadPacking {
    public static final int STRIDE = 28;

    private ParticleQuadPacking() {}

    public static boolean write(ByteBuffer buffer, int offset, Vector3f tmp, Quaternionf q,
                                float x, float y, float z, float w, float h,
                                float u0, float u1, float v0, float v1,
                                float r, float g, float b, float a, int light) {
        // 原版在 endVertex 后还为下一个顶点预留空间。需要扩容时让原版写整个面。
        if (offset < 0 || offset > buffer.limit() - 5 * STRIDE || buffer.order() != ByteOrder.LITTLE_ENDIAN) return false;
        int rgba = ((int)(r * 255) & 255) | (((int)(g * 255) & 255) << 8) |
                (((int)(b * 255) & 255) << 16) | ((int)(a * 255) << 24);
        // 对角顶点互为相反向量。等宽高时沿用先旋转再缩放的舍入顺序。
        if (w == h) tmp.set(1, -1, 0).rotate(q).mul(w);
        else tmp.set(w, -h, 0).rotate(q);
        vertex(buffer, offset, x + tmp.x, y + tmp.y, z + tmp.z, u1, v1, rgba, light);
        vertex(buffer, offset + 2 * STRIDE, x - tmp.x, y - tmp.y, z - tmp.z, u0, v0, rgba, light);
        if (w == h) tmp.set(1, 1, 0).rotate(q).mul(w);
        else tmp.set(w, h, 0).rotate(q);
        vertex(buffer, offset + STRIDE, x + tmp.x, y + tmp.y, z + tmp.z, u1, v0, rgba, light);
        vertex(buffer, offset + 3 * STRIDE, x - tmp.x, y - tmp.y, z - tmp.z, u0, v1, rgba, light);
        return true;
    }

    private static void vertex(ByteBuffer out, int i, float x, float y, float z, float u, float v, int rgba, int light) {
        out.putFloat(i, x).putFloat(i + 4, y).putFloat(i + 8, z);
        out.putFloat(i + 12, u).putFloat(i + 16, v);
        out.putInt(i + 20, rgba).putInt(i + 24, light);
    }
}

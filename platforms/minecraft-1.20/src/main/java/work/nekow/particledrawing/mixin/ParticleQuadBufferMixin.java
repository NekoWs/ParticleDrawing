package work.nekow.particledrawing.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.DefaultedVertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import work.nekow.particledrawing.core.client.ParticleQuadBuffer;
import work.nekow.particledrawing.core.client.ParticleQuadPacking;

import java.nio.ByteBuffer;

@Mixin(BufferBuilder.class)
abstract class ParticleQuadBufferMixin extends DefaultedVertexConsumer implements ParticleQuadBuffer {
    @Shadow private ByteBuffer buffer;
    @Shadow private VertexFormat format;
    @Shadow private VertexFormat.Mode mode;
    @Shadow private boolean building;
    @Shadow private int elementIndex;
    @Shadow private int nextElementByte;
    @Shadow private int vertices;

    @Override
    public boolean pdWriteQuad(Vector3f scratch, Quaternionf rotation, float x, float y, float z,
                               float width, float height, float u0, float u1, float v0, float v1,
                               float r, float g, float b, float a, int light) {
        if (!BufferBuilder.class.equals(getClass()) || !building || defaultColorSet || elementIndex != 0 ||
                mode != VertexFormat.Mode.QUADS || format != DefaultVertexFormat.PARTICLE ||
                format.getVertexSize() != ParticleQuadPacking.STRIDE) return false;
        if (!ParticleQuadPacking.write(buffer, nextElementByte, scratch, rotation, x, y, z, width, height,
                u0, u1, v0, v1, r, g, b, a, light)) return false;
        nextElementByte += 4 * ParticleQuadPacking.STRIDE;
        vertices += 4;
        return true;
    }
}

package work.nekow.particledrawing.lighting;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

public final class TerrainVertexConsumer implements VertexConsumer {
    private final VertexConsumer target;
    private final int[] data;
    private final int stride;
    private final BlockPos pos;
    private final Vec3 offset;
    private int vertex;

    public TerrainVertexConsumer(VertexConsumer target, int[] data, BlockPos pos, Vec3 offset) {
        this.target = target;
        this.data = data;
        this.stride = data.length / 4;
        this.pos = pos;
        this.offset = offset;
    }

    @Override
    public void addVertex(float x, float y, float z, int color, float u, float v,
                          int overlay, int light, float nx, float ny, float nz) {
        int i = vertex++ * stride;
        long lit = DynamicLightManager.shadeTerrainVertex(color, light,
                pos.getX() + offset.x + Float.intBitsToFloat(data[i]),
                pos.getY() + offset.y + Float.intBitsToFloat(data[i + 1]),
                pos.getZ() + offset.z + Float.intBitsToFloat(data[i + 2]));
        target.addVertex(x, y, z, (int) (lit >>> 32), u, v, overlay, (int) lit, nx, ny, nz);
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        target.addVertex(x, y, z);
        return this;
    }

    @Override
    public VertexConsumer setColor(int red, int green, int blue, int alpha) {
        target.setColor(red, green, blue, alpha);
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        target.setUv(u, v);
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        target.setUv1(u, v);
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        target.setUv2(u, v);
        return this;
    }

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        target.setNormal(x, y, z);
        return this;
    }
}

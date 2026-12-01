package work.nekow.particledrawing.lighting;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;
import java.util.function.IntFunction;

abstract class TerrainVertexConsumerBase implements VertexConsumer {
    protected final VertexConsumer target;
    private final IntFunction<Vector3fc> positions;
    private final BlockPos pos;
    private final Vec3 offset;
    private int vertex;

    TerrainVertexConsumerBase(VertexConsumer target, IntFunction<Vector3fc> positions, BlockPos pos, Vec3 offset) {
        this.target = target;
        this.positions = positions;
        this.pos = pos;
        this.offset = offset;
    }

    @Override
    public void addVertex(float x, float y, float z, int color, float u, float v,
                          int overlay, int light, float nx, float ny, float nz) {
        var point = positions.apply(vertex++);
        long lit = DynamicLightManager.shadeTerrainVertex(color, light,
                pos.getX() + offset.x + point.x(),
                pos.getY() + offset.y + point.y(),
                pos.getZ() + offset.z + point.z());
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
    public VertexConsumer setColor(int color) {
        target.setColor(color);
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

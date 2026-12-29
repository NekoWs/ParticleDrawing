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
    public void vertex(float x, float y, float z, float r, float g, float b, float alpha,
                       float u, float v, int overlay, int light, float nx, float ny, float nz) {
        int i = vertex++ * stride;
        int color = 0xff000000 | ((int) (r * 255) << 16) | ((int) (g * 255) << 8) | (int) (b * 255);
        long lit = DynamicLightManager.shadeTerrainVertex(color, light,
                pos.getX() + offset.x + Float.intBitsToFloat(data[i]),
                pos.getY() + offset.y + Float.intBitsToFloat(data[i + 1]),
                pos.getZ() + offset.z + Float.intBitsToFloat(data[i + 2]));
        int tinted = (int) (lit >>> 32);
        if (tinted != color) {
            r = ((tinted >>> 16) & 255) / 255f;
            g = ((tinted >>> 8) & 255) / 255f;
            b = (tinted & 255) / 255f;
        }
        target.vertex(x, y, z, r, g, b, alpha, u, v, overlay, (int) lit, nx, ny, nz);
    }

    @Override public VertexConsumer vertex(double x, double y, double z) { target.vertex(x, y, z); return this; }
    @Override public VertexConsumer color(int r, int g, int b, int a) { target.color(r, g, b, a); return this; }
    @Override public VertexConsumer uv(float u, float v) { target.uv(u, v); return this; }
    @Override public VertexConsumer overlayCoords(int u, int v) { target.overlayCoords(u, v); return this; }
    @Override public VertexConsumer uv2(int u, int v) { target.uv2(u, v); return this; }
    @Override public VertexConsumer normal(float x, float y, float z) { target.normal(x, y, z); return this; }
    @Override public void endVertex() { target.endVertex(); }
    @Override public void defaultColor(int r, int g, int b, int a) { target.defaultColor(r, g, b, a); }
    @Override public void unsetDefaultColor() { target.unsetDefaultColor(); }
}

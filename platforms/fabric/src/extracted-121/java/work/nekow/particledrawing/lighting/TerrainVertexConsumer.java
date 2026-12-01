package work.nekow.particledrawing.lighting;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

public final class TerrainVertexConsumer extends TerrainVertexConsumerBase {
    public TerrainVertexConsumer(VertexConsumer target, BakedQuad quad, BlockPos pos, Vec3 offset) {
        super(target, quad::position, pos, offset);
    }

    @Override
    public VertexConsumer setLineWidth(float width) {
        target.setLineWidth(width);
        return this;
    }
}

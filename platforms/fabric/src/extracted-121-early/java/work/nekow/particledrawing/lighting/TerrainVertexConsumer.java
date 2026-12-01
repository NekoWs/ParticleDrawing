package work.nekow.particledrawing.lighting;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import java.util.function.IntFunction;

public final class TerrainVertexConsumer extends TerrainVertexConsumerBase {
    public TerrainVertexConsumer(VertexConsumer target, BakedQuad quad, BlockPos pos, Vec3 offset) {
        super(target, positions(quad), pos, offset);
    }

    private static IntFunction<Vector3fc> positions(BakedQuad quad) {
        int[] vertices = quad.vertices();
        int stride = vertices.length / 4;
        var position = new Vector3f();
        return vertex -> {
            int i = vertex * stride;
            return position.set(Float.intBitsToFloat(vertices[i]), Float.intBitsToFloat(vertices[i + 1]), Float.intBitsToFloat(vertices[i + 2]));
        };
    }
}

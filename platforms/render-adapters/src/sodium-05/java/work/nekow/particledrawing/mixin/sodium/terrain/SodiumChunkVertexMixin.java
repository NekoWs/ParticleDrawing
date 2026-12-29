package work.nekow.particledrawing.mixin.sodium.terrain;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import work.nekow.particledrawing.lighting.DynamicLightManager;
import work.nekow.particledrawing.lighting.SodiumTerrainVertex;

@Pseudo
@Mixin(targets = {
        "me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder$Vertex",
        "me.jellysquid.mods.sodium.client.render.vertex.type.ChunkVertexEncoder$Vertex"
}, remap = false)
abstract class SodiumChunkVertexMixin implements SodiumTerrainVertex {
    @Shadow public float x;
    @Shadow public float y;
    @Shadow public float z;
    @Shadow public int color;

    @Override
    public int particleDrawing$shade(int worldX, int worldY, int worldZ, int lightmap) {
        long lit = DynamicLightManager.shadeTerrainVertex(pd$swapRedBlue(color), lightmap,
                worldX + (double) x, worldY + (double) y, worldZ + (double) z);
        color = pd$swapRedBlue((int) (lit >>> 32));
        return (int) lit;
    }

    // Sodium stores ABGR while the shared terrain shader works in ARGB.
    @Unique
    private static int pd$swapRedBlue(int color) {
        return (color & 0xff00ff00) | ((color & 0xff) << 16) | ((color >>> 16) & 0xff);
    }
}

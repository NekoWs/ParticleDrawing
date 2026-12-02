package work.nekow.particledrawing.mixin.sodium.terrain;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.lighting.DynamicLightManager;
import work.nekow.particledrawing.lighting.SodiumTerrainVertex;

@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer", remap = false)
abstract class SodiumBlockRendererMixin {
    @Unique private boolean pd$hasTerrainLights;
    @Unique private int pd$worldX;
    @Unique private int pd$worldY;
    @Unique private int pd$worldZ;

    @Inject(method = "renderModel", at = @At("HEAD"))
    private void pd$prepareTerrainLighting(@Coerce Object model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        pd$hasTerrainLights = DynamicLightManager.hasTerrainLightsAt(pos.getX(), pos.getY(), pos.getZ());
        if (pd$hasTerrainLights) {
            pd$worldX = pos.getX() - origin.getX();
            pd$worldY = pos.getY() - origin.getY();
            pd$worldZ = pos.getZ() - origin.getZ();
        }
    }

    // The chunk vertex already contains the final position and tint when Sodium writes its lightmap.
    @WrapOperation(method = "bufferQuad", at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;light:I"))
    private void pd$shadeTerrain(@Coerce Object vertex, int lightmap, Operation<Void> original) {
        if (pd$hasTerrainLights) {
            lightmap = ((SodiumTerrainVertex) vertex).particleDrawing$shade(pd$worldX, pd$worldY, pd$worldZ, lightmap);
        }
        original.call(vertex, lightmap);
    }
}

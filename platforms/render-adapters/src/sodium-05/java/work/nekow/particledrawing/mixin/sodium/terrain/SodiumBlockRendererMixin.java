package work.nekow.particledrawing.mixin.sodium.terrain;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import org.joml.Vector3fc;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import work.nekow.particledrawing.lighting.DynamicLightManager;
import work.nekow.particledrawing.lighting.SodiumTerrainContext;
import work.nekow.particledrawing.lighting.SodiumTerrainVertex;

@Pseudo
@Mixin(targets = "me.jellysquid.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer", remap = false)
abstract class SodiumBlockRendererMixin {
    @Unique private boolean pd$hasTerrainLights;
    @Unique private int pd$worldX;
    @Unique private int pd$worldY;
    @Unique private int pd$worldZ;

    // Sodium 0.4 and Rubidium 0.6 use a boolean return and a different vertex package.
    // Validate exactly one entry point. The light lookup still runs just once per block.
    @Group(name = "pd$terrain", min = 1, max = 1)
    @Inject(method = "renderModel(Lme/jellysquid/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderContext;" +
            "Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildBuffers;)V", at = @At("HEAD"), require = 0)
    private void pd$prepareTerrainLighting(@Coerce Object context, @Coerce Object buffers, CallbackInfo ci) {
        pd$prepareLighting((SodiumTerrainContext) context);
    }

    @Group(name = "pd$terrain", min = 1, max = 1)
    @Inject(method = "renderModel(Lme/jellysquid/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderContext;" +
            "Lme/jellysquid/mods/sodium/client/render/chunk/compile/buffers/ChunkModelBuilder;)Z", at = @At("HEAD"), require = 0)
    private void pd$prepareLegacyTerrainLighting(@Coerce Object context, @Coerce Object buffers, CallbackInfoReturnable<Boolean> ci) {
        pd$prepareLighting((SodiumTerrainContext) context);
    }

    @Unique
    private void pd$prepareLighting(SodiumTerrainContext context) {
        BlockPos pos = context.particleDrawing$pos();
        pd$hasTerrainLights = DynamicLightManager.hasTerrainLightsAt(pos.getX(), pos.getY(), pos.getZ());
        if (pd$hasTerrainLights) {
            Vector3fc origin = context.particleDrawing$origin();
            pd$worldX = pos.getX() - (int) origin.x();
            pd$worldY = pos.getY() - (int) origin.y();
            pd$worldZ = pos.getZ() - (int) origin.z();
        }
    }

    // The chunk vertex already contains the final position and tint when Sodium writes its lightmap.
    @WrapOperation(method = "writeGeometry", at = {
            @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
                    target = "Lme/jellysquid/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;light:I"),
            @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
                    target = "Lme/jellysquid/mods/sodium/client/render/vertex/type/ChunkVertexEncoder$Vertex;light:I")
    })
    private void pd$shadeTerrain(@Coerce Object vertex, int lightmap, Operation<Void> original) {
        if (pd$hasTerrainLights) {
            lightmap = ((SodiumTerrainVertex) vertex).particleDrawing$shade(pd$worldX, pd$worldY, pd$worldZ, lightmap);
        }
        original.call(vertex, lightmap);
    }
}

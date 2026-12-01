package work.nekow.particledrawing.mixin.fabric;

import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.AltModelBlockRendererImpl;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import work.nekow.particledrawing.lighting.DynamicLightManager;
import work.nekow.particledrawing.lighting.FabricTerrainLighting;

@Mixin(value = AltModelBlockRendererImpl.class, remap = false)
abstract class IndigoTerrainLightMixin {
    @Shadow private BlockPos pos;
    @Shadow private BlockState blockState;

    @Inject(method = "transform", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/fabricmc/fabric/impl/client/indigo/renderer/render/AltModelBlockRendererImpl;tintQuad(Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/MutableQuadView;)V"))
    private void pd$shadeTerrain(MutableQuadView quad, CallbackInfoReturnable<Boolean> cir) {
        if (DynamicLightManager.hasTerrainLightsAt(pos.getX(), pos.getY(), pos.getZ())) {
            FabricTerrainLighting.shade(quad, pos, blockState.getOffset(pos));
        }
    }
}

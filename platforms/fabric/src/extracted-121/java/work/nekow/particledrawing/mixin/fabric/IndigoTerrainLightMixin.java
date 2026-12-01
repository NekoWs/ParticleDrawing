package work.nekow.particledrawing.mixin.fabric;

import net.fabricmc.fabric.impl.client.indigo.renderer.mesh.MutableQuadViewImpl;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.AbstractTerrainRenderContext;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.BlockRenderInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.lighting.DynamicLightManager;
import work.nekow.particledrawing.lighting.FabricTerrainLighting;

@Mixin(value = AbstractTerrainRenderContext.class, remap = false)
abstract class IndigoTerrainLightMixin {
    @Shadow @Final protected BlockRenderInfo blockInfo;

    @Inject(method = "shadeQuad", at = @At("RETURN"))
    private void pd$shadeTerrain(MutableQuadViewImpl quad, boolean ao, boolean emissive, boolean diffuse, CallbackInfo ci) {
        var pos = blockInfo.blockPos;
        if (DynamicLightManager.hasTerrainLightsAt(pos.getX(), pos.getY(), pos.getZ())) {
            FabricTerrainLighting.shade(quad, pos, blockInfo.blockState.getOffset(pos));
        }
    }
}

package work.nekow.particledrawing.mixin.fabric;

import net.fabricmc.fabric.impl.client.indigo.renderer.mesh.MutableQuadViewImpl;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.AbstractBlockRenderContext;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.BlockRenderInfo;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.TerrainRenderContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.lighting.DynamicLightManager;
import work.nekow.particledrawing.lighting.FabricTerrainLighting;
import work.nekow.particledrawing.platform.LegacyTerrainAccessKt;

@Mixin(value = AbstractBlockRenderContext.class, remap = false)
abstract class IndigoTerrainLightMixin {
    @Shadow @Final protected BlockRenderInfo blockInfo;

    @Inject(method = {
            "renderQuad(Lnet/fabricmc/fabric/impl/client/indigo/renderer/mesh/MutableQuadViewImpl;)V",
            "bufferQuad(Lnet/fabricmc/fabric/impl/client/indigo/renderer/mesh/MutableQuadViewImpl;)V"
    }, at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/fabricmc/fabric/impl/client/indigo/renderer/render/AbstractBlockRenderContext;shadeQuad(Lnet/fabricmc/fabric/impl/client/indigo/renderer/mesh/MutableQuadViewImpl;ZZZ)V"))
    private void pd$shadeTerrain(MutableQuadViewImpl quad, CallbackInfo ci) {
        if (!((Object) this instanceof TerrainRenderContext)) return;
        var pos = blockInfo.blockPos;
        if (DynamicLightManager.hasTerrainLightsAt(pos.getX(), pos.getY(), pos.getZ())) {
            FabricTerrainLighting.shade(quad, pos, LegacyTerrainAccessKt.legacyModelOffset(blockInfo.blockState, blockInfo.blockView, pos));
        }
    }
}

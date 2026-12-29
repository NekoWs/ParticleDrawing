package work.nekow.particledrawing.mixin.fabric;

import net.fabricmc.fabric.impl.client.indigo.renderer.mesh.MutableQuadViewImpl;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.AbstractQuadRenderer;
import net.fabricmc.fabric.impl.client.indigo.renderer.render.BlockRenderInfo;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import org.spongepowered.asm.mixin.injection.Desc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.lighting.DynamicLightManager;
import work.nekow.particledrawing.lighting.FabricTerrainLighting;
import work.nekow.particledrawing.platform.LegacyTerrainAccessKt;

@Mixin(value = AbstractQuadRenderer.class, remap = false)
abstract class IndigoTerrainLightMixin {
    @Shadow @Final protected BlockRenderInfo blockInfo;

    @Inject(target = @Desc(value = "bufferQuad", args = {MutableQuadViewImpl.class, RenderType.class}), at = @At("HEAD"))
    private void pd$shadeTerrain(MutableQuadViewImpl quad, RenderType layer, CallbackInfo ci) {
        if (!(blockInfo.blockView instanceof RenderChunkRegion)) return;
        var pos = blockInfo.blockPos;
        if (DynamicLightManager.hasTerrainLightsAt(pos.getX(), pos.getY(), pos.getZ())) {
            FabricTerrainLighting.shade(quad, pos, LegacyTerrainAccessKt.legacyModelOffset(blockInfo.blockState, blockInfo.blockView, pos));
        }
    }
}

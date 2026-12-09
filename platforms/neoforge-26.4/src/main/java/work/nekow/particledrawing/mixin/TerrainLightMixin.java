package work.nekow.particledrawing.mixin;

import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.lighting.DynamicLightManager;

@Mixin(value = ModelBlockRenderer.class, priority = 900)
public abstract class TerrainLightMixin {
    @Shadow @Final private QuadInstance quadInstance;

    // 26.4 在提交前写入整面 tint，光照仍按顶点保存。
    @Inject(method = "putQuadWithTint", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/block/BlockQuadOutput;put(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
    private void particleDrawing$lightVertices(
            BlockQuadOutput output, float x, float y, float z, BlockAndTintGetter level,
            BlockState state, BlockPos pos, BakedQuad quad, CallbackInfo ci
    ) {
        if (!DynamicLightManager.hasTerrainLightsAt(pos.getX(), pos.getY(), pos.getZ())) return;
        var offset = state.getOffset(pos);
        int color = quadInstance.getColor();
        int red = 0, green = 0, blue = 0;
        for (int i = 0; i < 4; i++) {
            var vertex = quad.position(i);
            long lit = DynamicLightManager.shadeTerrainVertex(color, quadInstance.getLightCoords(i),
                    pos.getX() + offset.x + vertex.x(),
                    pos.getY() + offset.y + vertex.y(),
                    pos.getZ() + offset.z + vertex.z());
            int tint = (int) (lit >>> 32);
            red += (tint >>> 16) & 255;
            green += (tint >>> 8) & 255;
            blue += tint & 255;
            quadInstance.setLightCoords(i, (int) lit);
        }
        quadInstance.setColor((color & 0xFF000000) | (((red + 2) / 4) << 16) | (((green + 2) / 4) << 8) | ((blue + 2) / 4));
    }
}

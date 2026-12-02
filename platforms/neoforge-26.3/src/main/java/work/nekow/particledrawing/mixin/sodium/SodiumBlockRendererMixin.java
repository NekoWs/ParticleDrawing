package work.nekow.particledrawing.mixin.sodium;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.ShaderCompat;
import work.nekow.particledrawing.lighting.DynamicLightManager;

@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer", remap = false)
abstract class SodiumBlockRendererMixin {
    @Unique private BlockPos pd$litBlock;
    @Unique private boolean pd$emissive;

    @Inject(method = "renderModel", at = @At("HEAD"))
    private void pd$prepareTint(BlockStateModel model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        pd$litBlock = !ShaderCompat.INSTANCE.legacyPipelines()
                && DynamicLightManager.hasTerrainLightsAt(pos.getX(), pos.getY(), pos.getZ()) ? pos : null;
    }

    @ModifyExpressionValue(method = "processQuad", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/model/MutableQuadViewImpl;emissive()Z"))
    private boolean pd$rememberEmissive(boolean emissive) {
        pd$emissive = emissive;
        return emissive;
    }

    // 在顶点编码时叠一次色调，保留模型与生物群系已经写入的颜色。
    @ModifyExpressionValue(method = "bufferQuad", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/model/MutableQuadViewImpl;baseColor(I)I"))
    private int pd$tintTerrainColor(int color) {
        if (pd$litBlock == null || pd$emissive) return color;
        return DynamicLightManager.tintSodiumQuadColor(color,
                pd$litBlock.getX() + 0.5, pd$litBlock.getY() + 0.5, pd$litBlock.getZ() + 0.5);
    }
}

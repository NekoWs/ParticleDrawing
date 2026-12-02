package work.nekow.particledrawing.mixin.sodium;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import work.nekow.particledrawing.lighting.DynamicLightManager;

/** 单方块渲染（流体等）也走同一套光数据缓存，同样把动态光并进方块光。 */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.model.light.data.SingleBlockLightDataCache", remap = false)
public abstract class SodiumSingleBlockLightDataCacheMixin {
    @ModifyReturnValue(method = "get(III)I", at = @At("RETURN"))
    private int particleDrawing$raiseBlockLight(int lightData, int x, int y, int z) {
        return DynamicLightManager.lightDataWithDynamicLight(lightData, x, y, z);
    }
}

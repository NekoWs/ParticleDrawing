package work.nekow.particledrawing.mixin.sodium;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import work.nekow.particledrawing.lighting.DynamicLightManager;

/**
 * 把动态光并进 Sodium 的方块光等级。
 *
 * Sodium 的区块光照走自己的 LightDataAccess 缓存（低 4 位是方块光），在查询结果上抬高方块光，
 * 它后面的平滑光照/AO 就会自然算出更亮的顶点光照。光影包若只把这一位当环境光用，亮度会受包限制。
 */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.model.light.data.ArrayLightDataCache", remap = false)
public abstract class SodiumArrayLightDataCacheMixin {
    @ModifyReturnValue(method = "get(III)I", at = @At("RETURN"))
    private int particleDrawing$raiseBlockLight(int lightData, int x, int y, int z) {
        return DynamicLightManager.lightDataWithDynamicLight(lightData, x, y, z);
    }
}

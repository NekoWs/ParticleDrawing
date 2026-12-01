package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import work.nekow.particledrawing.lighting.DynamicLightManager;

@Mixin(LevelRenderer.class)
abstract class BrightnessGetterMixin {
    @ModifyReturnValue(method = "getLightColor(Lnet/minecraft/world/level/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;)I",
            at = @At("RETURN"))
    private static int pd$applyDynamicLight(int original, BlockAndTintGetter level, BlockPos pos) {
        if (!(level instanceof ClientLevel)) return original;
        return DynamicLightManager.getLightmapWithDynamicLight(original, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
    }
}

package work.nekow.particledrawing.mixin.fabric;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import work.nekow.particledrawing.core.client.ParticleRenderHandler;

@Mixin(GameRenderer.class)
abstract class FovMixin {
    @Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
    private void pd$fov(Camera camera, float partialTick, boolean useFovSetting, CallbackInfoReturnable<Double> ci) {
        Float fov = ParticleRenderHandler.fovOverride(partialTick);
        if (fov != null) ci.setReturnValue(fov.doubleValue());
    }
}

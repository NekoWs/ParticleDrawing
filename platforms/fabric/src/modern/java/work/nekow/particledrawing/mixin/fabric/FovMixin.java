package work.nekow.particledrawing.mixin.fabric;

import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import work.nekow.particledrawing.core.client.ParticleRenderHandler;

@Mixin(Camera.class)
abstract class FovMixin {
    @Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
    private void pd$fov(float partialTick, CallbackInfoReturnable<Float> ci) {
        Float fov = ParticleRenderHandler.fovOverride(partialTick);
        if (fov != null) ci.setReturnValue(fov);
    }
}

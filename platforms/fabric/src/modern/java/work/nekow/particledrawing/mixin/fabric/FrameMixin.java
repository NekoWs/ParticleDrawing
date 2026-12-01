package work.nekow.particledrawing.mixin.fabric;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.ParticleRenderHandler;

@Mixin(GameRenderer.class)
abstract class FrameMixin {
    @Inject(method = "extract", at = @At("HEAD"))
    private void pd$renderFrame(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
        ParticleRenderHandler.onRenderFrame(delta.getGameTimeDeltaPartialTick(false));
    }
}

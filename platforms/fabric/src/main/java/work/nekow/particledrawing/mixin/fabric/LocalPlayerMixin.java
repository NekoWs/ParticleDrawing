package work.nekow.particledrawing.mixin.fabric;

import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.ParticleRenderHandler;

@Mixin(LocalPlayer.class)
abstract class LocalPlayerMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void pd$tick(CallbackInfo ci) {
        ParticleRenderHandler.onPlayerTick();
    }
}

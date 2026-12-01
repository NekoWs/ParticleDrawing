package work.nekow.particledrawing.mixin.fabric;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.ParticleRenderHandler;

@Mixin(Minecraft.class)
abstract class ClientWorldLifecycleMixin {
    @Inject(method = "updateLevelInEngines", at = @At("TAIL"))
    private void pd$worldChanged(ClientLevel level, CallbackInfo ci) {
        if (level != null) ParticleRenderHandler.onClientLevelUnload();
    }
}

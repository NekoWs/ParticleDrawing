package work.nekow.particledrawing.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.ParticleRenderHandler;

@Mixin(ClientLevel.class)
public abstract class ClientLevelTimeTickMixin {
    @Inject(method = "tickTime", at = @At("RETURN"))
    private void pd$recordLevelTick(CallbackInfo ci) {
        ParticleRenderHandler.onLevelTimeTick((ClientLevel) (Object) this);
    }
}

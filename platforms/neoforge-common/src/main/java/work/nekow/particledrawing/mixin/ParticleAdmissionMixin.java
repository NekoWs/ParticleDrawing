package work.nekow.particledrawing.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.ClientParticleEngine;

@Mixin(value = ParticleEngine.class, priority = 450)
abstract class ParticleAdmissionMixin {
    @Shadow protected ClientLevel level;

    // Resource reload clears the group map and the pending queue without killing PD's live entries.
    @Inject(method = "clearParticles()V", at = @At("TAIL"))
    private void particleDrawing$restoreAfterClear(CallbackInfo ci) {
        ClientParticleEngine engine = ClientParticleEngine.Companion.instance();
        if (level != null && engine != null) {
            engine.restoreClearedBridges((ParticleEngine) (Object) this, level);
        }
    }

    @Inject(method = "tick()V", at = @At("HEAD"))
    private void particleDrawing$submitPendingBridges(CallbackInfo ci) {
        ClientParticleEngine engine = ClientParticleEngine.Companion.instance();
        if (engine != null) engine.submitPendingBridges((ParticleEngine) (Object) this);
    }

    @Inject(method = "tick()V", at = @At("TAIL"))
    private void particleDrawing$completeAdmission(CallbackInfo ci) {
        ClientParticleEngine engine = ClientParticleEngine.Companion.instance();
        if (engine != null) engine.completeBridgeAdmission();
    }
}

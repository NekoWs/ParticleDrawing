package work.nekow.particledrawing.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.IrisFinalParticles;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.FinalPassRenderer", remap = false)
abstract class IrisFinalPassMixin {
    @Inject(method = "renderFinalPass()V", at = @At("HEAD"), require = 0)
    private void pd$drawBeforeLens(CallbackInfo ci) {
        IrisFinalParticles.beforeFinal(this);
    }
}

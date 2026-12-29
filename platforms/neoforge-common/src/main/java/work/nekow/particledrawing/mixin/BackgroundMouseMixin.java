package work.nekow.particledrawing.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class BackgroundMouseMixin {
    // Enabled only for hidden jobs or an explicit background capture by the plugin.
    @Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
    private void pd$keepCursorFree(CallbackInfo ci) {
        ci.cancel();
    }
}

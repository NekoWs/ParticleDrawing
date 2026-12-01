package work.nekow.particledrawing.mixin;

import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.CameraPoseApplication;

@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow protected abstract void setPosition(double x, double y, double z);
    @Shadow protected abstract void setRotation(float yaw, float pitch, float roll);

    @Inject(method = "alignWithEntity", at = @At("RETURN"))
    private void pd$overrideCamera(float partialTicks, CallbackInfo ci) {
        CameraPoseApplication.apply(partialTicks, this::setPosition, this::setRotation);
    }
}

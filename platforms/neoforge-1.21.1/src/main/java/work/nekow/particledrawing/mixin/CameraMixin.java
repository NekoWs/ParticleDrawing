package work.nekow.particledrawing.mixin;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.CameraPoseApplication;
import work.nekow.particledrawing.core.client.ImmersivePortalView;

@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow protected abstract void setPosition(double x, double y, double z);
    @Shadow protected abstract void setRotation(float yaw, float pitch, float roll);

    @Inject(method = "setup", at = @At("RETURN"))
    private void pd$overrideCamera(
            BlockGetter level, Entity entity, boolean detached, boolean thirdPersonReverse,
            float partialTicks, CallbackInfo ci
    ) {
        if (!ImmersivePortalView.active()) {
            CameraPoseApplication.apply(partialTicks, this::setPosition, this::setRotation);
        }
    }
}

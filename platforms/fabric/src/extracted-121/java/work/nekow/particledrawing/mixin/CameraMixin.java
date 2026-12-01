package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Camera;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.CameraPoseApplication;

@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow protected abstract void setPosition(double x, double y, double z);
    @Shadow protected abstract void setRotation(float yaw, float pitch);
    @Shadow @Final private Quaternionf rotation;
    @Shadow @Final private Vector3f up;
    @Shadow @Final private Vector3f left;

    @Unique
    private void pd$setRotation(float yaw, float pitch, float roll) {
        setRotation(yaw, pitch);
        CameraPoseApplication.applyRoll(rotation, up, left, roll);
    }

    @Inject(method = "setup", at = @At("RETURN"))
    private void pd$overrideCamera(CallbackInfo ci, @Local(argsOnly = true) float partialTick) {
        CameraPoseApplication.apply(partialTick, this::setPosition, this::pd$setRotation);
    }
}

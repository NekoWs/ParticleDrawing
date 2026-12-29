package work.nekow.particledrawing.mixin;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.CameraPoseApplication;
import work.nekow.particledrawing.core.client.ImmersivePortalView;
import work.nekow.particledrawing.core.client.LegacyCameraRoll;

@Mixin(Camera.class)
public abstract class CameraMixin implements LegacyCameraRoll {
    @Shadow protected abstract void setPosition(double x, double y, double z);
    @Shadow protected abstract void setRotation(float yaw, float pitch);
    @Shadow @Final private Quaternionf rotation;
    @Shadow @Final private Vector3f up;
    @Shadow @Final private Vector3f left;

    @Unique private float pd$rollRadians;

    @Override
    public float pd$getRollRadians() {
        return pd$rollRadians;
    }

    @Unique
    private void pd$setRotation(float yaw, float pitch, float roll) {
        setRotation(yaw, pitch);
        if (roll == 0.0F) return;
        // 1.20 初始视向为 +Z，局部左方为 +X。相机与视图矩阵分别更新。
        pd$rollRadians = (float) Math.toRadians(roll);
        rotation.rotateZ(pd$rollRadians);
        up.set(0.0F, 1.0F, 0.0F).rotate(rotation);
        left.set(1.0F, 0.0F, 0.0F).rotate(rotation);
    }

    @Inject(method = "setup", at = @At("RETURN"))
    private void pd$overrideCamera(
            BlockGetter level, Entity entity, boolean detached, boolean thirdPersonReverse,
            float partialTicks, CallbackInfo ci
    ) {
        pd$rollRadians = 0.0F;
        if (!ImmersivePortalView.active()) {
            CameraPoseApplication.apply(partialTicks, this::setPosition, this::pd$setRotation);
        }
    }
}

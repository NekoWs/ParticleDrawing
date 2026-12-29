package work.nekow.particledrawing.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.LegacyCameraRoll;

@Mixin(GameRenderer.class)
abstract class CameraRollMixin {
    @Shadow public abstract Camera getMainCamera();

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;getXRot()F"))
    private void pd$applyRoll(float tick, long time, PoseStack view, CallbackInfo ci) {
        float roll = ((LegacyCameraRoll) getMainCamera()).pd$getRollRadians();
        if (roll != 0.0F) view.mulPose(Axis.ZP.rotation(roll));
    }
}

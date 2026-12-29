package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import work.nekow.particledrawing.core.client.LegacyCameraRoll;

@Mixin(GameRenderer.class)
abstract class CameraRollMixin {
    @Shadow public abstract Camera getMainCamera();

    @ModifyExpressionValue(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lorg/joml/Matrix4f;rotationXYZ(FFF)Lorg/joml/Matrix4f;", remap = false))
    private Matrix4f pd$applyRoll(Matrix4f view) {
        float roll = ((LegacyCameraRoll) getMainCamera()).pd$getRollRadians();
        return roll == 0.0F ? view : view.rotateLocalZ(roll);
    }
}

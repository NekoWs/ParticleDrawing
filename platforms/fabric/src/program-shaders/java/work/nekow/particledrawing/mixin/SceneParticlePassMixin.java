package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.IrisFinalParticles;
import work.nekow.particledrawing.core.client.SceneParticlePass;

@Mixin(LevelRenderer.class)
abstract class SceneParticlePassMixin {
    @Shadow private Frustum cullingFrustum;
    @Shadow private Frustum capturedFrustum;

    // Iris finalizes just before the world fog is reset on these versions.
    @Inject(method = "renderLevel", order = 900, require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;setShaderFog(Lnet/minecraft/client/renderer/FogParameters;)V"))
    private void pd$armIrisFinal(CallbackInfo ci, @Local(argsOnly = true) DeltaTracker time,
            @Local(argsOnly = true) Camera camera, @Local(argsOnly = true) GameRenderer renderer,
            @Local(argsOnly = true, ordinal = 0) Matrix4f view, @Local(argsOnly = true, ordinal = 1) Matrix4f projection) {
        if (!IrisFinalParticles.enabled() || IrisFinalParticles.drawn()) return;
        float tick = time.getGameTimeDeltaPartialTick(false);
        Frustum frustum = capturedFrustum != null ? capturedFrustum : cullingFrustum;
        IrisFinalParticles.arm(color -> pd$draw(camera, tick, frustum, renderer, view, projection, color));
    }

    @Inject(method = "renderLevel", order = 1100, at = @At("RETURN"))
    private void pd$renderSceneParticles(CallbackInfo ci, @Local(argsOnly = true) DeltaTracker time,
            @Local(argsOnly = true) Camera camera, @Local(argsOnly = true) GameRenderer renderer,
            @Local(argsOnly = true, ordinal = 0) Matrix4f view, @Local(argsOnly = true, ordinal = 1) Matrix4f projection) {
        boolean drawn = IrisFinalParticles.drawn();
        IrisFinalParticles.arm(null);
        if (!drawn) {
            pd$draw(camera, time.getGameTimeDeltaPartialTick(false),
                    capturedFrustum != null ? capturedFrustum : cullingFrustum, renderer, view, projection, 0);
        }
    }

    @Unique
    private boolean pd$draw(Camera camera, float tick, Frustum frustum, GameRenderer renderer,
            Matrix4f view, Matrix4f projection, int color) {
        var modelView = RenderSystem.getModelViewStack();
        var previousProjection = RenderSystem.getProjectionMatrix();
        var previousProjectionType = RenderSystem.getProjectionType();
        Runnable applyView = () -> {
            modelView.pushMatrix();
            if (color == 0) modelView.mul(view);
            else modelView.set(view);
            RenderSystem.setProjectionMatrix(projection, ProjectionType.PERSPECTIVE);
        };
        Runnable restoreView = () -> {
            modelView.popMatrix();
            RenderSystem.setProjectionMatrix(previousProjection, previousProjectionType);
        };
        if (color != 0) {
            return SceneParticlePass.renderIrisFinal(camera, tick, frustum, renderer.lightTexture(), applyView, restoreView, color);
        }
        SceneParticlePass.render(camera, tick, frustum, renderer.lightTexture(), applyView, restoreView);
        return true;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void pd$closeSceneParticlePass(CallbackInfo ci) {
        SceneParticlePass.close();
    }
}

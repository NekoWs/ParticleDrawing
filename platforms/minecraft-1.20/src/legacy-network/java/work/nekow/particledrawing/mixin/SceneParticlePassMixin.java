package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4f;
import com.mojang.blaze3d.vertex.PoseStack;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.IrisFinalParticles;
import work.nekow.particledrawing.core.client.SceneParticlePass;
import work.nekow.particledrawing.core.client.ShaderCompat;

// Iris finalizes at RETURN with the default priority. Mixin 0.8.6 orders these callbacks by mixin priority.
@Mixin(value = LevelRenderer.class, priority = 900)
abstract class SceneParticlePassMixin {
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;popPose()V", ordinal = 0),
            slice = @Slice(from = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/vertex/PoseStack;mulPoseMatrix(Lorg/joml/Matrix4f;)V")))
    private void pd$renderSceneParticles(PoseStack poses, float partialTick, long time, boolean outline, Camera camera, GameRenderer renderer,
        LightTexture light, Matrix4f projection, CallbackInfo ci, @Local Frustum frustum) {
        if (!ShaderCompat.INSTANCE.postShaderParticles()) {
            SceneParticlePass.render(camera, partialTick, frustum, light);
        } else if (IrisFinalParticles.enabled()) {
            IrisFinalParticles.arm(color -> pd$draw(camera, partialTick, frustum, light, poses.last().pose(), projection, color));
        }
    }

    // Iris finishes its composite at RETURN, after vanilla has already popped the world view.
    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void pd$renderAfterIris(PoseStack poses, float partialTick, long time, boolean outline, Camera camera, GameRenderer renderer,
        LightTexture light, Matrix4f projection, CallbackInfo ci, @Local Frustum frustum) {
        boolean drawn = IrisFinalParticles.drawn();
        IrisFinalParticles.arm(null);
        if (drawn || !ShaderCompat.INSTANCE.postShaderParticles()) return;
        pd$draw(camera, partialTick, frustum, light, poses.last().pose(), projection, 0);
    }

    @Unique
    private boolean pd$draw(Camera camera, float tick, Frustum frustum, LightTexture light,
            Matrix4f view, Matrix4f projection, int color) {
        PoseStack modelView = RenderSystem.getModelViewStack();
        Matrix4f previousProjection = RenderSystem.getProjectionMatrix();
        VertexSorting previousSorting = RenderSystem.getVertexSorting();
        Runnable applyView = () -> {
            modelView.pushPose();
            modelView.mulPoseMatrix(view);
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN);
        };
        Runnable restoreView = () -> {
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(previousProjection, previousSorting);
        };
        if (color != 0) {
            return SceneParticlePass.renderIrisFinal(camera, tick, frustum, light, applyView, restoreView, color);
        }
        SceneParticlePass.render(camera, tick, frustum, light, applyView, restoreView);
        return true;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void pd$closeSceneParticlePass(CallbackInfo ci) {
        SceneParticlePass.close();
    }
}

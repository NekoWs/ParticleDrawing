package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.SceneParticlePass;

@Mixin(LevelRenderer.class)
abstract class SceneParticlePassMixin {
    @Shadow private Frustum cullingFrustum;
    @Shadow private Frustum capturedFrustum;

    @Inject(method = "renderLevel", order = 1100, at = @At("RETURN"))
    private void pd$renderSceneParticles(CallbackInfo ci, @Local(argsOnly = true) DeltaTracker time,
            @Local(argsOnly = true) Camera camera, @Local(argsOnly = true) GameRenderer renderer,
            @Local(argsOnly = true, ordinal = 0) Matrix4f view, @Local(argsOnly = true, ordinal = 1) Matrix4f projection) {
        var modelView = RenderSystem.getModelViewStack();
        var previousProjection = RenderSystem.getProjectionMatrix();
        var previousProjectionType = RenderSystem.getProjectionType();
        int previousDepthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        modelView.pushMatrix().mul(view);
        RenderSystem.setProjectionMatrix(projection, ProjectionType.PERSPECTIVE);
        Minecraft.getInstance().getMainRenderTarget().bindWrite(true);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        try {
            SceneParticlePass.render(camera, time.getGameTimeDeltaPartialTick(false),
                    capturedFrustum != null ? capturedFrustum : cullingFrustum, renderer.lightTexture());
        } finally {
            modelView.popMatrix();
            RenderSystem.setProjectionMatrix(previousProjection, previousProjectionType);
            RenderSystem.depthFunc(previousDepthFunc);
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void pd$closeSceneParticlePass(CallbackInfo ci) {
        SceneParticlePass.close();
    }
}

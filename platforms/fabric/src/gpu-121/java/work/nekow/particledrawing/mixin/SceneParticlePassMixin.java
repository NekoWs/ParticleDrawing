package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.SceneParticlePass;
import work.nekow.particledrawing.core.client.GpuParticleFrameKt;
import work.nekow.particledrawing.core.client.IrisFinalParticles;

@Mixin(LevelRenderer.class)
abstract class SceneParticlePassMixin {
    @Shadow private Frustum cullingFrustum;
    @Shadow private Frustum capturedFrustum;

    // Iris finalizes while the world renderer still owns the rendered entity list.
    @Inject(method = "renderLevel", order = 900, require = 0,
            at = @At(value = "INVOKE", target = "Ljava/util/List;clear()V", remap = false))
    private void pd$armIrisFinal(CallbackInfo ci, @Local(argsOnly = true) DeltaTracker time,
            @Local(argsOnly = true) Camera camera, @Local(argsOnly = true, ordinal = 0) Matrix4f view,
            @Local(argsOnly = true, ordinal = 1) Matrix4f projection, @Local(argsOnly = true) GpuBufferSlice fog) {
        if (!IrisFinalParticles.enabled() || IrisFinalParticles.drawn()) return;
        float tick = time.getGameTimeDeltaPartialTick(false);
        Frustum frustum = capturedFrustum != null ? capturedFrustum : cullingFrustum;
        IrisFinalParticles.arm(color -> SceneParticlePass.renderIrisFinal(
                camera, tick, frustum, view, projection, GpuParticleFrameKt.gpuParticleFog(fog), color));
    }

    @Inject(method = "renderLevel", order = 1100, at = @At("RETURN"))
    private void pd$renderSceneParticles(CallbackInfo ci, @Local(argsOnly = true) DeltaTracker time,
            @Local(argsOnly = true) Camera camera, @Local(argsOnly = true, ordinal = 0) Matrix4f view,
            @Local(argsOnly = true, ordinal = 1) Matrix4f projection, @Local(argsOnly = true) GpuBufferSlice fog) {
        boolean drawn = IrisFinalParticles.drawn();
        IrisFinalParticles.arm(null);
        if (!drawn) {
            SceneParticlePass.render(camera, time.getGameTimeDeltaPartialTick(false),
                    capturedFrustum != null ? capturedFrustum : cullingFrustum, view, projection, GpuParticleFrameKt.gpuParticleFog(fog));
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void pd$closeSceneParticlePass(CallbackInfo ci) {
        SceneParticlePass.close();
    }
}

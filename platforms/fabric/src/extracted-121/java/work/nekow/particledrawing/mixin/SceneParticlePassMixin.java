package work.nekow.particledrawing.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.LevelRenderState;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.SceneParticlePass;

@Mixin(LevelRenderer.class)
abstract class SceneParticlePassMixin {
    @Inject(method = "submitEntities", at = @At("TAIL"))
    private void pd$submitLights(PoseStack poses, LevelRenderState state, SubmitNodeCollector collector, CallbackInfo ci) {
        SceneParticlePass.submitLights(poses, state, collector);
    }

    // Iris finishes the world composite before the hand; scene particles use the completed world depth.
    @Inject(method = "renderLevel", order = 1100, at = @At("RETURN"))
    private void pd$renderParticles(
            GraphicsResourceAllocator allocator, DeltaTracker time, boolean outline, Camera camera,
            Matrix4f view, Matrix4f projection, Matrix4f frustumProjection, GpuBufferSlice fog,
            Vector4f fogColor, boolean sky, CallbackInfo ci
    ) {
        SceneParticlePass.render(camera, view, projection, fog);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void pd$close(CallbackInfo ci) {
        SceneParticlePass.close();
    }
}

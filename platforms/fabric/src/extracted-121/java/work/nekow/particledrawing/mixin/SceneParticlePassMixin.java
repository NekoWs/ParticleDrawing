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
import work.nekow.particledrawing.core.client.IrisFinalParticles;
import work.nekow.particledrawing.core.client.SceneParticlePass;

@Mixin(LevelRenderer.class)
abstract class SceneParticlePassMixin {
    @Inject(method = "submitEntities", at = @At("TAIL"))
    private void pd$submitLights(PoseStack poses, LevelRenderState state, SubmitNodeCollector collector, CallbackInfo ci) {
        SceneParticlePass.submitLights(poses, state, collector);
    }

    // Iris finalizes at this matrix pop. Arm just before its injection for the current view.
    @Inject(method = "renderLevel", order = 900, require = 0, at = @At(value = "INVOKE",
            target = "Lorg/joml/Matrix4fStack;popMatrix()Lorg/joml/Matrix4fStack;", remap = false))
    private void pd$armIrisFinal(
            GraphicsResourceAllocator allocator, DeltaTracker time, boolean outline, Camera camera,
            Matrix4f view, Matrix4f projection, Matrix4f frustumProjection, GpuBufferSlice fog,
            Vector4f fogColor, boolean sky, CallbackInfo ci
    ) {
        if (IrisFinalParticles.enabled()) {
            IrisFinalParticles.arm(color -> SceneParticlePass.renderIrisFinal(camera, view, projection, fog, color));
        }
    }

    // Fall back to the completed world when the Iris final pass did not submit the particles.
    @Inject(method = "renderLevel", order = 1100, at = @At("RETURN"))
    private void pd$renderParticles(
            GraphicsResourceAllocator allocator, DeltaTracker time, boolean outline, Camera camera,
            Matrix4f view, Matrix4f projection, Matrix4f frustumProjection, GpuBufferSlice fog,
            Vector4f fogColor, boolean sky, CallbackInfo ci
    ) {
        boolean drawn = IrisFinalParticles.drawn();
        IrisFinalParticles.arm(null);
        if (!drawn) SceneParticlePass.render(camera, view, projection, fog);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void pd$close(CallbackInfo ci) {
        SceneParticlePass.close();
    }
}

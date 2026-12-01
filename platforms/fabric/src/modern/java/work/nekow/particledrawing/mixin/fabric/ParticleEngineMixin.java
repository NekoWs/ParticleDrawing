package work.nekow.particledrawing.mixin.fabric;

import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import work.nekow.particledrawing.core.client.BatchedQuadParticleGroup;

import static work.nekow.particledrawing.core.client.BatchedQuadParticleGroupKt.getBATCHED_QUADS;

@Mixin(ParticleEngine.class)
abstract class ParticleEngineMixin {
    @Shadow @Final private Map<ParticleRenderType, ParticleGroup<?>> particles;

    @Inject(method = "createParticleGroup", at = @At("HEAD"), cancellable = true)
    private void pd$createGroup(ParticleRenderType type, CallbackInfoReturnable<ParticleGroup<?>> ci) {
        if (type == getBATCHED_QUADS()) {
            ci.setReturnValue(new BatchedQuadParticleGroup((ParticleEngine) (Object) this, type));
        }
    }

    @Inject(method = "extract", at = @At("TAIL"))
    private void pd$extractGroup(ParticlesRenderState state, Frustum frustum, Camera camera, float partialTick, CallbackInfo ci) {
        var group = particles.get(getBATCHED_QUADS());
        if (group != null) state.add(group.extractRenderState(frustum, camera, partialTick));
    }
}

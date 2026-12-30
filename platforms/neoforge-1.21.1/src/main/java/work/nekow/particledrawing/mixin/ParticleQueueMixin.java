package work.nekow.particledrawing.mixin;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.function.Function;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import static work.nekow.particledrawing.core.client.ParticleRenderTypesKt.isParticleDrawingRenderType;

/** Forge、NeoForge 旧粒子引擎。只对 PD 的渲染组使用已有客户端容量预算。 */
@Mixin(ParticleEngine.class)
abstract class ParticleQueueMixin {
    // 原版队列在同一渲染组超过 16,384 颗时会静默挤掉最早的成员，PD 仍将它们计为活跃。
    @ModifyArg(method = "tick()V", index = 1, at = @At(value = "INVOKE", remap = false,
        target = "Ljava/util/Map;computeIfAbsent(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;"))
    private Function<ParticleRenderType, Queue<Particle>> particleDrawing$queueFactory(
        Object key, Function<ParticleRenderType, Queue<Particle>> original
    ) {
        if (key instanceof ParticleRenderType type && isParticleDrawingRenderType(type)) {
            return ignored -> new ArrayDeque<>();
        }
        return original;
    }
}

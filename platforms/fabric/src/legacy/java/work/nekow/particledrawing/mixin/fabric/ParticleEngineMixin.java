package work.nekow.particledrawing.mixin.fabric;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.function.Function;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import static work.nekow.particledrawing.core.client.ParticleRenderTypesKt.isParticleDrawingRenderType;
import static work.nekow.particledrawing.core.client.ParticleRenderTypesKt.isTranslucentParticleDrawingRenderType;

@Mixin(ParticleEngine.class)
abstract class ParticleEngineMixin {
    @Shadow @Final private Map<ParticleRenderType, Queue<Particle>> particles;

    // Iris selects a different render order for each phase before this iterator is created.
    @WrapOperation(method = "render", at = @At(value = "INVOKE", ordinal = 0, remap = false,
            target = "Ljava/util/List;iterator()Ljava/util/Iterator;"))
    private Iterator<ParticleRenderType> pd$renderGroups(List<ParticleRenderType> vanilla, Operation<Iterator<ParticleRenderType>> original) {
        boolean opaque = vanilla.contains(ParticleRenderType.PARTICLE_SHEET_OPAQUE);
        boolean translucent = vanilla.contains(ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT);
        List<ParticleRenderType> order = null;
        for (var type : particles.keySet()) {
            if (isParticleDrawingRenderType(type)) {
                boolean enabled = isTranslucentParticleDrawingRenderType(type) ? translucent : opaque;
                if (!enabled || vanilla.contains(type)) continue;
                if (order == null) order = new ArrayList<>(vanilla);
                order.add(type);
            }
        }
        return original.call(order == null ? vanilla : order);
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", remap = false,
            target = "Ljava/util/Map;computeIfAbsent(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;"))
    private Object pd$particleQueue(
            Map<ParticleRenderType, Queue<Particle>> groups,
            Object type,
            Function<ParticleRenderType, Queue<Particle>> vanilla,
            Operation<Object> original
    ) {
        if (type instanceof ParticleRenderType renderType && isParticleDrawingRenderType(renderType)) {
            return original.call(groups, type, (Function<ParticleRenderType, Queue<Particle>>) ignored -> new ArrayDeque<>());
        }
        return original.call(groups, type, vanilla);
    }
}

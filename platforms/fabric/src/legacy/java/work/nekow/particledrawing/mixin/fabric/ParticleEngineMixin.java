package work.nekow.particledrawing.mixin.fabric;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.function.Function;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import static work.nekow.particledrawing.core.client.ParticleRenderTypesKt.isParticleDrawingRenderType;

@Mixin(ParticleEngine.class)
abstract class ParticleEngineMixin {
    @Shadow @Final private Map<ParticleRenderType, Queue<Particle>> particles;

    @ModifyExpressionValue(method = "render", at = @At(value = "FIELD", opcode = Opcodes.GETSTATIC,
            target = "Lnet/minecraft/client/particle/ParticleEngine;RENDER_ORDER:Ljava/util/List;"))
    private List<ParticleRenderType> pd$renderGroups(List<ParticleRenderType> vanilla) {
        List<ParticleRenderType> order = null;
        for (var type : particles.keySet()) {
            if (isParticleDrawingRenderType(type)) {
                if (order == null) order = new ArrayList<>(vanilla);
                order.add(type);
            }
        }
        return order == null ? vanilla : order;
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

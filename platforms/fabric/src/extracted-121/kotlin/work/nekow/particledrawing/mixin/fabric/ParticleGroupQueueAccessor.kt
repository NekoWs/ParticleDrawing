package work.nekow.particledrawing.mixin.fabric

import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.ParticleGroup
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Mutable
import org.spongepowered.asm.mixin.gen.Accessor
import java.util.Queue

@Mixin(ParticleGroup::class)
interface ParticleGroupQueueAccessor {
    @Mutable
    @Accessor("particles")
    fun pdrawSetParticleQueue(queue: Queue<Particle>)
}

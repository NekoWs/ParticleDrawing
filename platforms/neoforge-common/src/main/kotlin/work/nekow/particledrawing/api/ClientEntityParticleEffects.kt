package work.nekow.particledrawing.api

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.animation.recipe.ParticleRecipeExecution
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.core.client.ClientParticleSources
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId

/** Client-only named recipe bindings for entities currently present in the client level. */
object ClientEntityParticleEffects {
    @JvmField val IMPACT = EntityParticleEffects.IMPACT
    @JvmField val DEATH = EntityParticleEffects.DEATH

    private class Binding(var source: ClientSourceHandle?, val events: MutableMap<ResourceId, EntityParticleBurst>) {
        fun stop() {
            source?.stop()
            source = null
        }
    }

    private class Bindings(entity: Entity) {
        val named = linkedMapOf<String, Binding>()
        var dead = (entity as? LivingEntity)?.isDeadOrDying == true
    }

    private val bindings = hashMapOf<Entity, Bindings>()
    private var bindingCount = 0
    private const val MAX_BINDINGS = 1_000_000
    private const val MAX_EVENTS = 64
    private val logger = LogManager.getLogger("ParticleDrawing")

    @JvmStatic
    @JvmOverloads
    fun bind(
        entity: Entity,
        name: String,
        emission: ParticleRecipe? = null,
        events: Map<ResourceId, EntityParticleBurst> = emptyMap(),
        emissionMode: ParticleRecipeMode = ParticleRecipeMode.STANDARD,
    ): Boolean {
        val level = entity.level()
        LocalParticleWorld.requireCurrent(level)
        if (bindings[entity]?.named?.containsKey(name) == true) return false
        requireLocalized(!entity.isRemoved && Minecraft.getInstance().level?.getEntity(entity.id) === entity &&
            name.isNotBlank() && name.length <= 64 &&
            (emission != null || events.isNotEmpty()) && events.size <= MAX_EVENTS) { translation("error.binding.invalid") }
        requireLocalized(bindingCount < MAX_BINDINGS) { translation("error.binding.limit", MAX_BINDINGS) }
        requireLocalized((emission == null || emission.lifetime > 0) && events.values.all { it.recipe.lifetime > 0 }) {
            translation("error.binding.lifetime")
        }
        val anchor = RecipeAnchor(entity.position())
        val frozen = events.mapValuesTo(linkedMapOf()) { (_, burst) ->
            val recipe = ClientParticleSources.freezeRecipe(burst.recipe)
            recipe.validate()
            RecipeRuntime.requireCadence(recipe, burst = true)
            ParticleRecipeExecution.validate(recipe, anchor, burst = true, mode = burst.mode)
            burst.copy(recipe = recipe)
        }
        val source = emission?.let {
            val followed = RecipeAnchor(entity.position(), entity.uuid, entity.id)
            val start = ClientParticleSources.prepareLocal(it, followed, false, emissionMode)
            ClientSourceHandle(start(), level)
        }
        bindings.getOrPut(entity) { Bindings(entity) }.named[name] = Binding(source, frozen)
        bindingCount++
        return true
    }

    @JvmStatic
    fun isBound(entity: Entity, name: String): Boolean {
        LocalParticleWorld.requireCurrent(entity.level())
        return bindings[entity]?.named?.containsKey(name) == true
    }

    @JvmStatic
    fun names(entity: Entity): List<String> {
        LocalParticleWorld.requireCurrent(entity.level())
        return bindings[entity]?.named?.keys?.toList().orEmpty()
    }

    @JvmStatic
    fun unbind(entity: Entity, name: String): Boolean {
        LocalParticleWorld.requireCurrent(entity.level())
        val named = bindings[entity]?.named ?: return false
        val binding = named.remove(name) ?: return false
        if (named.isEmpty()) bindings.remove(entity)
        bindingCount--
        binding.stop()
        return true
    }

    /** Dispatch a built-in or mod-defined visual event in the client world. */
    @JvmStatic
    fun trigger(entity: Entity, event: ResourceId, position: Vec3): Int {
        val level = entity.level()
        LocalParticleWorld.requireCurrent(level)
        val named = bindings[entity]?.named ?: return 0
        requireLocalized(position.x.isFinite() && position.y.isFinite() && position.z.isFinite()) {
            translation("error.render.position_range")
        }
        val anchor = RecipeAnchor(position)
        var started = 0
        for (binding in named.values) {
            val burst = binding.events[event] ?: continue
            if (!burst.each) binding.events.remove(event)
            if (burst.stopEmission) binding.stop()
            try {
                ClientParticleSources.prepareLocal(burst.recipe, anchor, true, burst.mode)()
                started++
            } catch (error: IllegalArgumentException) {
                logger.warn("Could not start {} client particle burst for {}: {}", event, entity.uuid, error.message)
            }
        }
        return started
    }

    internal fun onImpact(projectile: Entity, position: Vec3) {
        if (projectile in bindings && projectile.level() === Minecraft.getInstance().level) {
            trigger(projectile, IMPACT, position)
        }
    }

    internal fun tick() {
        if (bindings.isEmpty()) return
        val level = Minecraft.getInstance().level ?: return
        val iterator = bindings.entries.iterator()
        while (iterator.hasNext()) {
            val (entity, state) = iterator.next()
            if (entity.level() !== level) {
                bindingCount -= state.named.size
                iterator.remove()
                continue
            }
            if (entity.isRemoved || level.getEntity(entity.id) !== entity) {
                state.named.values.forEach(Binding::stop)
                bindingCount -= state.named.size
                iterator.remove()
                continue
            }
            val dead = (entity as? LivingEntity)?.isDeadOrDying == true
            if (dead && !state.dead) trigger(entity, DEATH, entity.position())
            state.dead = dead
        }
    }

    internal fun clear() {
        bindings.clear()
        bindingCount = 0
    }
}

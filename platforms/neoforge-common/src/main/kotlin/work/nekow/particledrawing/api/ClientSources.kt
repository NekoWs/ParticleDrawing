package work.nekow.particledrawing.api

import net.minecraft.world.level.Level
import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.core.client.ClientParticleSources
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import java.util.UUID

/** Client-only recipe playback in the current client level. */
object ClientSources {
    @JvmStatic
    @JvmOverloads
    fun start(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean = false): ClientSourceHandle =
        launch(level, recipe, anchor, burst, ParticleRecipeMode.STANDARD)

    @JvmStatic
    @JvmOverloads
    fun startInstanced(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean = false): ClientSourceHandle =
        launch(level, recipe, anchor, burst, ParticleRecipeMode.INSTANCED)

    @JvmStatic
    fun burstGpu(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor): ClientSourceHandle =
        launch(level, recipe, anchor, true, ParticleRecipeMode.GPU)

    @JvmStatic
    fun startBlock(level: Level, plan: ParticleEmitterBlock.Plan, anchor: RecipeAnchor): ClientSourceHandle? {
        LocalParticleWorld.requireCurrent(level)
        val recipe = plan.toRecipe()
        ClientParticleSources.validateLocalBatch(1)
        val start = ClientParticleSources.prepareLocal(recipe, anchor, plan.burst, ParticleSources.automaticMode(recipe))
        return if (plan.dryRun) null else ClientSourceHandle(start(), level)
    }

    @JvmStatic
    fun startComposition(level: Level, plan: ParticleComposition.Plan, anchor: RecipeAnchor): List<ClientSourceHandle> {
        LocalParticleWorld.requireCurrent(level)
        val recipes = plan.batches.mapNotNull { batch ->
            batch.toRecipe(plan.lifetime, batch.resolveSeeds { name -> ClientPointSets.get(level, name).points.points })
        }
        ClientParticleSources.validateLocalBatch(recipes.size)
        val starts = recipes.map { recipe ->
            ClientParticleSources.prepareLocal(recipe, anchor, true, ParticleSources.automaticMode(recipe))
        }
        if (plan.dryRun) return emptyList()
        val started = arrayListOf<ClientSourceHandle>()
        try {
            for (start in starts) started.add(ClientSourceHandle(start(), level))
        } catch (failure: RuntimeException) {
            started.forEach { it.remove() }
            throw failure
        }
        return started
    }

    @JvmStatic
    fun startReplacing(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor,
                       targets: Collection<ClientSourceHandle>, predicate: String): ClientSourceHandle {
        LocalParticleWorld.requireCurrent(level)
        val start = ClientParticleSources.prepareLocal(recipe, anchor, false, ParticleRecipeMode.INSTANCED,
            targets = idsInLevel(level, targets), predicate = predicate)
        return ClientSourceHandle(start(), level)
    }

    @JvmStatic
    fun select(level: Level, targets: Collection<ClientSourceHandle>): SourceSelection {
        LocalParticleWorld.requireCurrent(level)
        return SourceSelection(ClientParticleSources.endpoint(level, idsInLevel(level, targets)))
    }

    /** 旧写法保留返回类型与本地坐标语义。 */
    @Suppress("DEPRECATION")
    @Deprecated("Use ClientSources.select(level, targets).local().once(impulse.asKick())", level = DeprecationLevel.WARNING)
    @JvmStatic
    fun impulse(level: Level, targets: Collection<ClientSourceHandle>, impulse: RecipeSegmentImpulse) {
        select(level, targets).local().once(impulse.asKick())
    }

    private fun launch(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor,
                       burst: Boolean, mode: ParticleRecipeMode): ClientSourceHandle {
        LocalParticleWorld.requireCurrent(level)
        return ClientSourceHandle(ClientParticleSources.prepareLocal(recipe, anchor, burst, mode)(), level)
    }

    private fun idsInLevel(level: Level, targets: Collection<ClientSourceHandle>): List<UUID> {
        requireLocalized(targets.all { it.level === level }) { translation("error.recipe.source_level") }
        return targets.map { it.id }.distinct()
    }
}

/** A client-local source handle is scoped to the level in which it was created. */
class ClientSourceHandle internal constructor(val id: UUID, internal val level: Level) {
    fun update(recipe: ParticleRecipe) = apply { checkLevel(); ClientParticleSources.updateLocal(id, recipe) }
    fun anchor(anchor: RecipeAnchor) = apply { checkLevel(); ClientParticleSources.anchorLocal(id, anchor) }
    fun variable(name: String, value: Double) = apply { checkLevel(); ClientParticleSources.variableLocal(id, name, value) }
    fun stop() = apply { checkLevel(); ClientParticleSources.stopLocal(id, false) }
    fun remove() = apply { checkLevel(); ClientParticleSources.stopLocal(id, true) }
    fun removeWhere(predicate: String) = apply { checkLevel(); ClientParticleSources.editLocal(id, predicate, emptyMap(), true) }
    fun changeWhere(predicate: String, changes: Map<String, String>) = apply {
        checkLevel()
        ClientParticleSources.editLocal(id, predicate, changes, false)
    }
    fun motionWhere(predicate: String, motion: Map<String, String>?) = apply {
        checkLevel()
        ClientParticleSources.motionLocal(id, predicate, motion)
    }
    fun select() = ClientSources.select(level, listOf(this))
    @Suppress("DEPRECATION")
    @Deprecated("Use select().local().once(impulse.asKick()) and retain this handle for chaining",
        level = DeprecationLevel.WARNING)
    fun impulse(impulse: RecipeSegmentImpulse) = apply { select().local().once(impulse.asKick()) }
    fun isContinuouslyEmitting(): Boolean { checkLevel(); return ClientParticleSources.emittingLocal(id) }
    fun isActive(): Boolean { checkLevel(); return ClientParticleSources.activeLocal(id) }

    private fun checkLevel() = LocalParticleWorld.requireCurrent(level)
}

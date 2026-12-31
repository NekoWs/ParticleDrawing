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
        launch(level, recipe, anchor, SourceLaunch.using(ParticleRecipeMode.STANDARD, SourceLaunch.cadence(burst)))

    @JvmStatic
    @JvmOverloads
    fun startInstanced(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean = false): ClientSourceHandle =
        launch(level, recipe, anchor, SourceLaunch.using(ParticleRecipeMode.INSTANCED, SourceLaunch.cadence(burst)))

    @JvmStatic
    fun burstGpu(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor): ClientSourceHandle =
        launch(level, recipe, anchor, SourceLaunch.using(ParticleRecipeMode.GPU, SourceLaunch.Cadence.BURST))

    /** 检查当前配方、锚点、执行方式和容量，返回配方模式，不预留名额。 */
    @JvmStatic
    fun checkLaunch(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor, plan: SourceLaunch): ParticleRecipeMode {
        LocalParticleWorld.requireCurrent(level)
        plan.requireLocal()
        ClientParticleSources.validateLocalBatch(1)
        val mode = plan.modeFor(recipe)
        ClientParticleSources.prepareLocal(recipe, anchor, plan.burst, mode)
        return mode
    }

    @JvmStatic
    fun launch(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor, plan: SourceLaunch): ClientSourceHandle {
        LocalParticleWorld.requireCurrent(level)
        plan.requireLocal()
        val mode = plan.modeFor(recipe)
        return ClientSourceHandle(ClientParticleSources.prepareLocal(recipe, anchor, plan.burst, mode)(), level)
    }

    private fun batches(level: Level, anchor: RecipeAnchor): SourceBatches<ClientSourceHandle> {
        LocalParticleWorld.requireCurrent(level)
        return SourceBatches(
            capacity = ClientParticleSources::validateLocalBatch,
            prepare = { recipe, plan, _ ->
                val start = ClientParticleSources.prepareValidatedLocal(recipe, anchor, plan.burst, plan.modeFor(recipe))
                return@SourceBatches { ClientSourceHandle(start(), level) }
            },
            remove = { it.remove() },
        )
    }

    /** dry-run 校验后返回 null。 */
    @JvmStatic
    fun startBlock(level: Level, plan: ParticleEmitterBlock.Plan, anchor: RecipeAnchor): ClientSourceHandle? =
        batches(level, anchor).block(plan)

    /** 所有批次通过校验后才启动。dry-run 或筛选为空时返回空列表。 */
    @JvmStatic
    fun startComposition(level: Level, plan: ParticleComposition.Plan, anchor: RecipeAnchor): List<ClientSourceHandle> =
        batches(level, anchor).composition(plan) { name -> ClientPointSets.get(level, name).points.points }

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

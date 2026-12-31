package work.nekow.particledrawing.api

import net.minecraft.server.level.ServerLevel
import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.recipe.ParticleRecipeExecution
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.core.server.ServerParticleSources
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import java.util.UUID

/** 采样声明的服务端入口；与命令共用同一套出生、运动和筛选行为。 */
object ParticleSources {
    @JvmStatic
    @JvmOverloads
    fun start(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean = false,
    ): ParticleSourceHandle =
        ParticleSourceHandle(ServerParticleSources.start(level, recipe, anchor, burst), level)

    /** 服务端计算碰撞和事件，玩家进入视距时接收已运行的状态和尾迹。 */
    @JvmStatic
    @JvmOverloads
    fun startSynced(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean = false,
    ): ParticleSourceHandle =
        ParticleSourceHandle(ServerParticleSources.start(level, recipe, anchor, burst, synced = true), level)

    @JvmStatic
    @JvmOverloads
    fun startInstanced(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean = false,
    ): ParticleSourceHandle =
        ParticleSourceHandle(ServerParticleSources.start(level, recipe, anchor, burst, mode = ParticleRecipeMode.INSTANCED), level)

    @JvmStatic
    fun burstGpu(level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor): ParticleSourceHandle =
        ParticleSourceHandle(ServerParticleSources.start(level, recipe, anchor, burst = true, mode = ParticleRecipeMode.GPU), level)

    /** Validates and starts a parsed block. Dry-run plans validate and return null. */
    @JvmStatic
    fun startBlock(level: ServerLevel, plan: ParticleEmitterBlock.Plan, anchor: RecipeAnchor): ParticleSourceHandle? {
        val recipe = plan.toRecipe()
        val start = prepareValidatedStart(level, recipe, anchor, plan.burst, false, automaticMode(recipe))
        return if (plan.dryRun) null else start()
    }

    /** Resolves point sets and validates all batches before starting any of them. Dry runs return an empty list. */
    @JvmStatic
    fun startComposition(
        level: ServerLevel, plan: ParticleComposition.Plan, anchor: RecipeAnchor,
    ): List<ParticleSourceHandle> {
        val recipes = plan.batches.mapNotNull { batch ->
            batch.toRecipe(plan.lifetime, batch.resolveSeeds { name -> PointSets.get(level, name).points.points })
        }
        val starts = recipes.map { recipe ->
            prepareValidatedStart(
                level, recipe, anchor, true, false, automaticMode(recipe), batchSize = recipes.size,
            )
        }
        return if (plan.dryRun) emptyList() else starts.map { it() }
    }

    /** Starts a one-tick instanced source, replacing particles selected from the given sources. */
    @JvmStatic
    fun startReplacing(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor,
        targets: Collection<ParticleSourceHandle>, predicate: String,
    ): ParticleSourceHandle {
        recipe.validate()
        return prepareValidatedStart(level, recipe, anchor, false, false, ParticleRecipeMode.INSTANCED,
            replacement = Replacement(targets, predicate))()
    }

    @JvmStatic
    fun select(level: ServerLevel, targets: Collection<ParticleSourceHandle>): SourceSelection {
        return SourceSelection(ServerParticleSources.endpoint(level, idsInLevel(level, targets)))
    }

    /** 旧写法保留返回类型与本地坐标语义。 */
    @Suppress("DEPRECATION")
    @Deprecated("Use ParticleSources.select(level, targets).local().once(impulse.asKick())", level = DeprecationLevel.WARNING)
    @JvmStatic
    fun impulse(level: ServerLevel, targets: Collection<ParticleSourceHandle>, impulse: RecipeSegmentImpulse) {
        select(level, targets).local().once(impulse.asKick())
    }

    internal data class Replacement(val targets: Collection<ParticleSourceHandle>, val predicate: String)

    internal fun automaticMode(recipe: ParticleRecipe): ParticleRecipeMode =
        if (recipe.visual.sceneMaterial.active || recipe.strandSamples != 0 && !ParticleRecipeExecution.canInstanceStrand(recipe))
            ParticleRecipeMode.STANDARD
        else ParticleRecipeMode.INSTANCED

    internal fun prepareValidatedStart(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean,
        synced: Boolean, mode: ParticleRecipeMode, replacing: Set<UUID> = emptySet(), batchSize: Int = 1,
        replacement: Replacement? = null,
    ): () -> ParticleSourceHandle {
        val removal = replacement?.let { ServerParticleSources.Replacement(idsInLevel(level, it.targets), it.predicate) }
        val start = ServerParticleSources.prepareValidatedStart(
            level, recipe, anchor, burst, synced, mode, replacing, batchSize = batchSize, replacement = removal,
        )
        return { ParticleSourceHandle(start(), level) }
    }

    private fun idsInLevel(level: ServerLevel, targets: Collection<ParticleSourceHandle>): List<UUID> {
        requireLocalized(targets.all { it.level === level }) { translation("error.recipe.source_level") }
        return targets.map { it.id }.distinct()
    }
}

class ParticleSourceHandle internal constructor(val id: UUID, internal val level: ServerLevel) {
    fun update(recipe: ParticleRecipe) = apply { ServerParticleSources.update(id, recipe, level) }
    fun anchor(anchor: RecipeAnchor) = apply { ServerParticleSources.anchor(id, anchor, level) }
    /** 修改一个变量，保留采样布局和现存粒子。 */
    fun variable(name: String, value: Double) = apply { ServerParticleSources.variable(id, name, value, level) }
    /** 停止出生，现有粒子继续运动并走完寿命。 */
    fun stop() = apply { ServerParticleSources.stop(id, level, false) }
    /** 停止并立即移除全部成员。 */
    fun remove() = apply { ServerParticleSources.stop(id, level, true) }
    fun removeWhere(predicate: String) = apply { ServerParticleSources.edit(id, predicate, emptyMap(), true, level) }
    fun changeWhere(predicate: String, changes: Map<String, String>) = apply { ServerParticleSources.edit(id, predicate, changes, false, level) }
    /** 用新的逐刻输出替换选中存活粒子的运动。空映射保留物理积分，null 恢复来源运动。 */
    fun motionWhere(predicate: String, motion: Map<String, String>?) = apply {
        prepareMotion(predicate, motion)()
    }
    fun select() = ParticleSources.select(level, listOf(this))
    @Suppress("DEPRECATION")
    @Deprecated("Use select().local().once(impulse.asKick()) and retain this handle for chaining",
        level = DeprecationLevel.WARNING)
    fun impulse(impulse: RecipeSegmentImpulse) = apply { select().local().once(impulse.asKick()) }

    /** Whether this continuous source is still emitting. Bursts always return false. */
    fun isContinuouslyEmitting(): Boolean = ServerParticleSources.isContinuouslyEmitting(id)

    /** A stopped source can remain active while its existing particles can still be manipulated. */
    fun isActive() = ServerParticleSources.active(id)

    internal fun checkUpdate(recipe: ParticleRecipe, anchor: RecipeAnchor) =
        ServerParticleSources.checkUpdate(id, recipe, anchor)

    internal fun checkAnchor(anchor: RecipeAnchor) = ServerParticleSources.checkAnchor(id, anchor)

    internal fun checkEdit(predicate: String, changes: Map<String, String>) =
        ServerParticleSources.checkEdit(id, predicate, changes)

    internal fun prepareMotion(predicate: String, motion: Map<String, String>?): () -> Unit =
        ServerParticleSources.prepareMotion(id, predicate, motion, level)
}

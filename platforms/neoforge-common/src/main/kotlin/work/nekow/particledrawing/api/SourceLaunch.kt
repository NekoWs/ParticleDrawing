package work.nekow.particledrawing.api

import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.recipe.ParticleRecipeExecution
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3

/** 发射时机、模拟端与配方执行模式。自动模式只在 STANDARD 和 INSTANCED 之间选择。 */
class SourceLaunch private constructor(
    val cadence: Cadence,
    val authority: Authority,
    val mode: ParticleRecipeMode?,
) {
    enum class Cadence { START, BURST }
    enum class Authority { CLIENT, SERVER }

    internal val burst get() = cadence == Cadence.BURST
    internal val serverSimulation get() = authority == Authority.SERVER

    /** 按配方选路。可用性、预算和锚点由 ClientSources 或 ParticleSources 的 checkLaunch 检查。 */
    fun modeFor(recipe: ParticleRecipe): ParticleRecipeMode = mode ?: automaticMode(recipe)

    internal fun requireLocal() {
        requireLocalized(!serverSimulation) { translation("error.recipe.local_synced") }
    }

    companion object {
        @JvmStatic @JvmOverloads
        fun using(mode: ParticleRecipeMode, cadence: Cadence = Cadence.START): SourceLaunch {
            requireLocalized(mode != ParticleRecipeMode.GPU || cadence == Cadence.BURST) {
                translation("error.recipe.gpu_unsupported")
            }
            return SourceLaunch(cadence, Authority.CLIENT, mode)
        }

        @JvmStatic @JvmOverloads
        fun automatic(cadence: Cadence = Cadence.START) = SourceLaunch(cadence, Authority.CLIENT, null)

        @JvmStatic @JvmOverloads
        fun synced(cadence: Cadence = Cadence.START) = SourceLaunch(cadence, Authority.SERVER, ParticleRecipeMode.STANDARD)

        internal fun cadence(burst: Boolean) = if (burst) Cadence.BURST else Cadence.START

        internal fun automaticMode(recipe: ParticleRecipe): ParticleRecipeMode =
            if (recipe.visual.sceneMaterial.active || recipe.strandSamples != 0 && !ParticleRecipeExecution.canInstanceStrand(recipe))
                ParticleRecipeMode.STANDARD
            else ParticleRecipeMode.INSTANCED
    }
}

/** 解析出的配方已在 toRecipe 校验。先准备全批，提交失败按相反顺序撤销已启动的来源。 */
internal class SourceBatches<H>(
    private val capacity: (Int) -> Unit = {},
    private val prepare: (ParticleRecipe, SourceLaunch, Int) -> () -> H,
    private val remove: (H) -> Unit,
) {
    fun block(plan: ParticleEmitterBlock.Plan): H? {
        val recipe = plan.toRecipe()
        capacity(1)
        val start = prepare(recipe, SourceLaunch.automatic(SourceLaunch.cadence(plan.burst)), 1)
        return if (plan.dryRun) null else start()
    }

    fun composition(plan: ParticleComposition.Plan, points: (String) -> List<Vec3>): List<H> {
        val recipes = plan.batches.mapNotNull { batch ->
            batch.toRecipe(plan.lifetime, batch.resolveSeeds(points))
        }
        capacity(recipes.size)
        if (recipes.isEmpty()) return emptyList()
        val launch = SourceLaunch.automatic(SourceLaunch.Cadence.BURST)
        val starts = recipes.map { prepare(it, launch, recipes.size) }
        if (plan.dryRun) return emptyList()
        val started = ArrayList<H>(starts.size)
        try {
            for (start in starts) started.add(start())
        } catch (failure: RuntimeException) {
            for (i in started.indices.reversed()) {
                try {
                    remove(started[i])
                } catch (cleanup: RuntimeException) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
        return started
    }
}

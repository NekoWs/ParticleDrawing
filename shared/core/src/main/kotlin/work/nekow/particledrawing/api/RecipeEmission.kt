package work.nekow.particledrawing.api

import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId

enum class ParticleEvent { BIRTH, CONTACT, DEATH }

/** 在事件位置执行目标配方的一轮采样。 */
data class RecipeEmission(
    val event: ParticleEvent,
    val child: ParticleRecipe,
    val material: ResourceId? = null,
    val once: Boolean = true,
    val removeParent: Boolean = false,
    val decalRadius: Double = 0.0,
    val wrapDecal: Boolean = false,
    /** 命中后结束本次接触的规则匹配。与是否移除父粒子独立。 */
    val stopPropagation: Boolean = false,
    /** 限定实际命中类型。null 匹配所有接触，贴花只投影到固体或液体。 */
    val surface: RecipeCollision? = null,
) {
    // 旧版 Kotlin 调用者会直接链接含默认参数掩码的构造器和 copy 方法。
    constructor(
        event: ParticleEvent, child: ParticleRecipe, material: ResourceId? = null, once: Boolean = true,
        removeParent: Boolean = false, decalRadius: Double = 0.0, wrapDecal: Boolean = false,
    ) : this(event, child, material, once, removeParent, decalRadius, wrapDecal, false, null)

    @JvmName("copy")
    internal fun copyLegacy(
        event: ParticleEvent = this.event, child: ParticleRecipe = this.child, material: ResourceId? = this.material,
        once: Boolean = this.once, removeParent: Boolean = this.removeParent, decalRadius: Double = this.decalRadius,
        wrapDecal: Boolean = this.wrapDecal,
    ) = RecipeEmission(event, child, material, once, removeParent, decalRadius, wrapDecal, stopPropagation, surface)

    /** 为多个注册名生成相同的接触规则，重复的注册名只保留一次。 */
    fun forMaterials(vararg ids: ResourceId): List<RecipeEmission> = ids.distinct().map { copy(material = it) }

    internal fun validate() {
        requireLocalized(decalRadius in 0.0..MAX_DECAL_RADIUS && (decalRadius == 0.0 || event == ParticleEvent.CONTACT) &&
            (!wrapDecal || decalRadius > 0.0) && (decalRadius == 0.0 || surface != RecipeCollision.ENTITY)) {
            translation("error.recipe.event_decal", MAX_DECAL_RADIUS)
        }
        requireLocalized(event == ParticleEvent.CONTACT || (material == null && !removeParent && !stopPropagation && surface == null)) {
            translation("error.recipe.event_contact")
        }
        requireLocalized(surface == null || surface == RecipeCollision.SOLID ||
            surface == RecipeCollision.LIQUID || surface == RecipeCollision.ENTITY) {
            translation("error.recipe.event_surface")
        }
        requireLocalized(child.emissions.isEmpty() && child.subEmit == null && child.lifetime in 1..MAX_CHILD_LIFETIME &&
            child.seeds !is ProceduralSamples.Curve && child.seeds.size <= MAX_CHILD_SEEDS &&
            child.spacing == 0.0 && !child.follow && child.orbit.isBlank()) {
            translation("error.recipe.event_child", MAX_CHILD_SEEDS, MAX_CHILD_LIFETIME)
        }
        requireLocalized(child.simulationRange == 0.0) { translation("error.recipe.simulation_burst") }
        requireLocalized(child.strandSamples == 0) { translation("error.recipe.strand_mode") }
        child.validate()
    }

    companion object {
        const val MAX_RULES = 64
        const val MAX_DECAL_RADIUS = 64.0
        const val MAX_CHILD_SEEDS = 1024
        const val MAX_CHILD_LIFETIME = ParticleRecipe.MAX_LIFETIME
    }
}

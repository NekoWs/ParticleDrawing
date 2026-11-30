package work.nekow.particledrawing.api

import net.minecraft.server.level.ServerLevel
import work.nekow.particledrawing.core.server.ServerParticleSources
import java.util.UUID

/** 采样声明的服务端入口；与命令共用同一套出生、运动和筛选行为。 */
object ParticleSources {
    @JvmStatic
    @JvmOverloads
    fun start(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean = false,
        owner: java.util.UUID? = null,
    ): ParticleSourceHandle =
        ParticleSourceHandle(ServerParticleSources.start(level, recipe, anchor, burst, owner = owner), level)

    /** 服务端计算碰撞和事件，玩家进入视距时接收已运行的状态和尾迹。 */
    @JvmStatic
    @JvmOverloads
    fun startSynced(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean = false,
        owner: java.util.UUID? = null,
    ): ParticleSourceHandle =
        ParticleSourceHandle(ServerParticleSources.start(level, recipe, anchor, burst, synced = true, owner = owner), level)

    @JvmStatic
    @JvmOverloads
    fun startInstanced(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean = false,
        owner: java.util.UUID? = null,
    ): ParticleSourceHandle =
        ParticleSourceHandle(ServerParticleSources.start(level, recipe, anchor, burst, mode = ParticleRecipeMode.INSTANCED, owner = owner), level)

    @JvmStatic
    fun burstGpu(level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor): ParticleSourceHandle =
        ParticleSourceHandle(ServerParticleSources.start(level, recipe, anchor, burst = true, mode = ParticleRecipeMode.GPU), level)
}

class ParticleSourceHandle internal constructor(val id: UUID, private val level: ServerLevel) {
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
    fun isActive() = ServerParticleSources.active(id)
}

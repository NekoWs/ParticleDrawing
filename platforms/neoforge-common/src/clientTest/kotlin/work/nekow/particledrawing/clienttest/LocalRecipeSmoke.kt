package work.nekow.particledrawing.clienttest

import net.minecraft.client.Minecraft
import net.minecraft.world.level.Level
import net.minecraft.world.phys.EntityHitResult
import work.nekow.particledrawing.api.ClientEntityParticleEffects
import work.nekow.particledrawing.api.ClientForceFields
import work.nekow.particledrawing.api.ClientPointSets
import work.nekow.particledrawing.api.ClientSourceHandle
import work.nekow.particledrawing.api.ClientSources
import work.nekow.particledrawing.api.EntityParticleBurst
import work.nekow.particledrawing.api.ForceFieldKind
import work.nekow.particledrawing.api.ParticleForceField
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleRecipeMode
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.core.client.ClientParticleFields
import work.nekow.particledrawing.core.server.ServerEntityParticleEffects
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.pointset.PointSet

internal object LocalRecipeSmoke {
    private const val pointSetName = "pd_local_recipe_test"
    private const val bindingName = "pd_local_recipe_test"
    private val fieldId = ResourceId("particledrawing", "local_recipe_smoke")
    private val burstEvent = ResourceId("particledrawing", "local_recipe_smoke_burst")
    private lateinit var anchor: RecipeAnchor
    private lateinit var recipe: ParticleRecipe
    private lateinit var standard: ClientSourceHandle
    private lateinit var instanced: ClientSourceHandle
    private lateinit var gpu: ClientSourceHandle

    fun tick(level: Level, age: Int) {
        val player = checkNotNull(Minecraft.getInstance().player)
        when (age) {
            0 -> {
                anchor = RecipeAnchor(player.position().toCore().add(Vec3(0.0, 2.0, 1.0)))
                val points = PointSet(listOf(Vec3.ZERO, Vec3(0.3, 0.0, 0.0)))
                ClientPointSets.define(level, pointSetName, points, "client smoke")
                check(pointSetName in ClientPointSets.names(level))
                check(ClientPointSets.get(level, pointSetName).points == points)
                recipe = ParticleRecipe(points.points.map { ParticleSeed(it) }, rate = 2, interval = 2,
                    lifetime = 12, maxAlive = 16, variables = mapOf("speed" to 0.01),
                    birth = mapOf("velocity.y" to "speed"))
                val field = ParticleForceField(ForceFieldKind.WIND, 3.0, 0.02, direction = Vec3(1.0, 0.0, 0.0))
                ClientForceFields.set(level, fieldId, field, anchor)
                check(ClientForceFields.spec(level, fieldId) == field)
                check(ClientParticleFields.localAccelerationAt(anchor.position, 0).x > 0.0)
                standard = ClientSources.start(level, recipe, anchor)
                instanced = ClientSources.startInstanced(level, recipe, anchor)
                gpu = ClientSources.burstGpu(level, recipe.copy(visual = ParticleVisual().glowing(true).additive(true)), anchor)
                check(gpu.isActive() && !gpu.isContinuouslyEmitting())
                check(standard.isActive() && instanced.isActive())
                check(standard.isContinuouslyEmitting() && instanced.isContinuouslyEmitting())
                check(ClientEntityParticleEffects.bind(player, bindingName, recipe,
                    mapOf(burstEvent to EntityParticleBurst(recipe, mode = ParticleRecipeMode.INSTANCED),
                        ClientEntityParticleEffects.IMPACT to EntityParticleBurst(recipe))))
                check(!ClientEntityParticleEffects.bind(player, bindingName, recipe))
                check(ClientEntityParticleEffects.isBound(player, bindingName))
                check(bindingName in ClientEntityParticleEffects.names(player))
            }
            8 -> {
                check(standard.isActive() && instanced.isActive())
                ServerEntityParticleEffects.onImpact(player, EntityHitResult(player), canceled = false)
                check(ClientEntityParticleEffects.trigger(player, ClientEntityParticleEffects.IMPACT, player.position()) == 0)
                standard.variable("speed", 0.03)
                    .changeWhere("true", mapOf("color.r" to "0.4"))
                    .motionWhere("true", mapOf("velocity.y" to "0.02"))
                    .motionWhere("true", null)
                instanced.anchor(anchor.copy(offset = Vec3(0.5, 0.0, 0.0)))
                    .update(recipe.copy(variables = mapOf("speed" to 0.02)))
                check(ClientEntityParticleEffects.trigger(player, burstEvent, player.position()) == 1)
                check(ClientEntityParticleEffects.trigger(player, burstEvent, player.position()) == 0)
            }
            16 -> {
                standard.removeWhere("true").stop()
                instanced.stop()
                check(!standard.isContinuouslyEmitting() && !instanced.isContinuouslyEmitting())
                check(ClientEntityParticleEffects.unbind(player, bindingName))
                check(!ClientEntityParticleEffects.isBound(player, bindingName))
                check(ClientForceFields.remove(level, fieldId))
                check(ClientForceFields.spec(level, fieldId) == null)
                ClientPointSets.remove(level, listOf(pointSetName))
                check(ClientPointSets.find(level, pointSetName) == null)
            }
            52 -> {
                check(!gpu.isActive())
                check(!standard.isActive() && !instanced.isActive()) { "Local finite recipes failed to drain" }
                standard.remove()
                instanced.remove()
                check(bindingName !in ClientEntityParticleEffects.names(player))
                check(fieldId !in ClientForceFields.ids(level))

                // 跨过最大实例批次，余下 129 条同时覆盖一个整页和一个不满的小页。
                val count = 8_192 + 129
                gpu = ClientSources.burstGpu(level, ParticleRecipe(
                    ParticleSampling.countSequence(count), rate = count, maxAlive = count, lifetime = 7,
                    birth = mapOf("pos.x" to "8 * u", "scale" to "0.125"),
                    visual = ParticleVisual().glowing(true).additive(true),
                ), anchor)
            }
            55 -> check(gpu.isActive() && !gpu.isContinuouslyEmitting())
            60 -> check(!gpu.isActive())
        }
        LocalInstanceSmoke.tick(level, age, anchor)
    }
}

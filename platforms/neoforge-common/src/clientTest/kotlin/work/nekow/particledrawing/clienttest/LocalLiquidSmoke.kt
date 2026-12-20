package work.nekow.particledrawing.clienttest

import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.block.state.BlockState
import work.nekow.particledrawing.animation.recipe.ParticleSweep
import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.ClientParticleWorld
import work.nekow.particledrawing.core.client.ParticleModelRenderer
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3

/** The fixture exists only in the client's level. No block update goes to the server. */
internal object LocalLiquidSmoke {
    private val original = linkedMapOf<BlockPos, BlockState>()

    fun tick(level: Level, age: Int) {
        when (age) {
            32 -> start(level)
            38 -> try {
                var marks = 0
                checkNotNull(ClientParticleEngine.instance()).forEachBridgeParticle {
                    if (it.model?.patches?.isNotEmpty() == true) marks++
                }
                check(marks == 1) { "Expected one projected liquid contact, got $marks" }
            } finally {
                restore(level)
            }
        }
    }

    private fun restore(level: Level) {
        original.forEach { (pos, state) -> level.setBlock(pos, state, 2) }
        original.clear()
    }

    private fun start(level: Level) {
        val center = checkNotNull(Minecraft.getInstance().player).blockPosition().above(5)
        check(level.isClientSide)
        fun set(pos: BlockPos, state: BlockState) {
            original[pos] = level.getBlockState(pos)
            level.setBlock(pos, state, 2)
        }
        try {
            set(center, Blocks.WATER.defaultBlockState())
            set(center.east(), Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 4))
            set(center.west(), Blocks.LAVA.defaultBlockState())
            set(center.south(), Blocks.STONE.defaultBlockState())
            val top = Vec3(center.x + 0.5, center.y + 1.5, center.z + 0.5)
            val sweep = ParticleSweep(RecipeCollision.SOLID_AND_LIQUID, includeMaterial = true)
            fun hit(dx: Double) = checkNotNull(ClientParticleWorld.cast(sweep, top.add(dx, 0.0, 0.0), top.add(dx, -2.0, 0.0)))
            val water = hit(0.0)
            check(water.material.toString() == "minecraft:water" && water.kind == RecipeCollision.LIQUID)
            val flowing = level.getFluidState(center.east())
            check(!flowing.isSource && hit(1.0).material.toString() == BuiltInRegistries.FLUID.getKey(flowing.type).toString())
            check(hit(-1.0).material.toString() == "minecraft:lava")
            val model = checkNotNull(ParticleModelRenderer.decal(water.position, water.position, water.normal, 1.4, false, true))
            val vertices = model.patches.flatMap { patch -> patch.vertices.map { it.position } }
            check(vertices.all { it.x >= -0.501 && it.z <= 0.501 }) { "Decal crossed a bank or fluid boundary" }
            check(vertices.any { it.x > 0.501 }) { "Decal did not reach flowing water" }
            checkNotNull(ParticleModelRenderer.decal(water.position, water.position, water.normal, 0.45, true, true))
            val child = ParticleRecipe(ParticleSampling.count(1), lifetime = 12)
                .withAbsoluteAlpha(ParticleLifeCurve.of(ParticleCurve.alpha(CurveKey.at(0, 0.6))))
            val ripple = RecipeEmission(ParticleEvent.CONTACT, child, removeParent = true, decalRadius = 0.75,
                stopPropagation = true, surface = RecipeCollision.LIQUID)
            val parent = ParticleRecipe(ParticleSampling.count(1), rate = 1, lifetime = 8, maxAlive = 1,
                birth = mapOf("velocity.y" to "-2"), collision = RecipeCollision.SOLID_AND_LIQUID,
                emissions = ripple.forMaterials(ResourceId.parse("minecraft:water"), ResourceId.parse("minecraft:flowing_water")) +
                    ripple.copy(surface = null))
            ClientSources.start(level, parent, RecipeAnchor(top), burst = true)
        } catch (failure: Throwable) {
            restore(level)
            throw failure
        }
    }
}

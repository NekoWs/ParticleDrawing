package work.nekow.particledrawing.core.runtime

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.platform.minecraftId
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.command.CommandPlatform
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.toMinecraft
import work.nekow.particledrawing.runtime.Pos3i

/** Runs data pack functions once placement has committed to the world. */
internal object BlockPlacementFunctions {
    private val tag = minecraftId(ParticleDrawing.MODID, "block_place")
    private val pending = LinkedHashMap<Pair<ServerLevel, BlockPos>, Identifier>()

    fun enqueue(level: ServerLevel, position: Pos3i, block: ResourceId?) {
        if (block == null || !CommandPlatform.hasFunctionTag(level.server.functions, tag)) return
        pending[level to BlockPos(position.x, position.y, position.z)] = block.toMinecraft()
    }

    fun tick() {
        if (pending.isEmpty()) return
        val placements = pending.toMap()
        pending.clear()
        for ((location, block) in placements) {
            val (level, position) = location
            if (!level.chunkSource.hasChunk(position.x shr 4, position.z shr 4)) continue
            if (BuiltInRegistries.BLOCK.getKey(level.getBlockState(position).block) != block) continue
            val functions = level.server.functions
            val source = functions.gameLoopSender.withLevel(level).withPosition(Vec3.atCenterOf(position))
            CommandPlatform.runFunctionTag(functions, tag, source)
        }
    }

    fun unload(level: ServerLevel) {
        pending.keys.removeIf { (queuedLevel, _) -> queuedLevel === level }
    }

    fun clear() {
        pending.clear()
    }
}

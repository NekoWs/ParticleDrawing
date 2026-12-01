package work.nekow.particledrawing.fabric

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.server.ServerEntityParticleEffects
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.runtime.ChunkRef
import work.nekow.particledrawing.runtime.Pos3i

object FabricRuntimeEvents {
    fun chunkLoaded(level: ServerLevel, chunk: LevelChunk) =
        RuntimeServer.queueChunkLoad(level, ChunkRef(chunk.pos.x, chunk.pos.z))

    fun chunkUnloaded(level: ServerLevel, chunk: LevelChunk) =
        RuntimeServer.queueChunkUnload(level, ChunkRef(chunk.pos.x, chunk.pos.z))

    fun blockBroken(level: Level, pos: BlockPos, state: BlockState) {
        if (level is ServerLevel) {
            RuntimeServer.onBlockBreak(level, pos.runtimePosition(), blockId(state))
        }
    }

    @JvmStatic
    fun blockPlaced(level: ServerLevel, pos: BlockPos, placed: BlockState, previous: BlockState) {
        RuntimeServer.onBlockPlace(level, pos.runtimePosition(), blockId(placed), blockId(previous))
    }

    fun entityDied(entity: LivingEntity) {
        val level = entity.level() as? ServerLevel ?: return
        RuntimeServer.onEntityDeath(
            level, entity.uuid, entity.position().toCore(), ResourceId.parse(BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString()),
        )
        ServerEntityParticleEffects.onDeath(entity)
    }

    private fun BlockPos.runtimePosition() = Pos3i(x, y, z)
    private fun blockId(state: BlockState) = ResourceId.parse(BuiltInRegistries.BLOCK.getKey(state.block).toString())
}

package work.nekow.particledrawing.core.runtime

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.LevelAccessor
import net.minecraft.world.level.block.state.BlockState
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent
import net.neoforged.neoforge.event.level.BlockEvent
import net.neoforged.neoforge.event.level.ChunkEvent
import net.neoforged.neoforge.event.level.LevelEvent
import net.neoforged.neoforge.event.server.ServerStartedEvent
import net.neoforged.neoforge.event.server.ServerStoppingEvent
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.runtime.ChunkRef
import work.nekow.particledrawing.runtime.Pos3i

/** 把 NeoForge 世界事件翻译成运行时事件。 */
@EventBusSubscriber(modid = ParticleDrawing.MODID)
@Suppress("unused")
object RuntimeEventHooks {

    @SubscribeEvent
    @JvmStatic
    fun onServerStarted(event: ServerStartedEvent) {
        RuntimeServer.onServerStarted(event.server)
    }

    @SubscribeEvent
    @JvmStatic
    fun onServerStopping(event: ServerStoppingEvent) {
        RuntimeServer.onServerStopping()
    }

    @SubscribeEvent
    @JvmStatic
    fun onLevelLoad(event: LevelEvent.Load) {
        (event.level as? ServerLevel)?.let(RuntimeServer::onLevelLoad)
    }

    @SubscribeEvent
    @JvmStatic
    fun onChunkLoad(event: ChunkEvent.Load) {
        val level = event.level as? ServerLevel ?: return
        val pos = event.chunk.pos
        RuntimeServer.queueChunkLoad(level, ChunkRef(pos.x, pos.z))
    }

    @SubscribeEvent
    @JvmStatic
    fun onChunkUnload(event: ChunkEvent.Unload) {
        val level = event.level as? ServerLevel ?: return
        val pos = event.chunk.pos
        RuntimeServer.queueChunkUnload(level, ChunkRef(pos.x, pos.z))
    }

    internal fun onBlockBreak(level: LevelAccessor, pos: BlockPos, state: BlockState) {
        if (level is ServerLevel) RuntimeServer.onBlockBreak(level, Pos3i(pos.x, pos.y, pos.z), blockId(state))
    }

    @SubscribeEvent
    @JvmStatic
    fun onBlockPlace(event: BlockEvent.EntityPlaceEvent) {
        if (event.isCanceled) return
        val level = event.level as? ServerLevel ?: return
        RuntimeServer.onBlockPlace(
            level, Pos3i(event.pos.x, event.pos.y, event.pos.z),
            blockId(event.placedBlock), blockId(event.state),
        )
    }

    @SubscribeEvent
    @JvmStatic
    fun onLivingDeath(event: LivingDeathEvent) {
        val entity = event.entity
        val level = entity.level() as? ServerLevel ?: return
        val type = ResourceId.parse(
            net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString(),
        )
        RuntimeServer.onEntityDeath(level, entity.uuid, entity.position().toCore(), type)
    }

    private fun blockId(state: BlockState): ResourceId {
        val key = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.block)
        return ResourceId(key.namespace, key.path)
    }
}

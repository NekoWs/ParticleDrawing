package work.nekow.particledrawing.core.network

import work.nekow.particledrawing.animation.ServerEffectManager
import net.minecraft.network.Connection
import net.minecraft.server.level.ServerPlayer
import net.neoforged.neoforge.network.PacketDistributor
import net.neoforged.neoforge.network.handling.IPayloadContext
import work.nekow.particledrawing.api.EffectRegistry
import work.nekow.particledrawing.core.server.AnimationSyncConfigTask
import work.nekow.particledrawing.core.server.AnimationSyncService
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.core.server.ServerExitCompletion
import work.nekow.particledrawing.core.server.ServerProgramCompletion
import work.nekow.particledrawing.core.server.ServerProgramDelivery
import java.util.Collections
import java.util.WeakHashMap

/**
 * 服务器端载荷处理器：处理客户端上报的同步请求、特效字节请求与编排完成信号。
 */
internal object ServerPayloadHandler {
    private val LOGGER = LogManager.getLogger("ParticleDrawing")

    /** 已处理过同步请求的连接；弱引用键，连接断开后可被回收。 */
    private val handledConnections = Collections.newSetFromMap(
        Collections.synchronizedMap(WeakHashMap<Connection, Boolean>())
    )

    // 客户端「动画同步请求」：比对差异，分块下发缺失或变化的文件，最后发完成信号并结束配置任务。
    // 内存连接（单机 / LAN）与客户端共享目录，直接回完成信号；重复请求忽略。
    fun handleSyncRequest(payload: AnimationSyncRequestPayload, context: IPayloadContext) {
        context.enqueueWork {
            val connection = context.connection()
            if (!handledConnections.add(connection)) return@enqueueWork
            if (connection.isMemoryConnection()) {
                context.reply(AnimationSyncDonePayload(0))
                context.finishCurrentTask(AnimationSyncConfigTask.TYPE)
                return@enqueueWork
            }
            val report = AnimationSyncService.SyncReport()
            val diff = AnimationSyncService.computeDiff(payload.hashes, report = report)
            for (file in diff) {
                try {
                    sendFile(context, file.name, file.bytes)
                } catch (error: Exception) {
                    report.sent--
                    report.fail("下发失败 ${file.name}：${error.message}")
                    LOGGER.warn("[PD-sync] 下发动画文件失败：{}（{}）", file.name, error.message)
                }
            }
            if (report.walkFailed || report.readErrors > 0 || report.hashErrors > 0 || report.oversize > 0 || report.errors.isNotEmpty()) {
                LOGGER.warn("[PD-sync] 同步完成但有异常：{}；{}", report.summary(), report.errors.joinToString("；"))
            } else {
                LOGGER.info("[PD-sync] 同步完成：{}", report.summary())
            }
            context.reply(AnimationSyncDonePayload(diff.size))
            // 配置任务收尾，让连接进入下一阶段
            context.finishCurrentTask(AnimationSyncConfigTask.TYPE)
        }
    }

    /**
     * 处理客户端「特效字节请求」：客户端缓存缺失时按 key 下发注册表里的 .pdrawc 字节。
     */
    fun handleEffectRequest(payload: EffectRequestPayload, context: IPayloadContext) {
        context.enqueueWork {
            val player = context.player() as? ServerPlayer ?: return@enqueueWork
            // 只发回该玩家确实被下发过播放的特效字节，避免枚举/搬运注册表内容
            if (!ServerEffectManager.wasDelivered(player.uuid, payload.key)) return@enqueueWork
            if (!ServerEffectManager.allowEffectRequest(player.uuid)) return@enqueueWork
            val data = EffectRegistry.dataFor(payload.key) ?: return@enqueueWork
            PacketDistributor.sendToPlayer(player, EffectDataPayload(payload.key, data))
        }
    }

    /**
     * 客户端「编排动画跑完了」：触发注册的完成回调，登记了 retire 时在余量后销毁整组。
     * 多个客户端各自上报，第一个到达即生效。
     */
    fun handleProgramComplete(payload: ProgramCompletePayload, context: IPayloadContext) {
        context.enqueueWork {
            val player = context.player() as? ServerPlayer ?: return@enqueueWork
            // 只接受真正收到过这套程序的玩家的完成回报，避免任意客户端提前销毁别人的效果。
            if (!ServerProgramDelivery.isSent(payload.programId, player.uuid)) return@enqueueWork
            ServerProgramCompletion.complete(payload.programId)
        }
    }

    fun handleExitComplete(payload: ParticleExitCompletePayload, context: IPayloadContext) {
        context.enqueueWork {
            val player = context.player() as? ServerPlayer ?: return@enqueueWork
            ServerExitCompletion.complete(payload.exitId, payload.version, player.uuid)
        }
    }

    private fun sendFile(context: IPayloadContext, name: String, bytes: ByteArray) {
        if (bytes.isEmpty()) {
            context.reply(AnimationSyncFilePayload(name, true, ByteArray(0)))
            return
        }
        var offset = 0
        while (offset < bytes.size) {
            val len = minOf(AnimationSyncFilePayload.CHUNK_SIZE, bytes.size - offset)
            val chunk = bytes.copyOfRange(offset, offset + len)
            val eof = offset + len >= bytes.size
            context.reply(AnimationSyncFilePayload(name, eof, chunk))
            offset += len
        }
    }
}

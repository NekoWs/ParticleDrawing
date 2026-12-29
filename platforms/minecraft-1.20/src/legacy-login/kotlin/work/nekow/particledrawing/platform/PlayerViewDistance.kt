package work.nekow.particledrawing.platform

import net.minecraft.server.level.ServerPlayer

// 旧版将视距放在客户端选项包里，重生和换维度期间沿用同一网络连接。
internal fun playerViewDistance(player: ServerPlayer): Int =
    (player.connection as PlayerViewDistance).particleDrawingViewDistance().takeIf { it > 0 }
        ?: player.server.playerList.viewDistance

interface PlayerViewDistance {
    fun particleDrawingViewDistance(): Int
}

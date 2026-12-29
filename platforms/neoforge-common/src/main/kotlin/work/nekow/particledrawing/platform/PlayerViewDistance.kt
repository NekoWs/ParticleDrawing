package work.nekow.particledrawing.platform

import net.minecraft.server.level.ServerPlayer

internal fun playerViewDistance(player: ServerPlayer): Int = player.requestedViewDistance()

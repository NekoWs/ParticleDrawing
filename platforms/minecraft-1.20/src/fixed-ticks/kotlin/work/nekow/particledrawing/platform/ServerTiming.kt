package work.nekow.particledrawing.platform

import net.minecraft.commands.CommandSourceStack
import net.minecraft.server.MinecraftServer

// 1.20–1.20.2 没有 /tick，游戏时间每刻固定推进 50 ms。
internal fun clientTickMillis(server: MinecraftServer) = 50f

internal fun isolateCommandResult(source: CommandSourceStack): CommandSourceStack =
    source.withCallback { _, _, _ -> }

internal fun recordingCallback(callback: (Boolean, Int) -> Unit) =
    com.mojang.brigadier.ResultConsumer<CommandSourceStack> { _, ok, value -> callback(ok, value) }

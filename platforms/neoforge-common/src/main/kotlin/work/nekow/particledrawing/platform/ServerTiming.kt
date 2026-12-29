package work.nekow.particledrawing.platform

import net.minecraft.commands.CommandResultCallback
import net.minecraft.commands.CommandSourceStack
import net.minecraft.server.MinecraftServer

internal fun clientTickMillis(server: MinecraftServer): Float {
    val rate = server.tickRateManager()
    return if (rate.runsNormally()) rate.millisecondsPerTick() else 0f
}

internal fun isolateCommandResult(source: CommandSourceStack): CommandSourceStack =
    source.withCallback(CommandResultCallback.EMPTY)

internal fun recordingCallback(callback: (Boolean, Int) -> Unit) =
    CommandResultCallback(callback)

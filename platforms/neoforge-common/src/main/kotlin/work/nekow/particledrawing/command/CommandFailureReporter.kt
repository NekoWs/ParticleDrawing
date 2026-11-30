package work.nekow.particledrawing.command

import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.minecraft.commands.CommandSourceStack
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.i18n.LocalizedFailure
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.diagnosticSummary
import work.nekow.particledrawing.i18n.replyFailure
import work.nekow.particledrawing.i18n.translation
import java.util.concurrent.ConcurrentHashMap

/**
 * 命令失败统一上报。
 *
 * 目标：任何失败都必须给执行者一条带原因的回显，同时把非预期异常连堆栈写进服务端日志，
 * 便于用回显里的短错误 ID 对照日志。用户输入错误（[LocalizedFailure] / 语法错误）只回显
 * 已本地化的原因，不刷堆栈；非预期异常回显异常类型 + 消息链并记录完整堆栈。
 */
internal object CommandFailureReporter {
    private val LOGGER = LogManager.getLogger("ParticleDrawing")
    private const val LOG_INTERVAL_NANOS = 5_000_000_000L
    private val localRejectLogTimes = ConcurrentHashMap<String, Long>()

    /** 记录并回显一次命令失败；返回 0 便于直接作为命令结果。 */
    fun report(source: CommandSourceStack, context: String, error: Throwable): Int {
        val id = errorId()
        val summary = error.diagnosticSummary()
        logWithId(id, context, error, summary)
        source.replyFailure(translation("error.command.failed_detail", context, summary, id).component())
        return 0
    }

    /** 只记录，不回显；供已经自行回显的路径复用（例如 RuntimeCommands 的语法错误）。 */
    fun log(context: String, error: Throwable) {
        logWithId(errorId(), context, error, error.diagnosticSummary())
    }

    private fun logWithId(id: String, context: String, error: Throwable, summary: String) {
        if (error is LocalizedFailure || error is CommandSyntaxException) {
            // 用户输入错误：限频写一行日志，避免命令方块刷屏；回显本身已带原因。
            if (shouldLog("$context:$summary")) {
                LOGGER.warn("[PD-command][{}] {} 被拒绝：{}", id, context, summary)
            }
        } else {
            // 非预期异常：完整堆栈，必须能被定位。
            LOGGER.error("[PD-command][{}] {} 执行失败：{}", id, context, summary, error)
        }
    }

    private fun shouldLog(key: String): Boolean {
        val now = System.nanoTime()
        var log = false
        localRejectLogTimes.compute(key) { _, previous ->
            if (previous == null || now - previous >= LOG_INTERVAL_NANOS) {
                log = true
                now
            } else previous
        }
        if (localRejectLogTimes.size > 1024) {
            localRejectLogTimes.entries.removeIf { now - it.value >= LOG_INTERVAL_NANOS }
        }
        return log
    }

    private fun errorId(): String = java.util.UUID.randomUUID().toString().take(8)
}

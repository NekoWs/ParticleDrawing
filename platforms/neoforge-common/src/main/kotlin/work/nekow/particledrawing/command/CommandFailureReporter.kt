package work.nekow.particledrawing.command

import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.minecraft.commands.CommandSourceStack
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentUtils
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.i18n.LocalizedFailure
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.diagnosticSummary
import work.nekow.particledrawing.i18n.replyFailure
import work.nekow.particledrawing.i18n.translation
import java.util.UUID

/** 函数的回显可能被原版抑制，因此执行期错误也记录到服务端日志。 */
internal object CommandFailureReporter {
    private val logger = LogManager.getLogger("ParticleDrawing")
    private const val LOG_INTERVAL_NANOS = 5_000_000_000L
    private const val MAX_REJECTIONS = 1024
    private const val MAX_LOG_TEXT = 4096

    private data class RejectionKey(val operation: String, val command: String, val detail: String)
    private data class LoggedRejection(val id: String, val loggedAt: Long)
    private val rejections = linkedMapOf<RejectionKey, LoggedRejection>()

    fun execute(ctx: CommandContext<CommandSourceStack>, operation: String, action: () -> Int): Int = try {
        action()
    } catch (error: CommandSyntaxException) {
        val tail = error.input
        val located = if (tail != null && error.cursor >= 0 && ctx.input.endsWith(tail)) {
            CommandSyntaxException(error.type, error.rawMessage, ctx.input, ctx.input.length - tail.length + error.cursor)
        } else error
        val message = feedback(operation, ctx.input, located)
        throw CommandSyntaxException(located.type, message, located.input, located.cursor)
    } catch (error: RuntimeException) {
        report(ctx.source, operation, ctx.input, error)
    }

    fun report(source: CommandSourceStack, operation: String, command: String, error: Throwable): Int {
        source.replyFailure(feedback(operation, command, error))
        return 0
    }

    private fun feedback(operation: String, input: String, error: Throwable): Component {
        val command = logText(input)
        val summary = logText(error.diagnosticSummary())
        val id = if (error is LocalizedFailure || error is CommandSyntaxException || error is ScriptException) {
            logRejection(RejectionKey(operation, command, summary))
        } else {
            newId().also {
                logger.error("[PD-command][{}] {} failed: {} | command: {}", it, operation, summary, command, error)
            }
        }
        val reason = when (error) {
            is LocalizedFailure -> error.text.component()
            is CommandSyntaxException -> ComponentUtils.fromMessage(error.rawMessage)
            else -> Component.literal(summary)
        }
        return translation("error.command.failed_detail", operation, reason, id).component()
    }

    @Synchronized
    private fun logRejection(key: RejectionKey): String {
        val now = System.nanoTime()
        val previous = rejections[key]
        if (previous != null && now - previous.loggedAt < LOG_INTERVAL_NANOS) return previous.id

        val id = newId()
        rejections.remove(key)
        if (rejections.size >= MAX_REJECTIONS) rejections.remove(rejections.keys.first())
        rejections[key] = LoggedRejection(id, now)
        logger.warn("[PD-command][{}] {} rejected: {} | command: {}", id, key.operation, key.detail, key.command)
        return id
    }

    private fun logText(text: String): String {
        val singleLine = text.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
        return if (singleLine.length <= MAX_LOG_TEXT) singleLine
        else singleLine.take(MAX_LOG_TEXT - 1024) + " … " + singleLine.takeLast(1024)
    }

    private fun newId(): String = UUID.randomUUID().toString().take(8)
}

package work.nekow.particledrawing.diagnostics

/**
 * 动画/脚本/音频等“非命令入口”的运行期诊断。
 *
 * shared/core 不能依赖 Minecraft 日志，因此这里只收集有界环形缓冲，由平台注入 [sink]
 * 写日志/指标；`/pdraw animation debug` 也能直接读取最近错误，避免只出现在 stdout。
 * 线程安全：渲染线程、音频线程、客户端主线程都可能上报。
 */
enum class DiagnosticLevel { INFO, WARN, ERROR }

data class DiagnosticRecord(
    val timeMillis: Long,
    val level: DiagnosticLevel,
    val source: String,
    val message: String,
    val detail: String? = null,
)

object Diagnostics {
    const val MAX_RECORDS = 128
    private const val MAX_DETAIL_CHAIN = 4

    private val lock = Any()
    private val records = ArrayDeque<DiagnosticRecord>()

    /** 平台注入的落地实现（写日志/指标）。允许为 null（纯核心测试/未初始化）。 */
    @Volatile
    var sink: ((DiagnosticRecord) -> Unit)? = null

    fun report(level: DiagnosticLevel, source: String, message: String, error: Throwable? = null) {
        val detail = error?.let(::detailChain)
        val record = DiagnosticRecord(System.currentTimeMillis(), level, source, message, detail)
        // INFO（如脚本 print）只走日志，不进环；否则逐帧输出会把真正的错误挤掉。
        if (level != DiagnosticLevel.INFO) {
            synchronized(lock) {
                records.addLast(record)
                while (records.size > MAX_RECORDS) records.removeFirst()
            }
        }
        // 回调在锁外执行，避免日志实现反向调用 Diagnostics 造成死锁；sink 自身异常不得冒泡到渲染/音频线程。
        try {
            sink?.invoke(record)
        } catch (_: Throwable) {
            // 诊断上报失败不能再抛出，否则错误处理本身会打断渲染。
        }
    }

    /** 最近 [limit] 条，按时间从旧到新。 */
    fun recent(limit: Int = 32): List<DiagnosticRecord> = synchronized(lock) {
        if (limit <= 0 || records.isEmpty()) return emptyList()
        records.takeLast(limit)
    }

    fun clear() = synchronized(lock) { records.clear() }

    private fun detailChain(error: Throwable): String =
        generateSequence(error) { it.cause }.take(MAX_DETAIL_CHAIN).joinToString(" <- ") {
            val message = it.message?.takeIf(String::isNotBlank)
            if (message == null) it.javaClass.simpleName else "${it.javaClass.simpleName}: $message"
        }
}

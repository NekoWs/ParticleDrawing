package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.core.network.PayloadContext
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.animation.AnimationLoader
import work.nekow.particledrawing.animation.PdrawcReader
import work.nekow.particledrawing.core.network.AnimationSyncRequestPayload
import work.nekow.particledrawing.core.server.AnimationSyncService
import work.nekow.particledrawing.platform.InstallationMode
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

// 客户端动画文件同步管理器（配置阶段，按服务器区分目录）。
// 开始信号 → 内存连接跳过、远程连接上报已有哈希；逐块接收并按名累积；eof 块验签落盘；done 后清理会话。
object ClientAnimationSyncManager {
    private val LOGGER = LogManager.getLogger("ParticleDrawing")

    /** 单文件上限：与磁盘读取上限一致，防止对端用无限块把客户端内存撑爆。 */
    private const val MAX_FILE_BYTES = 64 * 1024 * 1024
    private const val MAX_PENDING_FILES = 256
    private const val MAX_PENDING_BYTES = 256 * 1024 * 1024

    /** 正在累积的文件内容（相对名 → 字节流）。 */
    private val pendingFiles = LinkedHashMap<String, ByteArrayOutputStream>()
    private var pendingBytes = 0

    /** 当前连接对应的服务器缓存根目录；内存连接或尚未开始时为 null。 */
    private var currentRoot: Path? = null

    /** 会话开始：识别连接并上报该服务器目录下已有文件哈希。 */
    @JvmStatic
    internal fun onBegin(context: PayloadContext) {
        pendingFiles.clear()
        pendingBytes = 0
        currentRoot = null
        if (!InstallationMode.isStandalone() || context.connection.isMemoryConnection) {
            // Reply so a server that started the task can finish configuration.
            context.reply(AnimationSyncRequestPayload(emptyMap()))
            return
        }
        val key = serverKey(context)
        if (key == null) {
            LOGGER.warn("[PD-sync] 无法解析服务器地址，本次跳过动画文件同步缓存")
            context.reply(AnimationSyncRequestPayload(emptyMap()))
            return
        }
        val root = AnimationLoader.DIRECTORY.resolve("servers").resolve(key).normalize()
        if (!root.startsWith(AnimationLoader.DIRECTORY)) {
            LOGGER.warn("[PD-sync] 服务器缓存目录越界，拒绝同步：{}", root)
            context.reply(AnimationSyncRequestPayload(emptyMap()))
            return
        }
        currentRoot = root
        val report = AnimationSyncService.SyncReport()
        val hashes = AnimationSyncService.computeLocalHashes(root, report)
        if (report.scanned != hashes.size || report.errors.isNotEmpty()) {
            LOGGER.warn("[PD-sync] 本地动画清单异常：{}；{}", report.summary(), report.errors.joinToString("；"))
        }
        context.reply(AnimationSyncRequestPayload(hashes))
    }

    /** 接收一个文件块。 */
    @JvmStatic
    fun onFileChunk(name: String, eof: Boolean, data: ByteArray) {
        val root = currentRoot ?: return
        // 累积前先校验相对名，非法路径不缓存进 pendingFiles
        if (!AnimationSyncService.sanitizeRelativeName(name.replace('\\', '/'))) {
            LOGGER.warn("[PD-sync] 拒绝非法同步文件名：{}", name)
            return
        }
        // 同步目录只服务动画文件；其它扩展名不落盘，避免被写入任意内容
        if (!name.endsWith(".pdrawc")) {
            LOGGER.debug("[PD-sync] 忽略非动画同步文件：{}", name)
            return
        }
        val out = pendingFiles.getOrPut(name) {
            if (pendingFiles.size >= MAX_PENDING_FILES) {
                LOGGER.warn("[PD-sync] 待同步文件数超过 {}，丢弃：{}", MAX_PENDING_FILES, name)
                return
            }
            ByteArrayOutputStream()
        }
        if (out.size() + data.size > MAX_FILE_BYTES) {
            LOGGER.warn("[PD-sync] 同步文件超过 {} 字节，丢弃：{}", MAX_FILE_BYTES, name)
            pendingBytes -= out.size()
            pendingFiles.remove(name)
            return
        }
        if (pendingBytes + data.size > MAX_PENDING_BYTES) {
            LOGGER.warn("[PD-sync] 待同步字节超过 {}，丢弃：{}", MAX_PENDING_BYTES, name)
            return
        }
        out.write(data)
        pendingBytes += data.size
        if (eof) {
            val bytes = out.toByteArray()
            // .pdrawc 落盘前验签，验签失败的文件不写入（下次进服会重新同步）
            if (!name.endsWith(".pdrawc") || PdrawcReader.verify(bytes)) {
                writeFile(root, name, bytes)
            } else {
                LOGGER.warn("[PD-sync] 动画文件验签失败，拒绝落盘：{}（{} 字节）", name, bytes.size)
            }
            pendingBytes -= bytes.size
            pendingFiles.remove(name)
        }
    }

    /** 同步完成：清理缓存，等待服务端结束配置任务；客户端不能调用 finishCurrentTask。 */
    @JvmStatic
    fun onDone() {
        pendingFiles.clear()
        pendingBytes = 0
        currentRoot = null
    }

    /** 从连接远端地址推导服务器目录名：用可读 host，非默认端口追加 `_port`。 */
    private fun serverKey(context: PayloadContext): String? {
        val addr = context.connection.remoteAddress as? InetSocketAddress ?: return null
        val host = addr.hostString ?: addr.address?.hostAddress ?: return null
        val safe = buildString {
            for (c in host.take(128)) {
                append(if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '-' || c == '_') c else '_')
            }
        }.trimEnd('.')
        val normalized = safe.ifEmpty { "server" }
        return if (addr.port == 25565) normalized else "${normalized}_${addr.port}"
    }

    /** 把单个同步文件写进当前服务器缓存目录，覆盖已有文件。 */
    private fun writeFile(root: Path, name: String, bytes: ByteArray) {
        val rel = name.replace('\\', '/')
        if (!AnimationSyncService.sanitizeRelativeName(rel)) return
        val target: Path = root.resolve(rel).normalize()
        if (!target.startsWith(root)) return
        try {
            Files.createDirectories(target.parent)
            Files.write(target, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)
        } catch (error: Exception) {
            // 下次进服会重新同步，但要留一条日志，磁盘满/无权限时才能排查
            org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing")
                .warn("[ParticleDrawing] failed to write synced animation {}: {}", rel, error.message)
        }
    }

    // 本类不能调用 finishCurrentTask：客户端的 ClientPayloadContext 会直接抛异常。
    // 服务端完成由 ServerPayloadHandler 用 ServerPayloadContext.finishCurrentTask(TYPE) 触发。
}
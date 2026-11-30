package work.nekow.particledrawing.core.server

import work.nekow.particledrawing.animation.AnimationLoader
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * 服务器端动画文件同步服务（纯逻辑，无网络依赖）。
 *
 * 服务器 `<gameDir>/animations/` 的 .pdrawc 为权威源；对比客户端上报的
 * SHA-1 清单，返回客户端缺失或内容变化的差异文件，供配置阶段增量下发。
 */
object AnimationSyncService {
    /** 需要同步的扩展名（相对 animations/ 根）；贴图内嵌于 .pdrawc，不单独同步 PNG。 */
    private val SYNC_EXTENSIONS = setOf(".pdrawc")

    /** 单个动画文件上限：与客户端读取上限一致，超大文件跳过不下发。 */
    private const val MAX_FILE_BYTES = 64L * 1024 * 1024

    /** 待同步文件描述（相对文件名 + 文件字节）。 */
    data class SyncFile(val name: String, val bytes: ByteArray)

    /** 一次同步扫描的聚合结果；错误明细只留前 8 条，避免坏目录刷屏。 */
    data class SyncReport(
        var scanned: Int = 0,
        var matched: Int = 0,
        var sent: Int = 0,
        var bytes: Long = 0L,
        var oversize: Int = 0,
        var readErrors: Int = 0,
        var hashErrors: Int = 0,
        var walkFailed: Boolean = false,
        val errors: MutableList<String> = ArrayList(),
    ) {
        fun fail(message: String) {
            if (errors.size < 8) errors += message
        }

        fun summary(): String = buildString {
            append("扫描 ").append(scanned).append("，命中 ").append(matched).append("，下发 ").append(sent)
            append("（").append(bytes).append(" 字节）")
            if (oversize > 0) append("，超大跳过 ").append(oversize)
            if (readErrors > 0) append("，读取失败 ").append(readErrors)
            if (hashErrors > 0) append("，哈希失败 ").append(hashErrors)
            if (walkFailed) append("，目录遍历失败")
        }
    }

    /** 递归收集 animations/ 下所有待同步文件。 */
    fun collectServerFiles(root: Path = AnimationLoader.DIRECTORY, report: SyncReport = SyncReport()): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        forEachSyncFile(root, report) { rel, path ->
            report.scanned++
            try {
                if (Files.size(path) > MAX_FILE_BYTES) {
                    report.oversize++
                    report.fail("超过大小上限：$rel")
                    return@forEachSyncFile
                }
                result[rel] = Files.readAllBytes(path)
            } catch (error: IOException) {
                report.readErrors++
                report.fail("读取失败 $rel：${error.message}")
            }
        }
        return result
    }

    /**
     * 增量差异：返回客户端缺失或内容变化（SHA-1 不同）的文件，按相对名稳定顺序。
     */
    fun computeDiff(
        clientHashes: Map<String, String>,
        root: Path = AnimationLoader.DIRECTORY,
        report: SyncReport = SyncReport(),
    ): List<SyncFile> {
        // 逐文件流式哈希，只有真正需要下发的文件才读进内存。
        val entries = ArrayList<Pair<String, Path>>()
        forEachSyncFile(root, report) { rel, path -> entries.add(rel to path) }
        entries.sortBy { it.first }
        val diff = ArrayList<SyncFile>()
        for ((name, path) in entries) {
            report.scanned++
            try {
                if (Files.size(path) > MAX_FILE_BYTES) {
                    report.oversize++
                    report.fail("超过大小上限：$name")
                    continue
                }
                val serverHash = hashFile(path, report) ?: continue
                if (clientHashes[name] == serverHash) {
                    report.matched++
                    continue
                }
                val bytes = Files.readAllBytes(path)
                diff.add(SyncFile(name, bytes))
                report.bytes += bytes.size
            } catch (error: IOException) {
                // 读取失败跳过，下次进服再同步；但必须留下原因，否则客户端缺文件无迹可查。
                report.readErrors++
                report.fail("读取失败 $name：${error.message}")
            }
        }
        report.sent = diff.size
        return diff
    }

    /** 流式 SHA-1；读取失败返回 null 并计入报告。 */
    private fun hashFile(path: Path, report: SyncReport? = null): String? = try {
        val digest = java.security.MessageDigest.getInstance("SHA-1")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (error: Exception) {
        report?.hashErrors = (report.hashErrors + 1)
        report?.fail("哈希失败 $path：${error.message}")
        null
    }

    /** 校验相对文件名：允许 Unicode 字符，长度上限 512，禁止 .. 与控制字符。 */
    fun sanitizeRelativeName(name: String): Boolean {
        if (name.isEmpty() || name.length > 512) return false
        if (name.contains("..")) return false
        // 禁止 ASCII 控制字符与文件系统非法字符：< > : " | ? *
        for (c in name) {
            if (c.code < 0x20) return false
            if (c in "<>:\"|?*") return false
        }
        return true
    }

    /** 计算本地动画文件（.pdrawc）相对 animations/ 的 SHA-1 清单。 */
    fun computeLocalHashes(root: Path, report: SyncReport = SyncReport()): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        forEachSyncFile(root, report) { rel, path ->
            report.scanned++
            try {
                if (Files.size(path) > MAX_FILE_BYTES) {
                    report.oversize++
                    report.fail("本地超过大小上限：$rel")
                    return@forEachSyncFile
                }
                hashFile(path)?.let { result[rel] = it }
            } catch (error: IOException) {
                report.readErrors++
                report.fail("本地读取失败 $rel：${error.message}")
            }
        }
        return result
    }

    /** 遍历 root 下待同步文件，action 收到相对名与绝对 Path；遍历失败返回空结果。 */
    private fun forEachSyncFile(root: Path, report: SyncReport, action: (String, Path) -> Unit) {
        if (!Files.isDirectory(root)) return
        try {
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) }
                    .filter { it.fileName.toString().let { n -> SYNC_EXTENSIONS.any { ext -> n.endsWith(ext) } } }
                    .forEach { path ->
                        action(root.relativize(path).toString().replace('\\', '/'), path)
                    }
            }
        } catch (error: IOException) {
            report.walkFailed = true
            report.fail("遍历失败 $root：${error.message}")
        }
    }
}

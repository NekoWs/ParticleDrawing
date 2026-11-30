package work.nekow.particledrawing

import work.nekow.particledrawing.core.server.AnimationSyncService
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 配置阶段动画同步的扫描/差异/异常聚合（可注入根目录，不依赖游戏目录）。 */
class AnimationSyncServiceTest {
    @Test
    fun `缺失目录返回空且不报错`() {
        val root = Files.createTempDirectory("pd-sync-missing").resolve("not-here")
        val report = AnimationSyncService.SyncReport()
        assertTrue(AnimationSyncService.collectServerFiles(root, report).isEmpty())
        assertTrue(AnimationSyncService.computeDiff(emptyMap(), root, report).isEmpty())
        assertEquals(0, report.scanned)
        assertEquals(0, report.readErrors)
        assertFalse(report.walkFailed)
    }

    @Test
    fun `只同步 pdrawc 且客户端相同哈希不重发`() {
        val root = Files.createTempDirectory("pd-sync-diff")
        try {
            Files.createDirectories(root.resolve("sub"))
            Files.write(root.resolve("a.pdrawc"), byteArrayOf(1, 2, 3))
            Files.write(root.resolve("sub/b.pdrawc"), byteArrayOf(4, 5))
            Files.write(root.resolve("ignored.txt"), byteArrayOf(9))

            val files = AnimationSyncService.collectServerFiles(root)
            assertEquals(setOf("a.pdrawc", "sub/b.pdrawc"), files.keys)

            val hashes = AnimationSyncService.computeLocalHashes(root)
            assertEquals(setOf("a.pdrawc", "sub/b.pdrawc"), hashes.keys)

            val report = AnimationSyncService.SyncReport()
            val diff = AnimationSyncService.computeDiff(hashes, root, report)
            assertTrue(diff.isEmpty())
            assertEquals(2, report.matched)
            assertEquals(0, report.sent)

            val changed = AnimationSyncService.computeDiff(hashes - "a.pdrawc", root)
            assertEquals(listOf("a.pdrawc"), changed.map { it.name })
        } finally {
            deleteTree(root)
        }
    }

    @Test
    fun `超过大小上限的文件计入报告且不影响其他文件`() {
        val root = Files.createTempDirectory("pd-sync-oversize")
        try {
            Files.write(root.resolve("small.pdrawc"), byteArrayOf(1))
            val big = root.resolve("big.pdrawc")
            Files.newByteChannel(big, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
                channel.position(64L * 1024 * 1024)
                channel.write(java.nio.ByteBuffer.wrap(byteArrayOf(0)))
            }

            val report = AnimationSyncService.SyncReport()
            val diff = AnimationSyncService.computeDiff(emptyMap(), root, report)
            assertEquals(listOf("small.pdrawc"), diff.map { it.name })
            assertEquals(1, report.oversize)
            assertEquals(1, report.readErrors + report.hashErrors + report.oversize)
            assertTrue(report.errors.isNotEmpty())
            assertEquals(2, report.scanned)
        } finally {
            deleteTree(root)
        }
    }

    private fun deleteTree(root: Path) {
        Files.walk(root).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
}

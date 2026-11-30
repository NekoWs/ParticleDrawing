package work.nekow.particledrawing

import work.nekow.particledrawing.command.CommandNamePattern
import work.nekow.particledrawing.runtime.NameGlob
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 命令名通配与运行时 `NameGlob` 必须保持同一语义（哨兵名、`*`/`?`、字面量）。 */
class CommandPatternTest {
    @Test
    fun `命令通配与 NameGlob 判定一致`() {
        val patterns = listOf("*", "a*", "*b", "a?c", "*a*b*", "a.b:c/d", "exact")
        val names = listOf("", "a", "abc", "axb", "a.b:c/d", "exact", "xxxab", "中文名", "a*b")
        for (pattern in patterns) {
            val command = assertNotNull(CommandNamePattern.parse(pattern), pattern)
            for (name in names) {
                assertEquals(NameGlob.matches(pattern, name), command.matches(name), "$pattern / $name")
            }
        }
    }

    @Test
    fun `命令通配拒绝控制字符与超长模式`() {
        assertNull(CommandNamePattern.parse("a b"))
        assertNull(CommandNamePattern.parse("a\nb"))
        assertNull(CommandNamePattern.parse("x".repeat(129)))
    }
}

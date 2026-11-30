package work.nekow.particledrawing

import work.nekow.particledrawing.diagnostics.DiagnosticLevel
import work.nekow.particledrawing.diagnostics.Diagnostics
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 动画/脚本/音频诊断的环形缓冲与 sink 契约。 */
class DiagnosticsTest {
    @Test
    fun `诊断按时间入队并可限制最近条数`() {
        Diagnostics.clear()
        Diagnostics.report(DiagnosticLevel.INFO, "test", "one")
        Diagnostics.report(DiagnosticLevel.WARN, "test", "two", IllegalStateException("cause"))
        Diagnostics.report(DiagnosticLevel.ERROR, "test", "three")

        val recent = Diagnostics.recent(2)
        assertEquals(listOf("two", "three"), recent.map { it.message })
        assertNotNull(recent.first().detail)
        assertTrue(recent.first().detail!!.contains("IllegalStateException"))
    }

    @Test
    fun `诊断缓冲有界且 sink 收到每次上报`() {
        Diagnostics.clear()
        val seen = AtomicInteger()
        Diagnostics.sink = { seen.incrementAndGet() }
        try {
            repeat(Diagnostics.MAX_RECORDS + 20) { Diagnostics.report(DiagnosticLevel.INFO, "test", "line-$it") }
            assertEquals(Diagnostics.MAX_RECORDS + 20, seen.get())
            assertEquals(Diagnostics.MAX_RECORDS, Diagnostics.recent(Diagnostics.MAX_RECORDS + 10).size)
        } finally {
            Diagnostics.sink = null
            Diagnostics.clear()
        }
    }
}

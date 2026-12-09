package work.nekow.particledrawing

import work.nekow.particledrawing.animation.script.GroupFormulaInputs
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.animation.script.ScriptException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class GroupFormulaNamespaceTest {
    @Test
    fun clockAndSamplesHaveQualifiedNames() {
        val compiled = assertNotNull(GroupFormulaInputs(emptyMap()).compile(
            "pos.x = sample.index + sample.count; pos.y = sample.u; pos.z = time.ms / 1000 + time.s + math.sin(math.pi / 2)",
        ))
        val registers = compiled.allocRegs()
        compiled.eval(1.0, 2.0, 200.0, registers, compiled.allocStack())
        val position = listOf("pos.x", "pos.y", "pos.z").map { registers[Reg.ATTR_SLOTS.getValue(it)] }
        assertEquals(listOf(3.0, 1.0, 1.4), position)
    }

    @Test
    fun groupAssignmentsCannotReplaceConstants() {
        for (name in listOf("PI", "E", "TAU")) {
            assertFailsWith<ScriptException> { GroupFormulaInputs(emptyMap()).compile("$name = 2") }
        }
    }
}

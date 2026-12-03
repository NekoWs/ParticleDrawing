package work.nekow.particledrawing

import work.nekow.particledrawing.animation.script.GroupFormulaInputs
import work.nekow.particledrawing.animation.script.InputKey
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.animation.script.evaluate
import work.nekow.particledrawing.api.EntityProp
import work.nekow.particledrawing.api.WorldProp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class FormulaInputsTest {
    @Test
    fun vectorAndScalarInputsShareSlots() {
        val inputs = GroupFormulaInputs(mapOf("target" to 0))
        val program = assertNotNull(inputs.compile(
            "pos = entity.target.pos + vec3(0, 1, 0); color.r = world.rain + entity.target.pos.x",
        ))
        assertEquals(listOf(
            InputKey.Entity(0, EntityProp.X), InputKey.Entity(0, EntityProp.Y),
            InputKey.Entity(0, EntityProp.Z), InputKey.World(WorldProp.RAIN),
        ), inputs.keys)
        val regs = program.allocRegs()
        program.eval(0.0, 1.0, 0.0, regs, program.allocStack(), doubleArrayOf(2.0, 3.0, 4.0, 0.5))
        assertEquals(2.0, regs[Reg.X])
        assertEquals(4.0, regs[Reg.Y])
        assertEquals(4.0, regs[Reg.Z])
        assertEquals(2.5, regs[Reg.R])
    }

    @Test
    fun constantMemberReadsWorkInScalarFormulasAndVariableFormulas() {
        val inputs = GroupFormulaInputs(mapOf("target" to 0))
        val program = assertNotNull(inputs.compile("pos.x = entity.target.pos.x * 2; pos.y = pos.x + world.rain"))
        val regs = program.allocRegs()
        program.eval(0.0, 1.0, 0.0, regs, program.allocStack(), doubleArrayOf(4.0, 0.25))
        assertEquals(8.25, regs[Reg.Y])
        val standalone = GroupFormulaInputs(emptyMap())
        assertEquals(0.75, evaluate(standalone.expression("1 - world.rain"), mapOf("world.rain" to 0.25)))
    }

    @Test
    fun rejectsOldGettersAndInvalidBindingsAndWrites() {
        val inputs = GroupFormulaInputs(mapOf("target" to 0))
        for (source in listOf(
            "x = 1", "pos.x = get_entity_x(target)", "pos.x = entity.missing.pos.x",
            "pos.x = world.missing", "world.rain = 0", "entity.target.pos.x = 0",
        )) {
            assertFailsWith<ScriptException>(source) { inputs.compile(source) }
        }
    }
}

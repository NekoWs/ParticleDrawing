package work.nekow.particledrawing

import work.nekow.particledrawing.animation.morph.MorphNoise
import work.nekow.particledrawing.animation.recipe.GroupExpressionOutputs
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.animation.script.VarDef
import work.nekow.particledrawing.animation.script.compileFunctionObject
import work.nekow.particledrawing.core.easing.EasingType
import java.util.UUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 全项目复查中确认的既有缺陷的回归测试（与原子运行时无关）。 */
class CoreDefectRegressionTest {
    @Test
    fun `标量快路径除零与解释器一致抛错`() {
        val function = assertNotNull(
            compileFunctionObject("pos.x = 1 / y;", listOf(VarDef("y", 0.0, emptyList()))),
            "纯标量代码应进入快路径",
        )
        val regs = function.allocRegs()
        val stack = function.allocStack()
        assertFailsWith<ScriptException> { function.eval(0.0, 1.0, 0.0, regs, stack) }
    }

    @Test
    fun `含逻辑运算符的代码回退解释器以保证短路语义`() {
        assertNull(compileFunctionObject("pos.x = 1 && 0;", emptyList()))
        assertNull(compileFunctionObject("pos.x = a || b;", listOf(VarDef("a", 1.0, emptyList()), VarDef("b", 0.0, emptyList()))))
    }

    @Test
    fun `固定组表达式拒绝复合赋值到运动与光照输出`() {
        assertFailsWith<Exception> { GroupExpressionOutputs.validate("velocity.x += 1") }
        assertFailsWith<Exception> { GroupExpressionOutputs.validate("light *= 2") }
        GroupExpressionOutputs.validate("pos.x += 1; pos.y = 2")
    }

    @Test
    fun `缓动反序列化拒绝非整数类型序号`() {
        assertFailsWith<Exception> { EasingType.deserialize(doubleArrayOf(2.9, 0.0, 0.0, 0.0, 0.0)) }
        assertFailsWith<Exception> { EasingType.deserialize(doubleArrayOf(-1.5, 0.0, 0.0, 0.0, 0.0)) }
        assertFailsWith<Exception> { EasingType.deserialize(doubleArrayOf(0.0, 0.0, 0.0, 0.0)) }
    }

    @Test
    fun `用户变量与采样属性使用独立名称`() {
        val recipe = work.nekow.particledrawing.api.ParticleRecipe(
            seeds = listOf(work.nekow.particledrawing.api.ParticleSeed(work.nekow.particledrawing.math.Vec3.ZERO, face = 3)),
            variables = mapOf("sample_face" to 7.0),
            birth = mapOf("pos.x" to "sample_face"),
        )
        for (preferFast in listOf(true, false)) {
            val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(recipe, burst = true, preferFast = preferFast)
            runtime.tick()
            assertEquals(7.0, runtime.particles.single().value("pos.x"), "preferFast=$preferFast")
        }
        // 通配的裸名与明确限定的原始点位可以独立读取。
        val qualified = recipe.copy(
            variables = mapOf("sample" to 7.0, "world" to 11.0),
            birth = mapOf("pos.x" to "sample + sample.face", "pos.y" to "world + world.pos.y"),
        )
        for (preferFast in listOf(true, false)) {
            val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(qualified, burst = true, preferFast = preferFast)
            runtime.tick()
            assertEquals(10.0, runtime.particles.single().value("pos.x"), "preferFast=$preferFast")
            assertEquals(11.0, runtime.particles.single().value("pos.y"), "preferFast=$preferFast")
        }
    }
}

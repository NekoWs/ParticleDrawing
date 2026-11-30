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
            compileFunctionObject("x = 1 / y;", listOf(VarDef("y", 0.0, emptyList()))),
            "纯标量代码应进入快路径",
        )
        val regs = function.allocRegs()
        val stack = function.allocStack()
        assertFailsWith<ScriptException> { function.eval(0.0, 1.0, 0.0, regs, stack) }
    }

    @Test
    fun `含逻辑运算符的代码回退解释器以保证短路语义`() {
        assertNull(compileFunctionObject("x = 1 && 0;", emptyList()))
        assertNull(compileFunctionObject("x = a || b;", listOf(VarDef("a", 1.0, emptyList()), VarDef("b", 0.0, emptyList()))))
    }

    @Test
    fun `固定组表达式拒绝复合赋值到运动与光照输出`() {
        assertFailsWith<Exception> { GroupExpressionOutputs.validate("vx += 1") }
        assertFailsWith<Exception> { GroupExpressionOutputs.validate("light *= 2") }
        GroupExpressionOutputs.validate("x += 1; y = 2")
    }

    @Test
    fun `缓动反序列化拒绝非整数类型序号`() {
        assertFailsWith<Exception> { EasingType.deserialize(doubleArrayOf(2.9, 0.0, 0.0, 0.0, 0.0)) }
        assertFailsWith<Exception> { EasingType.deserialize(doubleArrayOf(-1.5, 0.0, 0.0, 0.0, 0.0)) }
        assertFailsWith<Exception> { EasingType.deserialize(doubleArrayOf(0.0, 0.0, 0.0, 0.0)) }
    }

    @Test
    fun `旧工程可声明 sample_ 前缀变量并遮蔽内建采样输入`() {
        val recipe = work.nekow.particledrawing.api.ParticleRecipe(
            seeds = listOf(work.nekow.particledrawing.api.ParticleSeed(work.nekow.particledrawing.math.Vec3.ZERO, face = 3)),
            variables = mapOf("sample_face" to 7.0),
            birth = mapOf("x" to "sample_face"),
        )
        for (preferFast in listOf(true, false)) {
            val runtime = work.nekow.particledrawing.animation.recipe.RecipeRuntime(recipe, burst = true, preferFast = preferFast)
            runtime.tick()
            assertEquals(7.0, runtime.particles.single().value("x"), "preferFast=$preferFast")
        }
        // 非 sample_* 的封闭输入仍然保留，不能被用户变量覆盖。
        assertFailsWith<Exception> {
            work.nekow.particledrawing.api.ParticleRecipe(
                seeds = listOf(work.nekow.particledrawing.api.ParticleSeed(work.nekow.particledrawing.math.Vec3.ZERO)),
                variables = mapOf("world_loaded" to 1.0),
            ).validate()
        }
    }
}

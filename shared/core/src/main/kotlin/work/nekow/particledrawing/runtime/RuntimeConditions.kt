package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.animation.recipe.NumericFormula
import work.nekow.particledrawing.animation.recipe.RecipeNumericCompiler
import work.nekow.particledrawing.animation.script.CommandFormulaNames
import work.nekow.particledrawing.animation.script.bindFormulaMembers
import work.nekow.particledrawing.animation.script.formulaValue

import work.nekow.particledrawing.animation.script.BoolNode
import work.nekow.particledrawing.animation.script.BinaryNode
import work.nekow.particledrawing.animation.script.BuiltinRegistry
import work.nekow.particledrawing.animation.script.CallNode
import work.nekow.particledrawing.animation.script.CompNode
import work.nekow.particledrawing.animation.script.IndexNode
import work.nekow.particledrawing.animation.script.MemberNode
import work.nekow.particledrawing.animation.script.MethodNode
import work.nekow.particledrawing.animation.script.Node
import work.nekow.particledrawing.animation.script.NumNode
import work.nekow.particledrawing.animation.script.ScriptRuntime
import work.nekow.particledrawing.animation.script.StrNode
import work.nekow.particledrawing.animation.script.TernaryNode
import work.nekow.particledrawing.animation.script.UndefinedNode
import work.nekow.particledrawing.animation.script.UnaryNode
import work.nekow.particledrawing.animation.script.VarNode
import work.nekow.particledrawing.animation.script.parseExpression
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 条件表达式（CP-08 的输入层）。
 *
 * 复用脚本前端：只允许纯表达式（无赋值/语句），变量名必须来自封闭的输入集合。
 * 表达式按 `(条件) ? 1 : 0` 编译，求值结果非零即真。
 */
class CompiledCondition private constructor(
    val source: String,
    private val runner: ScriptRuntime.ExpressionRunner,
    /** 表达式实际引用到的变量名（含实例参数）；供宿主按作用域校验/按需注入输入。 */
    val usedInputs: Set<String>,
) {
    private val numeric = NumericFormula.compile(runner.node, usedInputs, RecipeNumericCompiler.Result.NUMBER)
    private val values = HashMap<String, Any?>(16)
    private val context = ScriptRuntime.ProcessCtx(0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 0.0, values)

    /** 用给定输入求值；同一个实例不能跨线程同时调用（与脚本运行时约定一致）。 */
    fun test(input: Map<String, Any?>): Boolean {
        values.clear()
        values.putAll(input)
        return evaluate()
    }

    fun testNumbers(input: Map<String, Double>): Boolean {
        values.clear()
        input.forEach { (key, value) -> values[key] = value }
        return evaluate()
    }

    private fun evaluate(): Boolean {
        val result = try {
            numeric?.eval(context) as? Double ?: runner.eval(context)
        } catch (error: RuntimeException) {
            throw LocalizedArgumentException(translation("error.runtime.condition_eval", source), error)
        }
        requireLocalized(result.isFinite()) { translation("error.runtime.condition_eval", source) }
        return result != 0.0
    }

    override fun toString(): String = source

    companion object {
        const val MAX_LENGTH = 1024

        /**
         * 编译条件；[extraInputs] 是宿主/调用方额外开放的变量名（例如实例参数名）。
         */
        @JvmStatic
        @JvmOverloads
        fun compile(source: String, extraInputs: Set<String> = emptySet()): CompiledCondition {
            val text = source.trim()
            requireLocalized(text.isNotEmpty() && text.length <= MAX_LENGTH) {
                translation("error.runtime.condition_length", MAX_LENGTH)
            }
            val node = try {
                parseExpression("($text) ? 1 : 0").bindFormulaMembers(
                    methodFunction = { CommandFormulaNames.mathFunction(it, BuiltinRegistry.names) },
                ) { path, node ->
                    val components = listOf("$path.x", "$path.y", "$path.z")
                    when {
                        path in RuntimeInputs.NAMES || path in extraInputs -> VarNode(path, node.line, node.col)
                        components.all { it in RuntimeInputs.NAMES } -> formulaValue(components, node)
                        else -> null
                    }
                }
            } catch (error: RuntimeException) {
                throw LocalizedArgumentException(translation("error.runtime.condition_syntax", text), error)
            }
            val used = LinkedHashSet<String>()
            validate(node, RuntimeInputs.NAMES + extraInputs, used)
            return CompiledCondition(text, ScriptRuntime.ExpressionRunner(node), used)
        }

        @JvmStatic
        @JvmOverloads
        fun tryCompile(source: String, extraInputs: Set<String> = emptySet()): CompiledCondition? =
            try {
                compile(source, extraInputs)
            } catch (_: RuntimeException) {
                null
            }

        private val CONSTANTS = setOf("PI", "E", "TAU", "HALF_PI", "QUARTER_PI", "DEG2RAD", "RAD2DEG")

        private fun validate(node: Node, allowed: Set<String>, used: MutableSet<String>) {
            when (node) {
                is NumNode, is BoolNode, is StrNode, is UndefinedNode -> Unit
                is VarNode -> {
                    requireLocalized(node.name in CONSTANTS || node.name in allowed) {
                        translation("error.runtime.condition_unknown", node.name)
                    }
                    if (node.name !in CONSTANTS) used += node.name
                }
                is UnaryNode -> validate(node.operand, allowed, used)
                is TernaryNode -> {
                    validate(node.cond, allowed, used)
                    validate(node.thenExpr, allowed, used)
                    validate(node.elseExpr, allowed, used)
                }
                is BinaryNode -> {
                    validate(node.left, allowed, used)
                    validate(node.right, allowed, used)
                }
                is CompNode -> validate(node.target, allowed, used)
                is MemberNode -> validate(node.obj, allowed, used)
                is IndexNode -> {
                    validate(node.target, allowed, used)
                    validate(node.index, allowed, used)
                }
                is work.nekow.particledrawing.animation.script.ArrayNode -> node.items.forEach { validate(it, allowed, used) }
                is CallNode -> {
                    val callee = node.callee as? VarNode
                    requireLocalized(callee != null && callee.name in BuiltinRegistry.names) {
                        translation("error.runtime.condition_call")
                    }
                    node.args.forEach { validate(it, allowed, used) }
                }
                is MethodNode -> {
                    requireLocalized(node.method in METHODS) {
                        translation("error.runtime.condition_method", node.method)
                    }
                    validate(node.obj, allowed, used)
                    node.args.forEach { validate(it, allowed, used) }
                }
                else -> throw LocalizedArgumentException(translation("error.runtime.condition_shape"))
            }
        }

        /** 与配方公式共用同一组方法名；条件里不做赋值和语句。 */
        private val METHODS = work.nekow.particledrawing.animation.recipe.RecipeExpressions.METHODS
    }
}

/**
 * 条件可读的封闭输入集合。
 *
 * 所有值都是数字（布尔用 0/1），不允许字符串/NBT/任意世界访问；
 * 事件载荷字段由平台在派发时填入，事件没带就取 0。
 */
object RuntimeInputs {
    const val OWNER_VALID = "owner.valid"
    const val OWNER_PRESENT = "owner.present"
    const val MEMBERS = "members"
    const val AGE_TICKS = "instance.ageTicks"
    const val CREATED_TICKS = "instance.createdTicks"
    const val GAME_TIME = "world.gameTime"
    const val MEMBER_X = "member.pos.x"
    const val MEMBER_Y = "member.pos.y"
    const val MEMBER_Z = "member.pos.z"
    const val MEMBER_SAMPLES = "member.samples"
    const val MEMBER_BOUND = "member.bound"
    /** 方块成员的原位方块是否仍然存在；非方块成员/未知维度按 1 处理。 */
    const val MEMBER_PRESENT = "member.present"
    const val EVENT_X = "event.pos.x"
    const val EVENT_Y = "event.pos.y"
    const val EVENT_Z = "event.pos.z"
    const val EVENT_NX = "event.normal.x"
    const val EVENT_NY = "event.normal.y"
    const val EVENT_NZ = "event.normal.z"
    const val EVENT_VX = "event.velocity.x"
    const val EVENT_VY = "event.velocity.y"
    const val EVENT_VZ = "event.velocity.z"

    val NAMES: Set<String> = linkedSetOf(
        OWNER_VALID, OWNER_PRESENT, MEMBERS, AGE_TICKS, CREATED_TICKS, GAME_TIME,
        MEMBER_X, MEMBER_Y, MEMBER_Z, MEMBER_SAMPLES, MEMBER_BOUND, MEMBER_PRESENT,
        EVENT_X, EVENT_Y, EVENT_Z, EVENT_NX, EVENT_NY, EVENT_NZ, EVENT_VX, EVENT_VY, EVENT_VZ,
    )

    /** 只有成员级求值/成员守卫才能提供的输入；实例级守卫与事件过滤器应拒绝。 */
    @JvmField
    val MEMBER_INPUTS: Set<String> = setOf(MEMBER_X, MEMBER_Y, MEMBER_Z, MEMBER_SAMPLES, MEMBER_BOUND, MEMBER_PRESENT)

    /** 常用输入构造器：事件、查询、成员字段都能直接映射到条件变量。 */
    @JvmStatic
    fun ofEvent(event: WorldEvent?): Map<String, Double> = buildMap {
        put(EVENT_X, event?.position?.x ?: 0.0)
        put(EVENT_Y, event?.position?.y ?: 0.0)
        put(EVENT_Z, event?.position?.z ?: 0.0)
        put(EVENT_NX, event?.normal?.x ?: 0.0)
        put(EVENT_NY, event?.normal?.y ?: 0.0)
        put(EVENT_NZ, event?.normal?.z ?: 0.0)
        put(EVENT_VX, event?.velocity?.x ?: 0.0)
        put(EVENT_VY, event?.velocity?.y ?: 0.0)
        put(EVENT_VZ, event?.velocity?.z ?: 0.0)
        put(GAME_TIME, (event?.gameTick ?: 0L).toDouble())
    }
}

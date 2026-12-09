package work.nekow.particledrawing.animation.script

import work.nekow.particledrawing.api.EntityProp
import work.nekow.particledrawing.api.WorldProp

/** A world or entity property actually referenced by a bound group formula. */
sealed interface InputKey {
    data class Entity(val handleIndex: Int, val prop: EntityProp) : InputKey
    data class World(val prop: WorldProp) : InputKey
}

class GroupFormulaInputs(private val handles: Map<String, Int>) {
    private val inputs = LinkedHashMap<String, InputKey>()
    val names: List<String> get() = inputs.keys.toList()
    val keys: List<InputKey> get() = inputs.values.toList()

    fun compile(code: String, variables: Collection<String> = emptyList()): CompiledExpression? {
        val statements = bindBlock(code)
        return compileBoundExpressionBlock(statements, names + variables)
    }

    internal fun bindBlock(code: String): List<Node> =
        parseStatements(code).map { statement ->
            if (statement !is AssignNode) {
                throw ScriptException("expected a formula assignment", statement.line, statement.col)
            }
            val target = statement.target
            val names = if (target is UnpackTarget) target.names else listOfNotNull(target.formulaName())
            for (name in names) {
                if (name in CommandFormulaNames.fixedConstants) {
                    throw ScriptException("cannot assign to formula constant '$name'", target.line, target.col)
                }
                if (name in removedOutputs || name == "position") {
                    throw ScriptException("old formula output '$name'; use named particle properties", target.line, target.col)
                }
                if (name.substringBefore('.') in setOf("world", "entity") ||
                    name.contains('.') && name !in Reg.ATTR_SLOTS
                ) throw ScriptException("unknown or read-only formula output '$name'", target.line, target.col)
            }
            AssignNode(target, bind(statement.value, particle = true), statement.line, statement.col)
        }
    fun expression(source: String): Node = bind(parseExpression(source), particle = false)

    private fun bind(root: Node, particle: Boolean): Node = root.bindFormulaMembers(checkCall = { call ->
        if (call.name.startsWith("get_entity_") || call.name.startsWith("get_world_")) {
            throw ScriptException("use entity.<binding>.<property> or world.<property>", call.line, call.col)
        }
    }, methodFunction = { CommandFormulaNames.mathFunction(it, BuiltinRegistry.names) }) { path, node ->
        fun read(name: String, key: InputKey): String {
            inputs.putIfAbsent(name, key)
            return name
        }
        fun invalid(message: String): Nothing = throw ScriptException(message, node.line, node.col)
        when {
            path.startsWith("world.") -> {
                val property = path.removePrefix("world.")
                val prop = WorldProp.fromWire(property) ?: invalid("unknown world property '$property'")
                VarNode(read(path, InputKey.World(prop)), node.line, node.col)
            }
            path.startsWith("entity.") -> {
                val handle = path.substringAfter('.').substringBefore('.')
                val property = path.substringAfter('.', "").substringAfter('.', "")
                val index = handles[handle] ?: invalid("unknown entity binding '$handle'")
                val vector = entityVectors[property]
                if (vector != null) {
                    formulaValue(vector.map { read("entity.$handle.${it.wire}", InputKey.Entity(index, it)) }, node)
                } else {
                    val prop = EntityProp.fromWire(property)?.takeUnless { it == EntityProp.POS }
                        ?: invalid("unknown property '$property' on entity '$handle'")
                    VarNode(read(path, InputKey.Entity(index, prop)), node.line, node.col)
                }
            }
            particle && path == "sample.u" -> parseExpression("i / max(1, n - 1)")
            particle && path in Reg.ATTR_SLOTS -> VarNode(path, node.line, node.col)
            particle && path in groupVectors -> formulaValue(
                groupVectors.getValue(path), node, if (path == "color") "color" else "vec3",
            )
            else -> CommandFormulaNames.bind(path, node, if (particle) groupContext else emptyMap(), clock = if (particle) "t" else null)
        }
    }

    companion object {
        private val groupContext = mapOf(
            "sample.index" to "i", "sample.ordinal" to "i", "sample.count" to "n", "time.ms" to "t",
        )
        private val removedOutputs = setOf("x", "y", "z", "r", "g", "b", "a", "vx", "vy", "vz", "sc")

        private val entityVectors = mapOf(
            "pos" to listOf(EntityProp.X, EntityProp.Y, EntityProp.Z),
            "velocity" to listOf(EntityProp.VEL_X, EntityProp.VEL_Y, EntityProp.VEL_Z),
            "direction" to listOf(EntityProp.DIR_X, EntityProp.DIR_Y, EntityProp.DIR_Z),
        )
    }
}

internal val groupVectors = particleVectors.filterKeys { it == "pos" || it == "color" }

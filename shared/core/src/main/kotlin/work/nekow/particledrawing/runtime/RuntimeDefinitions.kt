package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.math.ResourceId

/**
 * 定义仓库（CP-09）。
 *
 * 只持久化定义，不保存运行实例状态（那是 CP-10）。定义版本化、可带依赖，
 * 依赖缺失或成环时整组拒绝加载，避免留下半套定义。
 *
 * 这里的 store 仍是内存实现；平台层负责把它序列化到存档并在服务器启动/`/reload` 时重放。
 */
enum class DefinitionType {
    /** 粒子配方（发射器模板/配方草稿名）。 */
    RECIPE,

    /** 实例绑定声明（源集合、成员键、参数映射）。 */
    BINDING,

    /** 命名点集。 */
    POINTSET,

    /** 编排程序模板。 */
    PROGRAM,

    /** 通用模板引用（由平台解释）。 */
    TEMPLATE,

    /** 创建命令文本；加载时回放，用于把现有命令资产纳入定义仓库。 */
    COMMAND,

    /** 不透明 JSON；由扩展消费者解释。 */
    JSON,
    ;

    val label: String get() = name.lowercase()

    companion object {
        @JvmStatic
        fun parse(value: String): DefinitionType? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

/**
 * 定义的内容来源。
 *
 * - [Command]：保存创建命令，加载时回放到命令分发器；
 * - [Reference]：引用另一种定义/命名对象（例如 `emitter <name>`）；
 * - [Inline]：由消费者解释的不透明 JSON。
 */
sealed interface DefinitionSource {
    data class Command(val command: String) : DefinitionSource

    data class Reference(val kind: String, val key: String) : DefinitionSource

    data class Inline(val json: String) : DefinitionSource

    /** 用于展示与持久化的单行形式。 */
    fun display(): String = when (this) {
        is Command -> "command:$command"
        is Reference -> "ref:$kind:$key"
        is Inline -> "inline:${json.length} bytes"
    }
}

/**
 * 一条定义。
 *
 * [revision] 由仓库维护，替换时自增；[version] 是格式版本，加载时用于迁移/拒绝不兼容内容。
 */
data class Definition(
    val id: ResourceId,
    val type: DefinitionType,
    val source: DefinitionSource,
    val version: Int = 1,
    val revision: Int = 1,
    val dependencies: List<ResourceId> = emptyList(),
    val tags: Set<String> = emptySet(),
    val params: ParamSchema = ParamSchema(),
    val description: String? = null,
) {
    fun validate(): RuntimeError? {
        if (version <= 0) return RuntimeError.invalid("version", version.toString())
        if (type == DefinitionType.COMMAND) {
            val command = (source as? DefinitionSource.Command)?.command
            if (command.isNullOrBlank()) return RuntimeError.invalid("command", "empty")
            if (command.length > MAX_COMMAND) return RuntimeError.invalid("command", "too long")
        }
        if (id in dependencies) return RuntimeError.invalid("dependencies", "self reference")
        params.validate()?.let { return it }
        return null
    }

    companion object {
        const val MAX_COMMAND = 8192
        const val MAX_DEPENDENCIES = 64
    }
}

/**
 * 内存定义仓库；平台在加载/卸载边界整体替换。
 *
 * 依赖必须指向仓库内已存在的定义；[replaceAll] 支持原子重载（先整体校验再交换）。
 */
class DefinitionStore(private val maxDefinitions: Int = MAX_DEFINITIONS) {
    private val definitions = linkedMapOf<ResourceId, Definition>()
    private var revisionCounter = 0

    val size: Int get() = definitions.size

    fun get(id: ResourceId): Definition? = definitions[id]

    fun contains(id: ResourceId): Boolean = id in definitions

    fun names(): List<ResourceId> = definitions.keys.toList()

    fun all(): List<Definition> = definitions.values.toList()

    fun revisionOf(id: ResourceId): Int? = definitions[id]?.revision

    /** 总修订号：任何定义变化后递增，供实例判断是否需要重放。 */
    fun revision(): Int = revisionCounter

    /** 新增或替换定义。替换时 revision 自增；替换后若形成依赖环则拒绝。 */
    fun put(definition: Definition): RuntimeError? {
        definition.validate()?.let { return it }
        if (definition.dependencies.size > Definition.MAX_DEPENDENCIES) return RuntimeError.limit(definition.id.toString())
        val existing = definitions[definition.id]
        if (existing == null && definitions.size >= maxDefinitions) return RuntimeError.limit()
        for (dependency in definition.dependencies) {
            if (dependency !in definitions && dependency != definition.id) {
                return RuntimeError(RuntimeErrorCode.DEPENDENCY_MISSING, dependency.toString(), field = definition.id.toString())
            }
        }
        val previous = definitions[definition.id]
        definitions[definition.id] = definition.copy(revision = (existing?.revision ?: 0) + 1)
        cycle(definitions)?.let { error ->
            if (previous == null) definitions.remove(definition.id) else definitions[definition.id] = previous
            return error
        }
        revisionCounter++
        return null
    }

    /** 删除定义；仍被其它定义引用时拒绝。返回被引用者列表便于报错。 */
    fun remove(id: ResourceId): RuntimeError? {
        if (id !in definitions) return RuntimeError.notFound(id.toString())
        val dependents = dependents(id)
        if (dependents.isNotEmpty()) {
            return RuntimeError(RuntimeErrorCode.INVALID_STATE, id.toString(), detail = dependents.joinToString(",") { it.toString() })
        }
        definitions.remove(id)
        revisionCounter++
        return null
    }

    fun dependents(id: ResourceId): List<ResourceId> =
        definitions.values.filter { id in it.dependencies }.map { it.id }

    /**
     * 原子替换整组定义：先校验全部条目（含依赖闭包与环），通过后一次性交换。
     */
    fun replaceAll(next: List<Definition>): RuntimeError? {
        if (next.size > maxDefinitions) return RuntimeError.limit()
        val map = linkedMapOf<ResourceId, Definition>()
        for (definition in next) {
            definition.validate()?.let { return it }
            if (map.containsKey(definition.id)) return RuntimeError.exists(definition.id.toString())
            map[definition.id] = definition
        }
        for (definition in map.values) {
            for (dependency in definition.dependencies) {
                if (dependency !in map) {
                    return RuntimeError(RuntimeErrorCode.DEPENDENCY_MISSING, dependency.toString(), field = definition.id.toString())
                }
            }
        }
        cycle(map)?.let { return it }
        definitions.clear()
        // 磁盘上的 revision 优先保留（重载后不下降）；没有 revision 的内容按当前序号分配。
        var next = revisionCounter + 1
        for (definition in map.values) {
            val revision = if (definition.revision > 0) definition.revision else next++
            definitions[definition.id] = definition.copy(revision = revision)
        }
        revisionCounter = maxOf(revisionCounter + 1, definitions.values.maxOfOrNull { it.revision } ?: 0)
        return null
    }

    fun clear() {
        definitions.clear()
        revisionCounter++
    }

    /** 拓扑序（被依赖者在前），用于加载时按依赖顺序重放。 */
    fun loadOrder(): List<Definition> {
        val order = ArrayList<Definition>(definitions.size)
        val visiting = HashSet<ResourceId>()
        val done = HashSet<ResourceId>()
        fun visit(id: ResourceId) {
            if (id in done || id in visiting) return
            visiting += id
            val definition = definitions[id] ?: return
            definition.dependencies.forEach(::visit)
            visiting -= id
            if (done.add(id)) order += definition
        }
        definitions.keys.forEach(::visit)
        return order
    }

    private fun cycle(map: Map<ResourceId, Definition>): RuntimeError? {
        val visiting = LinkedHashSet<ResourceId>()
        val done = HashSet<ResourceId>()
        fun visit(id: ResourceId): ResourceId? {
            if (id in done) return null
            if (!visiting.add(id)) return id
            val definition = map[id]
            if (definition != null) {
                for (dependency in definition.dependencies) {
                    visit(dependency)?.let { return it }
                }
            }
            visiting.remove(id)
            done += id
            return null
        }
        for (id in map.keys) visit(id)?.let {
            return RuntimeError(RuntimeErrorCode.INVALID_STATE, it.toString(), detail = "dependency cycle")
        }
        return null
    }

    companion object {
        const val MAX_DEFINITIONS = 2048
    }
}

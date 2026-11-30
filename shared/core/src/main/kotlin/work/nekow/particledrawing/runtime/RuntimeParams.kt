package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 参数模式（CP-20）：给定义声明类型化参数、默认值、必填和值域，实例覆盖时校验。
 *
 * 参数值使用封闭类型集合，不开放任意字符串/脚本；ENUM 与 KEY 都要求宿主/定义给出候选集。
 */
enum class ParamType {
    NUMBER,
    BOOL,
    VEC3,
    COLOR,
    ENUM,
    KEY,
    ;

    val label: String get() = name.lowercase()

    companion object {
        @JvmStatic
        fun parse(value: String): ParamType? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

/** 一个参数值；类型由 [ParamSpec] 约束，不与类型绑定存储。 */
sealed interface ParamValue {
    data class Number(val value: Double) : ParamValue

    data class Flag(val value: Boolean) : ParamValue

    data class Vector(val x: Double, val y: Double, val z: Double) : ParamValue

    data class Color(val red: Float, val green: Float, val blue: Float, val alpha: Float = 1f) : ParamValue

    data class Text(val value: String) : ParamValue

    /** 转成公式可读的数值（向量取 x，颜色取亮度）；非数值参数的公式访问按 0 处理。 */
    fun asNumber(): Double = when (this) {
        is Number -> value
        is Flag -> if (value) 1.0 else 0.0
        is Vector -> x
        is Color -> (red + green + blue) / 3.0
        is Text -> 0.0
    }
}

/** 参数声明。 */
data class ParamSpec(
    val name: String,
    val type: ParamType = ParamType.NUMBER,
    val defaultValue: ParamValue? = null,
    val required: Boolean = false,
    val min: Double? = null,
    val max: Double? = null,
    val values: List<String> = emptyList(),
    val description: String? = null,
) {
    fun validate(): RuntimeError? {
        if (name.isEmpty() || name.length > MAX_NAME || !NAME.matches(name)) return RuntimeError.invalid("param name", name)
        if (min != null && max != null && min > max) return RuntimeError.invalid(name, "min > max")
        if (type == ParamType.ENUM && values.isEmpty()) return RuntimeError.invalid(name, "enum needs values")
        if (required && defaultValue != null) return RuntimeError.invalid(name, "required param cannot have a default")
        defaultValue?.let { return accepts(it) }
        return null
    }

    /** 校验一个覆盖值；类型不符/越界返回结构化错误。 */
    fun accepts(value: ParamValue): RuntimeError? {
        val typeOk = when (type) {
            ParamType.NUMBER -> value is ParamValue.Number
            ParamType.BOOL -> value is ParamValue.Flag
            ParamType.VEC3 -> value is ParamValue.Vector
            ParamType.COLOR -> value is ParamValue.Color
            ParamType.ENUM -> value is ParamValue.Text && value.value in values
            ParamType.KEY -> value is ParamValue.Text && KeyedMemberSet.validKey(value.value)
        }
        if (!typeOk) return RuntimeError.invalid(name, type.label)
        val number = (value as? ParamValue.Number)?.value
        if (number != null) {
            if (!number.isFinite()) return RuntimeError.invalid(name, "non-finite")
            if (min != null && number < min) return RuntimeError.invalid(name, "$number < $min")
            if (max != null && number > max) return RuntimeError.invalid(name, "$number > $max")
        }
        if (value is ParamValue.Vector) {
            if (!value.x.isFinite() || !value.y.isFinite() || !value.z.isFinite()) return RuntimeError.invalid(name, "non-finite")
        }
        if (value is ParamValue.Color) {
            val channels = listOf(value.red, value.green, value.blue, value.alpha)
            if (channels.any { !it.isFinite() || it < 0f || it > 1f }) return RuntimeError.invalid(name, "color range")
        }
        return null
    }

    companion object {
        private const val MAX_NAME = 48
        private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]{0,47}")
    }
}

/** 参数模式定义；同名参数只保留第一个。 */
data class ParamSchema(val params: List<ParamSpec> = emptyList()) {
    val isEmpty: Boolean get() = params.isEmpty()

    fun validate(): RuntimeError? {
        val seen = HashSet<String>()
        for (spec in params) {
            if (!seen.add(spec.name)) return RuntimeError.exists(spec.name)
            spec.validate()?.let { return it }
        }
        return null
    }

    fun get(name: String): ParamSpec? = params.firstOrNull { it.name == name }

    fun defaults(): Map<String, ParamValue> = buildMap {
        for (spec in params) spec.defaultValue?.let { put(spec.name, it) }
    }

    /**
     * 合并默认值与覆盖值；未知参数名、类型不符、缺必填都进 errors。
     */
    fun resolve(overrides: Map<String, ParamValue>): ParamResolution {
        val errors = ArrayList<RuntimeError>()
        validate()?.let { errors += it }
        val values = LinkedHashMap<String, ParamValue>(defaults())
        for ((name, value) in overrides) {
            val spec = get(name)
            if (spec == null) {
                errors += RuntimeError(RuntimeErrorCode.INVALID_ARGUMENT, name, detail = "unknown param")
                continue
            }
            spec.accepts(value)?.let { errors += it }
            values[name] = value
        }
        for (spec in params) {
            if (spec.required && spec.name !in values) {
                errors += RuntimeError(RuntimeErrorCode.INVALID_ARGUMENT, spec.name, detail = "required")
            }
        }
        return ParamResolution(values, errors)
    }
}

data class ParamResolution(
    val values: Map<String, ParamValue>,
    val errors: List<RuntimeError>,
) {
    val ok: Boolean get() = errors.isEmpty()

    /** 公式变量用的数值视图。 */
    fun numbers(): Map<String, Double> = values.mapValues { (_, value) -> value.asNumber() }
}

/** 参数值从命令文本解析：类型由声明决定，避免把 `true` 当名字或把颜色当坐标。 */
object ParamValues {
    @JvmStatic
    fun parse(spec: ParamSpec, text: String): ParamValue {
        return when (spec.type) {
            ParamType.NUMBER -> ParamValue.Number(
                requireNotNullLocalized(text.toDoubleOrNull()) { translation("error.runtime.param_number", spec.name) },
            )
            ParamType.BOOL -> ParamValue.Flag(
                when (text.lowercase()) {
                    "true", "1", "yes", "on" -> true
                    "false", "0", "no", "off" -> false
                    else -> throw RuntimeValidationException(RuntimeError.invalid(spec.name, "expected boolean"))
                },
            )
            ParamType.VEC3 -> {
                val parts = text.split(',').map { it.trim().toDoubleOrNull() }
                requireLocalized(parts.size == 3 && parts.all { it != null && it.isFinite() }) {
                    translation("error.runtime.param_vector", spec.name)
                }
                ParamValue.Vector(parts[0]!!, parts[1]!!, parts[2]!!)
            }
            ParamType.COLOR -> {
                val parts = text.split(',').map { it.trim().toFloatOrNull() }
                requireLocalized(parts.size in 3..4 && parts.all { it != null && it.isFinite() && it in 0f..1f }) {
                    translation("error.runtime.param_color", spec.name)
                }
                ParamValue.Color(parts[0]!!, parts[1]!!, parts[2]!!, parts.getOrNull(3) ?: 1f)
            }
            ParamType.ENUM -> {
                requireLocalized(text in spec.values) { translation("error.runtime.param_enum", spec.name) }
                ParamValue.Text(text)
            }
            ParamType.KEY -> ParamValue.Text(requireRuntimeName(text, spec.name))
        }
    }
}

package work.nekow.particledrawing.animation.script

/**
 * Author-facing command names mapped to existing formula slots. Binding happens once, not while
 * evaluating particles; the animation script language does not use this registry.
 */
internal object CommandFormulaNames {
    val fixedConstants = setOf("PI", "E", "TAU", "HALF_PI", "QUARTER_PI", "DEG2RAD", "RAD2DEG", "true", "false", "undefined", "this", "when")
    private val qualifiedMathConstants = mapOf(
        "math.pi" to kotlin.math.PI,
        "math.e" to kotlin.math.E,
        "math.tau" to 2 * kotlin.math.PI,
        "math.halfPi" to kotlin.math.PI / 2,
        "math.quarterPi" to kotlin.math.PI / 4,
        "math.deg2rad" to kotlin.math.PI / 180,
        "math.rad2deg" to 180 / kotlin.math.PI,
    )

    // Deprecated source-compatible reads; no longer used as a namespace or slot naming scheme.
    private val legacyMathConstants = mapOf(
        "PI" to "math.pi", "E" to "math.e", "TAU" to "math.tau",
        "HALF_PI" to "math.halfPi", "QUARTER_PI" to "math.quarterPi",
        "DEG2RAD" to "math.deg2rad", "RAD2DEG" to "math.rad2deg",
    ).mapValues { (_, name) -> qualifiedMathConstants.getValue(name) }

    val recipe = mapOf(
        "sample.ordinal" to "i", "sample.count" to "n", "sample.u" to "u",
        "time.ms" to "t", "time.deltaTicks" to "dt",
        "particle.ageTicks" to "age", "particle.lifeTicks" to "life", "particle.progress" to "progress",
        "particle.scale" to "scale", "particle.glow" to "glow", "particle.light" to "light",
    )

    /** Restrict time/s to the caller's clock; not every formula has a time input. */
    fun bind(path: String, node: Node, aliases: Map<String, String>, clock: String? = null): Node? =
        (qualifiedMathConstants[path] ?: legacyMathConstants[path])?.let { NumNode(it, node.line, node.col) }
            ?: if (clock != null && path == "time.s") {
                BinaryNode("/", VarNode(clock, node.line, node.col), NumNode(1000.0, node.line, node.col), node.line, node.col)
            } else aliases[path]?.let { VarNode(it, node.line, node.col) }

    fun mathFunction(call: MethodNode, names: Set<String>): String? =
        call.method.takeIf { call.obj.memberPath() == "math" && it in names }

    fun isQualified(path: String): Boolean = path == "time.s" || path in qualifiedMathConstants || path in recipe
}

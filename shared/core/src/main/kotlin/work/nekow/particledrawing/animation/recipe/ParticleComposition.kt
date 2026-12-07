package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.api.ParticleRecipe

/** Authoring layer for grouped draws. The runtime receives ordinary sampled particle recipes. */
object ParticleComposition {
    data class Batch(
        val count: Int,
        val strand: Int,
        val lets: Map<String, String>,
        val outputs: Map<String, String>,
        val look: Map<String, String>,
    )

    data class Plan(val lifetime: Int, val dryRun: Boolean, val batches: List<Batch>)

    fun parse(text: String): Plan = Parser(text).parse()

    private sealed interface Statement
    private data class Let(val name: String, val expr: String) : Statement
    private data class Repeat(
        val count: Int, val name: String, val body: List<Statement>, val along: Boolean, val phase: String?,
    ) : Statement
    private data class Path(val plane: String, val radius: String) : Statement
    private data class Transform(val rotations: List<Pair<Char, String>>) : Statement
    private data class Look(val lets: List<Let>, val values: Map<String, String>) : Statement
    private data class Draw(
        val kind: String, val plane: String, val arguments: List<String>,
        val offsets: List<Pair<String, String>>, val samples: Int, val ribbon: Boolean,
    ) : Statement
    private data class Life(val ticks: Int) : Statement
    private data object Burst : Statement

    private class Parser(private val input: String) {
        private var cursor = 0
        private var statements = 0

        fun parse(): Plan {
            if (input.length > 32_000) fail("body is too long")
            val body = block(0)
            val dryRun = take("dryrun")
            spaces()
            if (cursor != input.length) fail("expected end of command")
            val lifetime = body.filterIsInstance<Life>().singleOrNull()?.ticks ?: 80
            return Plan(lifetime, dryRun, Compiler().compile(body))
        }

        private fun block(depth: Int): List<Statement> {
            if (depth > 12) fail("too many nested groups")
            expect("{")
            val body = mutableListOf<Statement>()
            val unique = mutableSetOf<String>()
            while (!take("}")) {
                if (peek().isEmpty()) fail("expected '}'")
                if (++statements > 256) fail("too many composition statements")
                val kind = word()
                if (kind in setOf("transform", "path", "look", "life", "burst") && !unique.add(kind)) {
                    fail("repeat '$kind' in the same scope")
                }
                body += when (kind) {
                    "let" -> declaration()
                    "repeat", "along" -> {
                        if (kind == "along") {
                            expect("path")
                            expect("count")
                        }
                        val count = integer(1, ParticleRecipe.MAX_SEEDS)
                        expect("as")
                        val name = identifier()
                        val phase = if (kind == "along" && take("phase")) parenthesized() else null
                        Repeat(count, name, block(depth + 1), kind == "along", phase)
                    }
                    "path" -> {
                        expect("circle")
                        val plane = plane()
                        expect("radius")
                        Path(plane, scalar())
                    }
                    "draw" -> draw()
                    "transform" -> transform()
                    "look" -> look()
                    "life" -> {
                        if (depth != 0) fail("'life' belongs at the root")
                        Life(integer(1, ParticleRecipe.MAX_LIFETIME))
                    }
                    "burst" -> {
                        if (depth != 0) fail("'burst' belongs at the root")
                        expect("instanced")
                        Burst
                    }
                    else -> fail("unknown statement '$kind'")
                }
            }
            return body
        }

        private fun declaration(): Let {
            val name = identifier()
            expect("=")
            return Let(name, expression())
        }

        private fun draw(): Draw {
            val kind = word()
            var plane = "xz"
            val arguments = when (kind) {
                "circle" -> {
                    plane = plane()
                    expect("radius")
                    listOf(scalar())
                }
                "curve" -> listOf(parenthesized())
                "line" -> {
                    expect("radial")
                    expect("from")
                    val from = scalar()
                    expect("to")
                    listOf(from, scalar())
                }
                else -> fail("unknown shape '$kind'")
            }
            val offsets = buildList {
                while (take("offset")) {
                    val axis = word().removePrefix("local.")
                    if (axis !in setOf("x", "y", "z", "radial", "normal", "tangent")) fail("unknown local axis '$axis'")
                    add(axis to scalar())
                    if (size > 16) fail("too many offsets")
                }
            }
            expect("render")
            val ribbon = when (val mode = word()) {
                "ribbon" -> true
                "points" -> false
                else -> fail("unknown render mode '$mode'")
            }
            expect("samples")
            val samples = integer(if (ribbon) 2 else 1, ParticleRecipe.MAX_SEEDS)
            if (take("seam")) {
                if (kind != "circle") fail("'seam' is only available for circles")
                expect("duplicate")
            }
            return Draw(kind, plane, arguments, offsets, samples, ribbon)
        }

        private fun plane(): String {
            if (!take("plane")) return "xz"
            val plane = word()
            if (plane !in setOf("xy", "xz", "yz")) fail("unknown plane '$plane'")
            return plane
        }

        private fun transform(): Transform {
            val rotations = mutableListOf<Pair<Char, String>>()
            do {
                if (rotations.size == 16) fail("too many rotations")
                val name = word()
                if (name !in setOf("rotate_x", "rotate_y", "rotate_z")) fail("unknown transform '$name'")
                rotations += name.last().uppercaseChar() to parenthesized()
            } while (take(",").also { if (it) expect("then") })
            return Transform(rotations)
        }

        private fun look(): Look {
            expect("{")
            val lets = mutableListOf<Let>()
            val values = linkedMapOf<String, String>()
            while (!take("}")) {
                if (++statements > 256) fail("too many composition statements")
                val key = word()
                if (key == "let") {
                    lets += declaration()
                    continue
                }
                if (key in values) fail("duplicate look field '$key'")
                values[key] = when (key) {
                    "color", "alpha", "scale" -> {
                        expect("=")
                        expression()
                    }
                    "texture", "style", "glow" -> word()
                    "size" -> number()
                    else -> fail("unknown look field '$key'")
                }
            }
            if ("style" in values && "texture" in values) fail("'style' and 'texture' cannot both appear in one look")
            return Look(lets, values)
        }

        private fun scalar(): String = if (peek() == "(") parenthesized() else number()

        private fun number(): String = word().also {
            if (it.toDoubleOrNull()?.isFinite() != true) fail("expected number or parenthesized expression")
        }

        private fun integer(min: Int, max: Int): Int =
            word().toIntOrNull()?.takeIf { it in min..max } ?: fail("expected integer in $min..$max")

        private fun identifier(): String = word().also {
            if (!identifierPattern.matches(it) || it in setOf("sample", "time") || it.startsWith("__pd")) {
                fail("invalid composition identifier '$it'")
            }
        }

        private fun expression(): String {
            horizontal()
            val start = cursor
            var depth = 0
            while (cursor < input.length) {
                val ch = input[cursor]
                if (depth == 0 && ch in ";\n\r}") break
                when (ch) {
                    '(', '[' -> depth++
                    ')', ']' -> depth--
                    '{', '}' -> fail("unexpected '$ch' in expression")
                }
                if (depth < 0) fail("unexpected '$ch' in expression")
                cursor++
            }
            if (depth != 0) fail("unclosed expression")
            return formulaSlice(start, cursor)
        }

        private fun parenthesized(): String {
            expect("(")
            val start = cursor
            var depth = 1
            while (cursor < input.length) {
                when (input[cursor++]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) return formulaSlice(start, cursor - 1)
                    '{', '}', ';' -> fail("unclosed parenthesized expression")
                }
            }
            fail("unclosed parenthesized expression")
        }

        private fun formulaSlice(from: Int, to: Int): String = input.substring(from, to).trim().also {
            if (it.isEmpty() || it.length > 4096) fail("invalid expression length")
        }.replace(Regex("[\r\n]+"), " ")

        private fun horizontal() {
            while (cursor < input.length && input[cursor] in " \t") cursor++
        }

        private fun spaces() {
            while (cursor < input.length && (input[cursor].isWhitespace() || input[cursor] == ';')) cursor++
        }

        private fun peek(): String {
            val here = cursor
            return word().also { cursor = here }
        }

        private fun word(): String {
            spaces()
            if (cursor >= input.length) return ""
            val start = cursor
            if (input[cursor] in "{}()=,") return input[cursor++].toString()
            while (cursor < input.length && !input[cursor].isWhitespace() && input[cursor] !in ";{}()=,") cursor++
            return input.substring(start, cursor)
        }

        private fun take(token: String): Boolean {
            val here = cursor
            if (word() == token) return true
            cursor = here
            return false
        }

        private fun expect(token: String) {
            if (!take(token)) fail("expected '$token', found '" + peek() + "'")
        }

        private fun fail(message: String): Nothing = bad("$message (character " + (cursor + 1) + ")")
    }


    private data class Scope(val repeat: Repeat?, val statements: List<Statement>)
    private data class Guide(val plane: String, val radius: String)
    private data class Frame(val guide: Guide, val u: String)
    private data class ScopeOperations(val rotations: List<Pair<Char, String>>, val frame: Frame?)

    private class Compiler {
        private val batches = mutableListOf<Batch>()
        private var total = 0

        fun compile(body: List<Statement>): List<Batch> {
            visit(listOf(Scope(null, body)), 1)
            if (batches.isEmpty()) bad("at least one draw is required")
            return batches
        }

        private fun visit(scopes: List<Scope>, copies: Int) {
            for (statement in scopes.last().statements) {
                when (statement) {
                    is Draw -> {
                        val count = product(copies, statement.samples)
                        total += count
                        if (total > ParticleRecipe.MAX_SEEDS) bad("total samples exceed " + ParticleRecipe.MAX_SEEDS)
                        if (batches.size >= 32) bad("too many draw declarations (maximum 32)")
                        batches += Lowering(statement).lower(scopes, count)
                    }
                    is Repeat -> visit(scopes + Scope(statement, statement.body), product(copies, statement.count))
                    else -> Unit
                }
            }
        }

        private fun product(a: Int, b: Int): Int {
            if (a > ParticleRecipe.MAX_SEEDS / b) bad("total samples exceed " + ParticleRecipe.MAX_SEEDS)
            return a * b
        }
    }

    private class Lowering(private val draw: Draw) {
        private val definitions = linkedMapOf<String, String>()
        private val outputs = linkedMapOf<String, String>()
        private val appearance = linkedMapOf<String, String>()
        private val scopes = mutableListOf<ScopeOperations>()
        private val symbols = linkedMapOf("time.ms" to "t", "time.s" to "(t/1000)")
        private lateinit var u: String

        fun lower(path: List<Scope>, count: Int): Batch {
            val sample = temp("mod(i," + draw.samples + ")")
            u = temp("$sample/" + maxOf(1, draw.samples - 1))
            symbols["sample.index"] = sample
            symbols["sample.u"] = u
            symbols["sample.count"] = draw.samples.toString()
            var stride = count
            var guide: Guide? = null
            for (scope in path) {
                val copy = scope.repeat
                val frame = if (copy != null) {
                    stride /= copy.count
                    val idx = temp("mod(floor(i/$stride)," + copy.count + ")")
                    val progress = temp("$idx/" + if (copy.along) copy.count else maxOf(1, copy.count - 1))
                    symbols[copy.name + ".index"] = idx
                    symbols[copy.name + ".u"] = progress
                    symbols[copy.name + ".count"] = copy.count.toString()
                    if (copy.along) {
                        val phase = copy.phase?.let { expr(it, symbols) }
                        Frame(guide ?: bad("'along path' requires an ancestor path declaration"),
                            if (phase == null) progress else "($progress+($phase))")
                    } else null
                } else null
                localLets(scope.statements.filterIsInstance<Let>(), symbols)
                scope.statements.filterIsInstance<Path>().singleOrNull()?.let {
                    guide = Guide(it.plane, expr(it.radius, symbols))
                }
                val rotations = scope.statements.filterIsInstance<Transform>().singleOrNull()?.rotations.orEmpty()
                    .map { (axis, radians) -> axis to expr(radians, symbols) }
                scopes += ScopeOperations(rotations, frame)
                scope.statements.filterIsInstance<Look>().singleOrNull()?.let(::look)
            }
            var position = basePosition()
            val hasFrame = scopes.any { it.frame != null }
            for ((axis, source) in draw.offsets) {
                val component = when (axis) {
                    "x" -> 0
                    "y" -> 1
                    "z" -> 2
                    else -> {
                        if (!hasFrame) bad("'local.$axis' requires 'along path'")
                        listOf("radial", "normal", "tangent").indexOf(axis)
                    }
                }
                val delta = expr(source, symbols)
                val vector = List(3) { if (it == component) "($delta)" else "0" }
                position = "($position)+vec3(" + vector.joinToString(",") + ")"
            }
            for ((rotations, frame) in scopes.asReversed()) {
                for ((axis, radians) in rotations) position = "($position).rotate$axis($radians)"
                if (frame != null) position = place(position, frame)
            }
            outputs["pos"] = position
            return Batch(count, if (draw.ribbon) draw.samples else 0, definitions, outputs, appearance)
        }

        private fun basePosition(): String = when (draw.kind) {
            "circle" -> {
                val r = expr(draw.arguments.single(), symbols)
                val theta = temp("2*PI*$u")
                planeVector(draw.plane, "($r)*cos($theta)", "($r)*sin($theta)", "0")
            }
            "curve" -> expr(draw.arguments.single(), symbols)
            else -> {
                if (scopes.none { it.frame != null }) bad("'draw line radial' requires 'along path'")
                val start = temp(expr(draw.arguments[0], symbols))
                val end = expr(draw.arguments[1], symbols)
                "vec3($start+(($end)-$start)*$u,0,0)"
            }
        }

        private fun place(position: String, frame: Frame): String {
            val p = temp(position)
            val theta = temp("2*PI*" + frame.u)
            val c = temp("cos($theta)")
            val s = temp("sin($theta)")
            val r = temp("(" + frame.guide.radius + ")+$p.x")
            return planeVector(frame.guide.plane, "$r*$c-$p.z*$s", "$r*$s+$p.z*$c", "$p.y")
        }

        private fun planeVector(plane: String, a: String, b: String, normal: String): String =
            when (plane) {
                "xy" -> "vec3($a,$b,$normal)"
                "yz" -> "vec3($normal,$a,$b)"
                else -> "vec3($a,$normal,$b)"
            }

        private fun temp(formula: String): String = ("__pd" + definitions.size).also { definitions[it] = formula }

        private fun localLets(lets: List<Let>, into: MutableMap<String, String>) {
            val names = mutableSetOf<String>()
            for ((name, value) in lets) {
                if (!names.add(name)) bad("duplicate let '$name'")
                into[name] = temp(expr(value, into))
            }
        }

        private fun look(look: Look) {
            val lookSymbols = symbols.toMutableMap()
            localLets(look.lets, lookSymbols)
            for ((field, value) in look.values) {
                when (field) {
                    "color" -> {
                        val v = temp(expr(value, lookSymbols))
                        outputs["color.r"] = "$v.x"
                        outputs["color.g"] = "$v.y"
                        outputs["color.b"] = "$v.z"
                    }
                    "alpha" -> outputs["color.a"] = expr(value, lookSymbols)
                    "scale" -> outputs["scale"] = expr(value, lookSymbols)
                    else -> {
                        if (field == "texture") appearance.remove("style")
                        if (field == "style") appearance.remove("texture")
                        appearance[field] = value
                    }
                }
            }
        }
    }

    // Skip member names and exponent suffixes, but resolve the longest visible qualified alias.
    private val reference = Regex("(?<![A-Za-z0-9_.])[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*")
    private fun expr(source: String, symbols: Map<String, String>): String =
        mixCalls(reference.replace(source) { match ->
            val token = match.value
            if (token.startsWith("__pd")) bad("reserved formula identifier '$token'")
            var root = token
            var replacement: String? = null
            while (root.isNotEmpty()) {
                replacement = symbols[root]
                if (replacement != null) break
                root = root.substringBeforeLast('.', "")
            }
            when {
                replacement != null -> replacement + token.substring(root.length)
                token == "rgb" -> "vec3"
                else -> token
            }
        })

    // Recipe formulas use the vector lerp method. The authoring form names its two endpoints.
    private val mixStart = Regex("(?<![A-Za-z0-9_.])mix\\s*\\(")
    private fun mixCalls(expression: String, depth: Int = 0): String {
        if (depth > 24) bad("mix expression is too deeply nested")
        val result = StringBuilder()
        var start = 0
        while (true) {
            val mix = mixStart.find(expression, start) ?: break
            result.append(expression, start, mix.range.first)
            val args = mutableListOf<String>()
            var pos = mix.range.last + 1
            var arg = pos
            var nested = 0
            while (pos < expression.length) {
                val char = expression[pos]
                if (nested == 0 && (char == ',' || char == ')')) {
                    args += expression.substring(arg, pos).trim()
                    arg = pos + 1
                    if (char == ')') break
                } else if (char == '(' || char == '[') nested++ else if (char == ')' || char == ']') nested--
                pos++
            }
            if (pos == expression.length || args.size != 3 || args.any(String::isEmpty)) bad("mix expects three arguments")
            val (a, b, t) = args.map { mixCalls(it, depth + 1) }
            result.append("($a).lerp($b,$t)")
            start = pos + 1
        }
        return result.append(expression, start, expression.length).toString()
    }

    private val identifierPattern = Regex("[A-Za-z_][A-Za-z0-9_]{0,47}")

    private fun bad(message: String): Nothing = throw IllegalArgumentException("compose: $message")
}

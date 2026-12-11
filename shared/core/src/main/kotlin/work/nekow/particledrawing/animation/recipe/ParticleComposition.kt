package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.CommandFormulaNames

import work.nekow.particledrawing.animation.recipe.ParticleBlockReader.Token
import work.nekow.particledrawing.animation.recipe.ParticleBlockReader.TokenSink
import work.nekow.particledrawing.api.AdaptiveCurveParameters
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3

/** Authoring layer for grouped draws. The runtime receives ordinary sampled particle recipes. */
object ParticleComposition {
    // Each draw is a burst that emits all its samples in one tick.
    const val MAX_SAMPLES = ParticleRecipe.MAX_RATE

    private val staticLookFields = ParticleBlockLook.staticFields + "additive"

    data class Batch(
        val count: Int,
        val strand: Int,
        val lets: Map<String, String>,
        val outputs: Map<String, String>,
        val look: Map<String, String>,
        val figure: ComposeFigure? = null,
        val samples: Int = count,
        val where: SamplePredicate? = null,
    ) {
        internal val resolvedLook: Map<String, String>
            get() = if (strand != 0 && "glow" !in look) look + ("glow" to "additive") else look

        /** Builds one burst recipe in sample order. An empty selection produces no recipe. */
        fun toRecipe(lifetime: Int, seeds: List<ParticleSeed>): ParticleRecipe? {
            // Validate appearance and formulas even when the selection emits nothing.
            val count = maxOf(1, seeds.size)
            val recipe = ParticleRecipe(
                seeds = seeds.ifEmpty { ParticleSampling.countSequence(1) }, strandSamples = strand,
                lifetime = lifetime, rate = count, maxAlive = count, birth = outputs, lets = lets, motion = outputs,
                visual = ParticleBlockLook.visual(resolvedLook),
            ).also { it.validate() }
            return recipe.takeUnless { seeds.isEmpty() }
        }

        /** Materialize only the selection, never the entire candidate grid. */
        fun resolveSeeds(resolvePointSet: (String) -> List<Vec3>): List<ParticleSeed> {
            val candidates = figure?.seeds(samples, count, resolvePointSet) ?: ParticleSampling.countSequence(count)
            val selection = where ?: return candidates
            val definitions = LinkedHashMap(lets)
            definitions[selection.ordinal] = RecipeExpressions.COMPOSE_ORDINAL
            val adaptive = figure?.isAdaptiveCurve == true
            if (adaptive) definitions.remove(RecipeExpressions.COMPOSE_PARAMETER)
            definitions[WHERE_POSITION] = selection.position
            val copyParameters = figure?.hasCopyParameters == true
            if (copyParameters) {
                definitions.replaceAll { _, expression -> RecipeExpressions.COMPOSE_COPY_METADATA[expression] ?: expression }
            }
            val matches = RecipeExpressions.ComposePredicate(definitions, selection.condition, WHERE_POSITION, copyParameters)
            // Uniform adaptive candidates are explicit seeds. The per-copy table can retain its selection mask.
            if (adaptive && !copyParameters) return candidates.filterIndexed { index, _ -> selected(matches, index, candidates) }
            val source = if (candidates is ProceduralSamples.Selection) candidates.source else candidates as ProceduralSamples
            val mask = ByteArray(ProceduralSamples.Selection.maskSize(count))
            var kept = 0
            for (i in 0 until count) {
                if (!selected(matches, i, source)) continue
                mask[i ushr 3] = (mask[i ushr 3].toInt() or (1 shl (i and 7))).toByte()
                kept++
            }
            if (kept == 0) return emptyList()
            if (kept == count) return candidates
            return ProceduralSamples.Selection.fromMask(source, count, kept, mask)
        }

        private fun selected(matches: RecipeExpressions.ComposePredicate, index: Int, source: List<ParticleSeed>): Boolean = try {
            matches.test(index, source)
        } catch (error: RuntimeException) {
            if (error is IllegalArgumentException) throw error
            throw IllegalArgumentException("compose where: candidate $index: ${error.message}", error)
        }
    }

    data class SamplePredicate(val condition: String, val position: String, val ordinal: String)

    data class Plan(val lifetime: Int, val dryRun: Boolean, val batches: List<Batch>)

    fun parse(text: String): Plan = parse(text, null)

    internal fun parse(text: String, tokens: TokenSink?): Plan = Parser(text, tokens).parse()

    internal fun completion(text: String): Pair<Int, List<String>>? {
        var result: Pair<Int, List<String>>? = null
        try {
            Parser(text, null) { from, candidates ->
                val prefix = text.substring(from)
                val previous = text.getOrNull(from - 1)
                if (previous != null && (previous.isWhitespace() || previous in "{;") &&
                    prefix.all { it.isLetterOrDigit() || it == '_' }) {
                    val options = candidates.filter { it.startsWith(prefix, ignoreCase = true) && it != prefix }
                    if (options.isNotEmpty()) result = from to options
                }
            }.parse()
        } catch (_: IllegalArgumentException) {
            // The cursor can be at a missing or partially typed keyword.
        }
        return result
    }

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
        val offsets: List<Pair<String, String>>, val samples: Int, val ribbon: Boolean, val body: List<Statement>,
        val figure: ComposeFigure?, val where: String?, val maxGap: Double?,
    ) : Statement
    private data class Life(val ticks: Int) : Statement
    private data object Burst : Statement

    private class Parser(
        private val input: String, tokens: TokenSink?, private val suggest: ((Int, Collection<String>) -> Unit)? = null,
    ) :
        ParticleBlockReader(input, "compose", tokens) {
        fun parse(): Plan {
            val body = block(0)
            val dryRun = take("dryrun")
            if (!endOfInput()) fail("expected end of command")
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
                        val count = integer(1, MAX_SAMPLES)
                        expect("as")
                        val name = identifier(alias = true)
                        val phase = if (kind == "along" && take("phase")) parenthesized() else null
                        Repeat(count, name, block(depth + 1), kind == "along", phase)
                    }
                    "path" -> {
                        expect("circle")
                        val plane = plane()
                        expect("radius")
                        Path(plane, scalar())
                    }
                    "draw" -> draw(depth)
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

        private fun draw(depth: Int): Draw {
            suggest?.invoke(nextOffset(), drawKinds)
            val kind = word()
            if (kind !in drawKinds) fail("unknown shape '$kind'")
            var plane = "xz"
            var figure: ComposeFigure? = null
            val arguments = when (kind) {
                "circle" -> {
                    plane = plane()
                    expect("radius")
                    listOf(scalar())
                }
                "curve", "expr" -> listOf(drawFormula(curveTerminators, suggest != null))
                "path" -> when {
                    take("at") -> listOf(parenthesized())
                    take("from") -> {
                        val start = parenthesized()
                        expect("to")
                        listOf(start, parenthesized())
                    }
                    else -> fail("expected 'at' or 'from' after 'draw path'")
                }
                "line" -> if (take("radial")) {
                    expect("from")
                    val from = scalar()
                    expect("to")
                    listOf(from, scalar())
                } else {
                    figure = ComposeFigure.parse(kind, this)
                    emptyList()
                }
                else -> {
                    figure = ComposeFigure.parse(kind, this)
                    emptyList()
                }
            }
            val offsets = buildList {
                while (true) {
                    suggest?.invoke(nextOffset(), curveTerminators)
                    if (!take("offset")) break
                    val axis = word(Token.VALUE).removePrefix("local.")
                    if (axis !in setOf("x", "y", "z", "radial", "normal", "tangent")) fail("unknown local axis '$axis'")
                    add(axis to scalar())
                }
            }
            if (figure != null && peek() == "count") failLocalized("error.compose.count", nextOffset())
            val where = if (take("where")) parenthesized() else null
            if (where != null) suggest?.invoke(nextOffset(), listOf("render"))
            expect("render")
            val ribbon = when (val mode = word(Token.VALUE)) {
                "ribbon" -> true
                "points" -> false
                else -> fail("unknown render mode '$mode'")
            }
            if (ribbon && (kind == "grid" || where != null)) fail("grid and 'where' require 'render points'")
            val choices = if (kind == "curve" || kind == "expr") listOf("samples", "max_gap") else listOf("samples")
            var maxGap: Double? = null
            val samples = figure?.gridSize?.also {
                if (peek() in listOf("samples", "max_gap")) fail("'draw grid' determines samples from its bounds and step")
            } ?: run {
                suggest?.invoke(nextOffset(), choices)
                if ("max_gap" in choices && take("max_gap")) {
                    val gapAt = nextOffset()
                    val gap = word(Token.NUMBER)
                    maxGap = gap.takeIf(decimal::matches)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
                        ?: failLocalized("error.recipe.curve_gap", gapAt)
                    0
                } else {
                    expect("samples")
                    integer(if (ribbon) 2 else 1, MAX_SAMPLES)
                }
            }
            if (take("seam")) {
                if (kind != "circle") fail("'seam' is only available for circles")
                expect("duplicate")
            }
            val body = if (peek() == "{") block(depth + 1) else emptyList()
            if (body.any { it !is Let && it !is Look && it !is Transform }) {
                fail("draw body accepts only 'let', 'look' and 'transform'")
            }
            if (kind == "path" && arguments.size == 1 && (ribbon || samples != 1)) {
                fail("'draw path at' requires 'render points samples 1'")
            }
            return Draw(kind, plane, arguments, offsets, samples, ribbon, body, figure, where, maxGap)
        }

        private fun plane(): String {
            if (!take("plane")) return "xz"
            val plane = word(Token.VALUE)
            if (plane !in setOf("xy", "xz", "yz")) fail("unknown plane '$plane'")
            return plane
        }

        private fun transform(): Transform {
            val rotations = mutableListOf<Pair<Char, String>>()
            do {
                val name = word(Token.FUNCTION)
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
                suggest?.invoke(nextOffset(), (staticLookFields + ParticleBlockLook.dynamicFields + "let") - values.keys)
                val key = word()
                if (key == "let") {
                    lets += declaration()
                    continue
                }
                if (key in values) fail("duplicate look field '$key'")
                values[key] = when (key) {
                    in ParticleBlockLook.dynamicFields -> {
                        expect("=")
                        expression()
                    }
                    in staticLookFields -> ParticleBlockLook.read(this, key)
                    else -> fail("unknown look field '$key'")
                }
            }
            if ("style" in values && "texture" in values) fail("'style' and 'texture' cannot both appear in one look")
            return Look(lets, values)
        }

        private fun scalar(): String = if (peek() == "(") parenthesized() else number()

        private fun number(): String = word(Token.NUMBER).also {
            if (it.toDoubleOrNull()?.isFinite() != true) fail("expected number or parenthesized expression")
        }

        private fun integer(min: Int, max: Int): Int =
            word(Token.NUMBER).toIntOrNull()?.takeIf { it in min..max } ?: fail("expected integer in $min..$max")

        private fun identifier(alias: Boolean = false): String = word(Token.VARIABLE).also {
            if (!identifierPattern.matches(it) || it in CommandFormulaNames.fixedConstants || it.startsWith("__pd") ||
                alias && it in setOf("sample", "time", "path")) {
                fail("invalid composition identifier '$it'")
            }
        }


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
                        val adaptive = statement.maxGap?.let { gap -> adaptiveParameters(statement, scopes, copies, gap) }
                        val draw = if (adaptive is AdaptiveParameters.Shared) statement.copy(samples = adaptive.values.size) else statement
                        val count = if (adaptive is AdaptiveParameters.PerCopy) adaptive.values.sumOf { it.size }
                            else product(copies, draw.samples)
                        total += count
                        if (total > MAX_SAMPLES) bad("total samples exceed $MAX_SAMPLES")
                        batches += Lowering(draw).lower(scopes, count, copies, adaptive)
                    }
                    is Repeat -> visit(scopes + Scope(statement, statement.body), product(copies, statement.count))
                    else -> Unit
                }
            }
        }

        private fun adaptiveParameters(draw: Draw, scopes: List<Scope>, copies: Int, gap: Double): AdaptiveParameters {
            val parameter = RecipeExpressions.COMPOSE_PARAMETER
            val symbols = linkedMapOf("sample.u" to parameter, "time.deltaTicks" to "1")
            val definitions = linkedMapOf<String, String>()
            val counts = linkedMapOf<String, Int>()
            fun bind(formula: String): String = "__pdProbe${definitions.size}".also { definitions[it] = formula }
            fun bindLets(lets: List<Let>) {
                for ((name, value) in lets) symbols[name] = bind(expr(value, symbols))
            }
            var stride = copies
            for (scope in scopes) {
                scope.repeat?.let { copy ->
                    stride /= copy.count
                    val count = "__pdProbeCount${counts.size}".also { counts[it] = copy.count }
                    copy.bindSymbols(symbols, RecipeExpressions.COMPOSE_COPY, stride, ::bind, count)
                }
                bindLets(scope.statements.filterIsInstance<Let>())
            }
            bindLets(draw.body.filterIsInstance<Let>())
            val probe = RecipeExpressions.ComposeCurveProbe(definitions, expr(draw.arguments.single(), symbols), counts)
            val remaining = MAX_SAMPLES - total
            if (probe.copyDependent && !draw.ribbon) {
                if (remaining / copies < 2) bad("total samples exceed $MAX_SAMPLES")
                var budget = remaining
                return AdaptiveParameters.PerCopy(List(copies) { copy ->
                    val limit = budget - 2 * (copies - copy - 1)
                    probe.selectCopy(copy)
                    uniformParameters(probe, limit, gap, composeBudget = true).toDoubleArray().also { budget -= it.size }
                })
            }

            val limit = minOf(ParticleRecipe.MAX_SEEDS, remaining) / copies
            if (limit < 2) throw LocalizedArgumentException(translation("error.compose.max_gap_minimum"))
            if (!probe.readsCopy) return AdaptiveParameters.Shared(uniformParameters(probe, limit, gap))

            val parameters = AdaptiveCurveParameters.initial(limit)
            val caches = Array(copies) { HashMap<Double, Vec3>() }
            val limited = AdaptiveCurveParameters.refineByLength(parameters, limit, gap) { lo, hi ->
                var longest = 0.0
                for (copy in 0 until copies) {
                    probe.selectCopy(copy)
                    val cache = caches[copy]
                    longest = maxOf(longest, AdaptiveCurveParameters.estimateLength(lo, hi) { u ->
                        cache.getOrPut(u) { probe.point(u) }
                    })
                }
                longest
            }
            return AdaptiveParameters.Shared(finishParameters(parameters, limited, limit))
        }

        private fun uniformParameters(
            probe: RecipeExpressions.ComposeCurveProbe, limit: Int, gap: Double, composeBudget: Boolean = false,
        ): List<Double> {
            val cache = HashMap<Double, Vec3>()
            val parameters = AdaptiveCurveParameters.initial(limit)
            val limited = AdaptiveCurveParameters.refine(parameters, limit, gap) { u -> cache.getOrPut(u) { probe.point(u) } }
            if (limited && composeBudget) bad("total samples exceed $MAX_SAMPLES")
            return finishParameters(parameters, limited, limit)
        }

        private fun finishParameters(parameters: MutableList<Double>, limited: Boolean, limit: Int): List<Double> {
            if (limited) throw LocalizedArgumentException(translation("error.compose.max_gap_limit", limit))
            parameters.sort()
            return parameters
        }

        private fun product(a: Int, b: Int): Int {
            if (a > MAX_SAMPLES / b) bad("total samples exceed $MAX_SAMPLES")
            return a * b
        }
    }

    private sealed interface AdaptiveParameters {
        data class Shared(val values: List<Double>) : AdaptiveParameters
        data class PerCopy(val values: List<DoubleArray>) : AdaptiveParameters
    }

    private fun Repeat.bindSymbols(
        symbols: MutableMap<String, String>, copyOrdinal: String, stride: Int, bind: (String) -> String,
        countExpression: String = count.toString(),
    ): String {
        val index = bind("mod(floor($copyOrdinal/$stride),$count)")
        val progress = bind("$index/" + if (along) count else maxOf(1, count - 1))
        symbols["$name.index"] = index
        symbols["$name.u"] = progress
        symbols["$name.count"] = countExpression
        return progress
    }

    private class Lowering(private val draw: Draw) {
        private val definitions = linkedMapOf<String, String>()
        private val outputs = linkedMapOf<String, String>()
        private val appearance = linkedMapOf<String, String>()
        private val scopes = mutableListOf<ScopeOperations>()
        private val symbols = linkedMapOf("time.ms" to "t", "time.s" to "(t/1000)")
        private lateinit var u: String

        fun lower(path: List<Scope>, count: Int, copies: Int, parameters: AdaptiveParameters?): Batch {
            val perCopy = parameters is AdaptiveParameters.PerCopy
            // A filtered draw schedules a compact list but its u metadata still encodes
            // the original draw-wide ordinal. Keep the runtime on the same numeric path.
            val ordinal = when {
                perCopy -> temp("sample.face")
                draw.where == null -> "i"
                parameters != null -> temp("sample.index")
                else -> temp("round(u*${maxOf(1, count - 1)})")
            }
            val sample = if (perCopy) temp("sample.index") else temp("mod($ordinal,${draw.samples})")
            if (perCopy) symbols["i"] = ordinal
            u = if (parameters == null) temp("$sample/" + maxOf(1, draw.samples - 1)) else {
                symbols["time.deltaTicks"] = "1"
                RecipeExpressions.COMPOSE_PARAMETER.also { definitions[it] = "u" }
            }
            symbols["sample.index"] = sample
            symbols["sample.ordinal"] = sample
            symbols["sample.u"] = u
            symbols["sample.count"] = if (perCopy) temp("sample.area") else draw.samples.toString()
            val copyOrdinal = if (perCopy) temp("sample.member") else ordinal
            var stride = if (perCopy) copies else count
            var guide: Guide? = null
            val looks = mutableListOf<Pair<Look, Map<String, String>>>()
            for (scope in path) {
                val copy = scope.repeat
                val frame = if (copy != null) {
                    stride /= copy.count
                    val progress = copy.bindSymbols(symbols, copyOrdinal, stride, ::temp)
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
                scope.statements.filterIsInstance<Look>().singleOrNull()?.let { looks += it to symbols.toMap() }
            }
            val pathFrame = if (draw.kind == "path") {
                val nearest = guide ?: bad("'draw path' requires an ancestor path declaration")
                val start = temp(expr(draw.arguments[0], symbols))
                val turns = if (draw.arguments.size == 1) start else {
                    val end = expr(draw.arguments[1], symbols)
                    temp("$start+(($end)-$start)*$u")
                }
                symbols["path.u"] = turns
                Frame(nearest, turns)
            } else null
            for ((look, original) in looks) {
                val visible = if (pathFrame == null) original else original + ("path.u" to pathFrame.u)
                look(look, visible)
            }
            localLets(draw.body.filterIsInstance<Let>(), symbols)
            draw.body.filterIsInstance<Look>().singleOrNull()?.let { look(it, symbols) }
            val bodyRotations = draw.body.filterIsInstance<Transform>().singleOrNull()?.rotations.orEmpty()
            // A transform declared inside an individual path draw applies in its local path frame.
            val localPath = pathFrame?.takeIf { bodyRotations.isNotEmpty() }
            var position = when {
                localPath != null -> "vec3(0,0,0)"
                pathFrame != null -> place("vec3(0,0,0)", pathFrame)
                else -> basePosition()
            }
            val where = draw.where?.let {
                // A draw path has authored geometry on its guide even if a body rotation is
                // applied in the path frame. The filter sees it before this rotation.
                val candidate = when {
                    draw.figure != null -> "vec3(" + RecipeExpressions.COMPOSE_SEED.joinToString(",") + ")"
                    localPath != null -> place(position, localPath)
                    else -> position
                }
                SamplePredicate(expr(it, symbols + ("sample.pos" to WHERE_POSITION)), candidate, ordinal)
            }
            val shapeFrame = pathFrame?.takeUnless { it == localPath }
                ?: if (draw.kind == "circle") Frame(Guide(draw.plane, "0"), u) else null
            val attached = localPath != null || scopes.any { it.frame != null }
            for ((axis, source) in draw.offsets) {
                val delta = expr(source, symbols)
                val offset = if (axis.length == 1) vector("xyz".indexOf(axis), delta) else {
                    val basis = vector(listOf("radial", "normal", "tangent").indexOf(axis), delta)
                    if (shapeFrame != null) place(basis, shapeFrame.copy(guide = shapeFrame.guide.copy(radius = "0")))
                    else if (attached) basis
                    else bad("'local.$axis' requires a circle, 'along path' or 'draw path'")
                }
                position = temp("($position)+($offset)")
            }
            for ((axis, radians) in bodyRotations) {
                position = temp("($position).rotate$axis(${expr(radians, symbols)})")
            }
            if (localPath != null) position = place(position, localPath)
            for ((rotations, frame) in scopes.asReversed()) {
                for ((axis, radians) in rotations) position = temp("($position).rotate$axis($radians)")
                if (frame != null) position = place(position, frame)
            }
            outputs["pos"] = position
            outputs["color.a"]?.let { outputs["color.a"] = "clamp(${temp(it)},0,1)" }
            val figure = when (parameters) {
                is AdaptiveParameters.Shared -> ComposeFigure.adaptiveCurve(draw.kind, parameters.values)
                is AdaptiveParameters.PerCopy -> ComposeFigure.adaptiveCopies(draw.kind, parameters.values)
                null -> draw.figure
            }
            return Batch(count, if (draw.ribbon) draw.samples else 0, definitions, outputs, appearance, figure, draw.samples, where)
        }

        private fun basePosition(): String = when {
            draw.figure != null -> "vec3(seed.pos.x,seed.pos.y,seed.pos.z)"
            draw.kind == "circle" -> {
                val r = expr(draw.arguments.single(), symbols)
                val theta = temp("2*PI*$u")
                planeVector(draw.plane, "($r)*cos($theta)", "($r)*sin($theta)", "0")
            }
            draw.kind == "curve" || draw.kind == "expr" -> expr(draw.arguments.single(), symbols)
            else -> {
                if (scopes.none { it.frame != null }) bad("'draw line radial' requires 'along path'")
                val start = temp(expr(draw.arguments[0], symbols))
                val end = expr(draw.arguments[1], symbols)
                "vec3($start+(($end)-$start)*$u,0,0)"
            }
        }

        private fun vector(axis: Int, component: String): String =
            "vec3(" + List(3) { if (it == axis) "($component)" else "0" }.joinToString(",") + ")"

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

        private fun look(look: Look, visible: Map<String, String>) {
            val lookSymbols = visible.toMutableMap()
            localLets(look.lets, lookSymbols)
            if ("glow" in look.values) appearance.remove("additive")
            for ((field, value) in look.values) {
                when (field) {
                    "color" -> {
                        val v = temp(expr(value, lookSymbols))
                        outputs["color.r"] = "clamp($v.x,0,1)"
                        outputs["color.g"] = "clamp($v.y,0,1)"
                        outputs["color.b"] = "clamp($v.z,0,1)"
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
    internal fun expressionAliases(source: String, symbols: Map<String, String>): String =
        reference.replace(source) { match ->
            val token = match.value
            if (token.startsWith("__pd")) bad("reserved formula identifier '$token'")
            var after = match.range.last + 1
            while (after < source.length && source[after].isWhitespace()) after++
            val call = source.getOrNull(after) == '('
            if (call && (token.removePrefix("math.") in RecipeExpressions.FUNCTIONS || token == "rand01")) return@replace token
            if (token !in symbols && '.' in token &&
                (CommandFormulaNames.isQualified(token) || token in RecipeExpressions.INPUTS)) return@replace token
            var root = token
            var replacement: String? = null
            while (root.isNotEmpty()) {
                replacement = symbols[root]
                if (replacement != null) break
                root = root.substringBeforeLast('.', "")
            }
            when {
                replacement != null -> replacement + token.substring(root.length)
                else -> token
            }
        }

    private fun expr(source: String, symbols: Map<String, String>): String = expressionAliases(source, symbols)

    private val decimal = Regex("""[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[Ee][+-]?[0-9]+)?""")
    private val identifierPattern = Regex("[A-Za-z_][A-Za-z0-9_]{0,47}")
    private val drawKinds = ComposeFigure.shapes + "grid"
    private val curveTerminators = setOf("offset", "where", "render")
    private const val WHERE_POSITION = "__pdPoint"

    private fun bad(message: String): Nothing = throw IllegalArgumentException("compose: $message")
}

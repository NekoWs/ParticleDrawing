package work.nekow.particledrawing.command.v2

import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.arguments.coordinates.Coordinates
import net.minecraft.commands.arguments.coordinates.LocalCoordinates
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.command.CommandPlatform
import work.nekow.particledrawing.animation.recipe.ComposeFigure
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.CurveKey
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleManager
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.api.ParticleCurve
import work.nekow.particledrawing.api.ParticleLifeCurve
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.PointSets
import work.nekow.particledrawing.command.CommandParticleGroups
import work.nekow.particledrawing.command.ParticleCommandOptionParser
import work.nekow.particledrawing.command.help.HelpChat
import work.nekow.particledrawing.command.help.HelpClick
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.AnimationProgramCodecs
import work.nekow.particledrawing.core.server.AnimationScheduler
import work.nekow.particledrawing.core.server.ServerParticleEngine
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.reply
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.platform.PlatformCompat
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID

internal object DrawCommands {
    private data class Figure(
        val shape: String, val start: Coordinates?, val end: Coordinates?, val numbers: Map<String, Double>,
        val text: String?, val expression: String?, val look: Map<String, String>, val options: Map<String, String>,
        val life: Int, val stagger: Int, val velocity: Vec3?, val force: Vec3?, val forceTicks: Int,
        val edgeGap: Int?, val entrance: ParticleLifeCurve?, val pointSet: String?, val textFacing: String,
    )

    private data class Particle(val placement: Draw.Placement, val velocity: Vec3?, val force: Vec3?, val forceTicks: Int)

    /** 省略坐标时沿水平朝向绘图，使用命令源的 feet / eyes 锚点。 */
    private class HorizontalOffset(private val local: LocalCoordinates) : Coordinates by local {
        override fun getPosition(source: CommandSourceStack): Vec3 =
            local.getPosition(source.withRotation(Vec2(0f, source.rotation.y)))
    }

    private val lowCenter = HorizontalOffset(CommandPlatform.localCoordinates(0.0, 0.3, 4.0))
    private val raisedCenter = HorizontalOffset(CommandPlatform.localCoordinates(0.0, 1.6, 4.0))
    private val lineStart = HorizontalOffset(CommandPlatform.localCoordinates(1.5, 1.0, 4.0))
    private val lineEnd = HorizontalOffset(CommandPlatform.localCoordinates(-1.5, 1.0, 4.0))

    private val shapes = ComposeFigure.shapes
    private val planes = listOf("xy", "xz", "yz")
    private val planeFigures = setOf("circle", "disc", "triangle", "hexagram", "rect", "sin", "path")
    private val curveVariables = setOf("i", "n", "u", "sample")
    private val curveTerminators = setOf("look", "life", "stagger", "enter", "also", "then", "dryrun")
    private val beamLook = setOf("color", "gradient", CommandLook.COLOR_EXPRESSION, "texture", "additive", "glow", "through_blocks",
        "alpha_curve", "red_curve", "green_curve", "blue_curve", "size_curve", "light_curve") + ParticleCommandOptionParser.sceneMaterialKeys
    private const val MAX_DRAW_MEMBERS = 1_000_000
    private const val MAX_PROGRAM_MEMBERS = AnimationProgramCodecs.MAX_PROGRAM_MEMBERS

    fun parse(input: CommandInput, source: CommandSourceStack, quick: Boolean = false): () -> Int {
        val shape = input.choice(shapes)
        val dimension = ParticleUtils.dimensionUUID(source.level)
        val name = if (input.take("as")) input.name(CommandParticleGroups.names(dimension)) else null
        val anchor = if (input.take("group_pivot")) input.coordinates() else null
        val figures = figures(input, shape, quick)
        val program = ProgramCommands.chain(input)
        val dryrun = input.end()
        return {
            val pivot = anchor?.getPosition(source) ?: figures.first().start?.getPosition(source) ?: source.position
            val memberLimit = if (program.isEmpty()) MAX_DRAW_MEMBERS else MAX_PROGRAM_MEMBERS
            val particles = prepare(figures, source, pivot, memberLimit)
            val maxDelay = particles.maxOf { it.placement.delay }
            val readyDelay = if (maxDelay == 0) 0 else maxDelay + 1
            val steps = ProgramCommands.prepareMorphs(
                ProgramCommands.expand(program, source, dimension, particles.size), particles.size, source,
            )
            val state = ProgramCommands.validate(steps)
            if (steps.isNotEmpty()) {
                requireLocalized(particles.all { particle ->
                    val life = particle.placement.lifetime
                    life == -1 || life > readyDelay - particle.placement.delay
                }) { translation("error.command.v2.draw_life") }
            }
            val manager = ParticleManager.of(source.level)
            val replacing = name?.let { CommandParticleGroups.get(dimension, it)?.group?.id }
            checkCapacity(manager, particles.size, replacing)
            val feedbackName = if (!dryrun) {
                val group = manager.createGroup(pivot)
                val entry = CommandParticleGroups.install(dimension, name, group)
                spawn(entry, particles)
                record(entry, readyDelay)
                if (steps.isNotEmpty()) ProgramCommands.apply(dimension, entry, steps, state, false)
                entry.name
            } else name
            feedback(source, feedbackName, "draw", particles.size, dryrun)
        }
    }

    private fun figures(input: CommandInput, shape: String, quick: Boolean = false): List<Figure> = buildList {
        add(figure(input, shape, quick))
        while (input.take("also")) {
            add(figure(input, input.choice(shapes), quick))
        }
    }

    private fun figure(input: CommandInput, shape: String, quick: Boolean): Figure {
        val segment = shape in setOf("line", "beam")
        // 点集图元先读名字，`at` 决定这套相对坐标落在哪里。
        val pointSet = if (shape == "pointset") {
            val dimension = input.suggestionSource?.let { ParticleUtils.dimensionUUID(it.level) }
            input.name(dimension?.let { PointSets.names(it) }.orEmpty())
        } else null
        fun geometryField(key: String): Boolean {
            if (quick) return input.take(key)
            input.expect(key)
            return true
        }
        val hasStart = geometryField(if (segment) "from" else "at")
        val start = if (hasStart && !(shape == "field" && input.take("anchor"))) input.coordinates() else null
        val end = if (segment) {
            if (geometryField("to")) input.coordinates() else lineEnd
        } else null
        val numbers = linkedMapOf<String, Double>()
        var text: String? = null
        var textFacing = "south"
        var formula: String? = null
        fun number(field: String, default: Double, nonnegative: Boolean = true) {
            val value = if (geometryField(field)) input.number(field) else default
            if (nonnegative && value < 0.0) input.invalid("nonnegative $field", value.toString())
            numbers[field] = value
        }
        fun integer(field: String, default: Int, min: Int = 1) {
            val max = if (field == "count") MAX_DRAW_MEMBERS else MAX_PROGRAM_MEMBERS
            val value = if (geometryField(field)) input.integer(field, min, max) else default
            numbers[field] = value.toDouble()
        }
        when (shape) {
            "line" -> integer("count", 24)
            "field" -> integer("count", 1)
            "helix" -> {
                number("radius", 1.0)
                number("height", 2.0)
                number("turns", 2.0, nonnegative = false)
                integer("count", 64)
            }
            "circle", "sphere" -> {
                number("radius", 1.5)
                integer("count", if (shape == "circle") 48 else 128)
            }
            "disc" -> {
                number("radius", 1.5)
                integer("perimeter", 48)
                integer("layers", 6)
            }
            "triangle", "hexagram" -> {
                number("radius", 1.5)
                integer("segments", 12)
            }
            "rect", "cuboid" -> {
                if (shape == "cuboid" && input.take("size")) {
                    val size = input.number("size")
                    if (size <= 0.0) input.invalid("positive size", size.toString())
                    numbers["width"] = size
                    numbers["height"] = size
                    numbers["depth"] = size
                } else {
                    number("width", 2.0)
                    number("height", 2.0)
                    if (shape == "cuboid") number("depth", 2.0)
                }
                integer("density", if (shape == "rect") 10 else 5, min = 2)
                if (numbers.values.take(if (shape == "cuboid") 3 else 2).all { it == 0.0 }) input.invalid("nonzero size")
            }
            "text" -> {
                if (quick) {
                    input.suggest(listOf("\"HI\""))
                    if (!input.take("text") && input.peek().isNotEmpty()) input.invalid("text \"HI\"")
                } else {
                    input.expect("text")
                }
                text = input.value("text")
                if (input.take("size")) numbers["height"] = input.number("size")
                if (input.take("count")) numbers["count"] = input.integer("count", 1, ParticleRecipe.MAX_SEEDS).toDouble()
                textFacing = if (input.take("facing")) input.choice(listOf("source", "north", "south", "east", "west"))
                    else if (quick) "source" else "south"
            }
            "sin" -> {
                number("width", 3.0)
                number("height", 0.75)
                number("cycles", 1.0, nonnegative = false)
                integer("count", 48)
            }
            "expr" -> {
                integer("count", 48)
                formula = input.formula("position", variables = setOf("i", "n", "u"))
                if (input.suggesting) vectorExpression(formula)
            }
            "curve" -> {
                integer("count", 48)
                formula = input.drawFormula("position", curveVariables, curveTerminators)
                if (input.suggesting) vectorExpression(formula, curve = true)
            }
            "path" -> {
                number("radius", 1.5)
                number("from", 0.0, nonnegative = false)
                number("to", 1.0, nonnegative = false)
                integer("count", 48)
            }
        }
        val options = linkedMapOf<String, String>()
        if (shape in planeFigures && input.take("axis")) options["axis"] = input.choice(planes)
        else if (shape == "sin") options["axis"] = "xy"
        if (shape == "beam" && input.take("thickness")) options["thickness"] = input.number("thickness").toString()
        if (shape in setOf("line", "beam", "helix")) {
            val taper = if (input.take("taper")) input.flag() else shape == "beam"
            options["taper"] = taper.toString()
        }
        val edgeGap = if (shape == "cuboid" && input.take("edges")) {
            if (listOf("width", "height", "depth").any { numbers.getValue(it) <= 0.0 }) {
                input.invalid("positive width, height and depth for edges")
            }
            if (input.take("edge_gap")) input.integer("edge_gap", 0) else 0
        } else null
        if (edgeGap == null && shape in setOf("rect", "cuboid") && input.take("hollow")) {
            options["hollow"] = input.flag().toString()
        }
        val velocity = if (shape == "field" && input.take("velocity")) input.vector("velocity") else null
        val force = if (shape == "field" && input.take("force")) input.vector("force") else null
        val forceTicks = if (force != null && input.take("force_ticks")) input.integer("force_ticks", -1) else -1
        val look = if (input.take("look")) CommandLook.parse(input, if (shape == "beam") beamLook else CommandLook.fields) else emptyMap()
        val life = if (input.take("life")) input.integer("life", -1) else if (quick) 100 else -1
        val stagger = if (input.take("stagger")) input.integer("stagger", 0, Int.MAX_VALUE - 1) else 0
        if (stagger != 0 && shape in setOf("field", "dot")) input.invalid("stagger 0 for $shape", stagger.toString())
        val entrance = if (input.take("enter")) entrance(input) else null
        val appearance = if (quick && "glow" !in look) look + ("glow" to "true") else look
        if (input.suggesting) CommandLook.options(appearance, options)
        val origin = when {
            hasStart -> start
            segment -> lineStart
            options["axis"] in setOf("xy", "yz") -> raisedCenter
            shape in setOf("sphere", "cuboid", "helix", "text") -> raisedCenter
            else -> lowCenter
        }
        return Figure(shape, origin, end, numbers, text, formula, appearance, options, life, stagger, velocity, force, forceTicks,
            edgeGap, entrance, pointSet, textFacing)
    }

    private fun entrance(input: CommandInput): ParticleLifeCurve {
        val style = input.choice(listOf("fade", "grow", "fade_grow"))
        val ticks = input.integer("enter ticks", 1)
        val easing = if (input.take("ease")) ParticleCommandOptionParser.easing(input.value("easing", ParticleCommandOptionParser.easingNames))
            else EasingType.EASE_OUT_QUAD
        val start = CurveKey.at(0, 0)
        val end = CurveKey.at(ticks, 1, easing)
        return ParticleLifeCurve(buildList {
            if (style != "grow") add(ParticleCurve.alpha(start, end))
            if (style != "fade") add(ParticleCurve.scale(start, end))
        })
    }

    private fun prepare(
        figures: List<Figure>, source: CommandSourceStack, pivot: Vec3, memberLimit: Int,
    ): List<Particle> {
        val manager = ParticleManager.of(source.level)
        val result = ArrayList<Particle>()
        val scratch = ParticleGroup(UUID(0, 0), pivot, manager)
        for (figure in figures) {
            val start = figure.start?.getPosition(source) ?: pivot
            val end = figure.end?.getPosition(source)
            val parsed = CommandLook.options(figure.look, figure.options)
            val options = figure.entrance?.let { parsed.copy(lifeCurve = (parsed.lifeCurve ?: ParticleLifeCurve.EMPTY).plus(it)) }
                ?: parsed
            val remaining = memberLimit - result.size
            requireLocalized((figure.numbers["count"] ?: 0.0) <= remaining) {
                translation("error.group.capacity_unnamed", memberLimit)
            }
            val raw = ArrayList<Draw.Placement>()
            scratch.drawCollector = {
                requireLocalized(raw.size < remaining) {
                    translation("error.group.capacity_unnamed", memberLimit)
                }
                raw.add(it)
            }
            val edges = figure.edgeGap?.let {
                val n = figure.numbers
                Draw.cuboidEdgePoints(start, n.getValue("width"), n.getValue("height"), n.getValue("depth"),
                    n.getValue("density").toInt())
            }
            val custom = when (figure.shape) {
                "expr", "curve" -> expressionPoints(figure, start)
                "path" -> pathPoints(figure, start)
                "text" -> Draw.textPoints(figure.text.orEmpty(), start,
                    FigureDrawing.textRight(figure.textFacing, start, source.position, source.rotation.y),
                    figure.numbers["count"]?.toInt() ?: 1024, figure.numbers["height"] ?: 2.0)
                "field" -> List(figure.numbers.getValue("count").toInt()) { start }
                "pointset" -> pointSetPoints(figure, start, source.level)
                else -> edges?.flatten()
            }
            if (custom != null) {
                Draw.points(manager, start, custom, options.color, options.scale, group = scratch,
                    visual = options.visual, lifeCurve = options.lifeCurve, lifetime = figure.life)
            } else {
                FigureDrawing.render(FigureDrawing.Plan(figure.shape, options, figure.life,
                    start, end, figure.numbers), manager, scratch)
            }
            requireLocalized(raw.isNotEmpty()) { translation("error.text.points") }
            val color = figure.look[CommandLook.COLOR_EXPRESSION]?.let { vectorExpression(it) }
            var edgeIndex = 0
            var edgeEnd = edges?.firstOrNull()?.size ?: 0
            for ((i, point) in raw.withIndex()) {
                if (edges != null && i == edgeEnd) {
                    edgeIndex++
                    edgeEnd += edges[edgeIndex].size
                }
                val edgeDelay = (figure.edgeGap ?: 0).toLong() * edgeIndex
                val delay = i.toLong() * figure.stagger + edgeDelay
                requireLocalized(delay < Int.MAX_VALUE && point.position.hasFiniteCoordinates() && point.scale.isFinite()) {
                    translation("error.command.v2.draw_range")
                }
                val resolved = color?.invoke(i, raw.size, progress(i, raw.size))?.let {
                    requireLocalized(listOf(it.x, it.y, it.z).all { channel -> channel in 0.0..1.0 }) {
                        translation("error.command.v2.color_range")
                    }
                    Color.of(it.x.toFloat(), it.y.toFloat(), it.z.toFloat(), point.color.a)
                } ?: point.color
                result += Particle(point.copy(color = resolved, delay = delay.toInt()), figure.velocity, figure.force, figure.forceTicks)
            }
        }
        return result
    }

    /** 命名点集图元：相对坐标整体平移到 `at`。 */
    private fun pointSetPoints(figure: Figure, origin: Vec3, level: net.minecraft.server.level.ServerLevel): List<Vec3> {
        val name = requireNotNullLocalized(figure.pointSet) { translation("error.pointset.not_found", "pointset") }
        val entry = PointSets.get(level, name)
        return entry.points.points.map { origin.add(it.x, it.y, it.z) }
    }

    private fun expressionPoints(figure: Figure, origin: Vec3): List<Vec3> {
        val count = figure.numbers.getValue("count").toInt()
        val vector = vectorExpression(checkNotNull(figure.expression), curve = figure.shape == "curve")
        return List(count) { index ->
            val point = vector(index, count, progress(index, count))
            origin.add(point.x, point.y, point.z)
        }
    }

    private fun pathPoints(figure: Figure, origin: Vec3): List<Vec3> {
        val values = figure.numbers
        val count = values.getValue("count").toInt()
        val radius = values.getValue("radius")
        val from = values.getValue("from")
        val to = values.getValue("to")
        return List(count) { index ->
            val angle = 2 * Math.PI * (from + (to - from) * progress(index, count))
            val x = radius * kotlin.math.cos(angle)
            val y = radius * kotlin.math.sin(angle)
            when (figure.options["axis"]) {
                "xy" -> origin.add(x, y, 0.0)
                "yz" -> origin.add(0.0, x, y)
                else -> origin.add(x, 0.0, y)
            }
        }
    }

    private fun vectorExpression(formula: String, curve: Boolean = false) =
        RecipeExpressions(ParticleRecipe(ParticleSampling.count(1))).drawVector(formula, curve)

    private fun progress(index: Int, count: Int) = if (count <= 1) 0.0 else index.toDouble() / (count - 1)

    private fun Vec3.hasFiniteCoordinates() = x.isFinite() && y.isFinite() && z.isFinite()

    private fun checkCapacity(manager: ParticleManager, count: Int, replacing: UUID? = null) {
        val capacity = ServerParticleEngine.get(manager.dimensionId)?.availableDrawCapacity(replacing)
            ?: ParticleDrawingConfig.SERVER.maxParticlesPerDimension.get()
        requireLocalized(count <= capacity) { translation("error.command.v2.draw_capacity", count, capacity) }
    }

    private fun spawn(entry: CommandParticleGroups.Entry, particles: List<Particle>) {
        val group = entry.group
        val manager = group.manager
        val engine = manager.getEngine()
        if (engine.getGroup(group.id) == null) engine.createGroup(group.id, group.pivot)
        engine.reserveDraw(group.id, particles.size)
        fun place(particle: Particle) {
            if (!engine.claimDraw(group.id)) {
                work.nekow.particledrawing.core.runtime.RuntimeServer.metrics.increment("global", "draw_claims_missing")
                return
            }
            val handle = requireNotNullLocalized(Draw.spawnPlacement(manager, group, particle.placement)) {
                translation("error.command.v2.spawn_capacity")
            }
            particle.velocity?.let(handle::setVelocity)
            particle.force?.let { handle.applyForce(it, particle.forceTicks) }
        }
        for (particle in particles) {
            val delay = particle.placement.delay
            if (delay == 0) place(particle)
            else AnimationScheduler.scheduleOwned(manager.dimensionId, delay, group.id) {
                try {
                    place(particle)
                } catch (error: Throwable) {
                    CommandParticleGroups.reportError(entry, error)
                }
            }
        }
    }

    private fun record(entry: CommandParticleGroups.Entry, readyDelay: Int) {
        if (readyDelay > 0) entry.membersReadyTick =
            maxOf(entry.membersReadyTick, AnimationScheduler.currentTick() + readyDelay)
    }

    fun group(input: CommandInput, source: CommandSourceStack): () -> Int {
        val dimension = ParticleUtils.dimensionUUID(source.level)
        if (input.take("list")) {
            input.finish()
            return { EmitterCommands.list(source, CommandParticleGroups.names(dimension), "command.v2.list_empty.group") }
        }
        if (input.take("clear_all")) {
            input.finish()
            return {
                CommandParticleGroups.clearPrepared(dimension)
                EmitterCommands.success(source, "group", "clear_all")
            }
        }
        val name = input.name(CommandParticleGroups.names(dimension))
        return when (val op = input.choice(listOf("status", "create", "reset", "append", "program", "morph"))) {
            "status" -> {
                input.finish()
                command {
                    val entry = entry(dimension, name, source)
                    val readyIn = (entry.membersReadyTick - AnimationScheduler.currentTick()).coerceAtLeast(0L)
                    source.reply({
                        translation(
                            "command.v2.group.status", name, entry.group.size(), entry.programmed, readyIn,
                            entry.lastError ?: translation("command.v2.group.status_ok"),
                            if (entry.lastError == null) "" else translation(
                                "command.v2.group.status_error_age", AnimationScheduler.currentTick() - entry.lastErrorTick,
                            ),
                            entry.lastErrorCount,
                        ).component()
                    })
                    1
                }
            }
            "create", "reset" -> {
                input.expect("at")
                val pivot = input.coordinates()
                val dryrun = input.end()
                command {
                    requireLocalized(op == "reset" || CommandParticleGroups.get(dimension, name) == null) {
                        translation("error.group.exists", name)
                    }
                    val position = pivot.getPosition(source)
                    if (!dryrun) CommandParticleGroups.install(dimension, name, ParticleManager.of(source.level).createGroup(position))
                    EmitterCommands.success(source, name, if (dryrun) "dryrun" else op)
                }
            }
            "append" -> {
                val figures = figures(input, input.choice(shapes))
                val dryrun = input.end()
                command {
                    val entry = entry(dimension, name, source)
                    requireLocalized(!entry.programmed) { translation("error.command.v2.group_programmed", name) }
                    val manager = entry.group.manager
                    val remaining = MAX_DRAW_MEMBERS - readyMembers(entry)
                    requireLocalized(remaining > 0) { translation("error.group.capacity", name, MAX_DRAW_MEMBERS) }
                    val particles = prepare(figures, source, entry.group.pivot, remaining)
                    checkCapacity(manager, particles.size)
                    if (!dryrun) {
                        spawn(entry, particles)
                        val delay = particles.maxOf { it.placement.delay }
                        record(entry, if (delay == 0) 0 else delay + 1)
                    }
                    feedback(source, name, op, particles.size, dryrun)
                }
            }
            "program" -> {
                val replace = input.take("replace")
                if (!replace) input.take("append")
                val nodes = ProgramCommands.chain(input)
                if (nodes.isEmpty()) input.invalid("then")
                val dryrun = input.end()
                command { program(source, dimension, name, nodes, replace, dryrun) }
            }
            else -> morph(input, source, dimension, name)
        }
    }

    private fun morph(input: CommandInput, source: CommandSourceStack, dimension: UUID, name: String): () -> Int =
        when (val op = input.choice(listOf("configure", "start", "inspect", "reset"))) {
            "configure" -> {
                val morph = ProgramCommands.morph(input)
                val dryrun = input.end()
                command {
                    val entry = entry(dimension, name, source)
                    ProgramCommands.validateMorph(morph)
                    if (!dryrun) {
                        entry.morphDraft = morph
                        entry.morphDraftPointCount = null
                    }
                    EmitterCommands.success(source, name, if (dryrun) "dryrun" else op)
                }
            }
            "start" -> {
                val dryrun = input.end()
                command {
                    val entry = entry(dimension, name, source)
                    val draft = requireNotNullLocalized(entry.morphDraft) {
                        translation("error.morph.slots_command")
                    }
                    val steps = ProgramCommands.prepareMorphs(
                        listOf(ProgramCommands.Step(GroupActions.Action.MorphStart, draft)),
                        readyMembers(entry), source,
                    )
                    program(source, dimension, name, ProgramCommands.literal(steps), false, dryrun)
                    if (!dryrun) entry.morphDraftPointCount = steps.single().morph?.preparedTarget?.count
                    1
                }
            }
            else -> {
                input.finish()
                command {
                    val entry = entry(dimension, name, source)
                    if (op == "reset") {
                        entry.morphDraft = null
                        entry.morphDraftPointCount = null
                    }
                    val draft = entry.morphDraft
                    if (draft == null) EmitterCommands.success(source, name, op)
                    else {
                        val slots = draft.target?.let { spec ->
                            val count = entry.morphDraftPointCount ?: 0
                            if (count <= 0) translation("command.v2.morph.target.pending", spec.label())
                            else translation("command.v2.morph.target", spec.label(), count)
                        } ?: if (draft.autoSlots) translation("command.v2.morph.slots.all")
                        else translation("command.v2.morph.slots.count", draft.slotCount)
                        val space = translation("command.v2.morph.space.${draft.space.name.lowercase()}")
                        source.reply({ translation("command.v2.morph", name, slots, draft.ticks, space).component() })
                        1
                    }
                }
            }
        }

    private fun program(
        source: CommandSourceStack, dimension: UUID, name: String, nodes: List<ProgramCommands.Node>,
        replace: Boolean, dryrun: Boolean,
    ): Int {
        val entry = entry(dimension, name, source)
        requireLocalized(entry.group.size() > 0 || CommandParticleGroups.hasPendingMembers(entry)) {
            translation("error.group.no_members", name)
        }
        requireLocalized(!replace || !entry.group.hasDeliveredProgram()) { translation("error.command.v2.program_delivered", name) }
        val members = readyMembers(entry)
        requireLocalized(members <= MAX_PROGRAM_MEMBERS) { translation("error.group.capacity", name, MAX_PROGRAM_MEMBERS) }
        val steps = ProgramCommands.prepareMorphs(
            ProgramCommands.expand(nodes, source, dimension, members), members, source,
        )
        val state = ProgramCommands.validate(steps, if (replace) null else ProgramCommands.state(entry))
        if (!dryrun) ProgramCommands.apply(dimension, entry, steps, state, replace)
        return feedback(source, name, "program", steps.size, dryrun)
    }

    /** 组成员最终数量：已经出生的加上还在等待出生的。 */
    private fun readyMembers(entry: CommandParticleGroups.Entry): Int {
        val pending = ServerParticleEngine.get(entry.group.manager.dimensionId)?.pendingDrawCount(entry.group.id) ?: 0
        return entry.group.size() + pending
    }

    fun control(source: CommandSourceStack, op: String, input: CommandInput): () -> Int {
        val dimension = ParticleUtils.dimensionUUID(source.level)
        val pattern = input.namePattern(CommandParticleGroups.names(dimension) + "anon:*")
        input.finish()
        return {
            val names = pattern.select(CommandParticleGroups.names(dimension))
            for (name in names) {
                val entry = entry(dimension, name, source)
                if (op == "delete" || entry.anonymous) CommandParticleGroups.delete(dimension, name)
                else CommandParticleGroups.install(dimension, name, entry.group.manager.createGroup(entry.initialPivot))
            }
            EmitterCommands.success(source, pattern, op, names.size)
        }
    }

    private fun entry(dimension: UUID, name: String, source: CommandSourceStack) =
        requireNotNullLocalized(CommandParticleGroups.get(dimension, name)) {
            translation("error.group.not_found", name)
        }.also { it.lastPlayerUuid = source.player?.uuid }

    private fun command(action: () -> Int) = action

    private fun feedback(source: CommandSourceStack, name: String?, op: String, count: Int, dryrun: Boolean): Int {
        val key = when (op) {
            "program" -> "command.v2.program"
            "append" -> "command.v2.append"
            else -> "command.v2.draw"
        }
        val group = name ?: translation("command.v2.anonymous")
        source.reply({
            val message = translation(key, group, count, if (dryrun) translation("command.v2.dryrun") else "").component()
            if (op == "draw" && !dryrun && name != null && source.player != null) {
                val dimension = PlatformCompat.keyId(source.level.dimension())
                message.copy().append(" ").append(HelpChat.button(
                    translation("command.v2.remove_group"), "/execute in $dimension run pdraw particle delete group $name",
                    kind = HelpClick.SUGGEST,
                ))
            } else message
        })
        return if (dryrun) 1 else count
    }
}

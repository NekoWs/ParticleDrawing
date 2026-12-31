package work.nekow.particledrawing.command.v2

import net.minecraft.commands.CommandSourceStack
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleEvent
import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.api.CurveSampling
import work.nekow.particledrawing.api.ParticleImageSampler
import work.nekow.particledrawing.api.PointSets
import work.nekow.particledrawing.animation.recipe.ParticleProbe
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.api.RecipeEmission
import work.nekow.particledrawing.api.SampleAsset
import work.nekow.particledrawing.api.SubEmit
import work.nekow.particledrawing.command.CommandParticleRecipes
import work.nekow.particledrawing.command.CommandParticleRecipes.Draft
import work.nekow.particledrawing.command.CommandParticleRecipes.Sampling
import work.nekow.particledrawing.command.ParticleCommandOptionParser
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import work.nekow.particledrawing.util.ParticleUtils

internal data class EmitterDeclaration(private val changes: List<Change>) {
    internal data class Binding(val source: CommandSourceStack?, val name: String?) {
        fun child(name: String): ParticleRecipe? {
            if (source == null) return null
            requireLocalized(this.name != name) { translation("error.recipe.event_self") }
            return CommandParticleRecipes.get(ParticleUtils.dimensionUUID(source.level), name).recipe
        }
    }

    internal data class Change(val field: String, val apply: Draft.(Binding) -> Unit)

    val empty get() = changes.isEmpty()
    val changesSampling get() = changes.any { it.field == "sample" }
    // 选区、待应用的改动和分组只属于草稿，不会改写正在播放的配方。
    val changesRecipe get() = changes.any { it.field.substringBefore('.') !in draftFields }

    fun declaredVariables(): Set<String> =
        changes.mapNotNullTo(linkedSetOf()) { change ->
            change.field.takeIf { it.startsWith("variable.") }?.removePrefix("variable.")
        }

    fun variablesAfterRemoval(names: Set<String>): Set<String> =
        if (changes.any { it.field == "variable" }) emptySet() else names - declaredVariables()

    fun apply(draft: Draft, binding: Binding, useAnchor: Boolean = true) {
        for ((field, change) in changes) {
            if (useAnchor || field != "at") draft.change(binding)
        }
    }

    companion object {
        private val draftFields = setOf("select", "change", "group")
        private val outputFields = RecipeExpressions.OUTPUTS
        private val collisions = mapOf(
            "none" to RecipeCollision.NONE, "solid" to RecipeCollision.SOLID, "liquid" to RecipeCollision.LIQUID,
            "both" to RecipeCollision.SOLID_AND_LIQUID, "entity" to RecipeCollision.ENTITY, "all" to RecipeCollision.ALL,
        )
        private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]{0,47}")
        private val phases = listOf("spawn", "move")
        private val namedSections = setOf("let", "variable", "state", "change", "update")
        private val scalarSections = setOf("at", "sample", "filter", "kill", "orbit", "window", "collide", "subemit",
            "sim_range", "strand", "life", "rate", "interval", "max", "spacing", "follow", "select", "probe", "on")
        private val advancedFields = listOf("variable", "state", "select", "change", "group", "environment", "probe", "on")
        private val environmentFields = setOf("entity_radius", "entity_type", "neighbor_radius")
        private val boundedFields = mapOf(
            "life" to -1..ParticleRecipe.MAX_LIFETIME,
            "rate" to 1..ParticleRecipe.MAX_RATE,
            "interval" to 1..ParticleRecipe.MAX_EMIT_TICK,
            "max" to 1..ParticleRecipe.MAX_ALIVE,
        )
        private val sampleCounts = setOf("rate", "max")
        private val declarationFields = setOf(
            "at", "sample", "let", "spawn", "move", "both", "update", "filter", "kill", "orbit", "look", "strand",
            "life", "rate", "interval", "max", "window", "spacing", "sim_range", "follow", "collide", "subemit", "with",
        )
        private val emitterLook = CommandLook.emitterFields
        private const val MIN_TEXT_HEIGHT = 0.001
        private const val MAX_TEXT_HEIGHT = 1_000_000.0
        private val default get() = Draft(RecipeAnchor(CoreVec3.ZERO))

        fun parse(input: CommandInput, names: List<String>, inheritedVariables: Set<String> = emptySet()): EmitterDeclaration {
            input.contextualHints()
            val declarationChanges = mutableListOf<Change>()
            val seen = hashSetOf<String>()
            val variables = inheritedVariables.toMutableSet()
            inheritedVariables.forEach(input::formulaName)
            fun add(field: String, repeat: Boolean = false, change: Draft.(Binding) -> Unit) {
                if (!repeat && !seen.add(field)) input.invalid("distinct field", field)
                declarationChanges += Change(field, change)
            }
            while (true) {
                val field = input.takeChoice(declarationFields) ?: break
                when (field) {
                    "at" -> add(field, change = anchor(input, names))
                    "sample" -> add(field, change = sampling(input))
                    "let" -> {
                        fun let(name: String, formula: String) {
                            input.formulaName(name)
                            add("let.$name") { recipe = recipe.copy(lets = recipe.lets + (name to formula)) }
                        }
                        if (!input.takeAssignmentBlock(CommandInput.Argument.VARIABLE) { name, formula ->
                                let(input.checkIdentifier(name), formula)
                            }) let(input.identifier(), input.formula(field))
                    }
                    "spawn", "move", "both" -> {
                        val targets = if (field == "both") phases else listOf(field)
                        input.outputAssignments(default = if (field == "move") "velocity" else "pos") { key, formula ->
                            for (phase in targets) add("$phase.$key") {
                                if (phase == "spawn") rawBirth = birth() + (key to formula)
                                else recipe = recipe.copy(motion = recipe.motion + (key to formula))
                            }
                        }
                    }
                    "update" -> {
                        fun update(name: String, formula: String) {
                            add("update.$name") { recipe = recipe.copy(emitterUpdate = recipe.emitterUpdate + (name to formula)) }
                        }
                        if (!input.takeAssignmentBlock(CommandInput.Argument.VARIABLE, variables) { name, formula ->
                                update(input.checkIdentifier(name), formula)
                            }) {
                            input.expect("set")
                            val name = input.identifier(variables)
                            update(name, input.formula("update $name"))
                        }
                    }
                    "filter", "kill", "orbit" -> {
                        val formula = input.formula(field)
                        add(field) {
                            recipe = when (field) {
                                "filter" -> recipe.copy(where = formula)
                                "kill" -> recipe.copy(kill = formula)
                                else -> recipe.copy(orbit = formula)
                            }
                        }
                    }
                    "look" -> {
                        val look = CommandLook.parse(input, emitterLook)
                        val slots = look.keys.map(CommandLook::slot).toSet()
                        add(field) {
                            appearance.keys.removeAll { CommandLook.slot(it) in slots }
                            appearance.putAll(look)
                        }
                    }
                    "strand" -> {
                        val all = input.take("all")
                        val samples = if (all) 0 else input.integer(field, 0, ParticleRecipe.MAX_RATE)
                        val edgePairs = input.take("edge_pairs")
                        add(field) {
                            strandFromSamples = all
                            recipe = recipe.copy(strandSamples = samples, strandEdgePairs = edgePairs)
                        }
                    }
                    "life", "rate", "interval", "max" -> {
                        val range = boundedFields.getValue(field)
                        val all = field in sampleCounts && input.take("all")
                        val value = if (all) 1 else input.integer(field, range.first, range.last)
                        add(field) {
                            if (field == "rate") rateFromSamples = all
                            if (field == "max") maxFromSamples = all
                            recipe = when (field) {
                                "life" -> recipe.copy(lifetime = value)
                                "rate" -> recipe.copy(rate = value)
                                "interval" -> recipe.copy(interval = value)
                                else -> recipe.copy(maxAlive = value)
                            }
                        }
                    }
                    "window" -> {
                        val from = input.integer(field, 0, ParticleRecipe.MAX_EMIT_TICK)
                        val until = when {
                            input.take("until") -> input.integer("until", from + 1, ParticleRecipe.MAX_EMIT_TICK)
                            input.take("for") -> from + input.integer("for", 1, ParticleRecipe.MAX_EMIT_TICK - from)
                            else -> -1
                        }
                        add(field) { recipe = recipe.copy(emitFromTick = from, emitUntilTick = until) }
                    }
                    "spacing" -> {
                        val spacing = input.number(field)
                        add(field) { recipe = recipe.copy(spacing = spacing) }
                    }
                    "sim_range" -> {
                        val range = input.number(field)
                        val preserve = input.take("preserve") && input.flag()
                        add(field) { recipe = recipe.copy(simulationRange = range, preserveSimulation = preserve) }
                    }
                    "follow" -> {
                        val follow = input.boolean()
                        add(field) { recipe = recipe.copy(follow = follow) }
                    }
                    "collide" -> {
                        val mode = input.collision()
                        val bounce = if (input.take("bounce")) input.number("bounce") else 0.35
                        val friction = if (input.take("friction")) input.number("friction") else 0.55
                        val size = if (input.take("half_size")) input.number("half_size") else 0.0
                        val steps = if (input.take("steps")) input.integer("steps", 1, ParticleRecipe.MAX_COLLISION_STEPS) else 1
                        add(field) {
                            recipe = recipe.copy(collision = mode, bounce = bounce, friction = friction,
                                collisionHalfSize = size, collisionSteps = steps)
                        }
                    }
                    "subemit" -> {
                        val value = if (input.take("off")) null else {
                            val defaults = SubEmit()
                            input.expect("count")
                            val count = input.integer("count", 1, SubEmit.MAX_COUNT)
                            val life = if (input.take("life")) input.integer("life", 1, ParticleRecipe.MAX_LIFETIME) else defaults.lifetime
                            val speed = if (input.take("speed")) input.number("speed") else defaults.speed
                            val scale = if (input.take("scale")) input.number("scale") else defaults.scale
                            defaults.copy(count = count, lifetime = life, speed = speed, scale = scale)
                        }
                        add(field) { recipe = recipe.copy(subEmit = value) }
                    }
                    "with" -> {
                        val kind = input.choice(advancedFields)
                        if (kind == "change") {
                            fun change(key: String, formula: String) {
                                add("change.$key") { changes[key] = formula }
                            }
                            if (!input.outputBlock(::change)) {
                                val key = input.output()
                                change(key, input.formula(key))
                            }
                        } else {
                            val change = advanced(kind, input, names, variables)
                            add(change.field, change.field == "probe" || change.field == "on", change.apply)
                        }
                    }
                }
            }
            return EmitterDeclaration(declarationChanges)
        }

        private fun CommandInput.identifier(choices: Collection<String> = emptyList()): String =
            checkIdentifier(value("identifier", choices, CommandInput.Argument.VARIABLE))

        private fun CommandInput.checkIdentifier(name: String): String = name.also {
            if (!identifier.matches(it)) {
                invalid("identifier", it, translation("command.preview.invalid_variable"))
            }
        }

        private fun CommandInput.output(): String = checkOutput(value("output", outputFields, CommandInput.Argument.OUTPUT))

        private fun CommandInput.checkOutput(name: String): String = name.also {
            if (it !in outputFields && !identifier.matches(it)) invalid("output", it)
        }

        private fun CommandInput.outputBlock(read: (String, String) -> Unit): Boolean =
            takeAssignmentBlock(CommandInput.Argument.OUTPUT, outputFields) { key, formula -> read(checkOutput(key), formula) }

        private fun CommandInput.outputAssignments(default: String? = null, read: (String, String) -> Unit) {
            if (outputBlock(read)) return
            val first = if (default != null && !take("set")) default else {
                if (default == null) expect("set")
                output()
            }
            read(first, formula(first))
            while (take("set")) {
                val key = output()
                read(key, formula(key))
            }
        }

        fun selectedMotion(input: CommandInput): Map<String, String>? {
            if (input.take("reset")) return null
            if (input.take("none")) return emptyMap()
            val outputs = linkedMapOf<String, String>()
            input.outputAssignments { name, formula ->
                if (outputs.putIfAbsent(name, formula) != null) input.invalid("distinct output", name)
            }
            return outputs
        }

        private fun CommandInput.collision() = collisions.getValue(choice(collisions.keys))

        private fun anchor(input: CommandInput, names: List<String>): Draft.(Binding) -> Unit {
            if (input.take("emitter")) {
                val target = input.name(names, argument = CommandInput.Argument.NAME)
                return { anchorLink = target }
            }
            input.suggest(listOf("~ ~ ~", "^ ^ ^"))
            val first = input.peek()
            if (first.startsWith("~") || first.startsWith("^") || first.toDoubleOrNull() != null) {
                val position = input.coordinates(CommandInput.Argument.POSITION)
                val offset = if (input.take("offset")) input.vector("offset") else Vec3.ZERO
                return { binding ->
                    anchorLink = null
                    binding.source?.let { anchor = RecipeAnchor(position.getPosition(it).add(offset)) }
                }
            }
            val selector = input.entity(CommandInput.Argument.POSITION)
            val offset = if (input.take("offset")) input.vector("offset") else Vec3.ZERO
            val local = input.take("local")
            return { binding ->
                anchorLink = null
                binding.source?.let {
                    val entity = selector.resolve(it)
                    anchor = RecipeAnchor(entity.position(), entity.uuid, entity.id, offset, local)
                }
            }
        }

        private fun sampling(input: CommandInput): Draft.(Binding) -> Unit =
            when (input.choice(listOf("count", "range", "grid", "image", "mesh", "text", "pointset", "curve"))) {
                "curve" -> curveSampling(input)
                "count" -> {
                    val count = input.integer("count", 1, Int.MAX_VALUE)
                    sampleChange { range = null; this.count = count; sampling = Sampling.PARAMETER }
                }
                "range" -> {
                    val range = Triple(input.number("begin"), input.number("end"), input.number("step"))
                    sampleChange { this.range = range; sampling = Sampling.PARAMETER }
                }
                "grid" -> {
                    input.expect("from")
                    val min = input.vector("from")
                    input.expect("to")
                    val max = input.vector("to")
                    input.expect("step")
                    val step = input.number("step")
                    sampleChange { this.min = min; this.max = max; this.step = step; sampling = Sampling.GRID }
                }
                "image" -> {
                    val source = asset(input, "particleImages", ".png")
                    val spacing = if (input.take("pixel_spacing")) input.number("pixel_spacing") else 0.05
                    val alpha = if (input.take("alpha")) input.number("alpha") else 0.0
                    if (spacing <= 0 || alpha !in 0.0..1.0) input.invalid("image spacing and alpha")
                    val stride = if (input.take("stride")) input.integer("stride", 1, ParticleRecipe.MAX_SEEDS) else 1
                    val plane = if (input.take("plane")) input.choice(listOf("xy", "xz", "yz")).uppercase() else "XY"
                    val options = ParticleImageSampler.Options(stride, spacing, alpha, ParticleImageSampler.Plane.valueOf(plane))
                    sampleChange { image = source; imageOptions = options; sampling = Sampling.IMAGE }
                }
                "mesh" -> {
                    val source = asset(input, "particleMeshes", ".obj")
                    val count = if (input.take("count")) input.integer("count", 1, ParticleRecipe.MAX_SEEDS) else 256
                    val seed = if (input.take("seed")) input.integer("seed") else 0
                    sampleChange { mesh = source; meshCount = count; meshSeed = seed; sampling = Sampling.MESH }
                }
                "pointset" -> {
                    val dimension = input.suggestionSource?.let { ParticleUtils.dimensionUUID(it.level) }
                    val name = input.name(dimension?.let { PointSets.names(it) }.orEmpty())
                    val repeat = if (input.take("repeat_each")) input.integer("repeat_each", 1, ParticleRecipe.MAX_SEEDS) else 1
                    sampleChange { pointSet = name; pointSetRepeat = repeat; sampling = Sampling.POINTSET }
                }
                else -> {
                    val text = input.value("text")
                    if (text.isBlank()) input.invalid("nonempty text")
                    val count = if (input.take("count")) input.integer("count", 1, ParticleRecipe.MAX_SEEDS) else 1024
                    val height = if (input.take("height") || input.take("size")) input.number("height") else 2.0
                    if (height !in MIN_TEXT_HEIGHT..MAX_TEXT_HEIGHT) input.invalid("height ($MIN_TEXT_HEIGHT..$MAX_TEXT_HEIGHT)", height.toString())
                    sampleChange { this.text = text; textCount = count; textHeight = height; sampling = Sampling.TEXT }
                }
            }

        private fun curveSampling(input: CommandInput): Draft.(Binding) -> Unit {
            val expression = input.formula("curve")
            val strategy = when (input.takeChoice(listOf("count", "adaptive"))) {
                "count" -> CurveSampling.Fixed(input.integer("count", 1, ParticleRecipe.MAX_SEEDS))
                "adaptive" -> {
                    input.expect("max_gap")
                    val gap = input.number("max_gap")
                    if (gap <= 0.0) input.invalid("positive max_gap")
                    val limit = if (input.take("limit")) input.integer("limit", 2, ParticleRecipe.MAX_SEEDS)
                        else CurveSampling.DEFAULT_LIMIT
                    CurveSampling.Adaptive(gap, limit)
                }
                else -> CurveSampling.Fixed(CurveSampling.DEFAULT_COUNT)
            }
            val live = input.take("live")
            val duration = if (input.take("duration")) input.integer("duration", 1, ParticleRecipe.MAX_EMIT_TICK)
                else CurveSampling.DEFAULT_DURATION
            val curve = CurveSampling(expression, strategy, live, duration)
            return sampleChange { this.curve = curve; sampling = Sampling.CURVE }
        }

        private fun sampleChange(change: Draft.(Binding) -> Unit) = change

        private fun asset(input: CommandInput, directory: String, suffix: String): SampleAsset =
            PointTargets.asset(input, directory, suffix)

        private fun advanced(kind: String, input: CommandInput, names: List<String>, variables: MutableSet<String>): Change =
            when (kind) {
                "group" -> {
                    val dimension = input.suggestionSource?.let { ParticleUtils.dimensionUUID(it.level) }
                    val name = input.name(dimension?.let(CommandParticleRecipes::groups).orEmpty())
                    Change("group.$name") { groups = groups + name }
                }
                "variable", "state" -> {
                    val name = input.identifier()
                    val value = input.variableValue(kind)
                    if (kind == "variable") variables += name
                    input.formulaName(name)
                    Change("$kind.$name") {
                        recipe = if (kind == "variable") recipe.copy(variables = recipe.variables + (name to value))
                        else recipe.copy(state = recipe.state + (name to value))
                    }
                }
                "select" -> {
                    val formula = input.formula("select")
                    Change("select") { selector = formula }
                }
                "environment" -> environment(input)
                "probe" -> probe(input)
                else -> event(input, names)
            }

        private fun environment(input: CommandInput): Change =
            when (val key = input.choice(environmentFields)) {
                "entity_radius" -> {
                    val radius = input.number(key)
                    Change("environment.$key") { recipe = recipe.copy(entityQuery = recipe.entityQuery.copy(radius = radius)) }
                }
                "entity_type" -> {
                    input.valueSuggestions { BuiltInRegistries.ENTITY_TYPE.keySet().map { it.toString() } + "any" }
                    val type = input.value(key).takeUnless { it == "any" }?.let(ResourceId::parse)
                    Change("environment.$key") { recipe = recipe.copy(entityQuery = recipe.entityQuery.copy(type = type)) }
                }
                else -> {
                    val radius = input.number(key)
                    Change("environment.$key") { recipe = recipe.copy(neighborRadius = radius) }
                }
            }

        private fun probe(input: CommandInput): Change {
            val action = input.choice(listOf("add", "set", "remove", "clear"))
            if (action == "clear") return Change("probe") { recipe = recipe.copy(probes = emptyList()) }
            val index = if (action in setOf("set", "remove")) input.integer("probe index", 0, ParticleRecipe.MAX_PROBES - 1) else -1
            val probe = if (action == "remove") null else {
                val mode = input.collision()
                if (mode == RecipeCollision.NONE) input.invalid("probe collision", "none")
                val direction = if (input.choice(listOf("velocity", "direction")) == "direction")
                    input.vector("direction").toCore() else null
                val range = input.number("range")
                val origin = if (input.take("origin")) input.vector("origin").toCore() else CoreVec3.ZERO
                val half = if (input.take("halfsize")) input.number("halfsize") else 0.0
                val material = if (input.take("material")) material(input) else null
                ParticleProbe(range, mode, direction, material, origin, half)
            }
            return Change("probe") {
                val result = recipe.probes.toMutableList()
                requireLocalized(index < 0 || index in result.indices) { translation("error.command.v2.expected", "probe index", index) }
                when (action) {
                    "add" -> result.add(checkNotNull(probe))
                    "set" -> result[index] = checkNotNull(probe)
                    else -> result.removeAt(index)
                }
                recipe = recipe.copy(probes = result)
            }
        }

        private fun event(input: CommandInput, names: List<String>): Change {
            val action = input.choice(listOf("birth", "death", "contact", "clear"))
            if (action == "clear") return Change("on") { recipe = recipe.copy(emissions = emptyList()) }
            val event = ParticleEvent.valueOf(action.uppercase())
            val name = input.name(names)
            val surface = if (event == ParticleEvent.CONTACT && input.take("surface")) {
                collisions.getValue(input.choice(listOf("solid", "liquid", "entity")))
            } else null
            val material = if (event == ParticleEvent.CONTACT && input.take("material")) material(input) else null
            val decal = if (event == ParticleEvent.CONTACT && input.take("decal")) {
                input.number("decal").also {
                    if (it !in 0.01..RecipeEmission.MAX_DECAL_RADIUS) input.invalid("decal radius", it.toString())
                }
            } else 0.0
            val wrap = decal > 0 && input.take("wrap")
            val once = event != ParticleEvent.CONTACT || !input.take("repeat")
            val remove = event == ParticleEvent.CONTACT && once && input.take("remove_parent")
            val stop = event == ParticleEvent.CONTACT && input.take("stop_propagation")
            return Change("on") { binding ->
                binding.child(name)?.let {
                    recipe = recipe.copy(emissions = recipe.emissions +
                        RecipeEmission(event, it, material, once, remove, decal, wrap, stop, surface))
                }
            }
        }

        private fun material(input: CommandInput): ResourceId {
            input.valueSuggestions {
                (BuiltInRegistries.BLOCK.keySet() + BuiltInRegistries.FLUID.keySet()).map { it.toString() }
            }
            return ResourceId.parse(input.value("material"))
        }

        fun without(input: CommandInput, variables: Set<String> = emptySet()): EmitterDeclaration {
            input.contextualHints()
            val changes = mutableListOf<Change>()
            val seen = hashSetOf<String>()
            while (input.take("without")) {
                input.valueSuggestions {
                    ((scalarSections + namedSections + setOf("look", "spawn", "move", "both", "environment", "group")) +
                        emitterLook.map { "look.$it" } + environmentFields.map { "environment.$it" } +
                        outputFields.flatMap { listOf("spawn.$it", "move.$it", "both.$it") } +
                        variables.map { "variable.$it" }).filterNot {
                        val section = it.substringBefore('.')
                        val field = it.substringAfter('.', "")
                        val slot = if (section == "look") CommandLook.slot(field) else field
                        (if (section == "both") phases else listOf(section)).any { "$it.$slot" in seen }
                    }
                }
                val path = input.value("path", argument = CommandInput.Argument.PATH)
                val section = path.substringBefore('.')
                val field = path.substringAfter('.', "")
                val slot = if (section == "look") CommandLook.slot(field) else field
                val valid = when (section) {
                    "look" -> field.isEmpty() || CommandLook.key(field) in emitterLook
                    "spawn", "move", "both" -> field.isEmpty() || field in outputFields || identifier.matches(field)
                    "environment" -> field.isEmpty() || field in environmentFields
                    "group" -> field.isEmpty() || field.matches(Regex("[A-Za-z0-9_.:-]{1,64}"))
                    in namedSections -> field.isEmpty() || identifier.matches(field)
                    else -> section in scalarSections && field.isEmpty()
                }
                if (!valid || path.endsWith('.')) input.invalid("distinct configuration path", path)
                for (target in if (section == "both") phases else listOf(section)) {
                    if (!seen.add("$target.$slot")) input.invalid("distinct configuration path", path)
                    changes += Change("$target.$slot".trimEnd('.')) { binding ->
                        requireLocalized(target !in phases || slot.isEmpty() || slot in outputFields || slot in recipe.state) {
                            translation("error.command.v2.expected", "output field", slot)
                        }
                        clear(target, slot, binding)
                    }
                }
            }
            return EmitterDeclaration(changes)
        }

        private fun Draft.clear(section: String, field: String, binding: Binding) {
            val defaults = default.recipe
            fun <T> Map<String, T>.omit(): Map<String, T> = if (field.isEmpty()) emptyMap() else this - field
            when (section) {
                "at" -> {
                    anchorLink = null
                    binding.source?.let { anchor = RecipeAnchor(it.position) }
                }
                "sample" -> { sampling = Sampling.PARAMETER; count = 1; range = null; curve = null }
                "look" -> appearance.keys.removeAll { field.isEmpty() || CommandLook.slot(it) == field }
                "spawn" -> rawBirth = birth().omit()
                "change" -> {
                    if (field.isEmpty()) changes.clear() else changes.remove(field)
                }
                "group" -> groups = if (field.isEmpty()) emptySet() else groups - field
                "select" -> selector = "true"
                else -> recipe = when (section) {
                    "let" -> recipe.copy(lets = recipe.lets.omit())
                    "move" -> recipe.copy(motion = recipe.motion.omit())
                    "variable" -> recipe.copy(variables = recipe.variables.omit())
                    "state" -> recipe.copy(state = recipe.state.omit())
                    "update" -> recipe.copy(emitterUpdate = recipe.emitterUpdate.omit())
                    "filter" -> recipe.copy(where = defaults.where)
                    "kill" -> recipe.copy(kill = defaults.kill)
                    "orbit" -> recipe.copy(orbit = defaults.orbit)
                    "window" -> recipe.copy(emitFromTick = defaults.emitFromTick, emitUntilTick = defaults.emitUntilTick)
                    "collide" -> recipe.copy(collision = defaults.collision, bounce = defaults.bounce, friction = defaults.friction,
                        collisionHalfSize = defaults.collisionHalfSize, collisionSteps = defaults.collisionSteps)
                    "subemit" -> recipe.copy(subEmit = null)
                    "sim_range" -> recipe.copy(simulationRange = 0.0, preserveSimulation = false)
                    "strand" -> recipe.copy(strandSamples = 0, strandEdgePairs = false).also { strandFromSamples = false }
                    "life" -> recipe.copy(lifetime = defaults.lifetime)
                    "rate" -> recipe.copy(rate = defaults.rate).also { rateFromSamples = false }
                    "interval" -> recipe.copy(interval = defaults.interval)
                    "max" -> recipe.copy(maxAlive = defaults.maxAlive).also { maxFromSamples = false }
                    "spacing" -> recipe.copy(spacing = defaults.spacing)
                    "follow" -> recipe.copy(follow = defaults.follow)
                    "probe" -> recipe.copy(probes = emptyList())
                    "on" -> recipe.copy(emissions = emptyList())
                    "environment" -> recipe.copy(
                        entityQuery = if (field.isEmpty()) defaults.entityQuery else recipe.entityQuery.copy(
                            radius = if (field == "entity_radius") defaults.entityQuery.radius else recipe.entityQuery.radius,
                            type = if (field == "entity_type") null else recipe.entityQuery.type,
                        ),
                        neighborRadius = if (field in setOf("", "neighbor_radius")) defaults.neighborRadius else recipe.neighborRadius,
                    )
                    else -> error("Unknown declaration section $section")
                }
            }
        }

        fun Draft.birth(): Map<String, String> = rawBirth ?: recipe.birth

        fun Draft.prepareRecipe(samplesResolved: Boolean = true) {
            val options = CommandLook.options(appearance)
            val authored = birth()
            rawBirth = authored
            val writes = linkedMapOf<String, String>()
            appearance["color"]?.let {
                val color = ParticleCommandOptionParser.parseColor(it)
                writes += mapOf("color.r" to color.r.toString(), "color.g" to color.g.toString(),
                    "color.b" to color.b.toString())
                if ("color.a" !in authored) writes["color.a"] = color.a.toString()
            }
            appearance[CommandLook.COLOR_EXPRESSION]?.let { writes["color"] = it }
            if ("scale" in appearance) writes["scale"] = options.scale.toString()
            requireLocalized(writes.keys.none { it in authored }) { translation("error.command.v2.look_conflict") }
            val curve = recipe.seeds as? ProceduralSamples.Curve
            val sampleCapacity = curve?.sampling?.strategy?.limit ?: recipe.seeds.size
            recipe = recipe.copy(
                birth = authored + writes, visual = options.visual, lifeCurve = options.lifeCurve,
                rate = if (rateFromSamples && samplesResolved) sampleCapacity else recipe.rate,
                maxAlive = if (maxFromSamples && samplesResolved) sampleCapacity else recipe.maxAlive,
                strandSamples = if (strandFromSamples && samplesResolved) recipe.seeds.size else recipe.strandSamples,
                strandEdgePairs = recipe.strandEdgePairs && (samplesResolved || !strandFromSamples),
            )
            recipe.validate()
            if (changes.isNotEmpty()) recipe.copy(birth = changes, where = selector).validate()
            else if (selector != "true" && selector != recipe.where) RecipeExpressions.SelectorCheck(selector).validateFor(recipe)
        }

        private fun Vec3.toCore() = CoreVec3(x, y, z)
    }
}

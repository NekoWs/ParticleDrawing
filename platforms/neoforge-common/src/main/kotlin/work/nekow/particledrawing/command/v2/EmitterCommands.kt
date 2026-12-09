package work.nekow.particledrawing.command.v2

import net.minecraft.commands.CommandSourceStack
import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleRecipeMode
import work.nekow.particledrawing.api.ParticleSourceHandle
import work.nekow.particledrawing.api.PointSets
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.command.CommandNamePattern
import work.nekow.particledrawing.command.CommandParticleRecipes
import work.nekow.particledrawing.command.CommandParticleRecipes.Draft
import work.nekow.particledrawing.command.v2.EmitterDeclaration.Companion.prepareRecipe
import work.nekow.particledrawing.core.server.ServerParticleSources
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.diagnostic
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.reply
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID

internal object EmitterCommands {
    private data class Template(val declaration: EmitterDeclaration?, val snapshot: Draft?, val body: ParameterizedBody?)
    private data class ParameterizedBody(val defaults: Map<String, String>, val text: String)

    private const val MAX_PARAMETERS = 128
    private val parameterName = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val templates = hashMapOf<UUID, LinkedHashMap<String, Template>>()
    private val operations = setOf("list", "inspect", "edit", "apply", "remove_selected", "motion", "impulse")
    private val startModes = setOf("standard", "instanced", "synced")
    private val burstModes = startModes + "gpu"

    private data class Replacement(val group: String, val predicate: String)

    private data class Launch(val burst: Boolean, val mode: String? = null, val replacement: Replacement? = null) {
        fun prepare(source: CommandSourceStack, draft: Draft, replacing: Set<UUID> = emptySet(), batchSize: Int = 1): () -> UUID {
            val removal = replacement?.let { (group, predicate) ->
                val targets = CommandParticleRecipes.group(ParticleUtils.dimensionUUID(source.level), group)
                val selector = RecipeExpressions.SelectorCheck(predicate)
                for (target in targets) selector.validateFor(target.recipe)
                val handles = targets.flatMap { it.activeHandles() }.map { it.id }.distinct()
                requireLocalized(handles.none { it in replacing }) { translation("error.command.v2.replace_target") }
                ServerParticleSources.Replacement(handles, predicate)
            }
            return ServerParticleSources.prepareValidatedStart(source.level, draft.recipe, draft.anchor, burst, mode == "synced",
                when (mode) {
                    null -> if (draft.recipe.visual.sceneMaterial.active) ParticleRecipeMode.STANDARD
                        else ParticleRecipeMode.INSTANCED
                    "instanced" -> ParticleRecipeMode.INSTANCED
                    "gpu" -> ParticleRecipeMode.GPU
                    else -> ParticleRecipeMode.STANDARD
                }, replacing, batchSize = batchSize, replacement = removal)
        }
    }

    fun parse(op: String, input: CommandInput, source: CommandSourceStack): () -> Int {
        input.contextualHints()
        val dimension = ParticleUtils.dimensionUUID(source.level)
        val names = CommandParticleRecipes.names(dimension)
        return when (op) {
            "emitter" -> {
                val op = input.takeChoice(operations)
                if (op != null) return operate(input, source, dimension, names, op)
                val name = input.name(names, reserved = operations, argument = CommandInput.Argument.NAME)
                if (startsBlock(input)) return block(input, source, dimension, name)
                val declaration = EmitterDeclaration.parse(input, names)
                val launch = input.launch(dimension)
                val dryrun = input.end()
                command {
                    val draft = fresh(source)
                    declaration.apply(draft, EmitterDeclaration.Binding(source, name))
                    install(source, dimension, name, draft, launch, dryrun)
                }
            }
            "template" -> {
                val name = input.name(templates[dimension]?.keys.orEmpty())
                val copied = if (input.take("from")) {
                    input.expect("emitter")
                    input.name(names)
                } else null
                val parameters = if (copied == null) input.parameterValues("param") else emptyMap()
                val bodyStart = input.mark()
                if (parameters.isNotEmpty()) input.emitterTemplateValues(parameters)
                val declaration = if (copied == null) EmitterDeclaration.parse(input, names) else null
                val body = if (parameters.isEmpty()) null else ParameterizedBody(parameters, input.rawSince(bodyStart))
                val dryrun = input.end()
                command {
                    val snapshot = copied?.let { CommandParticleRecipes.get(dimension, it).copyDraft() }
                    if (declaration != null) {
                        val preview = fresh(null)
                        declaration.apply(preview, EmitterDeclaration.Binding(null, name))
                        val samplesResolved = preview.sampling in setOf(CommandParticleRecipes.Sampling.PARAMETER,
                            CommandParticleRecipes.Sampling.GRID, CommandParticleRecipes.Sampling.CURVE)
                        if (samplesResolved) {
                            preview.recipe = preview.recipe.copy(seeds = preview.samples(source.level))
                        }
                        preview.prepareRecipe(samplesResolved)
                    }
                    if (!dryrun) templates.getOrPut(dimension) { linkedMapOf() }[name] = Template(declaration, snapshot, body)
                    success(source, name, if (dryrun) "dryrun" else "template")
                }
            }
            "use" -> {
                val template = input.name(templates[dimension]?.keys.orEmpty())
                input.expect("as")
                val name = input.name(names)
                val saved = templates[dimension]?.get(template).takeIf { input.suggesting }
                val arguments = input.parameterValues("arg", saved?.body?.defaults?.keys.orEmpty())
                val variables = saved?.snapshot?.recipe?.variables?.keys.orEmpty() + saved?.declaration?.declaredVariables().orEmpty()
                val without = EmitterDeclaration.without(input, variables)
                val declaration = EmitterDeclaration.parse(input, names, without.variablesAfterRemoval(variables))
                val launch = input.launch(dimension)
                val dryrun = input.end()
                command {
                    val binding = EmitterDeclaration.Binding(source, name)
                    val draft = resolveTemplate(source, template, binding, arguments = arguments)
                    without.apply(draft, binding)
                    declaration.apply(draft, binding)
                    install(source, dimension, name, draft, launch, dryrun)
                }
            }
            "start", "burst" -> {
                val name = input.name(names)
                val launch = input.withReplacement(input.mode(op == "burst"), dimension)
                val dryrun = input.end()
                command {
                    val draft = CommandParticleRecipes.get(dimension, name)
                    requireLocalized(launch.burst || draft.activeHandles().none { ServerParticleSources.isContinuouslyEmitting(it.id) }) {
                        translation("error.recipe.running")
                    }
                    val prepared = draft.copyDraft()
                    prepared.recipe = prepared.recipe.copy(seeds = prepared.samples(source.level))
                    prepared.prepareRecipe()
                    val start = launch.prepare(source, prepared)
                    if (!dryrun) {
                        draft.record(ParticleSourceHandle(start(), source.level))
                        draft.recipe = prepared.recipe
                    }
                    result(source, name, prepared, launch, dryrun)
                }
            }
            "stop" -> {
                val pattern = input.namePattern(names)
                input.finish()
                command {
                    val targets = pattern.select(CommandParticleRecipes.names(dimension))
                    targets.forEach { name -> CommandParticleRecipes.get(dimension, name).activeHandles().forEach { it.stop() } }
                    success(source, pattern, "stop", targets.size)
                }
            }
            else -> throw work.nekow.particledrawing.i18n.LocalizedStateException(translation("error.command.v2.failed"))
        }
    }


    private fun startsBlock(input: CommandInput): Boolean {
        val probe = CommandInput(input.remainingRaw())
        if (!probe.take("at")) return false
        return try {
            probe.coordinates()
            probe.remainingRaw().startsWith('{')
        } catch (_: com.mojang.brigadier.exceptions.CommandSyntaxException) {
            false
        }
    }

    private fun block(input: CommandInput, source: CommandSourceStack, dimension: UUID, name: String): () -> Int {
        input.expect("at")
        val location = input.coordinates(CommandInput.Argument.POSITION)
        val plan = try {
            input.readParticleBlock(ParticleEmitterBlock::parse)
        } catch (error: IllegalArgumentException) {
            throw LocalizedArgumentException(translation("error.emitter.block", error.diagnostic()), error)
        }
        return command {
            val draft = Draft(
                anchor = RecipeAnchor(location.getPosition(source)), count = plan.seedCount, rawBirth = plan.birth,
                appearance = LinkedHashMap(blockAppearance(plan.appearance)),
                recipe = ParticleRecipe(
                    seeds = ParticleSampling.countSequence(plan.seedCount), lifetime = plan.life, rate = plan.rate,
                    maxAlive = plan.maxAlive, state = plan.state, motion = plan.motion, phases = plan.phases,
                ),
            )
            install(source, dimension, name, draft, Launch(plan.burst), plan.dryRun)
        }
    }

    private fun blockAppearance(look: Map<String, String>): Map<String, String> = buildMap {
        for ((field, value) in look) {
            when (field) {
                "glow" -> {
                    put("glow", (value != "none").toString())
                    if (value == "additive") put("additive", "true")
                }
                "size" -> put("size_world", "$value,$value")
                else -> put(field, value)
            }
        }
    }

    fun compose(input: CommandInput, source: CommandSourceStack): () -> Int {
        input.contextualHints()
        val dimension = ParticleUtils.dimensionUUID(source.level)
        val name = input.name(CommandParticleRecipes.names(dimension))
        input.expect("at")
        val location = input.coordinates(CommandInput.Argument.POSITION)
        input.suggest(listOf("{"), keyword = true)
        val plan = try {
            input.readParticleBlock(ParticleComposition::parse, ParticleComposition::completion)
        } catch (error: IllegalArgumentException) {
            throw LocalizedArgumentException(translation("error.compose.syntax", error.diagnostic()), error)
        }
        return command {
            val anchor = RecipeAnchor(location.getPosition(source))
            val launch = Launch(burst = true)
            val previous = CommandParticleRecipes.snapshot(dimension).filterValues { it.composition == name }
            val intended = plan.batches.mapIndexedNotNull { index, batch ->
                val key = if (index == 0) name else "$name." + (index + 1)
                val look = if (batch.strand != 0 && "glow" !in batch.look) {
                    batch.look + ("glow" to "additive")
                } else batch.look
                val appearance = blockAppearance(look)
                val seeds = try {
                    batch.resolveSeeds { pointset -> PointSets.get(source.level, pointset).points.points }
                } catch (error: IllegalArgumentException) {
                    throw LocalizedArgumentException(translation("error.compose.syntax", error.message.orEmpty()), error)
                }
                // Even an empty selection validates its appearance and formulas, but
                // it creates no emitter and does not claim another effect's name.
                val recipeCount = maxOf(1, seeds.size)
                val draft = Draft(
                    anchor = anchor, count = seeds.size, composition = name, rawBirth = batch.outputs,
                    sampling = CommandParticleRecipes.Sampling.COMPOSE,
                    appearance = LinkedHashMap(appearance),
                    recipe = ParticleRecipe(
                        seeds = seeds.ifEmpty { ParticleSampling.countSequence(1) }, strandSamples = batch.strand,
                        lifetime = plan.lifetime, rate = recipeCount, maxAlive = recipeCount,
                        lets = batch.lets, motion = batch.outputs,
                    ),
                )
                draft.prepareRecipe()
                if (seeds.isEmpty()) return@mapIndexedNotNull null
                requireLocalized(key.length <= 64) { translation("error.compose.name_length") }
                val old = CommandParticleRecipes.find(dimension, key)
                requireLocalized(old == null || old.composition == name || index == 0 && old.composition == null) {
                    translation("error.compose.name_collision", key)
                }
                key to draft
            }
            val replacing = (previous.values + intended.mapNotNull { (key, _) ->
                CommandParticleRecipes.find(dimension, key)
            }).flatMap { it.activeHandles() }.map { it.id }.toSet()
            val drafts = intended.toMap()
            val unused = previous.keys - drafts.keys
            val updates = anchorUpdates(dimension, drafts, unused)
            val prepared = intended.map { (key, draft) ->
                Triple(key, draft, launch.prepare(source, draft, replacing, batchSize = intended.size))
            }
            if (!plan.dryRun) {
                CommandParticleRecipes.remove(dimension, unused.toList())
                updateAnchors(updates)
                for ((key, draft, start) in prepared) {
                    CommandParticleRecipes.find(dimension, key)?.removeParticles()
                    CommandParticleRecipes.install(dimension, key, draft)
                    draft.record(ParticleSourceHandle(start(), source.level))
                }
            }
            source.reply({
                translation("command.compose.result", name, intended.size, intended.sumOf { it.second.count },
                    if (plan.dryRun) translation("command.v2.dryrun") else "").component()
            })
            intended.size
        }
    }

    fun templateNames(dimension: UUID): Set<String> = templates[dimension]?.keys.orEmpty()

    fun bindingRecipe(source: CommandSourceStack, name: String): ParticleRecipe {
        val draft = resolveTemplate(source, name, EmitterDeclaration.Binding(source, null), useAnchor = false)
        draft.recipe = draft.recipe.copy(seeds = draft.samples(source.level))
        draft.prepareRecipe()
        return draft.recipe
    }

    private fun resolveTemplate(
        source: CommandSourceStack, name: String, binding: EmitterDeclaration.Binding, useAnchor: Boolean = true,
        arguments: Map<String, String> = emptyMap(),
    ): Draft {
        val dimension = ParticleUtils.dimensionUUID(source.level)
        val saved = requireNotNullLocalized(templates[dimension]?.get(name)) {
            translation("error.command.v2.template_missing", name)
        }
        val defaults = saved.body?.defaults.orEmpty()
        arguments.keys.firstOrNull { it !in defaults }?.let { key ->
            throw LocalizedArgumentException(translation("error.command.v2.template_parameter", key))
        }
        val declaration = if (arguments.isEmpty()) saved.declaration else {
            val input = CommandInput(checkNotNull(saved.body).text)
            input.emitterTemplateValues(defaults + arguments)
            EmitterDeclaration.parse(input, CommandParticleRecipes.names(dimension)).also { input.finish() }
        }
        return (saved.snapshot?.copyDraft() ?: fresh(source)).also {
            declaration?.apply(it, binding, useAnchor)
        }
    }

    private fun CommandInput.parameterValues(keyword: String, names: Set<String> = emptySet()): Map<String, String> {
        val values = linkedMapOf<String, String>()
        while (take(keyword)) {
            if (values.size == MAX_PARAMETERS) invalid("up to $MAX_PARAMETERS parameters")
            val key = value("parameter", names - values.keys, CommandInput.Argument.VARIABLE)
            if (!parameterName.matches(key) || key in values) invalid("distinct parameter", key)
            values[key] = value(if (keyword == "param") "default" else "value")
        }
        return values
    }

    private fun CommandInput.emitterTemplateValues(parameters: Map<String, String>) {
        templateValues(parameters) { key ->
            throw LocalizedArgumentException(translation("error.command.v2.template_parameter", key))
        }
    }

    private fun command(action: () -> Int) = action

    private fun CommandInput.launch(dimension: UUID): Launch? = when {
        take("start") -> withReplacement(mode(false), dimension)
        take("burst") -> withReplacement(mode(true), dimension)
        else -> null
    }

    private fun CommandInput.withReplacement(launch: Launch, dimension: UUID): Launch {
        if (launch.burst || launch.mode != "instanced" || !take("replace")) return launch
        expect("group")
        val group = name(CommandParticleRecipes.groups(dimension))
        expect("where")
        return launch.copy(replacement = Replacement(group, formula("where")))
    }

    private fun CommandInput.mode(burst: Boolean): Launch {
        val valid = if (burst) burstModes else startModes
        // 两种写法都收：裸写 standard/instanced/... 与显式 mode <m>（与 bind 一致）。
        if (take("mode")) {
            val raw = value("mode", valid)
            if (raw !in valid) invalid("mode (${valid.joinToString("|")})", raw)
            return Launch(burst, raw)
        }
        val picked = takeChoice(valid)
        if (picked != null) return Launch(burst, picked)
        // 明确的模式词但当前动词不支持（如 start gpu）要给出可用值，而不是落到 end-of-command。
        if (peek() in burstModes) invalid("mode (${valid.joinToString("|")})")
        return Launch(burst, "standard")
    }

    private fun fresh(source: CommandSourceStack?) = Draft(
        source?.let { RecipeAnchor(it.position) } ?: RecipeAnchor(Vec3.ZERO),
    )

    private fun anchorUpdates(dimension: UUID, name: String, draft: Draft): List<Pair<Draft, RecipeAnchor>> =
        anchorUpdates(dimension, mapOf(name to draft))

    private fun anchorUpdates(
        dimension: UUID, candidates: Map<String, Draft>, removed: Set<String> = emptySet(),
    ): List<Pair<Draft, RecipeAnchor>> {
        val current = CommandParticleRecipes.snapshot(dimension)
        val values = CommandParticleRecipes.resolveAnchors(current + candidates)
        candidates.forEach { (key, draft) -> draft.anchor = values.getValue(key) }
        return current.mapNotNull { (key, existing) ->
            val anchor = values.getValue(key)
            if (key in candidates || key in removed || existing.anchor == anchor) null else {
                existing.activeHandles().forEach { ServerParticleSources.checkAnchor(it.id, anchor) }
                existing to anchor
            }
        }
    }

    private fun updateAnchors(updates: List<Pair<Draft, RecipeAnchor>>) {
        for ((draft, anchor) in updates) {
            draft.activeHandles().forEach { it.anchor(anchor) }
            draft.anchor = anchor
        }
    }

    private fun install(
        source: CommandSourceStack, dimension: UUID, name: String, draft: Draft,
        launch: Launch?, dryrun: Boolean,
    ): Int {
        val existing = CommandParticleRecipes.find(dimension, name)
        val updates = anchorUpdates(dimension, name, draft)
        draft.recipe = draft.recipe.copy(seeds = draft.samples(source.level))
        draft.prepareRecipe()
        val start = launch?.prepare(source, draft, existing?.activeHandles().orEmpty().map { it.id }.toSet())
        if (!dryrun) {
            existing?.removeParticles()
            CommandParticleRecipes.install(dimension, name, draft)
            updateAnchors(updates)
            if (start != null) draft.record(ParticleSourceHandle(start(), source.level))
        }
        return result(source, name, draft, launch, dryrun)
    }

    private fun operate(
        input: CommandInput, source: CommandSourceStack, dimension: UUID, names: List<String>, op: String,
    ): () -> Int {
        if (op == "list") {
            input.finish()
            return { list(source, names, "command.v2.list_empty.emitter") }
        }
        if (op == "impulse") return impulse(input, source, dimension, names)
        if (op in setOf("apply", "remove_selected", "motion")) return selectParticles(input, source, dimension, names, op)
        val name = input.name(names)
        return when (op) {
            "inspect" -> {
                input.finish()
                command {
                    val draft = CommandParticleRecipes.get(dimension, name)
                    source.reply({
                        translation("command.v2.inspect", name, draft.sampling.name.lowercase(), draft.recipe.seeds.size,
                            draft.recipe.lifetime, draft.recipe.rate, draft.recipe.maxAlive, draft.activeHandles().size,
                            draft.anchorLink ?: draft.anchor.position).component()
                    })
                    if (draft.groups.isNotEmpty()) source.reply({
                        translation("command.v2.emitter_groups", draft.groups.joinToString(", ")).component()
                    })
                    1
                }
            }
            "edit" -> {
                val variables = if (input.suggesting) CommandParticleRecipes.find(dimension, name)?.recipe?.variables?.keys.orEmpty()
                    else emptySet()
                val without = EmitterDeclaration.without(input, variables)
                val declaration = EmitterDeclaration.parse(input, names, without.variablesAfterRemoval(variables))
                if (!input.suggesting && without.empty && declaration.empty) input.invalid("configuration changes")
                val dryrun = input.end()
                command {
                    val existing = CommandParticleRecipes.get(dimension, name)
                    val draft = existing.copyDraft()
                    val binding = EmitterDeclaration.Binding(source, name)
                    without.apply(draft, binding)
                    declaration.apply(draft, binding)
                    val updates = anchorUpdates(dimension, name, draft)
                    if (without.changesSampling || declaration.changesSampling) {
                        draft.recipe = draft.recipe.copy(seeds = draft.samples(source.level))
                    }
                    draft.prepareRecipe()
                    val handles = existing.activeHandles()
                    val recipeChanged = !ProceduralSamples.same(draft.recipe.seeds, existing.recipe.seeds) ||
                        draft.recipe.copy(seeds = existing.recipe.seeds) != existing.recipe
                    if (recipeChanged) handles.forEach { ServerParticleSources.checkUpdate(it.id, draft.recipe, draft.anchor) }
                    if (draft.anchor != existing.anchor) handles.forEach { ServerParticleSources.checkAnchor(it.id, draft.anchor) }
                    if (!dryrun) {
                        for (handle in handles) {
                            if (recipeChanged) handle.update(draft.recipe)
                            if (draft.anchor != existing.anchor) handle.anchor(draft.anchor)
                            draft.record(handle)
                        }
                        CommandParticleRecipes.install(dimension, name, draft)
                        updateAnchors(updates)
                    }
                    result(source, name, draft, null, dryrun, "command.v2.action.edit")
                }
            }
            else -> error("Unknown emitter operation $op")
        }
    }

    private fun impulse(input: CommandInput, source: CommandSourceStack, dimension: UUID, names: List<String>): () -> Int {
        val grouped = input.take("group")
        val name = input.name(if (grouped) CommandParticleRecipes.groups(dimension) else names)
        input.expect("segment")
        fun point() = Vec3(input.number("x"), input.number("y"), input.number("z"))
        val start = point()
        val end = point()
        input.expect("radius")
        val outer = input.number("radius")
        input.expect("inner")
        val inner = input.number("inner")
        input.expect("speed")
        val speed = input.number("speed")
        val jitter = input.number("jitter")
        input.expect("radial")
        val radial = input.number("radial")
        input.finish()
        val impulse = RecipeSegmentImpulse(start, end, outer, inner, speed, jitter, radial)
        return command {
            val drafts = if (grouped) CommandParticleRecipes.group(dimension, name) else listOf(CommandParticleRecipes.get(dimension, name))
            val handles = drafts.flatMap { it.activeHandles() }
            ServerParticleSources.impulse(source.level, handles.map { it.id }, impulse)
            success(source, name, "impulse")
        }
    }

    private fun selectParticles(
        input: CommandInput, source: CommandSourceStack, dimension: UUID, names: List<String>, op: String,
    ): () -> Int {
        val grouped = input.take("group")
        val name = input.name(if (grouped) CommandParticleRecipes.groups(dimension) else names)
        val motion = if (op == "motion") EmitterDeclaration.selectedMotion(input) else null
        val formula = if (input.take("where")) input.formula("where") else null
        input.finish()
        return command {
            val drafts = if (grouped) CommandParticleRecipes.group(dimension, name) else listOf(CommandParticleRecipes.get(dimension, name))
            val operations = drafts.flatMap { draft ->
                val predicate = formula ?: draft.selector
                val handles = draft.activeHandles()
                if (op == "motion") {
                    RecipeRuntime.motionSelection(draft.recipe, predicate, motion).validate()
                    handles.map { ServerParticleSources.prepareMotion(it.id, predicate, motion, source.level) }
                } else {
                    val remove = op == "remove_selected"
                    val edits = if (remove) emptyMap() else draft.changes
                    draft.recipe.copy(birth = edits, where = predicate).validate()
                    handles.map { handle ->
                        ServerParticleSources.checkEdit(handle.id, predicate, edits)
                        val apply: () -> Unit = {
                            if (remove) handle.removeWhere(predicate) else handle.changeWhere(predicate, edits)
                        }
                        apply
                    }
                }
            }
            operations.forEach { it() }
            success(source, name, op)
        }
    }

    fun control(source: CommandSourceStack, op: String, kind: String, input: CommandInput): () -> Int {
        val dimension = ParticleUtils.dimensionUUID(source.level)
        val names = if (kind == "template") templates[dimension]?.keys.orEmpty() else CommandParticleRecipes.names(dimension)
        val pattern = input.namePattern(names)
        input.finish()
        return {
            val targets = pattern.select(if (kind == "template") templateNames(dimension) else CommandParticleRecipes.names(dimension))
            when {
                kind == "template" -> targets.forEach { name ->
                    requireLocalized(templates[dimension]?.remove(name) != null) { translation("error.command.v2.template_missing", name) }
                }
                op == "delete" -> CommandParticleRecipes.remove(dimension, targets)
                else -> targets.forEach { CommandParticleRecipes.get(dimension, it).removeParticles() }
            }
            success(source, pattern, op, targets.size)
        }
    }

    internal fun success(source: CommandSourceStack, pattern: CommandNamePattern, op: String, count: Int): Int =
        if (pattern.isWildcard) pattern.report(source, count) else success(source, pattern.text, op)

    private fun result(
        source: CommandSourceStack, name: String, draft: Draft, launch: Launch?, dryrun: Boolean,
        actionKey: String? = null,
    ): Int {
        val action = when {
            actionKey != null -> translation(actionKey)
            launch == null -> translation("command.v2.action.config")
            launch.burst -> translation("command.v2.action.burst")
            else -> translation("command.v2.action.start")
        }
        source.reply({
            translation("command.v2.emitter", action, name, draft.recipe.seeds.size,
                if (dryrun) translation("command.v2.dryrun") else "").component()
        })
        val curve = (draft.recipe.seeds as? ProceduralSamples.Curve)?.sampling
        if (curve?.initial?.limited == true) {
            source.reply({ translation("command.v2.curve_limited", curve.strategy.limit).component() })
        }
        return 1
    }

    /** 列表命令统一空态：返回 1（命令成功）并明确说“没有”，避免悬空的“已列出：”。 */
    internal fun list(source: CommandSourceStack, names: Collection<String>, emptyKey: String): Int {
        if (names.isEmpty()) {
            source.reply({ translation(emptyKey).component() })
            return 1
        }
        return success(source, names.joinToString(", "), "list")
    }

    internal fun success(source: CommandSourceStack, name: String, op: String): Int {
        val key = when (op) {
            "start" -> "command.v2.op.start"
            "burst" -> "command.v2.op.burst"
            "stop" -> "command.v2.op.stop"
            "clear" -> "command.v2.op.clear"
            "delete" -> "command.v2.op.delete"
            "template" -> "command.v2.op.template"
            "list" -> "command.v2.op.list"
            "edit" -> "command.v2.op.edit"
            "apply" -> "command.v2.op.apply"
            "remove_selected" -> "command.v2.op.remove_selected"
            "motion" -> "command.v2.op.motion"
            "impulse" -> "command.v2.op.impulse"
            "dryrun" -> "command.v2.op.dryrun"
            "define" -> "command.v2.op.define"
            "copy" -> "command.v2.op.copy"
            "transform" -> "command.v2.op.transform"
            "combine" -> "command.v2.op.combine"
            "filter" -> "command.v2.op.filter"
            "sort" -> "command.v2.op.sort"
            "shuffle" -> "command.v2.op.shuffle"
            "create" -> "command.v2.op.create"
            "reset" -> "command.v2.op.reset"
            "clear_all" -> "command.v2.op.clear_all"
            else -> "command.v2.done"
        }
        source.reply({
            if (key == "command.v2.done") translation(key, name, op).component()
            else translation(key, name).component()
        })
        return 1
    }

    fun discard(dimension: UUID) { templates.remove(dimension) }
    fun clear() { templates.clear() }
}

package work.nekow.particledrawing.command.runtime

import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.storage.LevelResource
import work.nekow.particledrawing.command.v2.CommandInput
import work.nekow.particledrawing.core.runtime.RuntimeDefinitions
import work.nekow.particledrawing.core.runtime.RuntimeEvents
import work.nekow.particledrawing.core.runtime.RuntimeInstances
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.runtime.RuntimeWorlds
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.reply
import work.nekow.particledrawing.i18n.replyFailure
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.platform.PlatformCompat
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.platform.toMinecraft
import work.nekow.particledrawing.runtime.AnchorSpec
import work.nekow.particledrawing.runtime.BindMode
import work.nekow.particledrawing.runtime.BlockMatcher
import work.nekow.particledrawing.runtime.CompiledCondition
import work.nekow.particledrawing.runtime.CoverageRequest
import work.nekow.particledrawing.runtime.CoverageSampler
import work.nekow.particledrawing.runtime.CoverageShape
import work.nekow.particledrawing.runtime.CoverageBoundary
import work.nekow.particledrawing.runtime.Definition
import work.nekow.particledrawing.runtime.DefinitionSource
import work.nekow.particledrawing.runtime.DefinitionType
import work.nekow.particledrawing.runtime.EventFilter
import work.nekow.particledrawing.runtime.Frame
import work.nekow.particledrawing.runtime.GuardErrorPolicy
import work.nekow.particledrawing.runtime.GuardPolicy
import work.nekow.particledrawing.runtime.GuardScope
import work.nekow.particledrawing.runtime.GuardSpec
import work.nekow.particledrawing.runtime.GuardTarget
import work.nekow.particledrawing.runtime.InstanceMode
import work.nekow.particledrawing.runtime.InstanceQuery
import work.nekow.particledrawing.runtime.InstanceState
import work.nekow.particledrawing.runtime.InstantiateSpec
import work.nekow.particledrawing.runtime.LodPolicy
import work.nekow.particledrawing.runtime.MemberSource
import work.nekow.particledrawing.runtime.MemberUnit
import work.nekow.particledrawing.runtime.NameGlob
import work.nekow.particledrawing.runtime.OwnerPolicy
import work.nekow.particledrawing.runtime.OwnerRef
import work.nekow.particledrawing.runtime.OwnerStatus
import work.nekow.particledrawing.runtime.ParamType
import work.nekow.particledrawing.runtime.ParamValue
import work.nekow.particledrawing.runtime.ParamValues
import work.nekow.particledrawing.runtime.Pos3i
import work.nekow.particledrawing.runtime.QueryField
import work.nekow.particledrawing.runtime.RuntimeError
import work.nekow.particledrawing.runtime.RuntimeInputs
import work.nekow.particledrawing.runtime.RuntimeJson
import work.nekow.particledrawing.runtime.SampleFaces
import work.nekow.particledrawing.runtime.SampleMode
import work.nekow.particledrawing.runtime.SampleSpec
import work.nekow.particledrawing.runtime.VisibilityPolicy
import work.nekow.particledrawing.runtime.WorldEventType
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CompletableFuture
import kotlin.io.path.exists
import kotlin.io.path.readText

/** 运行时原子能力的命令入口：`/pdraw runtime ...`。 */
internal object RuntimeCommands {
    private val instanceVerbs = listOf("instance", "definition", "instantiate", "world", "event", "guard", "visibility", "lod", "budget", "metrics", "snapshot", "sample")

    fun tree(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("runtime")
            .requires(PlatformCompat.gamemastersOnly())
            .executes { usage(it.source) }
            .then(
                Commands.argument("args", StringArgumentType.greedyString())
                    .suggests { ctx, builder -> suggest(ctx.source, builder, ctx) }
                    .executes { ctx ->
                        try {
                            parse(CommandInput(StringArgumentType.getString(ctx, "args"), suggestionSource = ctx.source), ctx.source)()
                        } catch (error: CommandSyntaxException) {
                            work.nekow.particledrawing.command.CommandFailureReporter.log("runtime", error)
                            throw error
                        } catch (error: RuntimeException) {
                            work.nekow.particledrawing.command.CommandFailureReporter.report(ctx.source, "runtime", error)
                        }
                    },
            )

    private fun usage(source: CommandSourceStack): Int {
        source.reply({ translation("command.runtime.usage").component() })
        return 1
    }

    private fun suggest(
        source: CommandSourceStack,
        builder: SuggestionsBuilder,
        context: com.mojang.brigadier.context.CommandContext<CommandSourceStack>,
    ): CompletableFuture<Suggestions> {
        val forward = CommandInput(builder.remaining, suggesting = true, suggestionSource = source)
        try {
            parse(forward, source)
        } catch (_: CommandSyntaxException) {
            // 不完整输入由同一解析器给出候选
        } catch (_: RuntimeException) {
            // 保留出错位置前的候选
        }
        return forward.buildSuggestions(builder, context)
    }

    private fun parse(input: CommandInput, source: CommandSourceStack): () -> Int {
        val verb = input.choice(instanceVerbs)
        return when (verb) {
            "instance" -> instance(input, source)
            "definition" -> definition(input, source)
            "instantiate" -> instantiate(input, source)
            "world" -> world(input, source)
            "event" -> event(input, source)
            "guard" -> guard(input, source)
            "visibility" -> visibility(input, source)
            "lod" -> lod(input, source)
            "budget" -> budget(input, source)
            "metrics" -> metrics(input, source)
            "snapshot" -> snapshot(input, source)
            "sample" -> sample(input, source)
            else -> error("unreachable")
        }
    }

    // ── instance ────────────────────────────────────────────────────────────

    private fun instance(input: CommandInput, source: CommandSourceStack): () -> Int {
        return when (val op = input.choice(listOf("list", "inspect", "rename", "stop", "remove", "delete", "members", "member"))) {
            "list" -> {
                var state: InstanceState? = null
                var tag: String? = null
                var ownerFilter: OwnerRef? = null
                var limit = 32
                while (true) {
                    when {
                        input.take("state") -> {
                            val stateName = input.choice(InstanceState.entries.map { it.name.lowercase() })
                            state = InstanceState.entries.first { it.name.equals(stateName, ignoreCase = true) }
                        }
                        input.take("owner") -> ownerFilter = parseOwner(input, source)
                        input.take("tag") -> tag = input.value("tag")
                        input.take("limit") -> limit = input.integer("limit", 1, 256)
                        else -> break
                    }
                }
                input.finish()
                return {
                    val query = InstanceQuery(
                        dimension = RuntimeWorlds.dimension(source.level),
                        owner = ownerFilter,
                        states = state?.let { setOf(it) } ?: emptySet(),
                        tags = tag?.let { setOf(it) } ?: emptySet(),
                        limit = limit,
                    )
                    val records = RuntimeInstances.query(query)
                    if (records.isEmpty()) {
                        source.reply({ translation("command.runtime.instance.empty").component() })
                        0
                    } else {
                        for (record in records) {
                            source.reply({
                                translation(
                                    "command.runtime.instance.row",
                                    (record.name ?: record.id.toString().take(8)),
                                    record.id.toString(),
                                    record.state.name.lowercase(),
                                    record.members,
                                    record.definition?.toString() ?: "-",
                                    record.owner?.let(::describeOwner) ?: "-",
                                    record.priority,
                                ).component()
                            })
                        }
                        records.size
                    }
                }
            }
            "inspect" -> {
                val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
                input.finish()
                return {
                    val instance = lookup(source, name)
                    if (instance == null) {
                        source.replyFailure(translation("command.runtime.instance.missing", name).component())
                        0
                    } else {
                        val record = requireNotNull(RuntimeInstances.recordOf(instance.id))
                        val tier = instance.lodTracker?.tier?.name ?: "off"
                        source.reply({
                            translation(
                                "command.runtime.instance.inspect",
                                record.id.toString(),
                                record.name ?: "-",
                                record.state.name.lowercase(),
                                instance.mode.name.lowercase(),
                                instance.bindMode.name.lowercase(),
                                record.members,
                                instance.memberSources.size,
                                record.definition?.toString() ?: "-",
                                record.owner?.let(::describeOwner) ?: "-",
                                record.priority,
                                describeVisibility(instance.visibility),
                                tier,
                                instance.lastError?.let(::describeError) ?: "-",
                            ).component()
                        })
                        1
                    }
                }
            }
            "rename" -> {
                val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
                val next = input.name()
                input.finish()
                return {
                    val instance = lookup(source, name)
                    if (instance == null) {
                        source.replyFailure(translation("command.runtime.instance.missing", name).component())
                        0
                    } else {
                        val error = RuntimeInstances.rename(instance.id, next)
                        if (error != null) {
                            source.replyFailure(error.message().component())
                            0
                        } else {
                            source.reply({ translation("command.runtime.instance.renamed", next).component() })
                            1
                        }
                    }
                }
            }
            "stop", "remove", "delete" -> {
                val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
                input.finish()
                return {
                    val instance = lookup(source, name)
                    if (instance == null) {
                        source.replyFailure(translation("command.runtime.instance.missing", name).component())
                        0
                    } else {
                        val error = RuntimeInstances.stop(instance.id, remove = op != "stop")
                        if (error != null) {
                            source.replyFailure(error.message().component())
                            0
                        } else {
                            source.reply({ translation("command.runtime.instance.stopped", name, op).component() })
                            1
                        }
                    }
                }
            }
            "members" -> {
                val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
                val pattern = if (input.hasNext()) {
                    input.namePattern(instancesId(source, name)?.let { RuntimeInstances.memberRecords(it) }?.map { it.key } ?: emptyList())
                } else null
                input.finish()
                return {
                    val instance = lookup(source, name)
                    if (instance == null) {
                        source.replyFailure(translation("command.runtime.instance.missing", name).component())
                        0
                    } else {
                        val members = RuntimeInstances.memberRecords(instance.id)
                            .filter { pattern == null || NameGlob.matches(pattern.text, it.key) }
                        for (member in members.take(64)) {
                            source.reply({
                                translation(
                                    "command.runtime.member.row",
                                    member.key,
                                    member.state.name.lowercase(),
                                    member.sampleCount,
                                    member.sampleCountBound,
                                    member.params.entries.take(4).joinToString(" ") { "${it.key}=${it.value}" },
                                    member.lastError?.let(::describeError) ?: "-",
                                ).component()
                            })
                        }
                        source.reply({ translation("command.runtime.member.count", members.size).component() })
                        members.size
                    }
                }
            }
            "member" -> {
                val action = input.choice(listOf("add", "remove"))
                val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
                if (action == "add") {
                    val key = input.value("key")
                    if (!work.nekow.particledrawing.runtime.KeyedMemberSet.validKey(key)) input.invalid("valid member key", key)
                    input.expect("at")
                    val position = input.coordinates().getPosition(source).toCore()
                    val params = linkedMapOf<String, Double>()
                    while (input.take("param")) {
                        val field = input.name()
                        params[field] = input.number(field)
                    }
                    input.finish()
                    return {
                        val instance = lookup(source, name)
                        if (instance == null) {
                            source.replyFailure(translation("command.runtime.instance.missing", name).component())
                            0
                        } else {
                            val result = RuntimeInstances.addMember(
                                source.level,
                                instance.id,
                                work.nekow.particledrawing.runtime.SourceElement(key, position, params = params),
                            )
                            val error = result.error
                            if (error != null) {
                                source.replyFailure(error.message().component())
                                0
                            } else {
                                source.reply({ translation("command.runtime.member.added", key).component() })
                                1
                            }
                        }
                    }
                } else {
                    val pattern = input.namePattern(instancesId(source, name)?.let { RuntimeInstances.memberRecords(it) }?.map { it.key } ?: emptyList())
                    input.finish()
                    return {
                        val instance = lookup(source, name)
                        if (instance == null) {
                            source.replyFailure(translation("command.runtime.instance.missing", name).component())
                            0
                        } else {
                            val (removed, errors) = RuntimeInstances.removeMembers(instance.id, pattern.text)
                            if (errors.isNotEmpty()) {
                                source.replyFailure(errors.first().message().component())
                                0
                            } else {
                                source.reply({ translation("command.runtime.member.removed", removed).component() })
                                removed
                            }
                        }
                    }
                }
            }
            else -> error("unreachable")
        }
    }

    private fun instancesId(source: CommandSourceStack, name: String): UUID? = lookup(source, name)?.id

    // ── definition ──────────────────────────────────────────────────────────

    private fun definition(input: CommandInput, source: CommandSourceStack): () -> Int {
        return when (val op = input.choice(listOf("save", "list", "inspect", "delete", "reload"))) {
            "save" -> {
                val name = definitionId(input.value("name"))
                val params = ArrayList<work.nekow.particledrawing.runtime.ParamSpec>()
                val dependencies = ArrayList<ResourceId>()
                while (true) {
                    when {
                        input.take("param") -> params += parseParamSpec(input)
                        input.take("depends") -> dependencies += definitionId(input.value("depends"))
                        else -> break
                    }
                }
                val fromEmitter = if (input.take("from")) {
                    input.expect("emitter")
                    input.name()
                } else null
                val command = if (fromEmitter == null) {
                    input.expect("command")
                    input.consumeRemaining()
                } else null
                input.finish()
                return {
                    val schema = work.nekow.particledrawing.runtime.ParamSchema(params)
                    val definition = if (fromEmitter != null) {
                        Definition(
                            name, DefinitionType.RECIPE, DefinitionSource.Reference("emitter", fromEmitter),
                            tags = setOf("emitter"), params = schema, dependencies = dependencies,
                        )
                    } else {
                        Definition(
                            name, DefinitionType.COMMAND, DefinitionSource.Command(requireNotNull(command)),
                            params = schema, dependencies = dependencies, tags = setOf("command"),
                        )
                    }
                    val error = RuntimeDefinitions.save(definition)
                    if (error != null) {
                        source.replyFailure(error.message().component())
                        0
                    } else {
                        val replayError = if (fromEmitter == null && command != null) {
                            runCatching { source.server.commands.dispatcher.execute(command, source) }.exceptionOrNull()
                        } else null
                        if (replayError != null) {
                            // 定义已经写入，但回放命令失败：必须把原因报给执行者，不能只回“已保存”。
                            work.nekow.particledrawing.command.CommandFailureReporter.report(
                                source, "runtime definition replay", replayError,
                            )
                            0
                        } else {
                            source.reply({ translation("command.runtime.definition.saved", name.toString()).component() })
                            1
                        }
                    }
                }
            }
            "list" -> {
                input.finish()
                return {
                    val names = RuntimeDefinitions.names()
                    if (names.isEmpty()) {
                        source.reply({ translation("command.runtime.definition.empty").component() })
                        0
                    } else {
                        names.forEach { definition ->
                            val record = RuntimeDefinitions.get(definition)
                            source.reply({
                                translation(
                                    "command.runtime.definition.row",
                                    definition.toString(),
                                    record?.type?.label ?: "-",
                                    record?.revision ?: 0,
                                    record?.source?.display()?.take(80) ?: "-",
                                ).component()
                            })
                        }
                        names.size
                    }
                }
            }
            "inspect" -> {
                val name = definitionId(input.value("name", RuntimeDefinitions.names().map { it.toString() }))
                input.finish()
                return {
                    val record = RuntimeDefinitions.get(name)
                    if (record == null) {
                        source.replyFailure(translation("command.runtime.definition.missing", name.toString()).component())
                        0
                    } else {
                        source.reply({
                            translation(
                                "command.runtime.definition.inspect",
                                record.id.toString(), record.type.label, record.revision,
                                record.source.display(),
                                record.dependencies.joinToString(",") { it.toString() }.ifEmpty { "-" },
                                record.params.params.joinToString(" ") { "${it.name}:${it.type.label}" }.ifEmpty { "-" },
                            ).component()
                        })
                        1
                    }
                }
            }
            "delete" -> {
                val name = definitionId(input.value("name", RuntimeDefinitions.names().map { it.toString() }))
                input.finish()
                return {
                    val error = RuntimeDefinitions.remove(name)
                    if (error != null) {
                        source.replyFailure(error.message().component())
                        0
                    } else {
                        source.reply({ translation("command.runtime.definition.deleted", name.toString()).component() })
                        1
                    }
                }
            }
            "reload" -> {
                input.finish()
                return {
                    val error = RuntimeDefinitions.reload(source.server)
                    if (error != null) {
                        source.replyFailure(error.message().component())
                        0
                    } else {
                        for (level in source.server.allLevels) {
                            RuntimeInstances.reconcile(level, work.nekow.particledrawing.runtime.ReconcileTrigger.RELOAD)
                        }
                        val replayFailures = RuntimeDefinitions.replayFailureCount()
                        if (replayFailures > 0) {
                            source.replyFailure(
                                translation("command.runtime.definition.replay_failed", replayFailures).component(),
                            )
                            0
                        } else {
                            source.reply({ translation("command.runtime.definition.reloaded").component() })
                            1
                        }
                    }
                }
            }
            else -> error("unreachable")
        }
    }

    // ── instantiate ─────────────────────────────────────────────────────────

    private fun instantiate(input: CommandInput, source: CommandSourceStack): () -> Int {
        val definitionName = definitionId(input.value("definition", RuntimeDefinitions.names().map { it.toString() }))
        input.expect("as")
        val name = input.name()
        var owner: OwnerRef? = null
        var anchor: AnchorSpec? = null
        var sourceSpec: MemberSource = MemberSource.One(
            work.nekow.particledrawing.runtime.SourceElement("owner", source.position.toCore()),
        )
        var unit = MemberUnit.ELEMENT
        var bindMode = BindMode.NONE
        var mode = InstanceMode.STANDARD
        var priority = 0
        var policy = OwnerPolicy.RETAIN
        var sampling = SampleSpec()
        var visibility: VisibilityPolicy = VisibilityPolicy.DEFAULT
        var lod: LodPolicy? = null
        val params = linkedMapOf<String, ParamValue>()
        val tags = linkedSetOf<String>()
        var dryRun = false
        while (true) {
            when {
                input.take("at") -> {
                    anchor = AnchorSpec.Fixed(input.coordinates().getPosition(source).toCore())
                }
                input.take("owner") -> owner = parseOwner(input, source)
                input.take("from") -> {
                    sourceSpec = parseSourceSet(input, source)
                }
                input.take("unit") -> {
                    val value = input.choice(MemberUnit.entries.map { it.name.lowercase() })
                    unit = MemberUnit.parse(value) ?: unit
                }
                input.take("bind") -> {
                    val value = input.choice(BindMode.entries.map { it.name.lowercase() })
                    bindMode = BindMode.parse(value) ?: bindMode
                }
                input.take("mode") -> {
                    val value = input.choice(listOf("standard", "instanced", "synced"))
                    mode = InstanceMode.entries.first { it.name.equals(value, ignoreCase = true) }
                }
                input.take("sample") -> {
                    val value = input.choice(SampleMode.entries.map { it.name.lowercase() })
                    sampling = sampling.copy(mode = SampleMode.parse(value) ?: SampleMode.RECIPE)
                }
                input.take("footprint") -> sampling = sampling.copy(footprint = input.number("footprint"))
                input.take("max_gap") -> sampling = sampling.copy(maxGap = input.number("max_gap"))
                input.take("boundary") -> {
                    val value = input.choice(listOf("none", "include", "exclude"))
                    sampling = sampling.copy(boundary = CoverageBoundary.parse(value) ?: CoverageBoundary.NONE)
                }
                input.take("faces") -> {
                    val value = input.choice(listOf("exposed", "all"))
                    sampling = sampling.copy(faces = SampleFaces.parse(value) ?: SampleFaces.EXPOSED)
                }
                input.take("sample_limit") -> sampling = sampling.copy(perMemberLimit = input.integer("sample_limit", 1, 8192))
                input.take("bind_limit") -> sampling = sampling.copy(bindLimit = input.integer("bind_limit", 1, 4096))
                input.take("param") -> {
                    val field = input.name(RuntimeDefinitions.get(definitionName)?.params?.params?.map { it.name } ?: emptyList())
                    val paramSpec = RuntimeDefinitions.get(definitionName)?.params?.params?.firstOrNull { it.name == field }
                    params[field] = when (paramSpec?.type ?: ParamType.NUMBER) {
                        ParamType.NUMBER -> ParamValue.Number(input.number(field))
                        ParamType.BOOL -> ParamValue.Flag(input.boolean())
                        ParamType.VEC3 -> ParamValue.Vector(input.number("x"), input.number("y"), input.number("z"))
                        ParamType.COLOR -> ParamValue.Color(
                            input.number("r").toFloat(), input.number("g").toFloat(),
                            input.number("b").toFloat(), input.number("a").toFloat(),
                        )
                        ParamType.ENUM, ParamType.KEY -> ParamValue.Text(input.value(field))
                    }
                }
                input.take("tag") -> tags += input.name()
                input.take("priority") -> priority = input.integer("priority", -1024, 1024)
                input.take("policy") -> {
                    val value = input.choice(OwnerPolicy.entries.map { it.name.lowercase() })
                    policy = OwnerPolicy.entries.first { it.name.equals(value, ignoreCase = true) }
                }
                input.take("visibility") -> visibility = parseVisibility(input)
                input.take("lod") -> {
                    input.expect("full")
                    val full = input.number("full")
                    input.expect("reduced")
                    val reduced = input.number("reduced")
                    input.expect("frozen")
                    val frozen = input.number("frozen")
                    lod = LodPolicy(full, reduced, frozen)
                }
                input.take("dryrun") -> dryRun = true
                else -> break
            }
        }
        input.finish()
        val spec = InstantiateSpec(
            definition = definitionName,
            source = sourceSpec,
            unit = unit,
            bindMode = bindMode,
            mode = mode,
            params = params,
            tags = tags,
            priority = priority,
            owner = owner,
            anchor = anchor,
            ownerPolicy = policy,
            scope = work.nekow.particledrawing.runtime.RuntimeScope(dimension = RuntimeWorlds.dimension(source.level)),
            sampling = sampling,
            visibility = visibility,
            lodPolicy = lod,
        )
        return {
            val outcome = RuntimeInstances.instantiate(source.level, spec, name, dryRun)
            if (!outcome.result.ok) {
                for (error in outcome.result.errors.take(4)) source.replyFailure(error.message().component())
                0
            } else if (dryRun) {
                source.reply({ translation("command.runtime.instantiate.dryrun", outcome.members).component() })
                1
            } else {
                source.reply({
                    translation(
                        "command.runtime.instantiate.done",
                        outcome.id?.toString() ?: "-",
                        outcome.members,
                        outcome.bound,
                        outcome.samples,
                    ).component()
                })
                1
            }
        }
    }

    // ── world ───────────────────────────────────────────────────────────────

    private fun world(input: CommandInput, source: CommandSourceStack): () -> Int {
        return when (val op = input.choice(listOf("point", "region"))) {
            "point" -> {
                val position = input.coordinates().getPosition(source).toCore()
                input.finish()
                return {
                    val result = RuntimeWorlds.pointAt(
                        source.level, position,
                        setOf(QueryField.LOADED, QueryField.BLOCK_ID, QueryField.BLOCK_LIGHT, QueryField.SKY_LIGHT, QueryField.SOLID, QueryField.IN_FLUID),
                    )
                    source.reply({
                        translation(
                            "command.runtime.world.point",
                            result.loaded,
                            result.blockId?.toString() ?: "-",
                            result.blockLight,
                            result.skyLight,
                            result.solid,
                            result.inFluid,
                        ).component()
                    })
                    1
                }
            }
            "region" -> {
                val from = input.coordinates().getPosition(source).toCore()
                input.expect("to")
                val to = input.coordinates().getPosition(source).toCore()
                val matcher = if (input.take("where")) parseMatcher(input) else null
                val limit = if (input.take("limit")) input.integer("limit", 1, 8192) else 256
                val order = if (input.take("nearest")) work.nekow.particledrawing.runtime.ScanOrder.NEAREST_FIRST
                else work.nekow.particledrawing.runtime.ScanOrder.ROW_MAJOR
                input.finish()
                return {
                    val spec = work.nekow.particledrawing.runtime.RegionQuerySpec(
                        RuntimeWorlds.dimension(source.level),
                        work.nekow.particledrawing.runtime.RuntimeBox.between(Pos3i.containing(from), Pos3i.containing(to)),
                        matcher, limit, order, from,
                    )
                    val result = RuntimeWorlds.regionAt(source.level, spec)
                    source.reply({
                        translation(
                            "command.runtime.world.region",
                            result.cells.size, result.scanned, result.loaded, result.truncated,
                        ).component()
                    })
                    result.cells.size
                }
            }
            else -> error("unreachable")
        }
    }

    // ── event ───────────────────────────────────────────────────────────────

    private fun event(input: CommandInput, source: CommandSourceStack): () -> Int {
        return when (val op = input.choice(listOf("subscribe", "unsubscribe", "list", "emit"))) {
            "subscribe" -> {
                val typeText = input.choice(WorldEventType.BUILTIN.map { it.label } + listOf("custom"))
                val customKey = if (typeText == "custom") {
                    val raw = if (input.take("key")) input.value("key") else input.value("custom event")
                    ResourceId.parse(raw)
                } else null
                val types = if (customKey != null) setOf(WorldEventType.CUSTOM) else setOf(
                    WorldEventType.BUILTIN.first { it.label == typeText },
                )
                var condition: CompiledCondition? = null
                var once = false
                var priority = 0
                var label = ""
                while (true) {
                    when {
                        input.take("where") -> {
                            val compiled = CompiledCondition.compile(input.formula("where"))
                            if (compiled.usedInputs.any { it in RuntimeInputs.MEMBER_INPUTS }) {
                                throw work.nekow.particledrawing.i18n.LocalizedArgumentException(
                                    translation("command.runtime.event.member_scope"),
                                )
                            }
                            condition = compiled
                        }
                        input.take("once") -> once = true
                        input.take("priority") -> priority = input.integer("priority", -1024, 1024)
                        input.take("label") -> label = input.name()
                        else -> break
                    }
                }
                if (label.isEmpty()) label = "cmd:${source.textName}"
                input.finish()
                return {
                    val id = RuntimeEvents.subscribe(
                        EventFilter(types = types, condition = condition, customKeys = customKey?.let(::setOf) ?: emptySet()),
                        once, priority, label,
                    ) { event ->
                        source.reply({
                            translation(
                                "command.runtime.event.fired", event.type.label,
                                event.customKey?.toString() ?: event.dimension.toString(),
                                event.position?.let { "${it.x},${it.y},${it.z}" } ?: "-",
                            ).component()
                        })
                    }
                    if (id == null) {
                        source.replyFailure(translation("command.runtime.event.limit").component())
                        0
                    } else {
                        source.reply({ translation("command.runtime.event.subscribed", id.toString(), label).component() })
                        1
                    }
                }
            }
            "unsubscribe" -> {
                val pattern = input.namePattern(RuntimeEvents.subscriptions().map { it.label })
                input.finish()
                return {
                    var removed = 0
                    for (subscription in RuntimeEvents.subscriptions()) {
                        if (NameGlob.matches(pattern.text, subscription.label) ||
                            NameGlob.matches(pattern.text, subscription.id.toString())
                        ) {
                            if (RuntimeEvents.unsubscribe(subscription.id)) removed++
                        }
                    }
                    if (removed == 0) {
                        source.replyFailure(translation("command.runtime.event.missing", pattern.text).component())
                        0
                    } else {
                        source.reply({ translation("command.runtime.event.unsubscribed", removed).component() })
                        removed
                    }
                }
            }
            "list" -> {
                input.finish()
                return {
                    val subscriptions = RuntimeEvents.subscriptions()
                    if (subscriptions.isEmpty()) {
                        source.reply({ translation("command.runtime.event.empty").component() })
                        0
                    } else {
                        for (subscription in subscriptions) {
                            source.reply({
                                translation(
                                    "command.runtime.event.row",
                                    subscription.id.toString().take(8),
                                    subscription.label,
                                    subscription.filter.types.joinToString(",") { it.label }.ifEmpty { "*" },
                                    if (subscription.once) "once" else "each",
                                    subscription.priority,
                                ).component()
                            })
                        }
                        subscriptions.size
                    }
                }
            }
            "emit" -> {
                val key = ResourceId.parse(input.value("key"))
                var position: Vec3? = null
                val payload = linkedMapOf<String, Double>()
                while (true) {
                    when {
                        input.take("at") -> position = input.coordinates().getPosition(source).toCore()
                        input.take("payload") -> {
                            val field = input.name()
                            payload[field] = input.number(field)
                        }
                        else -> break
                    }
                }
                input.finish()
                return {
                    val report = RuntimeEvents.emitCustom(key, RuntimeWorlds.dimension(source.level), position, payload = payload)
                    if (report.errors.isNotEmpty()) {
                        val first = report.errors.first()
                        source.replyFailure(
                            translation(
                                "command.runtime.event.errors", report.errors.size, first.label, first.message,
                            ).component(),
                        )
                        0
                    } else {
                        source.reply({
                            translation("command.runtime.event.emitted", report.delivered, report.matched).component()
                        })
                        1
                    }
                }
            }
            else -> error("unreachable")
        }
    }

    // ── guard ───────────────────────────────────────────────────────────────

    private fun guard(input: CommandInput, source: CommandSourceStack): () -> Int {
        return when (val op = input.choice(listOf("add", "list", "remove"))) {
            "add" -> {
                val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
                val memberPattern = if (input.take("member")) {
                    input.namePattern(instancesId(source, name)?.let { RuntimeInstances.memberRecords(it) }?.map { it.key } ?: emptyList())
                } else null
                val kind = input.choice(listOf("keep", "retire"))
                if (kind == "keep") input.expect("while") else input.expect("when")
                val conditionText = input.formula("condition")
                var cadence = 0
                var once = false
                var grace = 0
                var fade = 0
                var policy = GuardPolicy.REMOVE
                var onError = GuardErrorPolicy.IGNORE
                val events = linkedSetOf<WorldEventType>()
                while (true) {
                    when {
                        input.take("cadence") -> cadence = input.integer("cadence", 1, 1_000_000)
                        input.take("grace") -> grace = input.integer("grace", 0, 1_000_000)
                        input.take("fade") -> fade = input.integer("fade", 1, 1_000_000)
                        input.take("once") -> once = true
                        input.take("remove") -> policy = GuardPolicy.REMOVE
                        input.take("stop") -> policy = GuardPolicy.STOP
                        input.take("on_error") -> {
                            val value = input.choice(listOf("ignore", "stop", "remove", "fail"))
                            onError = GuardErrorPolicy.entries.first { it.name.equals(value, ignoreCase = true) }
                        }
                        input.take("on") -> {
                            val eventName = input.choice(WorldEventType.BUILTIN.map { it.label })
                            events += WorldEventType.parse(eventName) ?: input.invalid("event type", eventName)
                        }
                        else -> break
                    }
                }
                input.finish()
                return {
                    val instance = lookup(source, name)
                    if (instance == null) {
                        source.replyFailure(translation("command.runtime.instance.missing", name).component())
                        0
                    } else if (cadence == 0 && events.isEmpty()) {
                        source.replyFailure(translation("command.runtime.guard.trigger").component())
                        0
                    } else if (fade > 0 && memberPattern == null) {
                        source.replyFailure(translation("command.runtime.guard.fade_scope").component())
                        0
                    } else {
                        // 条件里可以直接引用实例参数，编译时把参数名加入闭合输入。
                        val compiled = runCatching { CompiledCondition.compile(conditionText, instance.params.keys) }
                        if (compiled.isFailure) {
                            source.replyFailure(
                                translation("command.runtime.guard.condition", compiled.exceptionOrNull()?.message ?: "").component(),
                            )
                            0
                        } else {
                            val condition = compiled.getOrThrow()
                            if (memberPattern == null && condition.usedInputs.any { it in RuntimeInputs.MEMBER_INPUTS }) {
                                throw work.nekow.particledrawing.i18n.LocalizedArgumentException(
                                    translation("command.runtime.guard.member_scope"),
                                )
                            }
                            val spec = GuardSpec(
                                id = UUID.randomUUID(),
                                scope = if (memberPattern == null) GuardScope.INSTANCE else GuardScope.MEMBER,
                                target = memberPattern?.let { GuardTarget.Member(instance.id, it.text) } ?: GuardTarget.Instance(instance.id),
                                keepWhile = if (kind == "keep") condition else null,
                                retireWhen = if (kind == "retire") condition else null,
                                cadenceTicks = cadence,
                                onEvents = events,
                                graceTicks = grace,
                                fadeTicks = fade,
                                once = once,
                                policy = policy,
                                onError = onError,
                                label = "${instance.id}:$name",
                            )
                            val error = RuntimeInstances.addGuard(spec)
                            if (error != null) {
                                source.replyFailure(error.message().component())
                                0
                            } else {
                                source.reply({ translation("command.runtime.guard.added", spec.id.toString().take(8)).component() })
                                1
                            }
                        }
                    }
                }
            }
            "list" -> {
                val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
                input.finish()
                return {
                    val instance = lookup(source, name)
                    if (instance == null) {
                        source.replyFailure(translation("command.runtime.instance.missing", name).component())
                        0
                    } else {
                        val specs = RuntimeInstances.guardSpecs(instance.id)
                        if (specs.isEmpty()) {
                            source.reply({ translation("command.runtime.guard.empty").component() })
                            0
                        } else {
                            for (spec in specs) {
                                source.reply({
                                    translation(
                                        "command.runtime.guard.row",
                                        spec.id.toString().take(8),
                                        spec.scope.name.lowercase(),
                                        spec.conditionText(),
                                        spec.cadenceTicks,
                                        spec.onEvents.joinToString(",") { it.label }.ifEmpty { "-" },
                                        spec.policy.name.lowercase(),
                                    ).component()
                                })
                            }
                            specs.size
                        }
                    }
                }
            }
            "remove" -> {
                val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
                val pattern = input.namePattern(instancesId(source, name)?.let { RuntimeInstances.guardSpecs(it) }?.map { it.id.toString() } ?: emptyList())
                input.finish()
                return {
                    val instance = lookup(source, name)
                    if (instance == null) {
                        source.replyFailure(translation("command.runtime.instance.missing", name).component())
                        0
                    } else {
                        val removed = RuntimeInstances.removeGuard(instance.id, pattern.text)
                        if (removed == 0) {
                            source.replyFailure(translation("command.runtime.guard.missing", pattern.text).component())
                            0
                        } else {
                            source.reply({ translation("command.runtime.guard.removed", removed).component() })
                            removed
                        }
                    }
                }
            }
            else -> error("unreachable")
        }
    }

    private fun GuardSpec.conditionText(): String =
        (keepWhile ?: retireWhen)?.source ?: "-"

    // ── visibility / lod / budget / metrics ────────────────────────────────

    private fun visibility(input: CommandInput, source: CommandSourceStack): () -> Int {
        val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
        val policy = parseVisibility(input)
        input.finish()
        return {
            val instance = lookup(source, name)
            if (instance == null) {
                source.replyFailure(translation("command.runtime.instance.missing", name).component())
                0
            } else {
                val error = RuntimeInstances.setVisibility(instance.id, policy)
                if (error != null) {
                    source.replyFailure(error.message().component())
                    0
                } else {
                    source.reply({ translation("command.runtime.visibility.set", describeVisibility(policy)).component() })
                    1
                }
            }
        }
    }

    private fun lod(input: CommandInput, source: CommandSourceStack): () -> Int {
        val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
        if (input.take("off")) {
            input.finish()
            return {
                val instance = lookup(source, name)
                if (instance == null) {
                    source.replyFailure(translation("command.runtime.instance.missing", name).component())
                    0
                } else {
                    RuntimeInstances.setLodPolicy(instance.id, null)
                    source.reply({ translation("command.runtime.lod.off").component() })
                    1
                }
            }
        }
        input.expect("full")
        val full = input.number("full")
        input.expect("reduced")
        val reduced = input.number("reduced")
        input.expect("frozen")
        val frozen = input.number("frozen")
        val hysteresis = if (input.take("hysteresis")) input.number("hysteresis") else 4.0
        input.finish()
        return {
            val instance = lookup(source, name)
            if (instance == null) {
                source.replyFailure(translation("command.runtime.instance.missing", name).component())
                0
            } else {
                RuntimeInstances.setLodPolicy(instance.id, LodPolicy(full, reduced, frozen, hysteresis = hysteresis))
                source.reply({ translation("command.runtime.lod.set", full, reduced, frozen).component() })
                1
            }
        }
    }

    private fun budget(input: CommandInput, source: CommandSourceStack): () -> Int {
        return when (val op = input.choice(listOf("set", "list", "remove"))) {
            "set" -> {
                val scopeName = input.choice(work.nekow.particledrawing.runtime.BudgetScope.entries.map { entry -> entry.name.lowercase() })
                val scope = work.nekow.particledrawing.runtime.BudgetScope.entries.first {
                    it.name.equals(scopeName, ignoreCase = true)
                }
                val id = input.value("id")
                val resourceName = input.choice(work.nekow.particledrawing.runtime.RuntimeResource.entries.map { entry -> entry.name.lowercase() })
                val resource = work.nekow.particledrawing.runtime.RuntimeResource.entries.first {
                    it.name.equals(resourceName, ignoreCase = true)
                }
                val amount = input.integer("amount", 0, Int.MAX_VALUE)
                val priority = if (input.take("priority")) input.integer("priority", -1024, 1024) else 0
                val weight = if (input.take("weight")) input.number("weight") else 1.0
                input.finish()
                return {
                    RuntimeServer.budget.configure(scope, id, resource, amount.toLong(), priority, weight)
                    source.reply({ translation("command.runtime.budget.set", scope.name.lowercase(), id, resource.name.lowercase(), amount).component() })
                    1
                }
            }
            "list" -> {
                input.finish()
                return {
                    val status = RuntimeServer.budget.status()
                    if (status.isEmpty()) {
                        source.reply({ translation("command.runtime.budget.empty").component() })
                        0
                    } else {
                        for (entry in status) {
                            source.reply({
                                translation(
                                    "command.runtime.budget.row",
                                    entry.key.scope.name.lowercase(), entry.key.id, entry.key.resource.name.lowercase(),
                                    entry.limit, entry.used, entry.quota, entry.priority, entry.weight,
                                ).component()
                            })
                        }
                        status.size
                    }
                }
            }
            "remove" -> {
                val scopeName = input.choice(work.nekow.particledrawing.runtime.BudgetScope.entries.map { entry -> entry.name.lowercase() })
                val scope = work.nekow.particledrawing.runtime.BudgetScope.entries.first {
                    it.name.equals(scopeName, ignoreCase = true)
                }
                val id = input.value("id")
                input.finish()
                return {
                    val removed = RuntimeServer.budget.removeScope(scope, id)
                    source.reply({ translation("command.runtime.budget.removed", removed).component() })
                    removed
                }
            }
            else -> error("unreachable")
        }
    }

    private fun metrics(input: CommandInput, source: CommandSourceStack): () -> Int {
        val scope = if (input.take("global")) {
            "global"
        } else if (input.take("instance")) {
            val name = input.name(RuntimeInstances.records().mapNotNull { it.name })
            val instance = lookup(source, name)
            if (instance == null) return {
                source.replyFailure(translation("command.runtime.instance.missing", name).component())
                0
            }
            "instance:${instance.id}"
        } else {
            input.take("dimension")
            "dimension:${RuntimeWorlds.dimension(source.level)}"
        }
        input.finish()
        return {
            val snapshot = RuntimeServer.metrics.snapshot(scope)
            if (snapshot.counters.isEmpty() && snapshot.gauges.isEmpty() && snapshot.timings.isEmpty()) {
                source.reply({ translation("command.runtime.metrics.empty").component() })
                0
            } else {
                snapshot.counters.forEach { (key, value) -> source.reply({ translation("command.runtime.metrics.counter", scope, key, value).component() }) }
                snapshot.gauges.forEach { (key, value) -> source.reply({ translation("command.runtime.metrics.gauge", scope, key, value).component() }) }
                snapshot.timings.forEach { (key, value) ->
                    source.reply({
                        translation(
                            "command.runtime.metrics.timing", scope, key, value.averageNanos / 1000, value.maxNanos / 1000,
                        ).component()
                    })
                }
                snapshot.counters.size
            }
        }
    }

    // ── snapshot ────────────────────────────────────────────────────────────

    private fun snapshot(input: CommandInput, source: CommandSourceStack): () -> Int {
        return when (val op = input.choice(listOf("save", "list", "restore"))) {
            "save" -> {
                val name = if (input.hasNext()) input.name() else "manual_${System.currentTimeMillis() / 1000}"
                input.finish()
                return {
                    val path = RuntimeServer.snapshotFile(name)
                    if (path == null) {
                        source.replyFailure(translation("command.runtime.snapshot.disabled").component())
                        0
                    } else {
                        val fileError = runCatching {
                            Files.createDirectories(path.parent)
                            Files.writeString(path, RuntimeJson.encodeSnapshots(RuntimeInstances.snapshots()))
                        }.exceptionOrNull()
                        if (fileError != null) {
                            work.nekow.particledrawing.command.CommandFailureReporter.report(
                                source, "runtime snapshot save", fileError,
                            )
                        } else {
                            val definitionError = RuntimeDefinitions.saveToDisk(source.server)
                            if (definitionError != null) {
                                source.replyFailure(
                                    translation(
                                        "command.runtime.snapshot.definitions_failed",
                                        path.toString(),
                                        definitionError.detail ?: definitionError.code.name,
                                    ).component(),
                                )
                                0
                            } else {
                                source.reply({ translation("command.runtime.snapshot.saved", path.toString()).component() })
                                1
                            }
                        }
                    }
                }
            }
            "list" -> {
                input.finish()
                return {
                    val names = RuntimeServer.listSnapshotFiles()
                    if (names.isEmpty()) {
                        source.reply({ translation("command.runtime.snapshot.empty").component() })
                        0
                    } else {
                        source.reply({ translation("command.runtime.snapshot.list", names.joinToString(", ")).component() })
                        names.size
                    }
                }
            }
            "restore" -> {
                val name = input.name(RuntimeServer.listSnapshotFiles())
                input.finish()
                return {
                    val path = RuntimeServer.snapshotFile(name)
                    if (path == null || !path.exists()) {
                        source.replyFailure(translation("command.runtime.snapshot.missing", name).component())
                        0
                    } else {
                        val restored = runCatching {
                            RuntimeInstances.restoreFromSnapshots(RuntimeJson.decodeSnapshots(path.readText()))
                        }
                        restored.fold(
                            onSuccess = { count ->
                                RuntimeInstances.onLevelLoad(source.level)
                                source.reply({ translation("command.runtime.snapshot.restored", count).component() })
                                count
                            },
                            onFailure = { error ->
                                source.replyFailure(translation("command.runtime.snapshot.failed", error.message ?: "").component())
                                0
                            },
                        )
                    }
                }
            }
            else -> error("unreachable")
        }
    }

    // ── sample ──────────────────────────────────────────────────────────────

    private fun sample(input: CommandInput, source: CommandSourceStack): () -> Int {
        input.expect("coverage")
        val shape = when (val kind = input.choice(listOf("line", "box", "sphere", "disc"))) {
            "line" -> {
                val from = input.coordinates().getPosition(source).toCore()
                input.expect("to")
                CoverageShape.Line(from, input.coordinates().getPosition(source).toCore())
            }
            "box" -> {
                val from = input.coordinates().getPosition(source).toCore()
                input.expect("to")
                CoverageShape.BoxSurface(from, input.coordinates().getPosition(source).toCore())
            }
            "sphere" -> {
                val center = input.coordinates().getPosition(source).toCore()
                input.expect("radius")
                CoverageShape.Sphere(center, input.number("radius"))
            }
            "disc" -> {
                val center = input.coordinates().getPosition(source).toCore()
                input.expect("radius")
                CoverageShape.Disc(center, Vec3(0.0, 1.0, 0.0), input.number("radius"))
            }
            else -> error("unreachable")
        }
        var footprint = 0.2
        var maxGap: Double? = null
        var boundary = CoverageBoundary.NONE
        var limit = 4096
        while (true) {
            when {
                input.take("footprint") -> footprint = input.number("footprint")
                input.take("max_gap") -> maxGap = input.number("max_gap")
                input.take("boundary") -> {
                    val value = input.choice(listOf("none", "include", "exclude"))
                    boundary = CoverageBoundary.entries.first { it.name.equals(value, ignoreCase = true) }
                }
                input.take("limit") -> limit = input.integer("limit", 1, 8192)
                else -> break
            }
        }
        input.finish()
        return {
            val result = CoverageSampler.sample(CoverageRequest(shape, footprint, maxGap, boundary, seed = 0, limit = limit))
            source.reply({
                translation(
                    "command.runtime.sample.coverage",
                    result.samples.size, result.actualGap, result.recommendedSize, result.coverage, result.boundarySamples, result.truncated,
                ).component()
            })
            result.samples.size
        }
    }

    // ── 解析辅助 ────────────────────────────────────────────────────────────

    private fun lookup(source: CommandSourceStack, token: String): RuntimeInstances.ServerInstance? {
        val id = runCatching { UUID.fromString(token) }.getOrNull()
        if (id != null) RuntimeInstances.find(id)?.let { return it }
        return RuntimeInstances.find(source.level, token)
    }

    private fun memberRecordsIfAny(name: String): List<work.nekow.particledrawing.runtime.MemberRecord> =
        lookupAny(name)?.let { RuntimeInstances.memberRecords(it.id) } ?: emptyList()

    private fun lookupAny(name: String): RuntimeInstances.ServerInstance? =
        RuntimeInstances.records().firstOrNull { it.name == name }?.let { RuntimeInstances.find(it.id) }

    private fun definitionId(token: String): ResourceId =
        if (token.contains(':')) ResourceId.parse(token) else ResourceId("particledrawing", token)

    private fun parseSourceSet(input: CommandInput, source: CommandSourceStack): MemberSource {
        return when (val kind = input.choice(listOf("block", "region", "pointset", "entities", "entity"))) {
            "block" -> {
                val position = input.coordinates().getPosition(source).toCore()
                val blockPos = net.minecraft.core.BlockPos.containing(position.toMinecraft())
                val blockId = RuntimeWorlds.blockId(source.level.getBlockState(blockPos))
                MemberSource.One(
                    work.nekow.particledrawing.runtime.SourceElement(
                        Pos3i.containing(position).packed(), position,
                        tags = blockId?.let { setOf(it.toString()) } ?: emptySet(),
                        type = blockId,
                        blockId = blockId,
                    ),
                )
            }
            "region" -> {
                val from = input.coordinates().getPosition(source).toCore()
                input.expect("to")
                val to = input.coordinates().getPosition(source).toCore()
                var matcher = BlockMatcher.ANY
                var limit = 4096
                var keyPattern = "{x},{y},{z}"
                while (true) {
                    when {
                        input.take("where") -> matcher = parseMatcher(input)
                        input.take("limit") -> limit = input.integer("limit", 1, 4096)
                        input.take("key") -> keyPattern = input.value("key")
                        else -> break
                    }
                }
                MemberSource.Region(
                    RuntimeWorlds.dimension(source.level),
                    Pos3i.containing(from), Pos3i.containing(to),
                    matcher, keyPattern, limit,
                )
            }
            "pointset" -> {
                val name = input.name(work.nekow.particledrawing.api.PointSets.names(source.level))
                val keyPattern = if (input.take("key")) input.value("key") else "{index}"
                MemberSource.NamedSet(RuntimeWorlds.dimension(source.level), name, keyPattern)
            }
            "entities", "entity" -> {
                var radius = 64.0
                var type: ResourceId? = null
                var limit = 256
                var keyPattern = "{uuid}"
                while (true) {
                    when {
                        input.take("radius") -> radius = input.number("radius")
                        input.take("type") -> type = ResourceId.parse(input.value("type"))
                        input.take("limit") -> limit = input.integer("limit", 1, 1024)
                        input.take("key") -> keyPattern = input.value("key")
                        else -> break
                    }
                }
                MemberSource.Entities(
                    RuntimeWorlds.dimension(source.level), source.position.toCore(), radius, type,
                    keyPattern = keyPattern, limit = limit,
                )
            }
            else -> error("unreachable")
        }
    }

    private fun parseParamSpec(input: CommandInput): work.nekow.particledrawing.runtime.ParamSpec {
        val name = input.name()
        val typeName = input.choice(ParamType.entries.map { it.label })
        val type = ParamType.parse(typeName) ?: ParamType.NUMBER
        var default: ParamValue? = null
        var required = false
        var min: Double? = null
        var max: Double? = null
        val values = ArrayList<String>()
        while (true) {
            when {
                input.take("default") -> default = when (type) {
                    ParamType.NUMBER -> ParamValue.Number(input.number("default"))
                    ParamType.BOOL -> ParamValue.Flag(input.value("default", listOf("true", "false")).equals("true", ignoreCase = true))
                    ParamType.VEC3 -> ParamValue.Vector(input.number("x"), input.number("y"), input.number("z"))
                    ParamType.COLOR -> ParamValue.Color(
                        input.number("r").toFloat(), input.number("g").toFloat(),
                        input.number("b").toFloat(), input.number("a").toFloat(),
                    )
                    ParamType.ENUM, ParamType.KEY -> ParamValue.Text(input.value("default"))
                }
                input.take("min") -> min = input.number("min")
                input.take("max") -> max = input.number("max")
                input.take("required") -> required = true
                input.take("values") -> values += input.value("values").split(',').map(String::trim)
                else -> break
            }
        }
        return work.nekow.particledrawing.runtime.ParamSpec(
            name = name, type = type, defaultValue = default, required = required,
            min = min, max = max, values = values,
        )
    }

    private fun parseOwner(input: CommandInput, source: CommandSourceStack): OwnerRef {
        return when (val kind = input.choice(listOf("entity", "block", "region", "custom"))) {
            "entity" -> {
                val selector = input.entity()
                val entity = selector.findSingleEntity(source)
                OwnerRef.Entity(entity.uuid)
            }
            "block" -> {
                val position = Pos3i.containing(input.coordinates().getPosition(source).toCore())
                val matcher = if (input.take("where")) parseMatcher(input) else BlockMatcher.ANY
                OwnerRef.Block(RuntimeWorlds.dimension(source.level), position, matcher)
            }
            "region" -> {
                val from = Pos3i.containing(input.coordinates().getPosition(source).toCore())
                input.expect("to")
                val to = Pos3i.containing(input.coordinates().getPosition(source).toCore())
                val matcher = if (input.take("where")) parseMatcher(input) else BlockMatcher.ANY
                val limit = if (input.take("limit")) input.integer("limit", 1, 65536) else 4096
                OwnerRef.Region(RuntimeWorlds.dimension(source.level), from, to, matcher, limit)
            }
            "custom" -> OwnerRef.Custom(ResourceId.parse(input.value("id")), input.name())
            else -> error("unreachable")
        }
    }

    private fun parseMatcher(input: CommandInput): BlockMatcher {
        var negate = false
        val ids = linkedSetOf<ResourceId>()
        val tags = linkedSetOf<ResourceId>()
        val properties = linkedMapOf<String, Set<String>>()
        while (true) {
            when {
                input.take("not") -> negate = true
                input.take("id") -> ids += parseIdList(input.value("id"))
                input.take("tag") -> tags += parseIdList(input.value("tag"))
                input.take("property") -> {
                    val pair = input.value("property").split('=')
                    require(pair.size == 2) { "property" }
                    properties[pair[0].trim()] = pair[1].split(',').map(String::trim).toSet()
                }
                else -> break
            }
        }
        return BlockMatcher(ids, tags, properties, negate)
    }

    private fun parseIdList(value: String): List<ResourceId> =
        value.split(',').map { ResourceId.parse(it.trim()) }

    private fun parseVisibility(input: CommandInput): VisibilityPolicy {
        return when (val value = input.choice(listOf("all", "dimension", "range", "team"))) {
            "all" -> VisibilityPolicy.All
            "dimension" -> VisibilityPolicy.Dimension
            "range" -> VisibilityPolicy.Range(input.number("range"))
            "team" -> VisibilityPolicy.Team(input.value("team"))
            else -> error("unreachable")
        }
    }

    private fun describeVisibility(policy: VisibilityPolicy): String = when (policy) {
        VisibilityPolicy.All -> "all"
        VisibilityPolicy.Dimension -> "dimension"
        is VisibilityPolicy.Range -> "range(${policy.distance})"
        is VisibilityPolicy.Team -> "team(${policy.team})"
        is VisibilityPolicy.Players -> "players(${policy.players.size})"
    }

    private fun describeOwner(owner: OwnerRef): String = when (owner) {
        is OwnerRef.Entity -> "entity(${owner.uuid})"
        is OwnerRef.Block -> "block(${owner.dimension}@${owner.position.packed()})"
        is OwnerRef.Region -> "region(${owner.dimension}:${owner.low.packed()}..${owner.high.packed()})"
        is OwnerRef.Item -> "item(${owner.uuid})"
        is OwnerRef.Custom -> "custom(${owner.id}:${owner.key})"
    }

    private fun describeError(error: RuntimeError): String =
        "${error.code.name.lowercase()}${error.target?.let { ":$it" } ?: ""}${error.detail?.let { "($it)" } ?: ""}"

    /** 错误码到本地化文本；命令层统一从这里取文案。 */
    internal fun RuntimeError.message(): work.nekow.particledrawing.i18n.LocalizedText = translation(
        "runtime.error.${code.name.lowercase()}", target ?: "-", field ?: "-", detail ?: "-",
    )
}

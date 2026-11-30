package work.nekow.particledrawing.runtime

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import work.nekow.particledrawing.api.ParticleMeshUv
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import java.util.UUID

/**
 * 定义与快照的 JSON 编解码（CP-09 / CP-10 的持久化格式）。
 *
 * 全部手写字段读写，不依赖反射；每个对象都带 `kind`/`type` 判别字段，
 * 顶层带格式版本号。未知/更高版本显式失败，不静默丢实例。
 */
object RuntimeJson {
    const val FORMAT_VERSION = 1
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    // ── 定义 ────────────────────────────────────────────────────────────────

    fun encodeDefinitions(definitions: List<Definition>): String {
        val root = JsonObject()
        root.addProperty("version", FORMAT_VERSION)
        root.add("definitions", JsonArray().also { array -> definitions.forEach { array.add(definitionToJson(it)) } })
        return gson.toJson(root)
    }

    fun decodeDefinitions(text: String): List<Definition> {
        val root = parseRoot(text)
        requireVersion(root)
        val array = root.get("definitions") as? JsonArray ?: malformed("definitions")
        return (0 until array.size()).map { index ->
            definitionFromJson(elementAt(array, index, "definitions[$index]"))
        }
    }

    fun definitionToJson(definition: Definition): JsonObject = JsonObject().apply {
        addProperty("id", definition.id.toString())
        addProperty("type", definition.type.name)
        addProperty("version", definition.version)
        addProperty("revision", definition.revision)
        addProperty("description", definition.description)
        add("source", definitionSourceToJson(definition.source))
        add("dependencies", JsonArray().also { array -> definition.dependencies.forEach { array.add(it.toString()) } })
        add("tags", JsonArray().also { array -> definition.tags.forEach { array.add(it) } })
        add("params", paramSchemaToJson(definition.params))
    }

    fun definitionFromJson(source: JsonObject): Definition = Definition(
        id = resource(source, "id"),
        type = DefinitionType.entries.firstOrNull { it.name == source.string("type") }
            ?: malformed("definition type"),
        source = definitionSourceFromJson(source.objectOrNull("source") ?: malformed("definition source")),
        version = source.intOr("version", 1),
        revision = source.intOr("revision", 1),
        dependencies = source.arrayOrNull("dependencies")?.let { listOfElements(it) }?.map { ResourceId.parse(it.asString) } ?: emptyList(),
        tags = source.arrayOrNull("tags")?.let { listOfElements(it) }?.map { it.asString }?.toSet() ?: emptySet(),
        params = source.arrayOrNull("params")?.let { paramSchemaFromJson(it) } ?: ParamSchema(),
        description = source.stringOrNull("description"),
    )

    private fun definitionSourceToJson(source: DefinitionSource): JsonObject = when (source) {
        is DefinitionSource.Command -> JsonObject().apply {
            addProperty("kind", "command")
            addProperty("command", source.command)
        }
        is DefinitionSource.Reference -> JsonObject().apply {
            addProperty("kind", "reference")
            addProperty("refKind", source.kind)
            addProperty("key", source.key)
        }
        is DefinitionSource.Inline -> JsonObject().apply {
            addProperty("kind", "inline")
            addProperty("json", source.json)
        }
    }

    private fun definitionSourceFromJson(source: JsonObject): DefinitionSource = when (source.string("kind")) {
        "command" -> DefinitionSource.Command(source.string("command"))
        "reference" -> DefinitionSource.Reference(source.string("refKind"), source.string("key"))
        "inline" -> DefinitionSource.Inline(source.string("json"))
        else -> malformed("definition source kind")
    }

    // ── 快照 ────────────────────────────────────────────────────────────────

    fun encodeSnapshots(snapshots: List<InstanceSnapshot>): String {
        val root = JsonObject()
        root.addProperty("version", FORMAT_VERSION)
        root.add("instances", JsonArray().also { array -> snapshots.forEach { array.add(snapshotToJson(it)) } })
        return gson.toJson(root)
    }

    fun decodeSnapshots(text: String): List<InstanceSnapshot> {
        val root = parseRoot(text)
        requireVersion(root)
        val array = root.get("instances") as? JsonArray ?: malformed("instances")
        return (0 until array.size()).map { index -> snapshotFromJson(elementAt(array, index, "instances[$index]")) }
    }

    fun snapshotToJson(snapshot: InstanceSnapshot): JsonObject = JsonObject().apply {
        addProperty("version", snapshot.version)
        addProperty("id", snapshot.id.toString())
        addProperty("name", snapshot.name)
        addProperty("definition", snapshot.definition?.toString())
        add("owner", snapshot.owner?.let(::ownerToJson))
        add("anchor", snapshot.anchor?.let(::anchorToJson))
        addProperty("dimension", snapshot.dimension.toString())
        addProperty("mode", snapshot.mode.name)
        addProperty("state", snapshot.state.name)
        add("scope", scopeToJson(snapshot.scope))
        addProperty("seed", snapshot.seed)
        addProperty("createdTick", snapshot.createdTick)
        addProperty("createdGameTime", snapshot.createdGameTime)
        addProperty("startTick", snapshot.startTick)
        addProperty("priority", snapshot.priority)
        addProperty("ownerPolicy", snapshot.ownerPolicy.name)
        addProperty("bindMode", snapshot.bindMode.name)
        add("sampling", sampleSpecToJson(snapshot.sampling))
        add("visibility", visibilityToJson(snapshot.visibility))
        add("lodPolicy", snapshot.lodPolicy?.let(::lodPolicyToJson))
        add("tags", JsonArray().also { array -> snapshot.tags.forEach { array.add(it) } })
        add("params", JsonObject().also { params ->
            snapshot.params.forEach { (name, value) -> params.add(name, paramValueToJson(value)) }
        })
        add("members", JsonArray().also { array -> snapshot.members.forEach { array.add(memberSnapshotToJson(it)) } })
        add("lastError", snapshot.lastError?.let(::runtimeErrorToJson))
    }

    fun snapshotFromJson(source: JsonObject): InstanceSnapshot {
        val snapshotVersion = source.intOr("version", InstanceSnapshot.SNAPSHOT_VERSION)
        if (snapshotVersion <= 0 || snapshotVersion > InstanceSnapshot.SNAPSHOT_VERSION) {
            throw LocalizedArgumentException(translation("error.runtime.snapshot_version", snapshotVersion))
        }
        return InstanceSnapshot(
            version = snapshotVersion,
            id = uuid(source, "id"),
            name = source.stringOrNull("name"),
            definition = source.stringOrNull("definition")?.let(ResourceId::parse),
            owner = source.objectOrNull("owner")?.let(::ownerFromJson),
            anchor = source.objectOrNull("anchor")?.let(::anchorFromJson),
            dimension = resource(source, "dimension"),
            mode = InstanceMode.entries.firstOrNull { it.name == source.string("mode") } ?: malformed("mode"),
            state = InstanceState.entries.firstOrNull { it.name == source.string("state") } ?: malformed("state"),
            scope = source.objectOrNull("scope")?.let(::scopeFromJson) ?: RuntimeScope(),
            seed = source.longOr("seed", 0L),
            createdTick = source.longOr("createdTick", 0L),
            createdGameTime = source.longOr("createdGameTime", 0L),
            startTick = source.longOr("startTick", 0L),
            tags = source.arrayOrNull("tags")?.let(::listOfElements)?.map { it.asString }?.toSet() ?: emptySet(),
            params = source.objectOrNull("params")?.entrySet()?.associate { (name, value) -> name to paramValueFromJson(value.asJsonObject) } ?: emptyMap(),
            priority = source.intOr("priority", 0),
            ownerPolicy = source.stringOrNull("ownerPolicy")?.let { name ->
                OwnerPolicy.entries.firstOrNull { it.name == name } ?: malformed("ownerPolicy")
            } ?: OwnerPolicy.RETAIN,
            bindMode = source.stringOrNull("bindMode")?.let { name ->
                BindMode.entries.firstOrNull { it.name == name } ?: malformed("bindMode")
            } ?: BindMode.NONE,
            sampling = source.objectOrNull("sampling")?.let(::sampleSpecFromJson) ?: SampleSpec(),
            visibility = source.objectOrNull("visibility")?.let(::visibilityFromJson) ?: VisibilityPolicy.DEFAULT,
            lodPolicy = source.objectOrNull("lodPolicy")?.let(::lodPolicyFromJson),
            members = source.arrayOrNull("members")?.let(::listOfElements)?.map { memberSnapshotFromJson(it.asJsonObject) } ?: emptyList(),
            lastError = source.objectOrNull("lastError")?.let(::runtimeErrorFromJson),
        )
    }

    private fun memberSnapshotToJson(member: MemberSnapshot): JsonObject = JsonObject().apply {
        addProperty("key", member.key)
        addProperty("seed", member.seed)
        addProperty("state", member.state)
        addProperty("sampleCount", member.sampleCount)
        addProperty("sampleCountBound", member.sampleCountBound)
        addProperty("binding", member.binding)
        add("position", member.position?.let(::vecToJson))
        add("frame", member.frame?.let(::frameToJson))
        addProperty("blockId", member.blockId?.toString())
        add("tags", JsonArray().also { array -> member.tags.forEach { array.add(it) } })
        add("params", JsonObject().also { params ->
            member.params.forEach { (name, value) -> params.addProperty(name, value) }
        })
    }

    private fun memberSnapshotFromJson(source: JsonObject): MemberSnapshot = MemberSnapshot(
        key = source.string("key"),
        params = source.objectOrNull("params")?.entrySet()?.associate { (name, value) -> name to value.asDouble } ?: emptyMap(),
        tags = source.arrayOrNull("tags")?.let(::listOfElements)?.map { it.asString }?.toSet() ?: emptySet(),
        seed = source.longOr("seed", 0L),
        state = source.stringOrNull("state") ?: MemberState.PENDING.name,
        sampleCount = source.intOr("sampleCount", 0),
        sampleCountBound = source.intOr("sampleCountBound", 0),
        position = source.arrayOrNull("position")?.let(::vecFromJson),
        frame = source.objectOrNull("frame")?.let(::frameFromJson),
        binding = source.stringOrNull("binding"),
        blockId = source.stringOrNull("blockId")?.let(ResourceId::parse),
    )

    fun scopeToJson(scope: RuntimeScope): JsonObject = JsonObject().apply {
        addProperty("namespace", scope.namespace)
        addProperty("dimension", scope.dimension?.toString())
        add("owner", scope.owner?.let(::ownerToJson))
    }

    fun scopeFromJson(source: JsonObject): RuntimeScope = RuntimeScope(
        namespace = source.stringOrNull("namespace") ?: "particledrawing",
        dimension = source.stringOrNull("dimension")?.let(ResourceId::parse),
        owner = source.objectOrNull("owner")?.let(::ownerFromJson),
    )

    // ── owner / anchor ──────────────────────────────────────────────────────

    fun ownerToJson(owner: OwnerRef): JsonObject = JsonObject().apply {
        when (owner) {
            is OwnerRef.Entity -> {
                addProperty("kind", "entity")
                addProperty("uuid", owner.uuid.toString())
                addProperty("epoch", owner.epoch)
            }
            is OwnerRef.Item -> {
                addProperty("kind", "item")
                addProperty("uuid", owner.uuid.toString())
                addProperty("epoch", owner.epoch)
            }
            is OwnerRef.Block -> {
                addProperty("kind", "block")
                addProperty("dimension", owner.dimension.toString())
                add("pos", JsonArray().also { array -> array.add(owner.position.x); array.add(owner.position.y); array.add(owner.position.z) })
                add("matcher", blockMatcherToJson(owner.matcher))
            }
            is OwnerRef.Region -> {
                addProperty("kind", "region")
                addProperty("dimension", owner.dimension.toString())
                add("low", JsonArray().also { array -> array.add(owner.low.x); array.add(owner.low.y); array.add(owner.low.z) })
                add("high", JsonArray().also { array -> array.add(owner.high.x); array.add(owner.high.y); array.add(owner.high.z) })
                add("matcher", blockMatcherToJson(owner.matcher))
                addProperty("limit", owner.limit)
            }
            is OwnerRef.Custom -> {
                addProperty("kind", "custom")
                addProperty("id", owner.id.toString())
                addProperty("key", owner.key)
            }
        }
    }

    fun ownerFromJson(source: JsonObject): OwnerRef = when (source.string("kind")) {
        "entity" -> OwnerRef.Entity(uuid(source, "uuid"), source.longOr("epoch", 0L))
        "item" -> OwnerRef.Item(uuid(source, "uuid"), source.longOr("epoch", 0L))
        "block" -> OwnerRef.Block(
            resource(source, "dimension"),
            pos(source.array("pos")),
            source.objectOrNull("matcher")?.let(::blockMatcherFromJson) ?: BlockMatcher.ANY,
        )
        "region" -> OwnerRef.Region(
            resource(source, "dimension"),
            pos(source.array("low")),
            pos(source.array("high")),
            source.objectOrNull("matcher")?.let(::blockMatcherFromJson) ?: BlockMatcher.ANY,
            source.intOr("limit", 4096),
        )
        "custom" -> OwnerRef.Custom(resource(source, "id"), source.string("key"))
        else -> malformed("owner kind")
    }

    fun anchorToJson(anchor: AnchorSpec): JsonObject = JsonObject().apply {
        when (anchor) {
            is AnchorSpec.Fixed -> {
                addProperty("kind", "fixed")
                add("pos", vecToJson(anchor.position))
            }
            is AnchorSpec.Entity -> {
                addProperty("kind", "entity")
                addProperty("uuid", anchor.uuid.toString())
                add("offset", vecToJson(anchor.offset))
                addProperty("local", anchor.local)
            }
            is AnchorSpec.OwnerAnchor -> {
                addProperty("kind", "owner")
                add("owner", ownerToJson(anchor.owner))
                add("offset", vecToJson(anchor.offset))
                addProperty("local", anchor.local)
            }
            is AnchorSpec.PointSetAnchor -> {
                addProperty("kind", "pointset")
                addProperty("name", anchor.name)
                addProperty("index", anchor.index)
            }
            is AnchorSpec.MemberAnchor -> {
                addProperty("kind", "member")
                add("offset", vecToJson(anchor.offset))
                addProperty("local", anchor.local)
            }
        }
    }

    fun anchorFromJson(source: JsonObject): AnchorSpec = when (source.string("kind")) {
        "fixed" -> AnchorSpec.Fixed(vecFromJson(source.array("pos")))
        "entity" -> AnchorSpec.Entity(uuid(source, "uuid"), vecFromJson(source.array("offset")), source.boolOr("local", false))
        "owner" -> AnchorSpec.OwnerAnchor(
            ownerFromJson(source.objectOrNull("owner") ?: malformed("anchor owner")),
            vecFromJson(source.array("offset")),
            source.boolOr("local", false),
        )
        "pointset" -> AnchorSpec.PointSetAnchor(source.string("name"), source.intOr("index", 0))
        "member" -> AnchorSpec.MemberAnchor(vecFromJson(source.array("offset")), source.boolOr("local", false))
        else -> malformed("anchor kind")
    }

    private fun blockMatcherToJson(matcher: BlockMatcher): JsonObject = JsonObject().apply {
        add("ids", JsonArray().also { array -> matcher.ids.forEach { array.add(it.toString()) } })
        add("tags", JsonArray().also { array -> matcher.tags.forEach { array.add(it.toString()) } })
        add("properties", JsonObject().also { properties ->
            matcher.properties.forEach { (name, values) ->
                properties.add(name, JsonArray().also { array -> values.forEach { array.add(it) } })
            }
        })
        addProperty("negate", matcher.negate)
    }

    private fun blockMatcherFromJson(source: JsonObject): BlockMatcher = BlockMatcher(
        ids = source.arrayOrNull("ids")?.let(::listOfElements)?.map { ResourceId.parse(it.asString) }?.toSet() ?: emptySet(),
        tags = source.arrayOrNull("tags")?.let(::listOfElements)?.map { ResourceId.parse(it.asString) }?.toSet() ?: emptySet(),
        properties = source.objectOrNull("properties")?.entrySet()?.associate { (name, values) ->
            name to listOfElements(values.asJsonArray).map { it.asString }.toSet()
        } ?: emptyMap(),
        negate = source.boolOr("negate", false),
    )

    // ── 参数 schema ─────────────────────────────────────────────────────────

    fun paramValueToJson(value: ParamValue): JsonObject = JsonObject().apply {
        when (value) {
            is ParamValue.Number -> {
                addProperty("type", "number")
                addProperty("value", value.value)
            }
            is ParamValue.Flag -> {
                addProperty("type", "bool")
                addProperty("value", value.value)
            }
            is ParamValue.Vector -> {
                addProperty("type", "vec3")
                addProperty("x", value.x)
                addProperty("y", value.y)
                addProperty("z", value.z)
            }
            is ParamValue.Color -> {
                addProperty("type", "color")
                addProperty("r", value.red)
                addProperty("g", value.green)
                addProperty("b", value.blue)
                addProperty("a", value.alpha)
            }
            is ParamValue.Text -> {
                addProperty("type", "text")
                addProperty("value", value.value)
            }
        }
    }

    fun paramValueFromJson(source: JsonObject): ParamValue = when (source.string("type")) {
        "number" -> {
            val element = source.get("value") ?: malformed("param.value")
            if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) malformed("param.value")
            ParamValue.Number(element.asDouble)
        }
        "bool" -> ParamValue.Flag(source.boolOr("value", false))
        "vec3" -> ParamValue.Vector(source.double("x"), source.double("y"), source.double("z"))
        "color" -> ParamValue.Color(
            source.floatOr("r", 1f), source.floatOr("g", 1f), source.floatOr("b", 1f), source.floatOr("a", 1f),
        )
        "text" -> ParamValue.Text(source.string("value"))
        else -> malformed("param kind")
    }

    fun paramSchemaToJson(schema: ParamSchema): JsonArray = JsonArray().also { array ->
        schema.params.forEach { spec ->
            array.add(JsonObject().apply {
                addProperty("name", spec.name)
                addProperty("type", spec.type.name)
                addProperty("required", spec.required)
                addProperty("min", spec.min)
                addProperty("max", spec.max)
                addProperty("description", spec.description)
                add("values", JsonArray().also { values -> spec.values.forEach { values.add(it) } })
                add("default", spec.defaultValue?.let(::paramValueToJson))
            })
        }
    }

    fun paramSchemaFromJson(source: JsonArray): ParamSchema = ParamSchema(listOfElements(source).map { element ->
        val spec = element.asJsonObject
        ParamSpec(
            name = spec.string("name"),
            type = ParamType.entries.firstOrNull { it.name == spec.string("type") }
                ?: malformed("param.type"),
            defaultValue = spec.objectOrNull("default")?.let(::paramValueFromJson),
            required = spec.boolOr("required", false),
            min = spec.get("min")?.takeUnless { it.isJsonNull }?.asDouble,
            max = spec.get("max")?.takeUnless { it.isJsonNull }?.asDouble,
            values = spec.arrayOrNull("values")?.let(::listOfElements)?.map { it.asString } ?: emptyList(),
            description = spec.stringOrNull("description"),
        )
    })

    fun sampleSpecToJson(spec: SampleSpec): JsonObject = JsonObject().apply {
        addProperty("mode", spec.mode.name)
        addProperty("footprint", spec.footprint)
        addProperty("maxGap", spec.maxGap)
        addProperty("boundary", spec.boundary.name)
        addProperty("faces", spec.faces.name)
        addProperty("perMemberLimit", spec.perMemberLimit)
        addProperty("bindLimit", spec.bindLimit)
    }

    fun sampleSpecFromJson(source: JsonObject): SampleSpec = SampleSpec(
        mode = SampleMode.entries.firstOrNull { it.name == source.stringOrNull("mode") } ?: SampleMode.RECIPE,
        footprint = source.get("footprint")?.takeUnless { it.isJsonNull }?.asDouble ?: 0.2,
        maxGap = source.get("maxGap")?.takeUnless { it.isJsonNull }?.asDouble,
        boundary = CoverageBoundary.entries.firstOrNull { it.name == source.stringOrNull("boundary") } ?: CoverageBoundary.NONE,
        faces = source.stringOrNull("faces")?.let { name ->
            SampleFaces.entries.firstOrNull { it.name == name } ?: malformed("faces")
        } ?: SampleFaces.EXPOSED,
        perMemberLimit = source.intOr("perMemberLimit", 4096),
        bindLimit = source.intOr("bindLimit", 1024),
    )

    fun visibilityToJson(policy: VisibilityPolicy): JsonObject = JsonObject().apply {
        when (policy) {
            VisibilityPolicy.All -> addProperty("kind", "all")
            VisibilityPolicy.Dimension -> addProperty("kind", "dimension")
            is VisibilityPolicy.Range -> {
                addProperty("kind", "range")
                addProperty("distance", policy.distance)
            }
            is VisibilityPolicy.Team -> {
                addProperty("kind", "team")
                addProperty("team", policy.team)
            }
            is VisibilityPolicy.Players -> {
                addProperty("kind", "players")
                add("players", JsonArray().also { array -> policy.players.forEach { array.add(it.toString()) } })
            }
        }
    }

    fun visibilityFromJson(source: JsonObject): VisibilityPolicy = when (source.string("kind")) {
        "all" -> VisibilityPolicy.All
        "dimension" -> VisibilityPolicy.Dimension
        "range" -> VisibilityPolicy.Range(
            source.double("distance").also { if (!it.isFinite() || it <= 0.0) malformed("visibility.distance") },
        )
        "team" -> VisibilityPolicy.Team(source.string("team").takeIf { it.isNotBlank() } ?: malformed("visibility.team"))
        "players" -> VisibilityPolicy.Players(
            source.arrayOrNull("players")?.let(::listOfElements)?.mapNotNull { runCatching { UUID.fromString(it.asString) }.getOrNull() }?.toSet()
                ?: malformed("visibility.players"),
        )
        else -> malformed("visibility.kind")
    }

    fun lodPolicyToJson(policy: LodPolicy): JsonObject = JsonObject().apply {
        addProperty("fullDistance", policy.fullDistance)
        addProperty("reducedDistance", policy.reducedDistance)
        addProperty("frozenDistance", policy.frozenDistance)
        addProperty("simulation", policy.simulation)
        addProperty("render", policy.render)
        addProperty("network", policy.network)
        addProperty("hysteresis", policy.hysteresis)
    }

    fun lodPolicyFromJson(source: JsonObject): LodPolicy = LodPolicy(
        fullDistance = source.get("fullDistance")?.takeUnless { it.isJsonNull }?.asDouble ?: 48.0,
        reducedDistance = source.get("reducedDistance")?.takeUnless { it.isJsonNull }?.asDouble ?: 96.0,
        frozenDistance = source.get("frozenDistance")?.takeUnless { it.isJsonNull }?.asDouble ?: 256.0,
        simulation = source.boolOr("simulation", true),
        render = source.boolOr("render", true),
        network = source.boolOr("network", true),
        hysteresis = source.get("hysteresis")?.takeUnless { it.isJsonNull }?.asDouble ?: 4.0,
    )
    fun runtimeErrorToJson(error: RuntimeError): JsonObject = JsonObject().apply {
        addProperty("code", error.code.name)
        addProperty("target", error.target)
        addProperty("field", error.field)
        addProperty("detail", error.detail)
    }

    fun runtimeErrorFromJson(source: JsonObject): RuntimeError = RuntimeError(
        RuntimeErrorCode.entries.firstOrNull { it.name == source.string("code") } ?: malformed("error.code"),
        source.stringOrNull("target"),
        source.stringOrNull("field"),
        source.stringOrNull("detail"),
    )

    // ── 基础工具 ────────────────────────────────────────────────────────────

    private fun parseRoot(text: String): JsonObject = try {
        JsonParser.parseString(text).asJsonObject
    } catch (error: RuntimeException) {
        throw LocalizedArgumentException(translation("error.runtime.json"), error)
    }

    private fun requireVersion(root: JsonObject) {
        val version = root.intOr("version", 0)
        if (version <= 0 || version > FORMAT_VERSION) {
            throw LocalizedArgumentException(translation("error.runtime.json_version", version, FORMAT_VERSION))
        }
    }

    fun frameToJson(frame: Frame): JsonObject = JsonObject().apply {
        add("origin", vecToJson(frame.origin))
        addProperty("yaw", frame.yawDegrees)
        addProperty("pitch", frame.pitchDegrees)
        addProperty("scale", frame.scale)
        add("velocity", vecToJson(frame.velocity))
    }

    fun frameFromJson(source: JsonObject): Frame = Frame(
        origin = source.arrayOrNull("origin")?.let(::vecFromJson) ?: malformed("frame.origin"),
        yawDegrees = source.double("yaw"),
        pitchDegrees = source.double("pitch"),
        scale = source.get("scale")?.takeUnless { it.isJsonNull }?.asDouble ?: 1.0,
        velocity = source.arrayOrNull("velocity")?.let(::vecFromJson) ?: Vec3.ZERO,
    )

    private fun vecToJson(value: Vec3): JsonArray = JsonArray().also {
        it.add(value.x); it.add(value.y); it.add(value.z)
    }

    private fun vecFromJson(array: JsonArray): Vec3 {
        if (array.size() != 3) malformed("vector")
        return Vec3(array[0].asDouble, array[1].asDouble, array[2].asDouble)
    }

    private fun pos(array: JsonArray): Pos3i {
        if (array.size() != 3) malformed("block position")
        return Pos3i(array[0].asInt, array[1].asInt, array[2].asInt)
    }

    private fun resource(source: JsonObject, key: String): ResourceId =
        ResourceId.parse(source.string(key))

    private fun uuid(source: JsonObject, key: String): UUID = try {
        UUID.fromString(source.string(key))
    } catch (error: RuntimeException) {
        throw LocalizedArgumentException(translation("error.runtime.json"), error)
    }

    private fun malformed(what: String): Nothing =
        throw LocalizedArgumentException(translation("error.runtime.json_field", what))

    private fun JsonElement.asObject(path: String): JsonObject =
        this as? JsonObject ?: throw LocalizedArgumentException(translation("error.runtime.json_field", path))

    private fun listOfElements(array: JsonArray): List<JsonElement> = List(array.size()) { array[it] }

    private fun elementAt(array: JsonArray, index: Int, path: String): JsonObject =
        array[index] as? JsonObject ?: malformed(path)

    private fun JsonObject.objectOrNull(key: String): JsonObject? =
        get(key)?.takeUnless { it.isJsonNull }?.asJsonObject

    private fun JsonObject.arrayOrNull(key: String): JsonArray? =
        get(key)?.takeUnless { it.isJsonNull }?.asJsonArray

    private fun JsonObject.array(key: String): JsonArray =
        arrayOrNull(key) ?: malformed(key)

    private fun JsonObject.string(key: String): String =
        stringOrNull(key) ?: malformed(key)

    private fun JsonObject.stringOrNull(key: String): String? =
        get(key)?.takeUnless { it.isJsonNull }?.asString

    private fun JsonObject.intOr(key: String, fallback: Int): Int =
        get(key)?.takeUnless { it.isJsonNull }?.asInt ?: fallback

    private fun JsonObject.longOr(key: String, fallback: Long): Long =
        get(key)?.takeUnless { it.isJsonNull }?.asLong ?: fallback

    private fun JsonObject.boolOr(key: String, fallback: Boolean): Boolean =
        get(key)?.takeUnless { it.isJsonNull }?.asBoolean ?: fallback

    private fun JsonObject.double(key: String): Double =
        get(key)?.takeUnless { it.isJsonNull }?.asDouble ?: malformed(key)

    private fun JsonObject.floatOr(key: String, fallback: Float): Float =
        get(key)?.takeUnless { it.isJsonNull }?.asFloat ?: fallback

    @Suppress("unused")
    private fun meshUvToJson(uv: ParticleMeshUv): JsonObject = JsonObject().apply {
        addProperty("u", uv.u)
        addProperty("v", uv.v)
    }
}

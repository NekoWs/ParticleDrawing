package work.nekow.particledrawing.api.procedural

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import work.nekow.particledrawing.api.ClientEffectHandle
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.diagnostics.DiagnosticLevel
import work.nekow.particledrawing.diagnostics.Diagnostics
import work.nekow.particledrawing.math.ResourceId

class ProceduralPlayResult internal constructor(
    val playback: ProceduralPlayback?,
    val rejection: ProceduralPlayRejection? = null,
)

/** Local, client-thread scene playback. Geometry callbacks run during view extraction. */
object ClientProceduralScenes {
    private const val MAX_INSTANCES = 48
    private const val MAX_NAMESPACE_INSTANCES = 16
    private const val MAX_MATERIALS = 512

    private data class SceneKey(val effect: ResourceId, val instance: String)
    private data class Material(val description: ParticleSceneMaterial, val fallback: ProceduralMaterialKey?)
    private data class Pending(
        val playback: ProceduralPlayback, val plan: ProceduralFramePlan, val layer: ProceduralFramePlan.Layer, val order: Int,
    )
    private data class Submission(val layer: ProceduralLayer, val order: Int)
    private data class Charge(val stats: ProceduralFrameStats, val memory: ProceduralLayerMemory)
    private class ViewBudgets(val world: ProceduralBudgetSnapshot, val namespaces: Map<String, ProceduralBudgetSnapshot>)

    private val entries = LinkedHashMap<SceneKey, ProceduralPlayback>()
    private val materials = LinkedHashMap<ProceduralMaterialKey, Material>()
    private var world: ClientLevel? = null
    private var view = 0L
    private var extracting = false
    private var clearing = false
    private var backend = ProceduralCapabilities(emptySet(), false, false, false, emptySet(), 0)
    private var latestBudgets: ViewBudgets? = null

    @JvmStatic
    fun capabilities(): ProceduralCapabilities = backend

    @JvmStatic
    @JvmOverloads
    fun activeCount(namespace: String? = null): Int =
        if (namespace == null) entries.size else entries.keys.count { it.effect.namespace == namespace }

    /** Snapshot of the last completed view. Pass null for the shared view budget. */
    @JvmStatic
    @JvmOverloads
    fun budgetStats(namespace: String? = null): ProceduralBudgetSnapshot? =
        if (namespace == null) latestBudgets?.world else latestBudgets?.namespaces?.get(namespace)

    @JvmStatic
    @JvmOverloads
    fun registerMaterial(id: ResourceId, material: ParticleSceneMaterial, fallback: ProceduralMaterialKey? = null): ProceduralMaterialKey {
        checkMutable()
        val key = ProceduralMaterialKey(id)
        val spec = Material(material, fallback)
        val existing = materials[key]
        if (existing != null) {
            require(existing == spec) { "Conflicting procedural material: $id" }
            return key
        }
        require(materials.size < MAX_MATERIALS)
        require(fallback == null || fallback in materials) { "Register the fallback material before $id" }
        materials[key] = spec
        return key
    }

    @JvmStatic
    @JvmOverloads
    fun play(
        clip: ProceduralClip,
        limits: ProceduralLimits = ProceduralLimits.DEFAULT,
        quality: ProceduralQuality = ProceduralQuality.FIXED,
        draw: ProceduralFrameDraw,
    ): ProceduralPlayResult {
        val client = checkMutable()
        val level = client.level ?: return rejected(ProceduralPlayRejection.NO_CLIENT_WORLD)
        if (backend.passes.isEmpty()) return rejected(ProceduralPlayRejection.UNSUPPORTED_BACKEND)
        bindWorld(level)
        val key = SceneKey(clip.effect, clip.instance)
        entries[key]?.let { return ProceduralPlayResult(it) }
        if (ProceduralClock.tickDelta(level.gameTime, clip.startGameTick) >= clip.durationTicks) {
            return rejected(ProceduralPlayRejection.EXPIRED)
        }
        if (entries.size >= MAX_INSTANCES) return rejected(ProceduralPlayRejection.WORLD_LIMIT)
        if (entries.keys.count { it.effect.namespace == clip.effect.namespace } >= MAX_NAMESPACE_INSTANCES) {
            return rejected(ProceduralPlayRejection.NAMESPACE_LIMIT)
        }
        val playback = ProceduralPlayback(clip, limits.capped(ProceduralLimits.MAX_NAMESPACE), quality, draw, level.gameTime)
        entries[key] = playback
        return ProceduralPlayResult(playback)
    }

    internal fun enableBackend(orderedAlpha: Boolean) {
        backend = ProceduralCapabilities(
            java.util.Collections.unmodifiableSet(ProceduralPass.entries.toSet()),
            orderedAlpha, true, false, emptySet(), ProceduralLimits.MAX_VIEW.vertices,
        )
    }

    internal fun extract(level: ClientLevel, camera: ProceduralCamera, partialTick: Float): List<ProceduralLayer> {
        if (level !== world || entries.isEmpty() || extracting) return emptyList()
        extracting = true
        try {
            return extractView(level, camera, partialTick)
        } finally {
            extracting = false
        }
    }

    private fun extractView(level: ClientLevel, camera: ProceduralCamera, partialTick: Float): List<ProceduralLayer> {
        val viewId = ++view
        val work = ArrayList<Pending>()
        val namespaceBudgets = HashMap<String, ProceduralFrameBudget>()
        for (playback in entries.values) {
            playback.latest.clear()
            playback.latestMemory.clear()
            val age = playback.clock.frame(level.gameTime, partialTick)
            if (age < 0.0 || age >= playback.clip.durationTicks) continue
            namespaceBudgets.getOrPut(playback.clip.effect.namespace) { ProceduralFrameBudget(ProceduralLimits.MAX_NAMESPACE) }
            val lod = playback.selectLod(camera.position.distanceTo(playback.clip.origin))
            val scale = playback.quality.pitchMultiplier * (1 shl lod)
            val plan = ProceduralFramePlan(age, playback.clip.seed, camera, lod, playback.clip.origin, playback.limits.layers, scale)
            try {
                playback.draw?.draw(plan.frame)
                for (layer in plan.layers) work.add(Pending(playback, plan, layer, work.size))
                if (plan.layerLimitHit) playback.note("", emptyStats(viewId, lod, ProceduralLimit.LAYERS))
            } catch (e: Exception) {
                playback.note("", emptyStats(viewId, lod, ProceduralLimit.CALLBACK), e)
            } finally {
                plan.close()
            }
        }
        val worldBudget = ProceduralFrameBudget(ProceduralLimits.MAX_VIEW)
        val sceneBudgets = HashMap<ProceduralPlayback, ProceduralFrameBudget>()
        val failed = HashSet<ProceduralPlayback>()
        val output = LinkedHashMap<ProceduralPlayback, MutableList<Submission>>()
        val recorded = HashMap<ProceduralPlayback, MutableList<Charge>>()
        for ((playback, plan, layer, order) in work.sortedBy { it.layer.priority }) {
            if (playback in failed) continue
            val namespace = namespaceBudgets.getValue(playback.clip.effect.namespace)
            val scene = sceneBudgets.getOrPut(playback) { ProceduralFrameBudget(playback.limits) }
            val allowed = worldBudget.remaining().capped(namespace.remaining()).capped(scene.remaining())
            if (allowed.layers == 0) {
                playback.note(layer.id, emptyStats(viewId, plan.lod, ProceduralLimit.LAYERS))
                continue
            }
            val material = resolveStyle(layer.style)
            val configured = ProceduralFramePlan.Layer(layer.id, material.first, layer.priority, layer.transform, layer.draw, layer.limits)
            val result = ProceduralLayerBuilder(plan, configured, allowed, plan.qualityScale).build(viewId)
            val stats = if (material.second) result.stats.copy(limits = result.stats.limits + ProceduralLimit.MATERIAL) else result.stats
            worldBudget.add(stats, result.memory)
            namespace.add(stats, result.memory)
            scene.add(stats, result.memory)
            val charged = recorded.getOrPut(playback, ::ArrayList)
            charged.add(Charge(stats, result.memory))
            playback.latestMemory[layer.id] = result.memory
            playback.note(layer.id, stats, result.error)
            if (result.error != null) {
                failed.add(playback)
                output.remove(playback)
                for (previous in charged) {
                    worldBudget.discardOutput(previous.stats, previous.memory)
                    namespace.discardOutput(previous.stats, previous.memory)
                    scene.discardOutput(previous.stats, previous.memory)
                }
                playback.latest.replaceAll { _, stats -> stats.copy(vertices = 0, batches = 0, uploadBytes = 0) }
                playback.latestMemory.replaceAll { _, memory -> memory.copy(retainedVertexBytes = 0) }
            } else if (result.layer != null) {
                output.getOrPut(playback, ::ArrayList).add(Submission(result.layer, order))
            }
        }
        val layers = output.values.flatten().sortedWith(compareBy<Submission> { it.layer.style.pass }
            .thenByDescending { if (it.layer.style.pass == ProceduralPass.ALPHA) it.layer.depth else 0.0 }
            .thenBy { it.order }).map { it.layer }
        latestBudgets = ViewBudgets(worldBudget.snapshot(viewId), namespaceBudgets.mapValues { it.value.snapshot(viewId) })
        return layers
    }

    private fun resolveStyle(style: ProceduralStyle): Pair<ProceduralStyle, Boolean> {
        var downgraded = !style.fullBright && !backend.environmentalLighting
        var material = style.material
        val materialKey = style.materialKey
        if (materialKey != null) {
            var entry = materials[materialKey]
            if (entry == null) downgraded = true
            while (entry != null && entry.description != ParticleSceneMaterial.NONE) {
                downgraded = true
                entry = entry.fallback?.let(materials::get)
            }
            material = entry?.description ?: ParticleSceneMaterial.NONE
        }
        if (material != ParticleSceneMaterial.NONE) {
            material = ParticleSceneMaterial.NONE
            downgraded = true
        }
        return style.copy(fullBright = true, material = material) to downgraded
    }

    internal fun tick(level: ClientLevel) {
        bindWorld(level)
        beginFragmentTick()
        for (playback in entries.values.toList()) {
            if (!playback.active) continue
            playback.advance(level.gameTime)
            if (playback.active && playback.age >= playback.clip.durationTicks) finish(playback, true)
        }
    }

    private fun bindWorld(level: ClientLevel) {
        if (world === level) return
        clear()
        world = level
    }

    internal fun clear() {
        if (clearing) return
        clearing = true
        try {
            world = null
            latestBudgets = null
            val old = entries.values.toList()
            entries.clear()
            for (playback in old) playback.finish(false)
            clearFragments()
        } finally {
            clearing = false
        }
    }

    internal fun finish(playback: ProceduralPlayback, natural: Boolean) {
        entries.remove(SceneKey(playback.clip.effect, playback.clip.instance), playback)
        if (entries.isEmpty()) latestBudgets = null
        playback.finish(natural)
    }

    internal fun checkMutable(): Minecraft {
        val client = Minecraft.getInstance()
        check(client.isSameThread && !extracting && !clearing) { "Procedural playback changes require the client thread and an idle scene registry" }
        return client
    }

    private fun rejected(reason: ProceduralPlayRejection) = ProceduralPlayResult(null, reason)

    private fun emptyStats(view: Long, lod: Int, reason: ProceduralLimit) =
        ProceduralFrameStats(view, lod, 0, 0, 0, 0, 0, 0, 0, 0, 0, setOf(reason))
}

class ProceduralPlayback internal constructor(
    val clip: ProceduralClip,
    limits: ProceduralLimits,
    quality: ProceduralQuality,
    internal var draw: ProceduralFrameDraw?,
    gameTick: Long,
) {
    internal val clock = ProceduralClock(clip.startGameTick, gameTick)
    internal val latest = LinkedHashMap<String, ProceduralFrameStats>()
    internal val latestMemory = LinkedHashMap<String, ProceduralLayerMemory>()
    internal var limits = limits
        private set
    internal var quality = quality
        private set
    private val cues = LinkedHashMap<String, ProceduralCueAction>()
    private val owned = ArrayList<ProceduralStopAction>()
    private val animations = LinkedHashSet<ClientEffectHandle>()
    private val reported = HashSet<Pair<String, ProceduralLimit>>()
    private var lod = 0

    val active: Boolean get() = draw != null
    val age: Double get() = clock.age()
    val paused: Boolean get() = clock.paused

    fun at(cue: String, action: ProceduralCueAction) {
        ClientProceduralScenes.checkMutable()
        require(active && clip.cues.any { it.name == cue })
        require(cues.putIfAbsent(cue, action) == null) { "Cue is already registered: $cue" }
    }

    /** Transfer lifetime ownership of a local effect or other client resource. */
    fun own(action: ProceduralStopAction) {
        ClientProceduralScenes.checkMutable()
        require(active && owned.size < 256)
        owned.add(action)
    }

    fun attach(id: String, binding: ProceduralBinding): ProceduralAttachment? = attachBinding(this, id, binding)

    /** Adopt a local animation and align its millisecond playhead to this scene. */
    fun follow(animation: ClientEffectHandle) {
        ClientProceduralScenes.checkMutable()
        require(active && age >= 0.0 && animations.size < 256 && animations.add(animation))
        animation.seek(age * 50.0).setSpeed(clock.speed * 50.0)
        if (paused) animation.pause() else animation.resume()
    }

    /** The most recently extracted stats, keyed by layer ID. Scene errors use the empty key. */
    fun stats(layer: String): ProceduralFrameStats? = latest[layer]
    fun stats(): Map<String, ProceduralFrameStats> = latest.toMap()

    fun memoryStats(layer: String): ProceduralLayerMemory? = latestMemory[layer]

    /** Replace the instance ceilings for the next view. Shared ceilings continue to apply. */
    fun updateLimits(limits: ProceduralLimits) {
        ClientProceduralScenes.checkMutable()
        if (active) this.limits = limits.capped(ProceduralLimits.MAX_NAMESPACE)
    }

    /** Update the next view's quality without restarting the scene clock. */
    fun updateQuality(quality: ProceduralQuality) {
        ClientProceduralScenes.checkMutable()
        if (!active) return
        if (this.quality.lodDistance != quality.lodDistance || this.quality.hysteresis != quality.hysteresis) lod = 0
        this.quality = quality
    }

    fun stop() {
        ClientProceduralScenes.checkMutable()
        ClientProceduralScenes.finish(this, false)
    }

    fun pause() {
        ClientProceduralScenes.checkMutable()
        if (!active) return
        clock.pause()
        for (animation in animations) animation.pause()
    }

    fun resume() {
        ClientProceduralScenes.checkMutable()
        if (!active) return
        clock.resume()
        for (animation in animations) animation.resume()
    }

    fun seek(tick: Double) {
        ClientProceduralScenes.checkMutable()
        if (active) {
            clock.seek(tick)
            resetBindings(this)
            for (animation in animations) animation.seek(tick * 50.0)
        }
    }

    fun speed(factor: Double) {
        ClientProceduralScenes.checkMutable()
        if (!active) return
        clock.speed(factor)
        for (animation in animations) animation.setSpeed(factor * 50.0)
    }

    internal fun advance(gameTick: Long) = clock.advance(gameTick) { a, b ->
        val events = ArrayList<Pair<Int, () -> Unit>>()
        for (cue in clip.cues) {
            if (cue.tick > a && cue.tick <= b) events.add(cue.tick to { invokeSafely(cue.name) { cues[cue.name]?.run(cue.tick) } })
        }
        events.addAll(bindingEvents(this, a, b))
        for ((_, action) in events.sortedBy { it.first }) {
            if (!active) break
            action()
        }
    }

    internal fun selectLod(distance: Double): Int {
        val threshold = quality.lodDistance ?: return 0
        while (lod < 3 && distance > threshold * (1 shl lod) * (1.0 + quality.hysteresis)) lod++
        while (lod > 0 && distance < threshold * (1 shl (lod - 1)) * (1.0 - quality.hysteresis)) lod--
        return lod
    }

    internal fun finish(natural: Boolean) {
        finishBindings(this, natural)
        if (!active) return
        draw = null
        cues.clear()
        for (animation in animations) invokeSafely("animation stop") { animation.stop() }
        animations.clear()
        val held = owned.toList()
        owned.clear()
        for (action in held) invokeSafely("stop") { action.stop() }
    }

    internal fun note(layer: String, stats: ProceduralFrameStats, error: Exception? = null) {
        latest[layer] = stats
        for (reason in stats.limits) {
            if (reported.size < 256 && reported.add(layer to reason)) {
                val message = "${clip.effect}/${clip.instance}/$layer $reason"
                Diagnostics.report(if (error == null) DiagnosticLevel.WARN else DiagnosticLevel.ERROR, "procedural", message, error)
            }
        }
    }

    internal inline fun invokeSafely(label: String, run: () -> Unit) {
        try {
            run()
        } catch (e: Exception) {
            Diagnostics.report(DiagnosticLevel.ERROR, "procedural", "${clip.effect}/${clip.instance}/$label", e)
        }
    }
}

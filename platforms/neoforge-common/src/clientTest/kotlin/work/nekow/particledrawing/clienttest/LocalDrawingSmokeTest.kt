package work.nekow.particledrawing.clienttest

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.apache.logging.log4j.LogManager
import org.joml.Matrix4f
import work.nekow.particledrawing.animation.morph.MorphOptions
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.core.TextureRegistry
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.TextureCache
import work.nekow.particledrawing.core.client.visibleBounds
import work.nekow.particledrawing.core.network.ProgramCompletePayload
import work.nekow.particledrawing.platform.LoaderPlatform
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.CompletableFuture
import javax.imageio.ImageIO

/** Runs after the real client tick, using the same API as a consuming mod. */
internal object LocalDrawingSmokeTest {
    private val mode = System.getProperty("pd.clientSelfTest")
    private val integrated = mode == "server"
    private val changeLevel = mode == "transition"
    private var lastTick = -1L
    private var age = -8
    private lateinit var manager: ParticleManager
    private lateinit var origin: Vec3
    private lateinit var ring: ParticleGroup
    private lateinit var member: UUID
    private lateinit var expression: ParticleGroup
    private lateinit var morph: ParticleGroup
    private var completedExits = 0
    private lateinit var breathing: ParticleGroup
    private lateinit var expanding: ParticleGroup
    private lateinit var delayedBeam: ParticleGroup
    private lateinit var delayedStar: ParticleGroup
    private lateinit var delayed: ParticleGroup
    private lateinit var shrinking: ParticleGroup
    private lateinit var emitter: EmitterHandle
    private lateinit var attached: ParticleHandle
    private lateinit var moving: ParticleHandle
    private lateinit var batch: ParticleManager
    private lateinit var texture: String
    private var completions = 0
    private var delayedCompletions = 0
    private val remote = CompletableFuture<ParticleGroup>()
    private val remoteMember = CompletableFuture<UUID>()
    private val removed = CompletableFuture<Unit>()
    private val engine get() = checkNotNull(ClientParticleEngine.instance())

    fun tick(): Boolean {
        val mc = Minecraft.getInstance()
        val level = mc.level ?: return false
        val player = mc.player ?: return false
        // Minecraft can install ClientLevel several ticks before ticking the local player.
        if (level.getEntity(player.id) !== player || mc.isPaused || player.tickCount < 25) return false
        val sequence = ClientParticleEngine.tickSequence()
        if (sequence == lastTick) return false
        lastTick = sequence
        if (++age < 0) return false
        if (age > 80) return verifyLevelChange(level)
        LocalAnimationSmoke.tick(level, age)
        LocalRecipeSmoke.tick(level, age)
        LocalRegionSmoke.tick(level, age)
        if (integrated) LocalLiquidSmoke.tick(level, age)
        if (age == 0) start(level)
        LocalIsolationSmoke.tick(level, age, origin)
        when (age) {
            3 -> {
                fun first(g: ParticleGroup) =
                    checkNotNull(engine.snapshot(checkNotNull(g.manager.store.getGroup(g.id)).memberIds().first()))
                val sized = first(breathing)
                val spaced = first(expanding)
                check(sized.scale > 1f && kotlin.math.abs(sized.position.distanceTo(origin) - 2.0) < 1e-5) { sized }
                check(spaced.scale == 1f && spaced.position.distanceTo(origin) > 2.0) { spaced }
                breathing.remove()
                expanding.remove()
                check(engine.containsParticle(member) && ring.size() == 16)
                check(checkNotNull(engine.positionOf(member)).y > origin.y) {
                    "Ring did not move: ${engine.positionOf(member)}, origin=$origin, playerTick=${player.tickCount}"
                }
                check(moving.position()!!.x > origin.x)
                check(TextureCache.has(texture))
                checkNear(expression, origin.add(2.0, 0.0, 0.0))
                expression.setVariable("dist", 3.0)
                ring.move(0, 1, 0, 4)
                check(completions == 0)
                emitter.updateAnchor(Anchor.Fixed(origin.add(1.0, 0.0, 0.0))).interval(2)
            }
            6 -> {
                checkNear(expression, origin.add(3.0, 0.0, 0.0))
                expression.setVariableInterpolated("dist", "4", 3)
                check(shiftedDistance(attached) < 0.1)
            }
            12 -> {
                check(delayedBeam.size() == 2 && delayedStar.size() == 12)
                delayedBeam.remove()
                delayedStar.remove()
                checkNear(expression, origin.add(4.0, 0.0, 0.0))
                checkNear(morph, origin.add(0.0, 2.0, 0.0))
                morph.remove()
                check(manager.getGroup(shrinking.id) == null && completedExits == 3)
                check(Draw.availableCapacity(batch) == 257)
                checkNotNull(batch.create().position(origin).lifetime(3).spawn())
                emitter.stop()
                check(!emitter.isActive())
                val stream = manager.emitter(Anchor.Fixed(origin)).life(4)
                check(runCatching { stream.fadeOut(0) }.exceptionOrNull() is IllegalArgumentException)
                check(runCatching { stream.shrinkTo(-1f, 1) }.exceptionOrNull() is IllegalArgumentException)
                check(runCatching { stream.fadeOut(5).spawn() }.exceptionOrNull() is IllegalArgumentException)
                stream.fadeOut(3).spawn().fadeOut(2).shrinkTo(0.2f, 1).stop()
            }
            18 -> {
                check(completions == 1 && !engine.containsParticle(member)) { "Group completion/retirement failed" }
                check(manager.getGroup(ring.id) == null)
                check(runCatching { Draw.dot(manager, origin, group = ring) }.isFailure)
                check(Draw.pendingCount(delayed) == 1)
                if (integrated) removeServerGroup()
            }
            24 -> expression.setVariable("dist", 5.0)
            28 -> {
                check(moving.data() == null && attached.data() == null)
                if (integrated) {
                    check(removed.isDone)
                    removed.join()
                    check(!engine.containsParticle(remoteMember.join()))
                }
                check(expression.size() == 1)
                checkNear(expression, origin.add(5.0, 0.0, 0.0))
                expression.remove()
            }
            49 -> check(delayed.size() == 1 && Draw.pendingCount(delayed) == 0)
            80 -> {
                check(completions == 1 && delayedCompletions == 1)
                check(manager.store.reservedDrawCount == 0 && manager.store.particles.isEmpty())
                check(manager.store.groups.isEmpty())
                check(manager.tasks.pendingCount() == 0)
                if (!changeLevel) return true
                val stale = Draw.dot(manager, origin).oscillate(1.2f, 5)
                member = manager.store.getGroup(stale.id)!!.memberIds().single()
                checkNotNull(manager.create().position(origin).delay(200).spawn())
                emitter = manager.emitter(Anchor.Fixed(origin)).life(5).spawn()
                LogManager.getLogger("ParticleDrawing").info("[PD-CLIENT-SELFTEST] READY FOR LEVEL CHANGE")
            }
        }
        return false
    }

    private fun verifyLevelChange(level: Level): Boolean {
        if (level === manager.world) return false
        check(!engine.containsParticle(member))
        check(runCatching { manager.create().position(origin).spawn() }.isFailure)
        check(runCatching { emitter.stop() }.isFailure)
        val fresh = ClientParticles.of(level, "pd_smoke", ParticleBudget(2, 1, 8))
        check(fresh.tasks.pendingCount() == 0 && fresh.store.groups.isEmpty())
        val p = checkNotNull(fresh.create().position(origin).texture(texture).spawn())
        check(engine.containsParticle(p.id) && TextureCache.has(texture))
        p.remove()
        return true
    }

    private fun checkNear(group: ParticleGroup, target: Vec3) {
        val id = manager.store.getGroup(group.id)!!.memberIds().single()
        val actual = checkNotNull(engine.positionOf(id))
        check(actual.distanceTo(target) < 0.05) { "Expected $target, got $actual at $age" }
    }

    private fun shiftedDistance(handle: ParticleHandle): Double {
        val target = Minecraft.getInstance().player!!.position().add(0.0, 2.0, 0.0)
        return checkNotNull(engine.positionOf(handle.id)).distanceTo(target)
    }

    // Exercise the actual transformed Frustum, including a box crossing the right clip plane.
    private fun checkFrustum() {
        val view = Frustum(Matrix4f(), Matrix4f())
        fun visible(x: Double) = view.visibleBounds(x - 0.25, -0.25, -0.25, x + 0.25, 0.25, 0.25)
        check(visible(0.0) && visible(1.1) && !visible(1.5)) { "Particle frustum clipped the wrong bounds" }
    }

    private fun start(level: Level) {
        checkFrustum()
        val player = Minecraft.getInstance().player!!
        origin = player.position().add(0.0, 2.0, 1.0)
        manager = ClientParticles.of(level, "pd_smoke", ParticleBudget(400, 1, 8))
        check(manager.isLocal && manager.world === level)
        val negotiated = LoaderPlatform.canSendToServer(ProgramCompletePayload(UUID(0, 0)))
        check(negotiated == (integrated || mode == "dedicated")) {
            "Unexpected ParticleDrawing play channel in $mode (negotiated=$negotiated)"
        }
        check(runCatching { ParticleManager.of(level) }.isFailure)
        check(runCatching { manager.getEngine() }.isFailure)
        val unscoped = ClientParticles.of(level)
        checkShapes(unscoped)
        val old = unscoped.createGroup(origin)
        old.remove()
        check(runCatching { Draw.dot(unscoped, origin, group = old) }.isFailure)
        val cancelled = manager.createGroup(origin)
        val pending = checkNotNull(manager.create().position(origin).delay(40).group(cancelled.id).spawn())
        check(pending.isPending())
        cancelled.remove()
        check(!pending.isPending())
        val bytes = ByteArrayOutputStream().also {
            val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
            image.setRGB(0, 0, -1)
            check(ImageIO.write(image, "png", it))
        }.toByteArray()
        texture = checkNotNull(ClientParticles.registerTexture("local_smoke", bytes))
        check(TextureRegistry.byName("local_smoke") == null)
        check(runCatching { manager.create().position(origin).fadeOut(1).spawn() }.exceptionOrNull() is IllegalArgumentException)
        moving = checkNotNull(manager.create().position(origin).texture(texture).lifetime(20)
            .fadeOut(3).shrinkTo(0.2f, 2).spawn())
        check(moving.data()?.lifeCurve()?.curves?.size == 2)
        moving.moveInstant(origin).lightLevel(8).lightIntensity(0.75f, 4)
            .recolor(Color.CYAN, Time.ticks(4)).resize(0.8f, Time.ticks(3))
            .setVelocity(0.1, 0, 0).applyForce(0.02, 0, 0, 3)
        attached = checkNotNull(manager.create().position(origin).lifetime(20).spawn())
            .attachTo(player.uuid, Vec3(0.0, 2.0, 0.0))
        batch = ClientParticles.of(level, "batch", ParticleBudget(257, 0, 0))
        val beforeBatch = engine.activeCount()
        val invalid = listOf(ParticleSpawnSpec.at(origin), ParticleSpawnSpec.at(origin).fadeOut(1))
        check(runCatching { batch.spawnAll(invalid) }.exceptionOrNull() is IllegalArgumentException)
        check(batch.budgetSnapshot()?.activeParticles == 0 && engine.activeCount() == beforeBatch)
        val results = batch.spawnAllDetailed(List(257) { ParticleSpawnSpec.at(origin).velocity(0, 0.01, 0).lifetime(5) } + invalid.last())
        check(results.take(257).all { it.success } && results.last().rejection == SpawnRejection.CAPACITY)
        check(Draw.availableCapacity(batch) == 0)
        // Batches may mix owners within one world. Only groups transfer ownership.
        check(ParticleBatch(batch).add(moving) === moving)
        val wrongGroup = batch.createGroup(origin)
        check(runCatching { wrongGroup.add(moving) }.isFailure)
        wrongGroup.remove()
        val exitBatch = ParticleBatch(manager)
        exitBatch.add(manager.create().position(origin).spawn())
        exitBatch.exit { particleSize.to(0.0, Time.ticks(4)).removeWhenComplete() }
        completedExits = 0
        shrinking = Draw.dot(manager, origin).exit {
            fade(ExitChannels.SIZE_AND_LIGHT, 4.ticks).removeWhenComplete().onComplete { completedExits++ }
        }
        for (channels in listOf(ExitChannels.SIZE, ExitChannels.LIGHT)) {
            val targetExit = Draw.dot(manager, origin, visual = ParticleVisual().lightLevel(8))
            targetExit.exit { fade(channels, 10.ticks).removeWhenComplete().onComplete { throw AssertionError("stale exit") } }
            targetExit.exit { fade(channels, 3.ticks).removeWhenComplete().onComplete { completedExits++ } }
        }
        ring = Draw.circle(manager, origin, 1.0, 16)
        member = manager.store.getGroup(ring.id)!!.memberIds().first()
        ring.move(0, 2, 0, 6).onAnimationComplete { completions++ }.retire()
        expression = Draw.dot(manager, origin).setVariable("dist", 1.0)
        expression.setVariableLive("dist", "2")
        expression.expressionLocal("pos.x=dist;pos.y=0;pos.z=0;", 36)
        val target = Draw.dot(manager, origin.add(0.0, 2.0, 0.0), lifetime = 10)
        morph = Draw.dot(manager, origin).morph(PointSource.group(target), MorphOptions(ticks = 6))
        delayed = manager.createGroup(origin)
        Draw.place(delayed, listOf(Draw.Placement(origin, delay = 45))) {
            it.move(0, 1, 0, 8).onAnimationComplete { delayedCompletions++ }.retire()
        }
        check(Draw.pendingCount(delayed) == 1)
        emitter = manager.emitter(Anchor.Fixed(origin)).interval(1).life(4).spawn()
        check(emitter.isActive() && !manager.emitter(Anchor.Fixed(origin)).spawn().isActive())
        if (integrated) startServerGroup() else check(LoaderPlatform.currentServer == null)
    }

    private fun checkShapes(m: ParticleManager) {
        fun members(group: ParticleGroup) =
            checkNotNull(m.store.getGroup(group.id)).memberIds().map { checkNotNull(m.store.getParticle(it)) }
        val pts = listOf(origin, origin, origin.add(2.0, 0.0, 0.0), origin.add(2.0, 3.0, 0.0))
        val look = ParticleVisual().throughBlocks(true).additive(true).glowing(true)
        val colors = ColorSource.gradient(Color.RED, Color.CYAN)
        val beam = Draw.polyline(m, pts, look, 0.2f, colorFn = colors)
        val old = Draw.polyline(m, pts, 0.2f, additive = true, glowing = true, colorFn = colors)
        val lines = members(beam)
        val reference = members(old)
        check(lines.size == 2 && reference.size == 2)
        check(lines.map { it.color() } == listOf(colors.colorAt(0.2), colors.colorAt(0.7)))
        for (i in lines.indices) {
            val a = checkNotNull(lines[i].visual())
            val b = checkNotNull(reference[i].visual())
            check(a.throughBlocks && !b.throughBlocks && a.additive && a.glowing)
            check(a.scaleW == b.scaleW && a.scaleH == b.scaleH && a.texture == b.texture)
            check(lines[i].position() == reference[i].position())
        }
        check(look.texture == null && look.scaleW == 0f && look.billboard)
        check(lines[0].visual() !== lines[1].visual())
        beam.remove()
        old.remove()
        delayedBeam = Draw.polyline(m, pts, look, taper = false, stagger = 2)
        check(delayedBeam.size() == 1 && delayedBeam.ticksUntilDrawReady() == 3L)

        breathing = Draw.circle(m, origin, 2.0, 3, scale = 1f)
            .oscillate(2f, 8, channel = OscillationChannel.SIZE, wave = OscillationWave.SINE)
        expanding = Draw.circle(m, origin, 2.0, 3, scale = 1f)
            .oscillate(2f, 8, channel = OscillationChannel.DISTANCE)

        val red = ColorSource.of(Color.RED)
        val cyan = ColorSource.of(Color.CYAN)
        val star = Draw.hexagram(m, origin, 2.0, 2, colorFn1 = red, colorFn2 = cyan)
        val points = members(star)
        check(points.map { it.color() } == List(6) { Color.RED } + List(6) { Color.CYAN })
        check(points[0].position() == origin.add(2.0, 0.0, 0.0))
        check(points[6].position().distanceTo(origin.add(1.0, 0.0, kotlin.math.sqrt(3.0))) < 1e-9)
        star.remove()
        delayedStar = Draw.hexagram(m, origin, 2.0, 2, stagger = 1)
        check(delayedStar.size() == 2 && delayedStar.ticksUntilDrawReady() == 6L)
        val wave = Draw.sineWave(m, origin, 4.0, 1.0, 1.0, 5)
        val sine = members(wave).map { it.position() }
        check(sine[1] == origin.add(-1.0, 1.0, 0.0) && sine.last().distanceTo(origin.add(2.0, 0.0, 0.0)) < 1e-9)
        wave.remove()
        val helix = Draw.helix(m, origin, 2.0, 4.0, -1.0, 4)
        check(members(helix).last().position().distanceTo(origin.add(0.0, 1.0, 2.0)) < 1e-9)
        helix.remove()
    }

    private fun startServerGroup() {
        val server = checkNotNull(LoaderPlatform.currentServer)
        server.execute {
            runCatching {
                val shared = ParticleManager.of(server.overworld(), "pd_smoke", ParticleBudget(4, 1, 8))
                check(!shared.isLocal && shared.getGroup(ring.id) == null)
                val group = ParticleGroup(expression.id, origin, shared)
                Draw.place(group, listOf(Draw.Placement(origin)))
                group.move(0, 2, 0, 30)
                remoteMember.complete(shared.store.getGroup(group.id)!!.memberIds().single())
                remote.complete(group)
            }.onFailure { remote.completeExceptionally(it) }
        }
    }

    private fun removeServerGroup() {
        check(remote.isDone)
        val group = remote.join()
        check(manager.getGroup(group.id) === expression)
        check(engine.containsParticle(remoteMember.join())) { "Server group failed to reach client" }
        checkNotNull(LoaderPlatform.currentServer).execute {
            runCatching { group.remove() }.onSuccess { removed.complete(Unit) }
                .onFailure { removed.completeExceptionally(it) }
        }
    }
}

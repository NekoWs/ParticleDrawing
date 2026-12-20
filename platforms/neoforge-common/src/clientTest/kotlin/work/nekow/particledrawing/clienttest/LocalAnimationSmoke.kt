package work.nekow.particledrawing.clienttest

import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.TrackPr
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Animation
import work.nekow.particledrawing.api.ClientAnimations
import work.nekow.particledrawing.api.ClientEffectHandle
import work.nekow.particledrawing.api.ClientEffects
import work.nekow.particledrawing.api.ClientKeyframes
import work.nekow.particledrawing.api.ClientParticleCameras
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.EffectOptions
import work.nekow.particledrawing.api.EffectRegistry
import work.nekow.particledrawing.core.client.CameraController
import work.nekow.particledrawing.core.client.ClientAnimationManager
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.ClientParticleKeyframes
import work.nekow.particledrawing.core.network.ParticleKeyframesPayload
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.platform.PlatformCompat
import java.util.UUID

internal object LocalAnimationSmoke {
    private lateinit var first: ClientEffectHandle
    private lateinit var second: ClientEffectHandle
    private var signed: ClientEffectHandle? = null
    private var firstFinished = 0
    private var secondFinished = 0
    private var paramChanges = 0
    private var pausedAt = -1

    fun tick(level: Level, age: Int) {
        check(Minecraft.getInstance().level === level)
        LocalKeyframeSmoke.tick(age)
        when (age) {
            0 -> start(level)
            2 -> {
                check(first.isActive() && second.isActive())
                check(status(first).particleCount >= 1 && status(second).particleCount >= 1)
                pausedAt = status(second).currentMs
                first.setParam("radius", 2.0)
                check(first.getParam("radius") == 2.0 && second.getParam("radius") == null)
                check(paramChanges == 1)
                ClientAnimationManager.stop(null) // Same entry point as a received stop-all packet.
                check(first.isActive() && second.isActive())
                check(signed?.isActive() != false)
            }
            4 -> {
                check(status(second).currentMs == pausedAt)
                check(status(first).currentMs > status(second).currentMs)
                first.seek(300.0).setSpeed(2.0)
                testCamera()
            }
            7 -> {
                check(status(first).currentMs >= 300)
                first.stop()
                check(firstFinished == 1 && !first.isActive())
                first.stop()
                check(firstFinished == 1 && second.isActive())
                signed?.stop()
                check(signed?.isActive() != true)
            }
            10 -> second.resume().setSpeed(2.0)
            15 -> check(second.isActive() && status(second).currentMs > pausedAt)
            45 -> {
                check(!second.isActive()) { "Local animation did not complete" }
                check(secondFinished == 1) { "Local completion callback must fire exactly once" }
            }
            65 -> {
                first.stop()
                second.stop()
                signed?.stop()
                check(firstFinished == 1 && secondFinished == 1)
            }
        }
    }

    private fun start(level: Level) {
        val origin = checkNotNull(Minecraft.getInstance().player).position().add(0.0, 3.0, 0.0)
        val animation = Animation.create {
            particle {
                id = "smoke"
                pos = Vec3.ZERO
                color = Color.CYAN
                scale = 1f
                glowing = true
                life = 1600
            }
            track {
                pr = TrackPr.POS_X
                ids = listOf("smoke")
                keyframe(0, 0.0, EasingType.LINEAR)
                keyframe(1600, 1.0, EasingType.LINEAR)
            }
            function {
                id = "smoke-fx"
                variable("radius", 1.0)
                duration = 1600
                source = "func setup() { let p = this.spawn(); p.pos = vec3(0, 1, 0); }"
            }
        }
        first = checkNotNull(ClientEffects.play(animation, Anchor.Fixed(origin), EffectOptions()))
        second = checkNotNull(ClientEffects.play(animation, Anchor.Fixed(origin.add(2.0, 0.0, 0.0)), EffectOptions()))
        check(first.id() != second.id())
        first.onFinished { id -> check(id == first.id()); firstFinished++ }
        second.onFinished { id -> check(id == second.id()); secondFinished++ }
        first.onParamChanged { id, name, value ->
            check(id == first.id() && name == "radius" && value == "2.0")
            paramChanges++
        }
        second.pause()

        // Exercise the existing remote entry and its stop-all path in the same world.
        val remoteId = UUID.randomUUID()
        ClientAnimationManager.play(remoteId, animation.animationModel, origin, level.gameTime)
        check(ClientAnimationManager.isActive(remoteId))
        ClientAnimationManager.stop(null)
        check(!ClientAnimationManager.isActive(remoteId) && first.isActive() && second.isActive())

        checkNotNull(LocalAnimationSmoke::class.java.getResourceAsStream("/editor-fixture/effect-additive.pdrawc")).use { input ->
            val key = Identifier.fromNamespaceAndPath("particledrawing", "local_smoke_fixture")
            val bytes = input.readBytes()
            check(ClientEffects.register(key, bytes))
            bytes.fill(0)
            check(!EffectRegistry.contains(key))
            signed = checkNotNull(ClientEffects.play(key, Anchor.Fixed(origin), EffectOptions().loop(true)))
            check(ClientEffects.unregister(key))
            check(ClientEffects.play(key, Anchor.Fixed(origin), EffectOptions()) == null)
        }
    }

    private fun status(handle: ClientEffectHandle) = ClientAnimations.playbacks().single { it.id == handle.id() }

    private fun testCamera() {
        if (!PlatformCompat.supportsCameraOverride) return
        val origin = checkNotNull(Minecraft.getInstance().player).position()
        try {
            ClientParticleCameras.lookAt(origin.add(0.0, 2.0, 0.0), origin.add(1.0, 2.0, 0.0), smooth = 0f)
            check(ClientParticleCameras.isActive())
            val local = checkNotNull(CameraController.freeCameraPose())
            check(local.yaw == -90f)
            CameraController.setFreeCamera(origin.x, origin.y, origin.z, 0f, 0f, 50f, 0.0)
            CameraController.clearFreeCamera()
            val after = checkNotNull(CameraController.freeCameraPose())
            check(ClientParticleCameras.isActive())
            // The interpolation step may turn a horizontal pitch of -0.0 into +0.0.
            check(after.x == local.x && after.y == local.y && after.z == local.z &&
                after.yaw == local.yaw && after.pitch == local.pitch && after.fov == local.fov) {
                "Remote camera stop changed local pose from $local to $after"
            }
        } finally {
            ClientParticleCameras.stop()
            CameraController.clearFreeCamera()
        }
        check(!ClientParticleCameras.isActive())
    }
}


/** Uses actual resource-pack loading and the engine's public particle observation API. */
private object LocalKeyframeSmoke {
    private val asset = Identifier.fromNamespaceAndPath("particledrawing", "local_smoke")
    private val resource = Identifier.fromNamespaceAndPath("particledrawing", "particle_keyframes/local_smoke.pdg.gz")
    private lateinit var localOrigin: Vec3
    private lateinit var remoteOrigin: Vec3
    private var stage = 0
    private var localIds = emptySet<UUID>()
    private var remoteIds = emptySet<UUID>()
    private var initialX = 0.0
    private var cancelledAge = -1
    private val engine get() = checkNotNull(ClientParticleEngine.instance())

    fun tick(age: Int) {
        if (age == 8) {
            val minecraft = Minecraft.getInstance()
            // The fixture is supplied by the local dev resource pack, never sourced from the user's saves.
            check(minecraft.resourceManager.getResource(resource).isPresent) { "Missing keyframe fixture: $resource" }
            val origin = checkNotNull(minecraft.player).position().add(0.0, 12.0, 0.0)
            localOrigin = origin.add(0.0, 0.0, 14.0)
            remoteOrigin = origin.add(0.0, 0.0, -14.0)
            check(ClientKeyframes.play(asset, localOrigin))
            check(ClientKeyframes.isActive())
        }
        if (age < 8) return
        check(age < 70 || stage == 4) { "Keyframe load, playback or stop isolation failed to complete (stage $stage)" }
        when (stage) {
            0 -> {
                check(ClientKeyframes.isActive()) { "Local keyframe resource failed to load" }
                val positions = sample(localOrigin)
                if (positions.size != 3) return
                localIds = positions.keys.toSet()
                initialX = positions.values.first().x
                playRemote()
                stage = 1
            }
            1 -> {
                val positions = sample(localOrigin)
                check(positions.keys == localIds)
                val loadedRemote = sample(remoteOrigin)
                if (loadedRemote.size != 3 || positions.values.none { it.x > initialX + 0.005 }) return
                remoteIds = loadedRemote.keys.toSet()
                // Actual remote payload receive path. Only its own clip may disappear.
                ClientParticleKeyframes.receive(ParticleKeyframesPayload(null))
                check(remoteIds.none(engine::containsParticle))
                check(localIds.all(engine::containsParticle) && ClientKeyframes.isActive())
                playRemote()
                stage = 2
            }
            2 -> {
                val loadedRemote = sample(remoteOrigin)
                if (loadedRemote.size != 3) return
                remoteIds = loadedRemote.keys.toSet()
                ClientKeyframes.stop()
                check(!ClientKeyframes.isActive() && localIds.none(engine::containsParticle))
                check(remoteIds.all(engine::containsParticle))
                ClientParticleKeyframes.receive(ParticleKeyframesPayload(null))
                check(remoteIds.none(engine::containsParticle))
                // Cancel a second local load before its async completion can mount particles.
                check(ClientKeyframes.play("particledrawing:local_smoke", localOrigin))
                ClientKeyframes.stop()
                check(!ClientKeyframes.isActive())
                cancelledAge = age
                stage = 3
            }
            3 -> {
                check(!ClientKeyframes.isActive() && sample(localOrigin).isEmpty())
                if (age >= cancelledAge + 5) {
                    stage = 4
                    org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing").info(
                        "[PD-CLIENT-SELFTEST] Keyframe resource, playback and stop isolation PASS",
                    )
                }
            }
        }
        if (age == 65) check(stage == 4)
    }

    private fun playRemote() {
        ClientParticleKeyframes.receive(ParticleKeyframesPayload(asset, remoteOrigin.x, remoteOrigin.y, remoteOrigin.z, 0f))
    }

    private fun sample(origin: Vec3): Map<UUID, Vec3> = buildMap {
        engine.forEachParticleSample(1f) { sample ->
            if (sample.alpha > 0f && sample.x in origin.x + 0.9..origin.x + 3.0 &&
                sample.y in origin.y - 0.1..origin.y + 1.1 && kotlin.math.abs(sample.z - origin.z) < 0.1) {
                put(sample.id, Vec3(sample.x, sample.y, sample.z))
            }
        }
    }
}

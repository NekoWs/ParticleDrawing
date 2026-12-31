package work.nekow.particledrawing.lighting

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.Minecraft
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3 as MinecraftVec
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.core.client.ShaderCompat
import work.nekow.particledrawing.light.LightMath
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.light.SpotlightField
import work.nekow.particledrawing.light.SpotlightField.Sample
import work.nekow.particledrawing.light.SpotlightOptics
import work.nekow.particledrawing.lighting.DynamicLightManager.LightSource
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.math.*

/** 用原版闪电的顶点格式提交局部光束和受光面。 */
internal object SpotlightBeams {
    private const val MAX_BEAMS = 32
    private const val MAX_DETAILED = 4

    class Beam(
        val field: SpotlightField, val origin: Vec3, val shape: LightShape,
        val rgb: Int, val power: Double, val air: Boolean,
    )

    private class Cached(
        val origin: Vec3, val shape: LightShape, val revision: Long, val field: SpotlightField,
    ) {
        fun overlaps(x: Int, y: Int?, z: Int): Boolean {
            val r = field.range + if (y == null) 10.0 else 2.0
            return abs(x - origin.x) <= r && abs(z - origin.z) <= r && (y == null || abs(y - origin.y) <= r)
        }
    }

    private val cache = hashMapOf<UUID, Cached>()

    fun invalidate(x: Int, y: Int?, z: Int) {
        if (cache.isNotEmpty()) cache.values.removeIf { it.revision == 0L && it.overlaps(x, y, z) }
    }

    fun clear() = cache.clear()

    fun collect(camera: MinecraftVec, postShader: Boolean = false): List<Beam> {
        val config = ParticleDrawingConfig.CLIENT
        val air = config.showSpotlightBeams.get()
        val surface = config.maxShadowedParticleLights.get() > 0 && DynamicLightManager.isTerrainEnabled() &&
            (postShader || !ShaderCompat.shaderpackActive())
        val brightness = config.lightBrightness.get()
        if ((!surface && !air) || !DynamicLightManager.hasActiveLights() || brightness <= 0.0) {
            clear()
            return emptyList()
        }
        val sources = DynamicLightManager.spotlights()
            .sortedWith(compareBy<LightSource> { camera.distanceToSqr(it.x, it.y, it.z) }.thenBy { it.id })
            .take(if (air) MAX_BEAMS else MAX_DETAILED).toList()
        if (sources.isEmpty()) {
            clear()
            return emptyList()
        }
        cache.keys.retainAll(sources.mapTo(hashSetOf()) { it.id })
        val result = ArrayList<Beam>(sources.size)
        for ((rank, source) in sources.withIndex()) {
            val shape = requireNotNull(source.shape)
            val detailed = rank < MAX_DETAILED
            val receiver = surface && detailed && source.occlusion != null && shape.outerDeg <= SpotlightField.MAX_ANGLE
            if (!air && !receiver) continue
            val origin = Vec3(source.x, source.y, source.z)
            val field = field(source, shape, origin, detailed, receiver) ?: continue
            result.add(Beam(field, origin.subtract(camera.x, camera.y, camera.z), shape,
                source.rgb, (source.luminance * brightness / 15.0).coerceIn(0.0, 1.0), air))
        }
        return result
    }

    private fun field(source: LightSource, shape: LightShape, origin: Vec3, detailed: Boolean, receiver: Boolean): SpotlightField? {
        val shadow = source.occlusion
        // 只有精细受光面需要密集采样。无阴影的近灯和远灯分别最多查询 81、13 次。
        val resolution = when {
            !detailed -> 2
            !receiver -> 5
            else -> ceil(1.35 * source.range * tan(Math.toRadians(shape.outerDeg))).toInt().coerceIn(8, 12)
        }
        val radius = if (detailed) ParticleDrawingConfig.CLIENT.spotlightEmitterRadius.get() else 0.0
        val cached = cache[source.id]
        if (cached != null && cached.origin == origin && cached.shape == shape &&
            cached.revision == source.occlusionRevision && cached.field.range == source.range &&
            cached.field.emitterRadius == radius && cached.field.resolution == resolution && cached.field.surfaces == receiver) return cached.field

        val minecraft = Minecraft.getInstance()
        val level = minecraft.level ?: return null
        val player = minecraft.player ?: return null
        val start = MinecraftVec(origin.x, origin.y, origin.z)
        val field = SpotlightField(shape, source.range, resolution, origin, shadow?.index, receiver, radius) { dir ->
            val end = start.add(dir.x * source.range, dir.y * source.range, dir.z * source.range)
            val hit = level.clip(ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
            if (hit.type == HitResult.Type.MISS) source.range else hit.location.distanceTo(start)
        }
        cache[source.id] = Cached(origin, shape, source.occlusionRevision, field)
        return field
    }

    fun draw(beams: List<Beam>, pose: PoseStack.Pose, vertices: VertexConsumer) {
        drawReceivers(beams, pose, vertices)
        drawAir(beams, pose, vertices)
    }

    fun drawReceivers(beams: List<Beam>, pose: PoseStack.Pose, vertices: VertexConsumer) {
        for (beam in beams) {
            if (beam.field.patches.isNotEmpty()) Mesh(beam, pose, vertices).receivers()
        }
    }

    fun drawAir(beams: List<Beam>, pose: PoseStack.Pose, vertices: VertexConsumer) {
        for (beam in beams) if (beam.air) Mesh(beam, pose, vertices).air()
    }

    private class Mesh(val beam: Beam, val pose: PoseStack.Pose, val vertices: VertexConsumer) {
        private val f = beam.field
        private val camera = beam.origin.scale(-1.0)
        private val eye = camera.normalize()
        private val aperture = min(f.emitterRadius, f.range * f.sinHalfAngle * 0.12)
        private val facing = eye.dot(f.axis)
        private val phase = 0.95 + 0.5 * max(0.0, facing).pow(3)

        fun receivers() {
            for (patch in f.patches) {
                val row = patch.stride
                for (y in 0 until row - 1) for (x in 0 until row - 1) {
                    val i = y * row + x
                    val b = patch.brightness
                    if (b[i] + b[i + 1] + b[i + row] + b[i + row + 1] < 0.002) continue
                    receiverVertex(patch, i)
                    receiverVertex(patch, i + 1)
                    receiverVertex(patch, i + row + 1)
                    receiverVertex(patch, i + row)
                }
            }
        }

        private fun receiverVertex(patch: SpotlightField.Patch, i: Int) {
            val light = patch.brightness[i]
            vertex(patch.positions[i], 1.0, 0.82 * light / (1.0 + 0.60 * light))
        }

        // 沿光轴展开三张截面，宽度方向连续渐变，避免多层透明锥壳在轮廓处形成亮线。
        fun air() {
            val side = f.axis.cross(eye)
            // 沿轴看时纵切片会退化成线，逐渐换成朝向观察者的横截面。
            val ratio = side.length() / max(0.02, f.sinHalfAngle)
            val t = ((1.3 - ratio) / 0.8).coerceIn(0.0, 1.0)
            val axial = t * t * (3.0 - 2.0 * t)
            if (axial > 0.0) crossSections(axial)
            if (axial >= 1.0) return
            val width = side.normalize()
            val depth = width.cross(f.axis)
            val dx = width.dot(f.right)
            val dy = width.dot(f.up)
            val nx = depth.dot(f.right)
            val ny = depth.dot(f.up)
            val detailed = f.resolution > 3
            val steps = if (detailed) 7 else 4
            val across = if (detailed) 8 else 4
            val layers = if (detailed) 1 else 0
            for (layer in -layers..layers) {
                val offset = 0.45 * layer
                val radius = sqrt(1.0 - offset * offset)
                val strength = phase * (1.0 - axial) * if (detailed) 0.18 else 0.39
                var previous = f.sample(nx * offset - dx * radius, ny * offset - dy * radius)
                for (column in 1 - across..across) {
                    val x = radius * column / across
                    val current = f.sample(nx * offset + dx * x, ny * offset + dy * x)
                    val end = max(previous.length, current.length)
                    for (step in 0 until steps) {
                        val d0 = end * step * step / (steps * steps)
                        val d1 = end * (step + 1) * (step + 1) / (steps * steps)
                        airVertex(previous, d0, strength)
                        airVertex(current, d0, strength)
                        airVertex(current, d1, strength)
                        airVertex(previous, d1, strength)
                    }
                    previous = current
                }
            }
        }

        private fun crossSections(weight: Double) {
            val length = if (facing > 0.0) min(f.range, beam.origin.length()) else f.range
            val half = if (f.resolution > 3) 5 else 3
            val sign = if (facing > 0.0) 1 else -1
            val size = 2 * half + 1
            val samples = Array(size * size) { i ->
                f.sample((i % size - half).toDouble() / half, sign * (i / size - half).toDouble() / half)
            }
            for (layer in 1..3) {
                val depth = length * layer * layer / 14.0
                fun emit(i: Int) {
                    val sample = samples[i]
                    val d = depth / sample.dir.dot(f.axis)
                    val visible = ((sample.length - d) / max(0.02, depth * 0.3)).coerceIn(0.0, 1.0)
                    scatter(sample, d, weight * phase * 0.19 * visible)
                }
                for (y in 0 until size - 1) for (x in 0 until size - 1) {
                    val i = y * size + x
                    emit(i)
                    emit(i + 1)
                    emit(i + size + 1)
                    emit(i + size)
                }
            }
        }

        private fun airVertex(s: Sample, distance: Double, strength: Double) {
            val d = min(s.length, distance)
            scatter(s, d, strength * min(1.0, (d + aperture) / 0.18))
        }

        private fun scatter(s: Sample, d: Double, strength: Double) {
            val fade = LightMath.attenuation(d, f.range, beam.shape.falloff) / (1.0 + 0.18 * d)
            if (f.resolution <= 3) {
                vertex(s.dir, d, strength * s.density * fade)
                return
            }
            // 对长光程做饱和映射，避免正对灯头时加色过曝。近灯口由圆盘平滑过渡到锥形。
            val path = SpotlightOptics.pathLength(f.axis, f.cosSquared, camera, s.dir, d, s.length)
            val width = max(0.0, aperture - d * f.sinHalfAngle)
            val thickness = path + 1.5 * width
            val weight = 1.28 * thickness / (0.8 + thickness)
            val alpha = strength * s.density * fade * weight
            if (width > 0.0) {
                val radial = s.dir.subtract(f.axis.scale(s.dir.dot(f.axis)))
                vertex(s.dir.scale(d).add(radial.scale(width / f.sinHalfAngle)), 1.0, alpha)
            } else {
                vertex(s.dir, d, alpha)
            }
        }

        private fun vertex(p: Vec3, scale: Double, amount: Double) {
            val alpha = (255.0 * amount * beam.power).roundToInt().coerceIn(0, 255)
            val o = beam.origin
            vertices.lightVertex(pose,
                (o.x + p.x * scale).toFloat(),
                (o.y + p.y * scale).toFloat(),
                (o.z + p.z * scale).toFloat(),
                (alpha shl 24) or beam.rgb)
        }
    }
}

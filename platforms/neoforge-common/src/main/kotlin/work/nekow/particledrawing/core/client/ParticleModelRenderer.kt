package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import org.joml.Quaternionf
import org.joml.Vector3f
import work.nekow.particledrawing.animation.ParticleUvRegion
import work.nekow.particledrawing.api.ParticleMeshSampler
import work.nekow.particledrawing.api.ParticleMeshUv
import work.nekow.particledrawing.api.ParticleTriangle
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.platform.toMinecraft
import work.nekow.particledrawing.render.SurfaceDecal
import work.nekow.particledrawing.render.SurfaceDecalWrap
import work.nekow.particledrawing.render.WorldBounds
import work.nekow.particledrawing.render.TextureAlpha

/** 三角网格共用粒子层的颜色、混合、贴图和光图。 */
internal object ParticleModelRenderer {
    data class Face(val triangle: ParticleTriangle, val normal: Vec3) {
        val uv get() = triangle.uv ?: fallbackUv
    }
    class Model(val faces: List<Face>, val patches: List<SurfaceDecal.Patch> = emptyList()) {
        val fixedRadius = patches.maxOfOrNull { patch -> patch.vertices.maxOf { it.position.length().toFloat() } } ?: 0f
    }

    private val cache = linkedMapOf<ResourceId, Model>()
    private val octahedron = ResourceId.parse("particledrawing:builtin/octahedron")
    private val cube = ResourceId.parse("particledrawing:builtin/cube")
    private val topLeft = ParticleMeshUv(0.0, 0.0)
    private val bottomLeft = ParticleMeshUv(0.0, 1.0)
    private val bottomRight = ParticleMeshUv(1.0, 1.0)
    private val topRight = ParticleMeshUv(1.0, 0.0)
    private val fallbackUv = Triple(bottomLeft, bottomRight, topLeft)

    fun model(id: ResourceId): Model = cache[id] ?: load(id).also {
        if (cache.size >= MAX_CACHE) cache.remove(cache.keys.first())
        cache[id] = it
    }

    private val uvModels = linkedMapOf<Int, Model>()
    private val uvCellBounds = linkedMapOf<Int, List<Pair<ParticleMeshUv, ParticleMeshUv>>>()
    private val cubeNormals = listOf(
        Vec3(1.0, 0.0, 0.0), Vec3(-1.0, 0.0, 0.0),
        Vec3(0.0, 1.0, 0.0), Vec3(0.0, -1.0, 0.0),
        Vec3(0.0, 0.0, 1.0), Vec3(0.0, 0.0, -1.0),
    )

    /** A fragment samples the union of the rectangles on its six faces. */
    fun cellSamplesAlpha(alpha: TextureAlpha, uv: ParticleUvRegion, cell: Int): Boolean {
        val bounds = uvCellBounds[cell] ?: cubeNormals.map { normal ->
            cellUv(cell, normal, topLeft) to cellUv(cell, normal, bottomRight)
        }.also {
            if (uvCellBounds.size >= 4096) uvCellBounds.remove(uvCellBounds.keys.first())
            uvCellBounds[cell] = it
        }
        fun mix(start: Float, end: Float, fraction: Double): Float {
            val ratio = fraction.toFloat()
            return start * (1f - ratio) + end * ratio
        }
        return bounds.any { (start, end) ->
            alpha.samplesAlpha(
                mix(uv.u0, uv.u1, start.u), mix(uv.v0, uv.v1, start.v),
                mix(uv.u0, uv.u1, end.u), mix(uv.v0, uv.v1, end.v),
            )
        }
    }
    private val unavailable = linkedSetOf<ResourceId>()

    /** Legacy rendering bakes the same per-face crop that the instance shader evaluates. */
    fun withUvCell(model: Model, cell: Int): Model {
        if (cell == 0) return model
        return uvModels[cell] ?: Model(model.faces.map { face ->
            val (a, b, c) = face.uv
            val normal = face.normal
            Face(face.triangle.copy(uv = Triple(cellUv(cell, normal, a), cellUv(cell, normal, b), cellUv(cell, normal, c))), normal)
        }).also {
            if (uvModels.size >= 4096) uvModels.remove(uvModels.keys.first())
            uvModels[cell] = it
        }
    }

    internal fun cellUv(cell: Int, normal: Vec3, corner: ParticleMeshUv): ParticleMeshUv {
        val bits = cell - 1
        val x = bits and 15
        val y = bits shr 4 and 15
        val z = bits shr 8 and 15
        val nx = (bits shr 12 and 15) + 1
        val ny = (bits shr 16 and 15) + 1
        val nz = (bits shr 20 and 15) + 1
        val (u, v) = corner
        return when {
            normal.x > 0.5 -> ParticleMeshUv((nz - 1 - z + u) / nz, (ny - 1 - y + v) / ny)
            normal.x < -0.5 -> ParticleMeshUv((z + u) / nz, (ny - 1 - y + v) / ny)
            normal.y > 0.5 -> ParticleMeshUv((x + u) / nx, (z + v) / nz)
            normal.y < -0.5 -> ParticleMeshUv((x + u) / nx, (nz - 1 - z + v) / nz)
            normal.z > 0.5 -> ParticleMeshUv((x + u) / nx, (ny - 1 - y + v) / ny)
            else -> ParticleMeshUv((nx - 1 - x + u) / nx, (ny - 1 - y + v) / ny)
        }
    }
    private val logger = LogUtils.getLogger()

    /** A model reference in an animation can outlive the resource pack providing it. */
    fun animationModel(id: ResourceId): Model? {
        if (id in unavailable) return null
        return try {
            model(id)
        } catch (error: Exception) {
            if (unavailable.size >= MAX_CACHE) unavailable.remove(unavailable.first())
            unavailable.add(id)
            logger.warn("Could not load animation particle model {}. Drawing a quad instead.", id, error)
            null
        }
    }

    fun clear() {
        cache.clear()
        uvModels.clear()
        uvCellBounds.clear()
        unavailable.clear()
    }

    private fun load(id: ResourceId): Model {
        val mesh = when (id) {
            octahedron -> builtinOctahedron()
            cube -> builtinCube()
            else -> {
                val manager = Minecraft.getInstance().resourceManager
                val resource = manager.getResource(id.toMinecraft()).orElse(null)
                requireNotNullLocalized(resource) { translation("error.mesh.missing", id) }.open().use(ParticleMeshSampler::readObj)
            }
        }
        return normalize(mesh, preserveUv = id == cube)
    }

    internal fun normalize(mesh: List<ParticleTriangle>, preserveUv: Boolean = false): Model {
        requireLocalized(mesh.isNotEmpty() && mesh.size <= MAX_FACES) { translation("error.mesh.model_size", MAX_FACES) }
        val vertices = mesh.flatMap { listOf(it.a, it.b, it.c) }
        val low = Vec3(vertices.minOf { it.x }, vertices.minOf { it.y }, vertices.minOf { it.z })
        val high = Vec3(vertices.maxOf { it.x }, vertices.maxOf { it.y }, vertices.maxOf { it.z })
        val center = low.lerp(high, 0.5)
        val radius = vertices.maxOf { it.distanceTo(center) }
        requireLocalized(radius.isFinite() && radius > 0.0) { translation("error.mesh.empty") }
        fun unit(v: Vec3) = v.subtract(center).scale(1.0 / radius)
        val triangles = mesh.map {
            ParticleTriangle(unit(it.a), unit(it.b), unit(it.c), uv = if (preserveUv) it.uv else null)
        }.filter {
            it.b.subtract(it.a).cross(it.c.subtract(it.a)).lengthSqr() > 1e-14
        }
        requireLocalized(triangles.isNotEmpty()) { translation("error.mesh.empty") }
        return Model(triangles.map { face ->
            Face(face, face.b.subtract(face.a).cross(face.c.subtract(face.a)).normalize())
        })
    }

    private fun builtinOctahedron(): List<ParticleTriangle> {
        val top = Vec3(0.0, 1.0, 0.0)
        val bottom = top.scale(-1.0)
        val equator = listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 0.0, 1.0), Vec3(-1.0, 0.0, 0.0), Vec3(0.0, 0.0, -1.0))
        return equator.indices.flatMap { i ->
            val a = equator[i]
            val b = equator[(i + 1) % equator.size]
            listOf(ParticleTriangle(top, b, a), ParticleTriangle(bottom, a, b))
        }
    }

    private fun builtinCube(): List<ParticleTriangle> {
        val vertices = listOf(
            Vec3(-1.0, -1.0, -1.0), Vec3(1.0, -1.0, -1.0), Vec3(1.0, 1.0, -1.0), Vec3(-1.0, 1.0, -1.0),
            Vec3(-1.0, -1.0, 1.0), Vec3(1.0, -1.0, 1.0), Vec3(1.0, 1.0, 1.0), Vec3(-1.0, 1.0, 1.0),
        )
        // Preserve each face's winding and diagonal. UV corners follow BoxGeometry, with v = 0 at the image top.
        val corners = listOf(topLeft, bottomLeft, bottomRight, topRight)
        fun face(a: Int, b: Int, c: Int, d: Int, firstCorner: ParticleMeshUv): List<ParticleTriangle> {
            val start = corners.indexOf(firstCorner)
            val uv = List(4) { corners[(start + it) % corners.size] }
            return listOf(
                ParticleTriangle(vertices[a], vertices[b], vertices[c], uv = Triple(uv[0], uv[1], uv[2])),
                ParticleTriangle(vertices[a], vertices[c], vertices[d], uv = Triple(uv[0], uv[2], uv[3])),
            )
        }
        return face(0, 3, 2, 1, bottomRight) + face(4, 5, 6, 7, bottomLeft) +
            face(0, 4, 7, 3, bottomLeft) + face(1, 2, 6, 5, bottomRight) +
            face(0, 1, 5, 4, bottomLeft) + face(3, 7, 6, 2, topLeft)
    }

    fun decal(position: Vec3, hit: Vec3, normal: Vec3, radius: Double, wrap: Boolean, liquid: Boolean): Model? {
        val range = radius + SurfaceDecal.DEPTH
        // 包裹需要比较所有相邻面。大范围液体用平面投影，避免整片水体参与两两遮挡检查。
        val fold = wrap && (!liquid || radius <= 4.0)
        val origin = if (fold) hit else position
        // 液体形状在一个方块内，正交贴花只查询命中平面附近的薄层。
        val depth = if (liquid && !fold) minOf(range, SurfaceDecal.DEPTH + 1.0) else range
        val x = if (normal.x == 0.0) range else depth
        val y = if (normal.y == 0.0) range else depth
        val z = if (normal.z == 0.0) range else depth
        val box = WorldBounds(origin.add(-x, -y, -z), origin.add(x, y, z))
        val shapes = if (liquid) ClientParticleWorld.liquidShapes(box, hit, normal) else ClientParticleWorld.blockShapes(box)
        val patches = if (fold && (!liquid || shapes.size <= SurfaceDecal.MAX_PATCHES * 4))
            SurfaceDecalWrap.project(origin, normal, radius, shapes, position)
            else SurfaceDecal.project(position, normal, radius, shapes, mergeCoplanar = liquid)
        return if (patches.isEmpty()) null else Model(emptyList(), patches)
    }

    private val scratch = Vector3f()

    fun draw(
        model: Model, consumer: VertexConsumer, position: Vector3f, rotation: Quaternionf,
        width: Float, height: Float, u0: Float, u1: Float, v0: Float, v1: Float, color: Int, light: Int,
    ) {
        if (!ParticleGeometryBudget.reserve(model.faces.size + model.patches.size)) return
        for (patch in model.patches) for ((point, u, v) in patch.vertices) {
            consumer.addVertex(position.x + point.x.toFloat(), position.y + point.y.toFloat(), position.z + point.z.toFloat())
                .setUv(u0 + (u1 - u0) * u, v1 + (v0 - v1) * v).setColor(color).setLight(light)
        }
        for (face in model.faces) {
            val (a, b, c) = face.triangle
            val (uvA, uvB, uvC) = face.uv
            val normal = face.normal
            rotation.transform(scratch.set(normal.x.toFloat(), normal.y.toFloat(), normal.z.toFloat()))
            val shade = (0.70f + 0.28f * scratch.y + 0.10f * scratch.x).coerceIn(0.32f, 1f)
            val shaded = (color and -0x1000000) or
                (((color ushr 16 and 255) * shade).toInt() shl 16) or
                (((color ushr 8 and 255) * shade).toInt() shl 8) or ((color and 255) * shade).toInt()

            fun vertex(point: Vec3, uv: ParticleMeshUv) {
                rotation.transform(scratch.set((point.x * width).toFloat(), (point.y * height).toFloat(), (point.z * height).toFloat()))
                consumer.addVertex(position.x + scratch.x, position.y + scratch.y, position.z + scratch.z)
                    .setUv(u0 + (u1 - u0) * uv.u.toFloat(), v0 + (v1 - v0) * uv.v.toFloat())
                    .setColor(shaded).setLight(light)
            }

            // 粒子通道使用四边形，重复末顶点提交一个退化的第二三角。
            vertex(a, uvA)
            vertex(b, uvB)
            vertex(c, uvC)
            vertex(c, uvC)
        }
    }

    private const val MAX_FACES = 128
    private const val MAX_CACHE = 64
}

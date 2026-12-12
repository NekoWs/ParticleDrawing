package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.feature.ParticleFeatureRenderer.ParticleBufferCache
import net.minecraft.client.renderer.state.CameraRenderState
import net.minecraft.client.renderer.state.QuadParticleRenderState
import org.joml.Quaternionf
import org.joml.Vector3f
import work.nekow.particledrawing.platform.writeExtractedParticleTransform

/** 同一份四边形数据可交给原版提交，也可在场景合成阶段逐层读取。 */
class OrientedQuadRenderState internal constructor(internal val compactScene: Boolean) : QuadParticleRenderState() {
    constructor() : this(false)

    init {
        // 1.21.9–1.21.11 的场景管线只接收展开顶点，共享批次池必须选择普通布局。
        require(!compactScene)
    }

    private class Quads {
        var floats = FloatArray(128 * STRIDE)
        var colors = IntArray(128)
        var lights = IntArray(128)
        var models = arrayOfNulls<ParticleModelRenderer.Model>(128)
        var size = 0

        fun reserve(): Int {
            if (size == colors.size) {
                val capacity = colors.size * 2
                floats = floats.copyOf(capacity * STRIDE)
                colors = colors.copyOf(capacity)
                lights = lights.copyOf(capacity)
                models = models.copyOf(capacity)
            }
            return size++
        }

        fun clear() {
            models.fill(null, 0, size)
            size = 0
        }
    }

    private val quads = linkedMapOf<SingleQuadParticle.Layer, Quads>()
    private val ribbons = linkedMapOf<SingleQuadParticle.Layer, RibbonVertices>()
    private val rotation = Quaternionf()
    private val offset = Vector3f()
    private val position = Vector3f()
    var pendingWidth = -1f
    internal var pendingModel: ParticleModelRenderer.Model? = null

    internal fun ribbonVertices(layer: SingleQuadParticle.Layer) = ribbons.getOrPut(layer) { RibbonVertices() }

    fun layers(): Set<SingleQuadParticle.Layer> =
        quads.keys.filterTo(linkedSetOf()) { quads.getValue(it).size > 0 }.also { active ->
            ribbons.forEach { (layer, ribbon) -> if (!ribbon.isEmpty) active.add(layer) }
        }

    fun isEmpty(): Boolean = quads.values.all { it.size == 0 } && ribbons.values.all { it.isEmpty }

    override fun add(
        layer: SingleQuadParticle.Layer, x: Float, y: Float, z: Float,
        xRot: Float, yRot: Float, zRot: Float, wRot: Float, scale: Float,
        u0: Float, u1: Float, v0: Float, v1: Float, color: Int, lightCoords: Int,
    ) {
        val data = quads.getOrPut(layer) { Quads() }
        val index = data.reserve()
        val start = index * STRIDE
        val values = data.floats
        values[start] = x
        values[start + 1] = y
        values[start + 2] = z
        values[start + 3] = xRot
        values[start + 4] = yRot
        values[start + 5] = zRot
        values[start + 6] = wRot
        values[start + 7] = if (pendingWidth < 0f) scale else pendingWidth
        values[start + 8] = scale
        values[start + 9] = u0
        values[start + 10] = u1
        values[start + 11] = v0
        values[start + 12] = v1
        data.colors[index] = color
        data.lights[index] = lightCoords
        data.models[index] = pendingModel
        pendingWidth = -1f
        pendingModel = null
    }

    fun buildLayer(layer: SingleQuadParticle.Layer, builder: VertexConsumer) {
        val data = quads[layer]
        if (data != null) for (index in 0 until data.size) {
            val start = index * STRIDE
            val values = data.floats
            position.set(values[start], values[start + 1], values[start + 2])
            rotation.set(values[start + 3], values[start + 4], values[start + 5], values[start + 6])
            val width = values[start + 7]
            val height = values[start + 8]
            val u0 = values[start + 9]
            val u1 = values[start + 10]
            val v0 = values[start + 11]
            val v1 = values[start + 12]
            val color = data.colors[index]
            val light = data.lights[index]
            val model = data.models[index]
            if (model != null) {
                ParticleModelRenderer.draw(model, builder, position, rotation, width, height, u0, u1, v0, v1, color, light)
            } else {
                vertex(builder, 1f, -1f, width, height, u1, v1, color, light)
                vertex(builder, 1f, 1f, width, height, u1, v0, color, light)
                vertex(builder, -1f, 1f, width, height, u0, v0, color, light)
                vertex(builder, -1f, -1f, width, height, u0, v1, color, light)
            }
        }
        ribbons[layer]?.writeTo(builder)
    }

    private fun vertex(
        builder: VertexConsumer,
        nx: Float, ny: Float, width: Float, height: Float,
        u: Float, v: Float, color: Int, light: Int,
    ) {
        cornerOffset(nx, ny, width, height, rotation, offset)
        offset.add(position)
        builder.addVertex(offset.x, offset.y, offset.z).setUv(u, v).setColor(color).setLight(light)
    }

    override fun clear() {
        quads.values.forEach(Quads::clear)
        ribbons.values.forEach(RibbonVertices::clear)
        pendingWidth = -1f
        pendingModel = null
    }

    override fun submit(collector: SubmitNodeCollector, camera: CameraRenderState) {
        if (!isEmpty()) collector.submitParticleGroup(this)
    }

    override fun prepare(cache: ParticleBufferCache): PreparedBuffers? = ByteBufferBuilder(16384).use { storage ->
        val builder = CountingBuilder(storage)
        val prepared = linkedMapOf<SingleQuadParticle.Layer, PreparedLayer>()
        for (layer in layers()) {
            val offset = builder.count
            buildLayer(layer, builder)
            val vertices = builder.count - offset
            if (vertices != 0) prepared[layer] = PreparedLayer(offset, vertices / 4 * 6)
        }
        builder.build()?.use { mesh ->
            cache.write(mesh.vertexBuffer())
            val indexCount = mesh.drawState().indexCount()
            RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS).getBuffer(indexCount)
            PreparedBuffers(indexCount, writeExtractedParticleTransform(), prepared)
        }
    }

    private class CountingBuilder(storage: ByteBufferBuilder) :
        BufferBuilder(storage, VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE) {
        var count = 0
            private set

        override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer {
            count++
            return super.addVertex(x, y, z)
        }
    }

    companion object {
        private const val STRIDE = 13

        @JvmStatic
        fun cornerOffset(nx: Float, ny: Float, width: Float, height: Float, rotation: Quaternionf, out: Vector3f) {
            out.set(nx * width, ny * height, 0f).rotate(rotation)
        }
    }
}

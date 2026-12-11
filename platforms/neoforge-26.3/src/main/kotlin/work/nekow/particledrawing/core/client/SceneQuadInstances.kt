package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexConsumer
import org.lwjgl.system.MemoryUtil
import work.nekow.particledrawing.api.ParticleSceneMaterial

/** Stores scene primitives before sorting and uploads the sorted records as texels. */
internal abstract class SceneQuadInstances : SceneQuadBatch {
    private var words = IntArray(1024)
    private var starts = IntArray(64)
    private var materials = IntArray(64)
    private var count = 0
    private var size = 0
    private var material = 0
    private var flags = 0
    private var quadFlags = IntArray(64)
    private var vertex = 0
    private var rawRecord = 0
    private var corner = 0
    private var order: SceneParticleOrder? = null
    private var draw = 0
    private val buffers = arrayListOf<SceneGpuBuffer>()
    private val bufferViews = arrayListOf<SceneGpuBufferSlice>()

    override fun begin(order: SceneParticleOrder, draw: Int) {
        count = 0
        size = 0
        corner = 0
        this.order = order
        this.draw = draw
    }

    override fun material(material: ParticleSceneMaterial, textureSlot: Int, additive: Boolean) {
        this.material = packSceneMaterial(material)
        flags = (textureSlot shl 16) or (if (additive) Int.MIN_VALUE else 0)
    }

    private fun reserve(length: Int): Int {
        if (size + length > words.size) words = words.copyOf(words.size * 2)
        if (count == starts.size) {
            starts = starts.copyOf(count * 2)
            materials = materials.copyOf(count * 2)
            quadFlags = quadFlags.copyOf(count * 2)
        }
        materials[count] = material
        quadFlags[count] = flags
        starts[count++] = size
        return size.also { size += length }
    }

    override fun sprite(
        x: Float, y: Float, z: Float, qx: Float, qy: Float, qz: Float, qw: Float,
        width: Float, height: Float, u0: Float, u1: Float, v0: Float, v1: Float, color: Int, light: Int,
    ) {
        val at = reserve(16)
        words[at] = x.toRawBits()
        words[at + 1] = y.toRawBits()
        words[at + 2] = z.toRawBits()
        words[at + 3] = 0
        words[at + 4] = qx.toRawBits()
        words[at + 5] = qy.toRawBits()
        words[at + 6] = qz.toRawBits()
        words[at + 7] = qw.toRawBits()
        words[at + 8] = width.toRawBits()
        words[at + 9] = height.toRawBits()
        words[at + 10] = color
        words[at + 11] = light
        words[at + 12] = u0.toRawBits()
        words[at + 13] = u1.toRawBits()
        words[at + 14] = v0.toRawBits()
        words[at + 15] = v1.toRawBits()
        val order = checkNotNull(order)
        order.addQuad(draw, order.depth(x, y, z))
    }

    override fun centerline(section: IntArray, start: Int) {
        val at = reserve(28)
        section.copyInto(words, at, start, start + 28)
        val order = checkNotNull(order)
        val a = order.depth(Float.fromBits(words[at]), Float.fromBits(words[at + 1]), Float.fromBits(words[at + 2]))
        val b = order.depth(Float.fromBits(words[at + 4]), Float.fromBits(words[at + 5]), Float.fromBits(words[at + 6]))
        order.addQuad(draw, (a + b) * 0.5)
    }

    override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer {
        if (corner == 0) {
            rawRecord = reserve(32)
            words[rawRecord + 3] = 1
        }
        vertex = rawRecord + 4 + 7 * corner
        corner = (corner + 1) % 4
        words[vertex] = x.toRawBits()
        words[vertex + 1] = y.toRawBits()
        words[vertex + 2] = z.toRawBits()
        return this
    }

    override fun setUv(u: Float, v: Float): VertexConsumer {
        words[vertex + 3] = u.toRawBits()
        words[vertex + 4] = v.toRawBits()
        return this
    }

    override fun setColor(argb: Int): VertexConsumer {
        words[vertex + 5] = argb
        return this
    }

    override fun setColor(red: Int, green: Int, blue: Int, alpha: Int): VertexConsumer =
        setColor((alpha and 255) shl 24 or ((red and 255) shl 16) or ((green and 255) shl 8) or (blue and 255))

    override fun setUv1(u: Int, v: Int): VertexConsumer = this

    override fun setUv2(u: Int, v: Int): VertexConsumer {
        words[vertex + 6] = (u and 65535) or (v shl 16)
        return this
    }

    override fun setNormal(x: Float, y: Float, z: Float): VertexConsumer = this
    override fun setLineWidth(width: Float): VertexConsumer = this

    private var scratchBytes = MemoryUtil.memAlloc(0)
    private var scratch = scratchBytes.asIntBuffer()

    override fun upload(indices: IntArray, count: Int) {
        check(this.count == count && corner == 0)
        if (count == 0) return
        val device = RenderSystem.getDevice()
        val encoder = device.createCommandEncoder()
        val pageCount = (count + SCENE_QUAD_PAGE_CAPACITY - 1) / SCENE_QUAD_PAGE_CAPACITY
        for (page in 0 until pageCount) {
            val first = page * SCENE_QUAD_PAGE_CAPACITY
            val end = minOf(first + SCENE_QUAD_PAGE_CAPACITY, count)
            val headers = ((end - first) * 2 + 3) and -4
            val maximum = headers + (end - first) * 32
            if (scratch.capacity() < maximum) {
                scratchBytes = MemoryUtil.memRealloc(scratchBytes.clear(), maximum * Int.SIZE_BYTES)
                scratch = scratchBytes.asIntBuffer()
            }
            var at = headers
            for (i in first until end) {
                val index = indices[i]
                val source = starts[index]
                val length = (if (index + 1 == count) size else starts[index + 1]) - source
                val header = (i - first) * 2
                scratch.put(header, at / 4 or quadFlags[index])
                scratch.put(header + 1, materials[index])
                scratch.put(at, words, source, length)
                at += length
            }
            val bytes = at.toLong() * Int.SIZE_BYTES
            val previous = buffers.getOrNull(page)
            if (previous == null || previous.size() < bytes) {
                previous?.close()
                val capacity = maxOf(4096L, java.lang.Long.highestOneBit(bytes - 1) * 2)
                device.createBuffer({ "Particle scene instances" }, sceneQuadBufferUsage(), capacity).also {
                    if (previous == null) {
                        buffers += it
                        bufferViews += it.slice()
                    } else {
                        buffers[page] = it
                        bufferViews[page] = it.slice()
                    }
                }
            }
            scratchBytes.clear().limit(bytes.toInt())
            encoder.writeToBuffer(bufferViews[page], scratchBytes)
        }
    }

    override fun page(index: Int): SceneGpuBufferSlice = bufferViews[index]

    override fun close() {
        buffers.forEach(SceneGpuBuffer::close)
        buffers.clear()
        bufferViews.clear()
        MemoryUtil.memFree(scratchBytes)
    }
}

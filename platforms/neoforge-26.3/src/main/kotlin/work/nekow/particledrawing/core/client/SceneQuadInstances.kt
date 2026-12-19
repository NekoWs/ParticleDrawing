package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexConsumer
import work.nekow.particledrawing.api.ParticleSceneMaterial
import java.nio.ByteBuffer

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
    private var allocatedBytes = 0L

    override fun begin(order: SceneParticleOrder, draw: Int) {
        count = 0
        size = 0
        corner = 0
        this.order = order
        this.draw = draw
    }

    override fun material(material: ParticleSceneMaterial, textureSlot: Int, additive: Boolean) {
        this.material = packSceneMaterial(material)
        // scene_particle.vsh：高位为加色标志和两位纹理槽，低 29 位为本页内的 texel 偏移。
        flags = (textureSlot shl 29) or (if (additive) Int.MIN_VALUE else 0)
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

    override fun ribbon(section: IntArray, start: Int) {
        val kind = section[start + 3]
        val length = RibbonVertices.recordWords(kind)
        val at = reserve(length)
        section.copyInto(words, at, start, start + length)
        val order = checkNotNull(order)
        if (kind == RibbonVertices.STRIP) {
            // 与 SceneParticleVertices 按相同的四角顺序和精度计算深度，保持透明排序的平局顺序。
            var depth = 0.0
            for (corner in 0..3) {
                val p = at + corner * 4
                depth += order.depth(Float.fromBits(words[p]), Float.fromBits(words[p + 1]), Float.fromBits(words[p + 2]))
            }
            order.addQuad(draw, depth * 0.25)
            return
        }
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

    private var deviceWords = 0
    final override val usage = SceneBufferUsage()
    final override var pageCapacity = SCENE_QUAD_PAGE_CAPACITY
        private set

    /** 设备要求绑定整个 texel buffer，取整后的分配容量也必须在上限内。 */
    internal fun pageWordLimit(texels: Long, allocationBytes: Long): Int {
        val limit = minOf(texels * 16L, allocationBytes, 32L * 1024 * 1024)
        return (java.lang.Long.highestOneBit(limit) / Int.SIZE_BYTES).toInt().coerceAtLeast(65536 * 4)
    }

    internal fun quadsPerPage(limit: Int): Int {
        if (count > 0 && ((count * 2 + 3) and -4) + size <= limit) return count
        // 整批放不下时按最宽记录等分，继续利用已分配的首页。
        return SCENE_QUAD_PAGE_CAPACITY * (limit / (65536 * 4))
    }

    /** 表头按透明排序，偏移量以 4 个 word 为单位，指向本页内的记录。 */
    internal fun packPage(indices: IntArray, first: Int, end: Int, staging: SceneQuadStaging): ByteBuffer {
        val headers = ((end - first) * 2 + 3) and -4
        if (first == 0 && end == count) {
            // 单页只重排索引。记录按生成顺序整块复制。
            val scratch = staging.reserve(headers + size)
            for (i in 0 until count) {
                val index = indices[i]
                scratch.put(i * 2, (headers + starts[index]) / 4 or quadFlags[index])
                scratch.put(i * 2 + 1, materials[index])
            }
            scratch.put(headers, words, 0, size)
            return staging.view(headers + size)
        }
        // 超过设备页容量时，各页只复制本段排序索引引用的记录。
        val scratch = staging.reserve(headers + (end - first) * 32)
        var at = headers
        for (i in first until end) {
            val index = indices[i]
            val source = starts[index]
            val next = if (index + 1 == count) size else starts[index + 1]
            val header = (i - first) * 2
            scratch.put(header, at / 4 or quadFlags[index])
            scratch.put(header + 1, materials[index])
            scratch.put(at, words, source, next - source)
            at += next - source
        }
        return staging.view(at)
    }

    override fun upload(indices: IntArray, count: Int, staging: SceneQuadStaging) {
        check(this.count == count && corner == 0)
        if (count == 0) return
        val device = RenderSystem.getDevice()
        if (deviceWords == 0) deviceWords = pageWordLimit(sceneQuadTexelLimit(), device.deviceInfo.limits().maxMemoryAllocationSize())
        pageCapacity = quadsPerPage(deviceWords)
        val encoder = device.createCommandEncoder()
        val pageCount = (count + pageCapacity - 1) / pageCapacity
        for (page in 0 until pageCount) {
            val first = page * pageCapacity
            val end = minOf(first + pageCapacity, count)
            val data = packPage(indices, first, end, staging)
            val bytes = data.remaining().toLong()
            val previous = buffers.getOrNull(page)
            if (previous == null || previous.size() < bytes) {
                allocatedBytes -= previous?.size() ?: 0L
                previous?.close()
                val capacity = maxOf(4096L, java.lang.Long.highestOneBit(bytes - 1) * 2)
                device.createBuffer({ "Particle scene instances" }, sceneQuadBufferUsage(), capacity).also {
                    allocatedBytes += capacity
                    if (previous == null) {
                        buffers += it
                        bufferViews += it.slice()
                    } else {
                        buffers[page] = it
                        bufferViews[page] = it.slice()
                    }
                }
            }
            encoder.writeToBuffer(bufferViews[page], data)
        }
        // 表头和取整可能让显存比 CPU 记录多一档，跨页时还要计入暂未使用的页。
        usage.record(size + count * 2L, maxOf(words.size.toLong(), allocatedBytes / Int.SIZE_BYTES))
    }

    override fun page(index: Int): SceneGpuBufferSlice = bufferViews[index]

    override fun close() {
        buffers.forEach(SceneGpuBuffer::close)
        buffers.clear()
        bufferViews.clear()
        allocatedBytes = 0L
        deviceWords = 0
    }
}

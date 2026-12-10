package work.nekow.particledrawing.core.client

import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import org.apache.logging.log4j.LogManager
import org.joml.Matrix4fc
import org.joml.Quaternionfc
import org.joml.Vector3d
import org.joml.Vector4f
import org.lwjgl.system.MemoryUtil
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.render.InstanceFrameCache
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import java.nio.ByteBuffer
import kotlin.math.floor

/** CPU 快照和 GPU 弹道共用实例页。透明实例按深度提交，同材质实例可按此顺序装入连续页。 */
internal object ParticleInstanceDraws {
    const val CAPACITY = 128
    private const val RECORD_BYTES = 8 * 16
    const val BLOCK_BYTES = CAPACITY * RECORD_BYTES
    const val FRAME_BYTES = 2 * 16 + CAPACITY * Int.SIZE_BYTES

    enum class Blend { OPAQUE, ALPHA, ADDITIVE }
    data class Material(
        val texture: Identifier, val model: ParticleModelRenderer.Model?, val blend: Blend,
        val strand: Boolean = false, val throughBlocks: Boolean = false,
    )

    class Sample {
        lateinit var texture: Identifier
        var model: ParticleModelRenderer.Model? = null
        var uvGridCell = 0
        var blend = Blend.OPAQUE
        var throughBlocks = false
        val from = Vector3d()
        val to = Vector3d()
        var width0 = 0f
        var height0 = 0f
        var width1 = 0f
        var height1 = 0f
        val color0 = Vector4f()
        val color1 = Vector4f()
        var light = -1
        var orientation: Quaternionfc? = null
        val uv = Vector4f()
        var strand: RecipeStrand? = null
    }

    class Block : AutoCloseable {
        private val data = MemoryUtil.memCalloc(BLOCK_BYTES)
        var count = 0
            private set
        var pageSet: CpuPages? = null
        var pageIndex = 0

        fun position(x: Float, y: Float, z: Float, width: Float) {
            data.putFloat(x).putFloat(y).putFloat(z).putFloat(width)
        }

        fun motion(vx: Float, vy: Float, vz: Float, height: Float, ax: Float, ay: Float, az: Float, birth: Float) {
            data.putFloat(vx).putFloat(vy).putFloat(vz).putFloat(height)
            data.putFloat(ax).putFloat(ay).putFloat(az).putFloat(birth)
        }

        fun appearance(color: Color, u0: Float, v0: Float, u1: Float, v1: Float) {
            data.putFloat(color.r).putFloat(color.g).putFloat(color.b).putFloat(color.a)
            data.putFloat(u0).putFloat(v0).putFloat(u1).putFloat(v1)
            data.putFloat(color.r).putFloat(color.g).putFloat(color.b).putFloat(color.a)
            data.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f)
            data.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f)
            count++
        }

        fun append(sample: Sample, origin: Vec3) {
            val from = sample.from
            val to = sample.to
            position((from.x - origin.x).toFloat(), (from.y - origin.y).toFloat(), (from.z - origin.z).toFloat(), sample.width0)
            motion((to.x - from.x).toFloat(), (to.y - from.y).toFloat(), (to.z - from.z).toFloat(),
                sample.height0, sample.width1, sample.height1, sample.light.toFloat(), 0f)
            val before = sample.color0
            val after = sample.color1
            val uv = sample.uv
            val orientation = sample.orientation
            data.putFloat(before.x).putFloat(before.y).putFloat(before.z).putFloat(before.w)
            data.putFloat(uv.x).putFloat(uv.y).putFloat(uv.z).putFloat(uv.w)
            data.putFloat(after.x).putFloat(after.y).putFloat(after.z).putFloat(after.w)
            data.putFloat(orientation?.x() ?: 0f).putFloat(orientation?.y() ?: 0f)
                .putFloat(orientation?.z() ?: 0f).putFloat(orientation?.w() ?: 0f)
            data.putFloat(sample.uvGridCell.toFloat()).putFloat(0f).putFloat(0f).putFloat(0f)
            count++
        }

        fun appendStrand(sample: Sample, bridge: BridgeParticle, origin: Vec3) {
            val strand = checkNotNull(sample.strand)
            val end = checkNotNull(strand.next)
            val a0 = strand.endpoint(bridge, 0f)
            val a1 = strand.endpoint(bridge, 1f)
            val b0 = strand.endpoint(end, 0f)
            val b1 = strand.endpoint(end, 1f)
            fun start(p: CoreVec3, width: Float) {
                position((p.x - origin.x).toFloat(), (p.y - origin.y).toFloat(), (p.z - origin.z).toFloat(), width)
            }
            fun delta(a: CoreVec3, b: CoreVec3, width: Float) {
                position((b.x - a.x).toFloat(), (b.y - a.y).toFloat(), (b.z - a.z).toFloat(), width)
            }
            start(a0.position, a0.width); delta(a0.position, a1.position, a1.width)
            start(b0.position, b0.width); delta(b0.position, b1.position, b1.width)
            data.putFloat((sample.uv.x + sample.uv.z) * 0.5f).putFloat(sample.uv.y).putFloat(sample.uv.w).putFloat(0f)
            fun rg(color: Int) = (color ushr 8 and 0xffff).toFloat()
            fun ba(color: Int) = ((color and 255) shl 8 or (color ushr 24)).toFloat()
            data.putFloat(rg(a0.color)).putFloat(rg(a1.color)).putFloat(rg(b0.color)).putFloat(rg(b1.color))
            data.putFloat(ba(a0.color)).putFloat(ba(a1.color)).putFloat(ba(b0.color)).putFloat(ba(b1.color))
            data.putFloat(a0.direction).putFloat(a1.direction).putFloat(b0.direction).putFloat(b1.direction)
            count++
        }

        fun bytes(): ByteBuffer = data.duplicate().order(data.order()).clear()

        fun appendRecord(source: Block, index: Int) {
            val offset = data.position()
            data.put(offset, source.data, index * RECORD_BYTES, RECORD_BYTES)
            data.position(offset + RECORD_BYTES)
            count++
        }

        fun reset() {
            data.clear()
            count = 0
            pageSet = null
        }

        override fun close() = MemoryUtil.memFree(data)
    }

    /** 同一批 CPU 页合并上传，按设备要求的对齐量绑定单页。 */
    class CpuPages : AutoCloseable {
        private val blocks = arrayListOf<Block>()
        private var staging: ByteBuffer? = null
        var revision = 0L
            private set

        fun add(block: Block) {
            block.pageSet = this
            block.pageIndex = blocks.size
            blocks += block
        }

        fun bytes(stride: Int): ByteBuffer {
            val size = stride * blocks.size
            val current = staging
            val data = if (current != null && current.capacity() >= size) current else {
                if (current != null) MemoryUtil.memFree(current)
                MemoryUtil.memAlloc(size).also { staging = it }
            }
            data.clear()
            for ((i, block) in blocks.withIndex()) {
                data.position(i * stride)
                data.put(block.bytes())
            }
            return data.position(size).flip()
        }

        fun reset() {
            blocks.clear()
            revision++
        }

        override fun close() {
            staging?.let { MemoryUtil.memFree(it) }
            staging = null
            reset()
        }
    }

    data class Frame(
        val origin: Vec3, val tick: Float, val lifetime: Float, val lastBirth: Float, val partialTick: Float,
    ) {
        fun write(out: ByteBuffer, order: IntArray?, count: Int) {
            out.putFloat(origin.x.toFloat()).putFloat(origin.y.toFloat()).putFloat(origin.z.toFloat()).putFloat(tick)
            out.putFloat(lifetime).putFloat(lastBirth).putFloat(partialTick).putFloat(if (order == null) 0f else 1f)
            if (order != null) for (i in 0 until count) out.putInt(order[i])
            out.position(FRAME_BYTES).flip()
        }
    }

    private data class Key(val material: Material, val origin: Vec3)
    private class Page(val key: Key, val block: Block)
    private class Ordered(val page: Page, val index: Int, sample: Sample, val id: java.util.UUID) {
        val x = sample.from.x
        val y = sample.from.y
        val z = sample.from.z
        val dx = sample.to.x - x
        val dy = sample.to.y - y
        val dz = sample.to.z - z
        var depth = 0.0
    }

    private class Batches {
        val cache = InstanceFrameCache<BridgeParticle>()
        val offered = arrayListOf<BridgeParticle>()
        val pages = linkedMapOf<Key, MutableList<Page>>()
        val data = CpuPages()
        val transparent = arrayListOf<Ordered>()
        var appearanceChanged = false
    }

    private val fixed = Batches()
    private val sampled = Batches()
    private val batches = listOf(fixed, sampled)
    private val available = ArrayDeque<Block>()
    private val sample = Sample()
    private val transparent = arrayListOf<Ordered>()
    private var transparentDirty = true
    private var transparentRuns: TransparentInstanceRuns? = null
    private val depthOrder = Comparator<Ordered> { a, b ->
        val depth = java.lang.Double.compare(b.depth, a.depth)
        if (depth == 0) a.id.compareTo(b.id) else depth
    }
    private val order = IntArray(CAPACITY)
    private val compactPages = arrayListOf<Page>()
    private val compactData = CpuPages()
    private val logger = LogManager.getLogger("ParticleDrawing")
    private var nextAlphaReport = 0L

    fun offer(bridge: BridgeParticle, sampledAppearance: Boolean, changed: Boolean) {
        val target = if (sampledAppearance) sampled else fixed
        target.offered.add(bridge)
        target.appearanceChanged = target.appearanceChanged || changed
    }

    fun invalidate() {
        for (batch in batches) batch.cache.clear()
    }

    fun hasDraws() = fixed.offered.isNotEmpty() || sampled.offered.isNotEmpty() || ClientGpuParticles.hasDraws()

    private fun pack(batch: Batches, partialTick: Float) {
        if (!batch.cache.needsPacking(ClientParticleEngine.tickSequence(), TextureCache.version(),
                batch.offered, batch.appearanceChanged)) return
        recyclePages(batch)
        var lastGroup: MutableList<Page>? = null
        var lastKey: Key? = null
        for (bridge in batch.offered) {
            bridge.instanceSample(partialTick, sample)
            val strand = sample.strand != null
            if (!strand && maxOf(sample.color0.w, sample.color1.w) <= 0f) continue
            val from = sample.from
            val x = cell(from.x); val y = cell(from.y); val z = cell(from.z)
            val prior = lastKey
            val key = if (prior != null && prior.origin.x == x && prior.origin.y == y && prior.origin.z == z &&
                prior.material.texture == sample.texture && prior.material.model === sample.model &&
                prior.material.blend == sample.blend && prior.material.strand == strand &&
                prior.material.throughBlocks == sample.throughBlocks
            ) prior else Key(Material(sample.texture, sample.model, sample.blend, strand, sample.throughBlocks), Vec3(x, y, z))
            val group = if (key === prior) checkNotNull(lastGroup) else batch.pages.getOrPut(key) { arrayListOf() }
            lastKey = key
            lastGroup = group
            val page = group.lastOrNull()?.takeIf { it.block.count < CAPACITY }
                ?: Page(key, available.removeFirstOrNull() ?: Block()).also {
                    group.add(it)
                    batch.data.add(it.block)
                }
            val block = page.block
            if (sample.blend == Blend.ALPHA) batch.transparent += Ordered(page, block.count, sample, bridge.particleId)
            if (strand) block.appendStrand(sample, bridge, key.origin) else block.append(sample, key.origin)
        }
        if (batch.transparent.isNotEmpty()) invalidateTransparent()
    }

    private fun cell(coordinate: Double) = floor(coordinate / 256.0 + 0.5) * 256.0

    fun forEach(camera: Vec3, matrix: Matrix4fc, draw: (Material, Block, Frame, IntArray?, Int) -> Unit) {
        val partialTick = ClientGpuParticles.partialTick.coerceIn(0f, 1f)
        for (batch in batches) pack(batch, partialTick)
        fun submit(page: Page, indices: IntArray?, count: Int) {
            val (material, origin) = page.key
            if (material.model != null && !ParticleGeometryBudget.reserve(count * material.model.faces.size)) return
            if (material.strand && !ParticleGeometryBudget.reserve(count)) return
            val mode = if (material.strand) -2f else -1f
            draw(material, page.block, Frame(origin.subtract(camera), mode, 0f, 0f, partialTick), indices, count)
        }
        fun submitUnordered(blend: Blend) {
            for (batch in batches) for ((key, blocks) in batch.pages) {
                if (key.material.blend == blend) for (page in blocks) submit(page, null, page.block.count)
            }
        }
        submitUnordered(Blend.OPAQUE)
        if (transparentDirty) {
            for (batch in batches) transparent.addAll(batch.transparent)
            transparentDirty = false
        }
        if (transparent.isNotEmpty()) {
            val viewX = matrix.m02()
            val viewY = matrix.m12()
            val viewZ = matrix.m22()
            var previous: Ordered? = null
            var needsSort = false
            for (entry in transparent) {
                val x = entry.x + entry.dx * partialTick - camera.x
                val y = entry.y + entry.dy * partialTick - camera.y
                val z = entry.z + entry.dz * partialTick - camera.z
                entry.depth = -(viewX * x + viewY * y + viewZ * z)
                if (!needsSort && previous != null && depthOrder.compare(previous, entry) > 0) needsSort = true
                previous = entry
            }
            if (needsSort) {
                transparent.sortWith(depthOrder)
                transparentRuns = null
                recycleCompactPages()
            }
            if (shouldCompactTransparent()) {
                if (compactPages.isEmpty()) compactTransparent()
                for (page in compactPages) submit(page, null, page.block.count)
            } else {
                var page = transparent.first().page
                var count = 0
                for (entry in transparent) {
                    if (entry.page !== page) {
                        submit(page, order, count)
                        page = entry.page
                        count = 0
                    }
                    order[count++] = entry.index
                }
                submit(page, order, count)
            }
        }
        submitUnordered(Blend.ADDITIVE)
        ClientGpuParticles.forEach(camera) { texture, blocks, frame, throughBlocks ->
            val material = Material(texture, null, Blend.ADDITIVE, throughBlocks = throughBlocks)
            for (block in blocks) draw(material, block, frame, null, block.count)
        }
    }

    private fun shouldCompactTransparent(): Boolean {
        if (transparent.size < CAPACITY * 2) return false
        val runs = transparentRuns ?: TransparentInstanceRuns(CAPACITY).also {
            var previous: Page? = null
            for (entry in transparent) {
                val page = entry.page
                val material = page.key.material
                val geometry = (material.model?.faces?.size ?: 0) + if (material.strand) 1 else 0
                it.add(
                    newSource = previous !== page,
                    newKey = previous !== page && previous?.key != page.key,
                    geometry = geometry,
                )
                previous = page
            }
            transparentRuns = it
        }
        val compact = runs.shouldPack(ParticleGeometryBudget.remaining)
        if (ParticleDrawingConfig.CLIENT.debugLogFps.get()) {
            val now = System.nanoTime()
            if (now >= nextAlphaReport) {
                nextAlphaReport = now + 5_000_000_000L
                logger.info(
                    "[PD-perf] alpha={} draws={} pageRuns={}", transparent.size,
                    if (compact) runs.packed else runs.source, runs.source,
                )
            }
        }
        return compact
    }

    /** 把深度顺序中相邻且同材质、同原点的实例连续写入页。 */
    private fun compactTransparent() {
        var current: Page? = null
        for (entry in transparent) {
            val key = entry.page.key
            var page = current
            if (page == null || page.block.count == CAPACITY || page.key != key) {
                page = Page(key, available.removeFirstOrNull() ?: Block())
                compactPages.add(page)
                compactData.add(page.block)
                current = page
            }
            page.block.appendRecord(entry.page.block, entry.index)
        }
    }

    private fun recycleCompactPages() {
        if (compactPages.isEmpty()) return
        for (page in compactPages) {
            page.block.reset()
            available.addLast(page.block)
        }
        compactPages.clear()
        compactData.reset()
    }

    fun endFrame() {
        for (batch in batches) {
            if (batch.offered.isEmpty() && batch.pages.isNotEmpty()) {
                batch.cache.clear()
                recyclePages(batch)
            }
            batch.offered.clear()
            batch.appearanceChanged = false
        }
    }

    private fun recyclePages(batch: Batches) {
        if (batch.transparent.isNotEmpty()) invalidateTransparent()
        for (blocks in batch.pages.values) for (page in blocks) {
            page.block.reset()
            available.addLast(page.block)
        }
        batch.pages.clear()
        batch.transparent.clear()
        batch.data.reset()
    }

    private fun invalidateTransparent() {
        transparent.clear()
        transparentDirty = true
        transparentRuns = null
        recycleCompactPages()
    }

    fun close() {
        for (batch in batches) {
            batch.cache.clear()
            batch.offered.clear()
            batch.appearanceChanged = false
            recyclePages(batch)
            batch.data.close()
        }
        compactData.close()
        for (block in available) block.close()
        available.clear()
    }
}

internal class TransparentInstanceRuns(private val capacity: Int) {
    var source = 0
        private set
    var packed = 0
        private set
    private var size = capacity
    private var geometryCost = 0L

    fun add(newSource: Boolean, newKey: Boolean, geometry: Int) {
        if (newSource) source++
        if (size == capacity || newKey) {
            packed++
            size = 0
        }
        size++
        geometryCost += geometry.toLong()
    }

    fun shouldPack(remainingGeometry: Int): Boolean {
        // Repacking changes run boundaries. Keep the original runs when geometry could be dropped.
        return source > packed * 2 && geometryCost <= remainingGeometry.toLong()
    }
}

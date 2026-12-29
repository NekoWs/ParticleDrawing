package work.nekow.particledrawing.core.client

import net.minecraft.resources.Identifier
import work.nekow.particledrawing.platform.minecraftId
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
import work.nekow.particledrawing.render.ParticleOutput.offset
import work.nekow.particledrawing.perf.ParticlePerf
import java.nio.ByteBuffer
import kotlin.math.floor

internal const val PARTICLE_ALPHA_CUTOFF = 0.001f

/** CPU 快照和 GPU 弹道共用实例页。透明实例按深度提交，同材质实例可按此顺序装入连续页。 */
internal object ParticleInstanceDraws {
    const val CAPACITY = 128
    private const val LARGE_CAPACITY = 8192
    val unorderedCapacity get() = if (SceneParticlePass.supportsSceneTexels) LARGE_CAPACITY else CAPACITY
    private const val RECORD_BYTES = 8 * 16
    const val BLOCK_BYTES = CAPACITY * RECORD_BYTES
    const val FRAME_BYTES = 2 * 16 + CAPACITY * Int.SIZE_BYTES

    enum class Blend { OPAQUE, ALPHA, ADDITIVE }
    data class Material(
        var texture: Identifier, var model: ParticleModelRenderer.Model?, var blend: Blend,
        var strand: Boolean = false, var throughBlocks: Boolean = false,
    )

    class Sample {
        val lights = InstanceBlockLights()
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

    class Block(val capacity: Int = CAPACITY) : AutoCloseable {
        private var data = MemoryUtil.memCalloc(BLOCK_BYTES)
        private var uploadView = data.duplicate().order(data.order())
        private var address = MemoryUtil.memAddress(data, 0)
        val texels get() = capacity > CAPACITY
        var revision = 0L
            private set
        var count = 0
            private set
        var pageSet: CpuPages? = null
        var pageIndex = 0

        private fun prepare() {
            check(count < capacity)
            if (data.remaining() >= RECORD_BYTES) return
            data = MemoryUtil.memRealloc(data, minOf(capacity * RECORD_BYTES, data.capacity() * 2))
            // memRealloc 保留写入位置。append 和 appendRecord 各自从缓冲区起点计算偏移。
            address = MemoryUtil.memAddress(data, 0)
            uploadView = data.duplicate().order(data.order())
        }

        fun position(x: Float, y: Float, z: Float, width: Float) {
            if (count * RECORD_BYTES == data.position()) prepare()
            data.putFloat(x).putFloat(y).putFloat(z).putFloat(width)
        }

        fun motion(vx: Float, vy: Float, vz: Float, height: Float, ax: Float, ay: Float, az: Float, birth: Float) {
            data.putFloat(vx).putFloat(vy).putFloat(vz).putFloat(height)
            data.putFloat(ax).putFloat(ay).putFloat(az).putFloat(birth)
        }

        fun appearance(color: Color, u0: Float, v0: Float, u1: Float, v1: Float, birthOnly: Boolean) {
            data.putFloat(color.r).putFloat(color.g).putFloat(color.b).putFloat(color.a)
            data.putFloat(u0).putFloat(v0).putFloat(u1).putFloat(v1)
            data.putFloat(color.r).putFloat(color.g).putFloat(color.b).putFloat(color.a)
            data.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f)
            data.putFloat(0f).putFloat(if (birthOnly) 1f else 0f).putFloat(0f).putFloat(0f)
            count++
        }

        fun append(sample: Sample, origin: Vec3) {
            val from = sample.from
            val to = sample.to
            val start = data.position()
            prepare()
            val record = address + start
            write(record, offset(from.x - origin.x), offset(from.y - origin.y), offset(from.z - origin.z), sample.width0)
            write(record + 16, offset(to.x - from.x), offset(to.y - from.y), offset(to.z - from.z), sample.height0)
            write(record + 32, sample.width1, sample.height1, sample.light.toFloat(), 0f)
            val before = sample.color0
            val after = sample.color1
            val uv = sample.uv
            val orientation = sample.orientation
            write(record + 48, before.x, before.y, before.z, before.w)
            write(record + 64, uv.x, uv.y, uv.z, uv.w)
            write(record + 80, after.x, after.y, after.z, after.w)
            write(record + 96, orientation?.x() ?: 0f, orientation?.y() ?: 0f,
                orientation?.z() ?: 0f, orientation?.w() ?: 0f)
            write(record + 112, sample.uvGridCell.toFloat(), 0f, 0f, 0f)
            data.position(start + RECORD_BYTES)
            count++
        }

        private fun write(address: Long, x: Float, y: Float, z: Float, w: Float) {
            MemoryUtil.memPutFloat(address, x)
            MemoryUtil.memPutFloat(address + 4, y)
            MemoryUtil.memPutFloat(address + 8, z)
            MemoryUtil.memPutFloat(address + 12, w)
        }

        fun appendStrand(sample: Sample, bridge: BridgeParticle, origin: Vec3) {
            val strand = checkNotNull(sample.strand)
            val end = checkNotNull(strand.next)
            strand.endpoint(bridge, 0f, strandA0)
            strand.endpoint(bridge, 1f, strandA1)
            strand.endpoint(end, 0f, strandB0)
            strand.endpoint(end, 1f, strandB1)
            fun start(point: RecipeStrand.Endpoint) {
                position(offset(point.x - origin.x), offset(point.y - origin.y), offset(point.z - origin.z), point.width)
            }
            fun delta(before: RecipeStrand.Endpoint, after: RecipeStrand.Endpoint) {
                position(offset(after.x - before.x), offset(after.y - before.y), offset(after.z - before.z), after.width)
            }
            start(strandA0)
            delta(strandA0, strandA1)
            start(strandB0)
            delta(strandB0, strandB1)
            data.putFloat((sample.uv.x + sample.uv.z) * 0.5f).putFloat(sample.uv.y).putFloat(sample.uv.w).putFloat(0f)
            fun rg(color: Int) = (color ushr 8 and 0xffff).toFloat()
            fun ba(color: Int) = ((color and 255) shl 8 or (color ushr 24)).toFloat()
            data.putFloat(rg(strandA0.color)).putFloat(rg(strandA1.color)).putFloat(rg(strandB0.color)).putFloat(rg(strandB1.color))
            data.putFloat(ba(strandA0.color)).putFloat(ba(strandA1.color)).putFloat(ba(strandB0.color)).putFloat(ba(strandB1.color))
            data.putFloat(strandA0.direction).putFloat(strandA1.direction).putFloat(strandB0.direction).putFloat(strandB1.direction)
            count++
        }

        fun bytes(): ByteBuffer = uploadView.clear().apply {
            if (texels) limit(count * RECORD_BYTES)
        }

        fun copyPageTo(target: ByteBuffer, offset: Int) {
            target.put(offset, data, 0, BLOCK_BYTES)
        }

        fun appendRecord(source: Block, index: Int) {
            val offset = data.position()
            check(offset <= BLOCK_BYTES - RECORD_BYTES && index in 0 until source.count)
            MemoryUtil.memCopy(source.address + index * RECORD_BYTES, address + offset, RECORD_BYTES.toLong())
            data.position(offset + RECORD_BYTES)
            count++
        }

        fun reset() {
            data.clear()
            count = 0
            pageSet = null
            revision++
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
            for (i in blocks.indices) blocks[i].copyPageTo(data, i * stride)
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
        private var x: Double, private var y: Double, private var z: Double,
        val tick: Float, val lifetime: Float, val lastBirth: Float, private var partialTick: Float,
    ) {
        constructor(origin: Vec3, tick: Float, lifetime: Float, lastBirth: Float, partialTick: Float) :
            this(origin.x, origin.y, origin.z, tick, lifetime, lastBirth, partialTick)

        fun relativeTo(origin: Vec3, camera: Vec3, partialTick: Float): Frame {
            x = origin.x - camera.x
            y = origin.y - camera.y
            z = origin.z - camera.z
            this.partialTick = partialTick
            return this
        }

        fun write(out: ByteBuffer, order: IntArray?, count: Int) {
            out.putFloat(offset(x)).putFloat(offset(y)).putFloat(offset(z)).putFloat(tick)
            out.putFloat(lifetime).putFloat(lastBirth).putFloat(partialTick).putFloat(if (order == null) 0f else 1f)
            if (order != null) for (i in 0 until count) out.putInt(order[i])
            out.position(FRAME_BYTES).flip()
        }
    }

    private data class Key(val material: Material, var x: Double, var y: Double, var z: Double)
    private class Group(val key: Key) {
        val pages = arrayListOf<Page>()
        val origin = Vec3(key.x, key.y, key.z)
        val frame = Frame(Vec3.ZERO, if (key.material.strand) -2f else -1f, 0f, 0f, 0f)
    }

    private class Page(val group: Group, val block: Block) {
        val key get() = group.key
    }

    fun interface DrawConsumer {
        fun draw(material: Material, block: Block, frame: Frame, order: IntArray?, count: Int)
    }
    private class TransparentBatch {
        private var pages = arrayOfNulls<Page>(0)
        private var slots = IntArray(0)
        private var positions = DoubleArray(0)
        private var ids = LongArray(0)
        var size = 0
            private set

        fun add(page: Page, index: Int, sample: Sample, id: java.util.UUID) {
            if (size == pages.size) {
                val capacity = maxOf(size + size / 2, CAPACITY)
                pages = pages.copyOf(capacity)
                slots = slots.copyOf(capacity)
                positions = positions.copyOf(capacity * 6)
                ids = ids.copyOf(capacity * 2)
            }
            pages[size] = page
            slots[size] = index
            val p = size * 6
            val from = sample.from
            val to = sample.to
            positions[p] = from.x
            positions[p + 1] = from.y
            positions[p + 2] = from.z
            positions[p + 3] = to.x - from.x
            positions[p + 4] = to.y - from.y
            positions[p + 5] = to.z - from.z
            ids[size * 2] = id.mostSignificantBits
            ids[size * 2 + 1] = id.leastSignificantBits
            size++
        }

        fun project(camera: Vec3, matrix: Matrix4fc, partialTick: Float, depths: DoubleArray, offset: Int) {
            val viewX = matrix.m02()
            val viewY = matrix.m12()
            val viewZ = matrix.m22()
            for (i in 0 until size) {
                val p = i * 6
                val x = positions[p] + positions[p + 3] * partialTick - camera.x
                val y = positions[p + 1] + positions[p + 4] * partialTick - camera.y
                val z = positions[p + 2] + positions[p + 5] * partialTick - camera.z
                depths[offset + i] = -(viewX * x + viewY * y + viewZ * z)
            }
        }

        fun page(i: Int): Page = checkNotNull(pages[i])
        fun slot(i: Int): Int = slots[i]
        fun mostSignificantBits(i: Int): Long = ids[i * 2]
        fun leastSignificantBits(i: Int): Long = ids[i * 2 + 1]

        fun clear() {
            pages.fill(null, toIndex = size)
            size = 0
        }
    }

    private class Batches {
        val cache = InstanceFrameCache<BridgeParticle>()
        val offered = arrayListOf<BridgeParticle>()
        val groups = linkedMapOf<Key, Group>()
        val data = CpuPages()
        val transparent = TransparentBatch()
        var appearanceChanged = false
    }

    private val fixed = Batches()
    private val sampled = Batches()
    private val batches = listOf(fixed, sampled)
    private val available = ArrayDeque<Block>()
    private val availableLarge = ArrayDeque<Block>()
    private val sample = Sample()
    private val strandA0 = RecipeStrand.Endpoint()
    private val strandA1 = RecipeStrand.Endpoint()
    private val strandB0 = RecipeStrand.Endpoint()
    private val strandB1 = RecipeStrand.Endpoint()
    // This mutable key is only a lookup probe. Keys retained by pages use their own values.
    private val keyProbe = Key(Material(minecraftId("minecraft", "textures/atlas/particles.png"), null, Blend.OPAQUE), 0.0, 0.0, 0.0)
    private val transparent = TransparentDepthOrder(::compareIds)
    private var transparentDirty = true
    private var transparentRuns: TransparentInstanceRuns? = null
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
        sample.lights.begin()
        var lastGroup: Group? = null
        for (bridge in batch.offered) {
            bridge.instanceSample(partialTick, sample)
            val strand = sample.strand != null
            if (!strand && maxOf(sample.color0.w, sample.color1.w) <= PARTICLE_ALPHA_CUTOFF) continue
            val from = sample.from
            val x = cell(from.x); val y = cell(from.y); val z = cell(from.z)
            val prior = lastGroup?.key
            val group = if (prior != null && prior.x == x && prior.y == y && prior.z == z &&
                prior.material.texture == sample.texture && prior.material.model === sample.model &&
                prior.material.blend == sample.blend && prior.material.strand == strand &&
                prior.material.throughBlocks == sample.throughBlocks
            ) {
                checkNotNull(lastGroup)
            } else {
                keyProbe.x = x
                keyProbe.y = y
                keyProbe.z = z
                val material = keyProbe.material
                material.texture = sample.texture
                material.model = sample.model
                material.blend = sample.blend
                material.strand = strand
                material.throughBlocks = sample.throughBlocks
                batch.groups[keyProbe] ?: Group(keyProbe.copy(material = material.copy())).also {
                    batch.groups[it.key] = it
                }
            }
            lastGroup = group
            val capacity = if (sample.blend == Blend.ADDITIVE && sample.model == null && !strand) unorderedCapacity else CAPACITY
            val page = group.pages.lastOrNull()?.takeIf { it.block.count < capacity } ?: run {
                val pool = if (capacity == CAPACITY) available else availableLarge
                Page(group, pool.removeFirstOrNull() ?: Block(capacity)).also {
                    group.pages.add(it)
                    if (!it.block.texels) batch.data.add(it.block)
                }
            }
            val block = page.block
            if (sample.blend == Blend.ALPHA) batch.transparent.add(page, block.count, sample, bridge.particleId)
            if (strand) block.appendStrand(sample, bridge, page.group.origin) else block.append(sample, page.group.origin)
        }
        sample.lights.end()
        if (batch.transparent.size != 0) invalidateTransparent()
    }

    private fun cell(coordinate: Double) = floor(coordinate / 256.0 + 0.5) * 256.0

    private fun transparentBatch(index: Int): TransparentBatch =
        if (index < fixed.transparent.size) fixed.transparent else sampled.transparent

    private fun localIndex(index: Int): Int =
        if (index < fixed.transparent.size) index else index - fixed.transparent.size

    private fun compareIds(a: Int, b: Int): Int {
        val batchA = transparentBatch(a)
        val batchB = transparentBatch(b)
        val indexA = localIndex(a)
        val indexB = localIndex(b)
        val high = batchA.mostSignificantBits(indexA).compareTo(batchB.mostSignificantBits(indexB))
        return if (high != 0) high else batchA.leastSignificantBits(indexA).compareTo(batchB.leastSignificantBits(indexB))
    }

    fun forEach(camera: Vec3, matrix: Matrix4fc, draw: DrawConsumer) {
        val partialTick = ClientGpuParticles.partialTick.coerceIn(0f, 1f)
        val packStart = ParticlePerf.start()
        for (batch in batches) pack(batch, partialTick)
        ParticlePerf.end(ParticlePerf.INSTANCE_PACK, packStart)
        fun submit(page: Page, indices: IntArray?, count: Int) {
            val material = page.key.material
            val origin = page.group.origin
            val model = material.model
            if (model != null && !ParticleGeometryBudget.reserve(count * model.faces.size)) return
            if (material.strand && !ParticleGeometryBudget.reserve(count)) return
            draw.draw(material, page.block, page.group.frame.relativeTo(origin, camera, partialTick), indices, count)
        }
        fun submitUnordered(blend: Blend) {
            for (batch in batches) for (group in batch.groups.values) {
                if (group.key.material.blend == blend) for (page in group.pages) submit(page, null, page.block.count)
            }
        }
        submitUnordered(Blend.OPAQUE)
        if (transparentDirty) {
            transparent.reset(fixed.transparent.size + sampled.transparent.size)
            transparentDirty = false
        }
        if (transparent.size != 0) {
            val projectStart = ParticlePerf.start()
            fixed.transparent.project(camera, matrix, partialTick, transparent.depths, 0)
            sampled.transparent.project(camera, matrix, partialTick, transparent.depths, fixed.transparent.size)
            val firstInversion = transparent.firstInversion()
            ParticlePerf.end(ParticlePerf.DEPTH_PROJECT, projectStart)
            if (firstInversion < transparent.size) {
                val sortStart = ParticlePerf.start()
                transparent.sort(firstInversion)
                ParticlePerf.end(ParticlePerf.DEPTH_SORT, sortStart)
                transparentRuns = null
                recycleCompactPages()
            }
            if (shouldCompactTransparent()) {
                if (compactPages.isEmpty()) ParticlePerf.measure(ParticlePerf.INSTANCE_COMPACT) { compactTransparent() }
                for (page in compactPages) submit(page, null, page.block.count)
            } else {
                val first = transparent.indices[0]
                var page = transparentBatch(first).page(localIndex(first))
                var count = 0
                for (i in 0 until transparent.size) {
                    val index = transparent.indices[i]
                    val batch = transparentBatch(index)
                    val local = localIndex(index)
                    val source = batch.page(local)
                    if (source !== page) {
                        submit(page, order, count)
                        page = source
                        count = 0
                    }
                    order[count++] = batch.slot(local)
                }
                submit(page, order, count)
            }
        }
        submitUnordered(Blend.ADDITIVE)
        ClientGpuParticles.forEach(camera) { texture, blocks, frame, throughBlocks ->
            val material = Material(texture, null, Blend.ADDITIVE, throughBlocks = throughBlocks)
            for (block in blocks) draw.draw(material, block, frame, null, block.count)
        }
    }

    private fun shouldCompactTransparent(): Boolean {
        if (transparent.size < CAPACITY * 2) return false
        val runs = transparentRuns ?: TransparentInstanceRuns(CAPACITY).also {
            var previous: Page? = null
            for (i in 0 until transparent.size) {
                val index = transparent.indices[i]
                val page = transparentBatch(index).page(localIndex(index))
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
        for (i in 0 until transparent.size) {
            val index = transparent.indices[i]
            val batch = transparentBatch(index)
            val local = localIndex(index)
            val source = batch.page(local)
            val key = source.key
            var page = current
            if (page == null || page.block.count == CAPACITY || page.key != key) {
                page = Page(source.group, available.removeFirstOrNull() ?: Block())
                compactPages.add(page)
                compactData.add(page.block)
                current = page
            }
            page.block.appendRecord(source.block, batch.slot(local))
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
            if (batch.offered.isEmpty() && batch.groups.isNotEmpty()) {
                batch.cache.clear()
                recyclePages(batch)
            }
            batch.offered.clear()
            batch.appearanceChanged = false
        }
    }

    private fun recyclePages(batch: Batches) {
        if (batch.transparent.size != 0) invalidateTransparent()
        for (group in batch.groups.values) for (page in group.pages) {
            page.block.reset()
            val pool = if (page.block.texels) availableLarge else available
            pool.addLast(page.block)
        }
        batch.groups.clear()
        batch.transparent.clear()
        batch.data.reset()
    }

    private fun invalidateTransparent() {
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
        for (block in availableLarge) block.close()
        availableLarge.clear()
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

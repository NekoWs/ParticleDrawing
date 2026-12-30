package work.nekow.particledrawing.lighting

import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.i18n.LocalizedText
import work.nekow.particledrawing.platform.PlatformCompat
import work.nekow.particledrawing.platform.toCore
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.SectionPos
import work.nekow.particledrawing.api.LightSample
import work.nekow.particledrawing.api.ParticleLights
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.core.client.ShaderCompat
import work.nekow.particledrawing.light.LightFalloff
import work.nekow.particledrawing.light.LightMath
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.RenderParticle
import java.util.LinkedHashSet
import java.util.PriorityQueue
import java.util.UUID
import java.util.concurrent.locks.ReentrantReadWriteLock
import work.nekow.particledrawing.math.SphereIndex
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt
import kotlin.math.roundToInt

/** 光图写入精度是 1/16 级：签名、烘焙脏判与缓存失效都按这个粒度比较。 */
private fun quantizeLuminance(luminance: Double): Int = (luminance * 16.0).toInt()

internal fun observerDistanceSquared(observer: Vec3, x: Double, y: Double, z: Double): Double {
    val dx = x - observer.x
    val dy = y - observer.y
    val dz = z - observer.z
    return dx * dx + dy * dy + dz * dz
}

/**
 * 地形烘焙的脏判策略。
 *
 * [base*] 是「已请求/完成重建」的基准，[last*] 是上一渲染帧观察到的位置。小位移先累计在
 * 基准上，超过阈值才重建；光源停住时即使只差一点也补一次，保证最终地形与当前光场一致。
 */
internal object LightBakePolicy {

    private const val MOVE_THRESHOLD_SQUARED = 0.06 * 0.06
    private const val SHADOW_MOVE_THRESHOLD_SQUARED = 0.03 * 0.03

    /** 上一帧位移小于该距离平方视为已停住。 */
    private const val SETTLE_EPSILON_SQUARED = 1e-12

    fun shouldRebake(
        baseX: Double, baseY: Double, baseZ: Double, baseLightQ: Int,
        lastX: Double, lastY: Double, lastZ: Double,
        x: Double, y: Double, z: Double, lightQ: Int,
        shadowed: Boolean = false,
    ): Boolean {
        val dx = x - baseX
        val dy = y - baseY
        val dz = z - baseZ
        val movedSq = dx * dx + dy * dy + dz * dz
        if (movedSq <= 0.0) return lightQ != baseLightQ

        val lastDx = x - lastX
        val lastDy = y - lastY
        val lastDz = z - lastZ
        val settled = lastDx * lastDx + lastDy * lastDy + lastDz * lastDz <= SETTLE_EPSILON_SQUARED
        val threshold = if (shadowed) SHADOW_MOVE_THRESHOLD_SQUARED else MOVE_THRESHOLD_SQUARED
        return movedSq > threshold || lightQ != baseLightQ || settled
    }
}

// 动态光照管理器：不放置光源方块，把带小数精度的光照值写进光图坐标，靠 GPU 逐顶点插值得到平滑过渡。
// 按灯的影响范围建立三轴位集；位移在「已请求重建」的基准上累计，脏 section 跨帧排队，
// 预算用完不丢请求；读写锁保证线程安全。
object DynamicLightManager {

    /** 空间哈希网格边长（格），与区块 section 边长一致。 */
    private const val CELL_BITS = 4
    private const val CELL_MASK = 0x1FFFFF

    /**
     * 每帧提交的重建预算：脏区块一产生就按预算逐帧消化。
     * 固定 50ms 分批会让移动光源的光斑隔几帧才动一次，看起来是一跳一跳的。
     */
    private const val MAX_REBUILDS_PER_FRAME = 64
    private const val MAX_SHADOW_REBUILDS_PER_FRAME = 24

    private val TRIPLE_ZERO = Triple(0.0, 0.0, 0.0)

    /** 光源最大照射半径（格），每帧从配置刷新，默认 16。 */
    private const val DEFAULT_RADIUS = 16.0
    private const val TERRAIN_SAMPLE_RADIUS = 1.6

    private val LOCK = ReentrantReadWriteLock()

    /** 活跃光源列表（写锁保护）。 */
    private val sources = ArrayList<LightSource>()

    private val index = SphereIndex()
    // 原查询按 x、y、z 顺序访问区段，区段内保持输入顺序。保留这个次序避免混色舍入变化。
    private val cellOrder = compareBy<LightSource>({ cellCoord(it.x) }, { cellCoord(it.y) }, { cellCoord(it.z) })

    @Volatile
    private var lightBounds: LightBounds? = null

    /** 粒子光整体亮度倍率，配置改动后下一次刷新光源时生效。 */
    @Volatile
    private var lightScale = 1.0

    private class LightBounds(
        val minX: Double, val minY: Double, val minZ: Double,
        val maxX: Double, val maxY: Double, val maxZ: Double,
    ) {
        fun contains(x: Double, y: Double, z: Double, margin: Double = 0.0): Boolean =
            x >= minX - margin && x <= maxX + margin &&
                y >= minY - margin && y <= maxY + margin &&
                z >= minZ - margin && z <= maxZ + margin
    }

    /** 光源数量快照（写锁内更新），诊断日志读它，避免无锁读可变列表。 */
    @Volatile
    private var sourceCountSnapshot = 0

    /** 最近一帧收集到的光源与照射半径：对外只读快照读它，避免读可变列表。 */
    @Volatile
    private var frameSources: Array<LightSource> = emptyArray()

    /** 射灯和阴影索引来自同一帧，只读使用。 */
    internal fun spotlights() = frameSources.asSequence().filter { it.shape?.isSpot == true }

    /**
     * 最近一帧动态光源的只读快照；没有光源或功能关闭时是空列表。
     *
     * 供第三方按自己的预算筛选取用（例如接入光影包），不依赖粒子引擎对象。
     */
    fun lightSnapshot(): List<LightSample> {
        val snapshot = frameSources
        if (snapshot.isEmpty()) return emptyList()
        val out = ArrayList<LightSample>(snapshot.size)
        toSamples(snapshot, out)
        return out
    }

    /** 把快照写进 [out]（先清空），返回数量；需要逐帧取用又不建列表时用它。 */
    fun snapshotInto(out: MutableList<LightSample>): Int {
        out.clear()
        toSamples(frameSources, out)
        return out.size
    }

    /** 光源 -> 快照项；映射本身无状态，单测直接喂构造好的光源。 */
    internal fun toSamples(sources: Array<LightSource>, out: MutableList<LightSample>) {
        for (src in sources) out += LightSample(src.id, src.x, src.y, src.z, src.luminance, src.range, src.shape, src.rgb)
    }

    /** 当前生效的动态光源数量（诊断用，精确到上一次重建）。 */
    @JvmStatic
    fun sourceCount(): Int = sourceCountSnapshot

    private val terrainOverrides = java.util.concurrent.atomic.LongAdder()
    @Volatile
    private var sectionsMarked = 0L

    @JvmStatic
    fun diagnostics(): String = diagnosticsText().resolve()

    internal fun diagnosticsText(): LocalizedText =
        translation("diagnostic.light.terrain", terrainOverrides.sum(), sectionsMarked)

    internal fun status(): ParticleLights.Status =
        ParticleLights.Status(isEnabled(), sourceCount(), version(), terrainOverrides.sum(), sectionsMarked)

    /**
     * 动态光照版本号：光源集合、位置、亮度或开关有任何变化就自增。
     *
     * 桥接粒子的光照缓存按它失效，缓存的是方块光叠加动态光之后的结果，
     * 光源挪走、销毁或关掉时若不失效，静止的非发光粒子会一直亮着旧值。
     */
    @Volatile
    private var version: Int = 0

    /** 上一次的轻量签名：与 [version] 一起用来判断「这一帧的光场变了没有」。 */
    private var lastSignature: Long = 0L
    private var lastEnabled: Boolean = false

    /**
     * 每个光源「已请求/完成地形重建」的基准（仅渲染线程访问）。
     *
     * 不是上一帧位置：小位移先累计在这里，超过阈值或光源停住时才更新，
     * 否则每帧重写基准会让 0.1 格/t 的慢移永远够不到重建阈值。
     */
    private val lastBaked = HashMap<UUID, BakedState>()

    /** 已排队的旧、新覆盖区；跨帧合并，防止快速扫过时遗漏要清掉的光斑。 */
    private val pendingSections = LinkedHashSet<Long>()
    private val pendingShadowSections = LinkedHashSet<Long>()

    /** [pendingSections] 所属的关卡；换维后旧 section 键不能带到新世界。 */
    private var pendingLevel: ClientLevel? = null

    internal class LightSource(
        val id: UUID,
        val x: Double, val y: Double, val z: Double,
        val luminance: Double,
        /** 这盏灯实际生效的照射半径（已按全局上限夹过）。 */
        val range: Double = DEFAULT_RADIUS,
        val dirX: Double = 0.0, val dirY: Double = 0.0, val dirZ: Double = 0.0,
        val innerCos: Double = 1.0, val outerCos: Double = -1.0,
        val edge: Double = 1.0,
        val falloff: LightFalloff = LightFalloff.LINEAR,
        val shape: LightShape? = null,
        val rgb: Int = 0xffffff,
    ) {
        var occlusion: ClientLightOccluders.Snapshot? = null
        val occlusionRevision: Long get() = occlusion?.revision ?: 0L

        /** 光图写入精度是 1/16 级；签名与烘焙比较都按这个精度量化。 */
        val lightQ: Int get() = quantizeLuminance(luminance)
    }

    private class BakedState(
        val x: Double, val y: Double, val z: Double, val lightQ: Int,
        val range: Double, val shape: LightShape?, val rgb: Int,
        val occlusionRevision: Long,
        var lastX: Double = x, var lastY: Double = y, var lastZ: Double = z,
    )

    /** 裁剪用的候选：分数用 double 存，不装箱；比 `Pair<Double, LightSource>` 少两次分配。 */
    private class Candidate(val score: Double, val src: LightSource)

    /** 候选的定序（先分数，同分按 id）：建一次复用，不逐 cell 逐帧新建比较器。 */
    private val CANDIDATE_ORDER: Comparator<Candidate> = Comparator { a, b ->
        val byScore = a.score.compareTo(b.score)
        if (byScore != 0) byScore else a.src.id.compareTo(b.src.id)
    }

    /** 本帧的发光粒子候选：复用同一份，不逐帧新建列表。 */
    private val candidates = ArrayList<RenderParticle>()

    @Volatile
    private var bakeTerrain = true

    /**
     * 每帧根据发光粒子刷新动态光源，并请求受影响的区块重建。
     *
     * @param engine 客户端粒子引擎
     * @param partialTick 渲染帧在本 tick 内的进度；0 = 取本 tick 的权威外观（客户端 tick 观察用）。
     *   渲染路径要传当前 partialTick，让光源位置、光强与画面处在同一帧。
     */
    @JvmStatic
    @JvmOverloads
    fun renderDynamicLights(engine: ClientParticleEngine, partialTick: Float = 0f) {
        if (!isEnabled()) {
            clear()
            applyPendingSections()
            return
        }

        // 没有发光粒子、也没有上一帧留下的光源和待重建区块：整段跳过。
        // 省掉配置读取、关卡查询和每帧的光源收集，没有光效的场面（占大多数）不再付这份成本。
        // 最后一个光源消失的那一帧 sources 仍非空，会正常走完重建并把版本号抬起来。
        if (pendingSections.isEmpty() && pendingShadowSections.isEmpty() && sources.isEmpty() && !engine.hasLightEmitters()) return

        lightScale = ParticleDrawingConfig.CLIENT.lightBrightness.get()
        val mc = Minecraft.getInstance()
        val player = mc.player
        val level = mc.level
        if (level == null || player == null) {
            clear()
            applyPendingSections()
            return
        }
        // 先切 pending 的关卡归属，再产生本帧脏 section，避免刚入队就被换维清掉
        ensurePendingLevel(level)

        val radius = ParticleDrawingConfig.CLIENT.dynamicLightMaxDistance.get().coerceIn(1.0, LightShape.MAX_RANGE)
        val renderDistance = mc.options.effectiveRenderDistance * 16.0
        // 旁观实体和编排镜头都可能脱离本地玩家的位置。
        val observer = PlatformCompat.cameraPosition(mc).toCore()
        val newSources = collectSources(engine, observer, renderDistance, partialTick, radius)
        val shadowLimit = ParticleDrawingConfig.CLIENT.maxShadowedParticleLights.get()
        if (shadowLimit == 0) ClientLightOccluders.clear()
        else ClientLightOccluders.assign(level, newSources, observer, shadowLimit)

        // 光场变了就抬版本号：位置、亮度、数量或照射半径任一变化都算
        val signature = signatureOf(newSources)
        val changed = signature != lastSignature || !lastEnabled

        // 软光斑启停时重建受光区块，避免缓存的地形动态光与光斑重叠。
        val terrain = ParticleDrawingConfig.CLIENT.terrainDynamicLights.get() && !ShaderCompat.useLightPools()
        val terrainChanged = terrain != bakeTerrain
        bakeTerrain = terrain

        // 计算需要重建的区块：新增、移动、移除的光源。
        val nextBaked = HashMap<UUID, BakedState>(newSources.size)
        for (src in newSources) {
            val prev = lastBaked[src.id]
            val shadowed = src.occlusionRevision != 0L
            val dirtySections = sectionQueue(shadowed || (prev?.occlusionRevision ?: 0L) != 0L)
            if (prev == null) {
                markSectionsAround(dirtySections, src.x, src.y, src.z, src.range, src.shape)
                nextBaked[src.id] = BakedState(src.x, src.y, src.z, src.lightQ, src.range, src.shape, src.rgb, src.occlusionRevision)
                continue
            }
            if (terrainChanged || prev.range != src.range || prev.shape != src.shape || prev.rgb != src.rgb ||
                prev.occlusionRevision != src.occlusionRevision || LightBakePolicy.shouldRebake(
                    prev.x, prev.y, prev.z, prev.lightQ,
                    prev.lastX, prev.lastY, prev.lastZ,
                    src.x, src.y, src.z, src.lightQ,
                    shadowed,
                )
            ) {
                markSectionsAround(dirtySections, prev.x, prev.y, prev.z, prev.range, prev.shape)
                markSectionsAround(dirtySections, src.x, src.y, src.z, src.range, src.shape)
                nextBaked[src.id] = BakedState(src.x, src.y, src.z, src.lightQ, src.range, src.shape, src.rgb, src.occlusionRevision)
            } else {
                // 小位移继续累计在基准上，只记下这一帧看到的位置
                prev.lastX = src.x
                prev.lastY = src.y
                prev.lastZ = src.z
                nextBaked[src.id] = prev
            }
        }
        // nextBaked 收齐了本帧全部光源，直接拿它当「还在不在」的集合，不再另建一份 id 表
        for ((id, prev) in lastBaked) {
            if (!nextBaked.containsKey(id)) {
                // 基准可能落后于最后看到的位置（小位移还没触发重建），两处都失效
                val dirtySections = sectionQueue(prev.occlusionRevision != 0L)
                markSectionsAround(dirtySections, prev.x, prev.y, prev.z, prev.range, prev.shape)
                markSectionsAround(dirtySections, prev.lastX, prev.lastY, prev.lastZ, prev.range, prev.shape)
            }
        }

        lastBaked.clear()
        lastBaked.putAll(nextBaked)
        if (changed) publishSources(newSources, signature)

        applyPendingSections()
    }

    internal fun publishSources(newSources: List<LightSource>, signature: Long = signatureOf(newSources)) {
        LOCK.writeLock().lock()
        try {
            sources.clear()
            sources.addAll(newSources)
            if (sources.size > SphereIndex.DIRECT_LIMIT) sources.sortWith(cellOrder)
            index.reset(sources.size)
            sources.forEachIndexed { i, src -> index.add(i, src.x, src.y, src.z, src.range) }
            frameSources = newSources.toTypedArray()
            sourceCountSnapshot = newSources.size
            lightBounds = if (newSources.isEmpty()) null else LightBounds(
                newSources.minOf { it.x - it.range },
                newSources.minOf { it.y - it.range },
                newSources.minOf { it.z - it.range },
                newSources.maxOf { it.x + it.range },
                newSources.maxOf { it.y + it.range },
                newSources.maxOf { it.z + it.range },
            )
            lastSignature = signature
            lastEnabled = true
            version++
        } finally {
            LOCK.writeLock().unlock()
        }
    }

    /**
     * 收集本帧活跃的动态光源：按渲染距离裁剪、按 cell 分区限数，位置按 partialTick 插值。
     *
     * 每个 16×16×16 cell 内只保留亮度得分最高的 [maxDynamicLightsPerCell] 个光源，
     * 再用全局上限兜底。
     */
    private fun collectSources(engine: ClientParticleEngine, observer: Vec3, renderDistance: Double, partialTick: Float, defaultRadius: Double): List<LightSource> {
        engine.lightEmittersInto(candidates)
        val maxLights = ParticleDrawingConfig.CLIENT.maxDynamicLights.get()
        if (candidates.isEmpty() || maxLights == 0) return emptyList()

        val cullDistSq = renderDistance * renderDistance
        val perCell = ParticleDrawingConfig.CLIENT.maxDynamicLightsPerCell.get().coerceAtLeast(1)

        fun lightScore(distanceSquared: Double, luminance: Double): Double =
            luminance / (1.0 + sqrt(distanceSquared))

        // 每个 cell 一个最小堆，保留该 cell 内亮度最高的 perCell 个光源
        val cellHeaps = HashMap<Long, PriorityQueue<Candidate>>()
        for (p in candidates) {
            val x = p.interpolatedX(partialTick)
            val y = p.interpolatedY(partialTick)
            val z = p.interpolatedZ(partialTick)
            val distSq = observerDistanceSquared(observer, x, y, z)
            if (distSq > cullDistSq) continue
            // 光强按本帧的分数年龄采样：寿命曲线、透明度、尺寸包络与运行时目标都在这里合流。
            // 光图最高 15 级，乘数大于 1 时只影响裁剪排序，最终仍封顶。
            val luminance = p.lightIntensity(partialTick).toDouble().coerceAtMost(15.0)
            if (luminance <= 0.0) continue
            val score = lightScore(distSq, luminance)
            val key = cellKey(cellCoord(x), cellCoord(y), cellCoord(z))
            // 形状是每颗粒子自带的外观参数：射灯给出锥角与朝向，点光拿到的是零向量。
            val shape = p.shape(partialTick)
            val spot = shape != null && shape.isSpot
            val dir = if (spot) shape.direction() else TRIPLE_ZERO
            val src = LightSource(
                p.id(), x, y, z, luminance,
                range = (shape?.range?.takeIf { it > 0.0 } ?: defaultRadius),
                dirX = dir.first, dirY = dir.second, dirZ = dir.third,
                innerCos = if (spot) shape.innerCos() else 1.0,
                outerCos = if (spot) shape.outerCos() else -1.0,
                edge = shape?.edge ?: 1.0,
                falloff = shape?.falloff ?: LightFalloff.LINEAR,
                shape = shape,
                rgb = p.lightColor(partialTick),
            )
            // 同分时按 id 定序：光源集合的遍历顺序抖动不应让预算裁剪在相邻帧换人
            val heap = cellHeaps.getOrPut(key) { PriorityQueue(CANDIDATE_ORDER) }
            val candidate = Candidate(score, src)
            if (heap.size < perCell || CANDIDATE_ORDER.compare(candidate, heap.peek()) > 0) {
                if (heap.size == perCell) heap.poll()
                heap.add(candidate)
            }
        }

        val out = ArrayList<LightSource>()
        for (heap in cellHeaps.values) for (c in heap) out.add(c.src)

        // 全局上限兜底：超出时按亮度得分裁剪
        if (out.size > maxLights) {
            val heap = PriorityQueue(CANDIDATE_ORDER)
            for (src in out) {
                val score = lightScore(observerDistanceSquared(observer, src.x, src.y, src.z), src.luminance)
                val candidate = Candidate(score, src)
                if (heap.size < maxLights || CANDIDATE_ORDER.compare(candidate, heap.peek()) > 0) {
                    if (heap.size == maxLights) heap.poll()
                    heap.add(candidate)
                }
            }
            val capped = ArrayList<LightSource>(heap.size)
            for (c in heap) capped.add(c.src)
            return capped
        }
        return out
    }

    /**
     * 清空全部动态光源状态（配置关闭或离开世界时调用）。
     */
    @JvmStatic
    fun clear() {
        candidates.clear()
        ClientLightOccluders.clear()
        SpotlightBeams.clear()
        val oldSources = ArrayList<LightSource>()
        LOCK.writeLock().lock()
        try {
            oldSources.addAll(sources)
            sources.clear()
            index.reset(0)
            lightBounds = null
            sourceCountSnapshot = 0
            frameSources = emptyArray()
        } finally {
            LOCK.writeLock().unlock()
        }

        // 光源没了也要把旧受光地形排进重建队列，否则关掉动态光后地形还亮着
        for (src in oldSources) {
            markSectionsAround(sectionQueue(src.occlusionRevision != 0L), src.x, src.y, src.z, src.range, src.shape)
        }
        for (prev in lastBaked.values) {
            markSectionsAround(sectionQueue(prev.occlusionRevision != 0L), prev.x, prev.y, prev.z, prev.range, prev.shape)
        }
        lastBaked.clear()

        // 光源全没了也算光场变了：桥接粒子必须重新采样，否则会亮着旧值
        if (lastEnabled || lastSignature != 0L) {
            lastEnabled = false
            lastSignature = 0L
            version++
        }
    }

    /** 旧关卡的重建请求与世界引用在卸载时直接丢弃。 */
    internal fun onLevelUnload() {
        clear()
        resetPendingSections()
        pendingLevel = null
    }

    /**
     * 当前动态光照版本（每次光场变化自增）。桥接粒子用它决定光照缓存是否还有效。
     */
    @JvmStatic
    fun version(): Int = version

    /**
     * 光源列表的轻量签名：数量、身份、位置与量化亮度都计入。
     *
     * 亮度按光图写入精度（1/16 级）量化，既不会把小数亮度截断成整数，也不会因为
     * 低于可见精度的抖动每帧抬版本号。各元素贡献相加，与遍历顺序无关。
     */
    internal fun signatureOf(list: List<LightSource>): Long {
        var h = 1125899906842597L + list.size
        for (src in list) {
            var e = src.id.hashCode().toLong()
            e = e * 31 + src.x.toBits()
            e = e * 31 + src.y.toBits().rotateLeft(21)
            e = e * 31 + src.z.toBits().rotateLeft(42)
            e = e * 31 + src.range.toBits()
            e = e * 31 + (src.shape?.hashCode() ?: 0)
            e = e * 31 + src.lightQ
            e = e * 31 + src.rgb
            if (src.occlusionRevision != 0L) e = e * 31 + src.occlusionRevision
            h += e * -7046029254386353131L
        }
        return h
    }

    /** @return 动态光照是否启用 */
    @JvmStatic
    fun isEnabled(): Boolean = ParticleDrawingConfig.CLIENT.enableDynamicLights.get()

    /** @return 动态光是否烘进地形顶点；光影包自己算地形光照时关掉这一路，实体仍走光图。 */
    @JvmStatic
    fun isTerrainEnabled(): Boolean =
        bakeTerrain && ParticleDrawingConfig.CLIENT.terrainDynamicLights.get() && isEnabled()

    @JvmStatic
    fun hasActiveLights(): Boolean = lightBounds != null && isEnabled()

    @JvmStatic
    fun hasTerrainLightsAt(x: Int, y: Int, z: Int): Boolean =
        lightBounds?.contains(x.toDouble(), y.toDouble(), z.toDouble(), margin = 2.0) == true && isTerrainEnabled()

    @JvmStatic
    fun getDynamicLightLevel(x: Double, y: Double, z: Double): Double = sampleLevel(x, y, z, 0.0)

    // Sodium 按方块中心取整级亮度。锥边按地形采样间距过滤，避免灯扫过中心时整面突亮。
    // 遮挡仍查中心一条射线，相邻方块由 Sodium 自己插值，避免跨墙混入背面的光。
    internal fun blockLightAt(x: Int, y: Int, z: Int): Double =
        sampleLevel(x + 0.5, y + 0.5, z + 0.5, TERRAIN_SAMPLE_RADIUS)

    private fun sampleLevel(x: Double, y: Double, z: Double, coneRadius: Double): Double {
        var brightest = 0.0
        visitContributions(x, y, z, coneRadius, shadowRadius = 0.0) { _, level ->
            if (level > brightest) brightest = level
        }
        return brightest
    }

    private inline fun visitContributions(
        x: Double, y: Double, z: Double,
        coneRadius: Double = 0.0,
        shadowRadius: Double = coneRadius,
        visit: (LightSource, Double) -> Unit,
    ) {
        if (lightBounds?.contains(x, y, z) != true) return
        LOCK.readLock().lock()
        try {
            index.visit(sources.size, x, y, z) { i ->
                val src = sources[i]
                visit(src, contribution(src, x, y, z, coneRadius, shadowRadius))
            }
        } finally {
            LOCK.readLock().unlock()
        }
    }

    private fun contribution(
        src: LightSource, x: Double, y: Double, z: Double, coneRadius: Double, shadowRadius: Double,
    ): Double {
        if (lightScale <= 0.0) return 0.0
        val brightness = LightMath.contributionOf(
            x, y, z, src.x, src.y, src.z, src.luminance, src.range,
            src.dirX, src.dirY, src.dirZ, src.innerCos, src.outerCos, src.falloff, src.edge, coneRadius,
        )
        if (brightness <= 0.0) return 0.0
        val shadow = src.occlusion
        if (shadow != null) {
            val visibility = visibilityOf(shadow, x, y, z, shadowRadius)
            if (visibility <= 0.0) return 0.0
            return (brightness * visibility * lightScale).coerceAtMost(15.0)
        }
        return (brightness * lightScale).coerceAtMost(15.0)
    }

    /**
     * 遮挡可见度：0 = 全挡住，1 = 全亮。
     *
     * 地形顶点间距一格，单条射线会让影子边界整格跳动；这里沿垂直于视线的方向再取两点平均，
     * 把影子边缘压成一条软过渡。采样半径 0（粒子/实体光图）仍走单点，省开销。
     */
    private fun visibilityOf(shadow: ClientLightOccluders.Snapshot, x: Double, y: Double, z: Double, sampleRadius: Double): Double {
        val centerBlocked = if (shadow.index.blocks(shadow.origin, x, y, z)) 0.0 else 1.0
        if (sampleRadius <= 0.0) return centerBlocked
        val dx = x - shadow.origin.x
        val dy = y - shadow.origin.y
        val dz = z - shadow.origin.z
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (len <= 1e-6) return centerBlocked
        // 视线方向与一个辅助轴的叉积，得到与视线垂直的方向
        val helperX = if (kotlin.math.abs(dy / len) < 0.9) 1.0 else 0.0
        val helperY = if (kotlin.math.abs(dy / len) < 0.9) 0.0 else 1.0
        var px = dy * 0.0 - dz * helperY
        var py = dz * helperX - dx * 0.0
        var pz = dx * helperY - dy * helperX
        // 上面叉积等价于 view × (helperX, helperY, 0)，再归一化
        val plen = sqrt(px * px + py * py + pz * pz)
        if (plen <= 1e-6) return centerBlocked
        val offset = sampleRadius * 0.6 / plen
        px *= offset
        py *= offset
        pz *= offset
        var visible = centerBlocked * 0.5
        if (!shadow.index.blocks(shadow.origin, x + px, y + py, z + pz)) visible += 0.25
        if (!shadow.index.blocks(shadow.origin, x - px, y - py, z - pz)) visible += 0.25
        return visible
    }

    /** 只抬高方块光，保留原版天空光与已照亮的方块。 */
    @JvmStatic
    fun getLightmapWithDynamicLight(lightmap: Int, x: Double, y: Double, z: Double): Int {
        if (!isEnabled()) return lightmap
        val dynamic = getDynamicLightLevel(x, y, z)
        return PlatformCompat.lightWithMinimumBlock(lightmap, dynamic)
    }

    /** 返回地形顶点的 ARGB（高 32 位）和光图坐标（低 32 位）。 */
    @JvmStatic
    fun shadeTerrainVertex(color: Int, lightmap: Int, x: Double, y: Double, z: Double): Long {
        var brightest = 0.0
        var weight = 0.0
        var red = 0.0
        var green = 0.0
        var blue = 0.0
        visitContributions(x, y, z, TERRAIN_SAMPLE_RADIUS) { source, level ->
            if (level > 0.0) {
                if (level > brightest) brightest = level
                weight += level
                red += ((source.rgb shr 16) and 255) * level
                green += ((source.rgb shr 8) and 255) * level
                blue += (source.rgb and 255) * level
            }
        }
        val merged = PlatformCompat.lightWithMinimumBlock(lightmap, brightest)
        if (merged == lightmap) return packVertex(color, lightmap)
        terrainOverrides.increment()
        val tinted = tintTerrainColor(color, PlatformCompat.lightBlock(lightmap), brightest, weight, red, green, blue)
        return packVertex(tinted, merged)
    }

    // 颜色随新增光占比变化，光斑边缘不会先褪成亮白再变暗。
    internal fun tintTerrainColor(
        color: Int, block: Int, brightest: Double, weight: Double, red: Double, green: Double, blue: Double,
    ): Int {
        val tint = (brightest - block).coerceAtLeast(0.0) / (brightest + 8.0) * 0.5
        fun channel(input: Int, total: Double): Int =
            (input * (1.0 - tint * (1.0 - total / (weight * 255.0)))).roundToInt().coerceIn(0, 255)
        val r = channel((color shr 16) and 255, red)
        val g = channel((color shr 8) and 255, green)
        val b = channel(color and 255, blue)
        return (color and 0xff000000.toInt()) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Sodium 的光数据：低 4 位是方块光等级。动态光更亮时抬高它，Sodium 自己的平滑光照与 AO
     * 管线就会顺着采样算出更亮的顶点光照，不用再改地形顶点。
     */
    @JvmStatic
    fun lightDataWithDynamicLight(lightData: Int, x: Int, y: Int, z: Int): Int {
        if (!hasTerrainLightsAt(x, y, z)) return lightData
        val level = blockLightAt(x, y, z).roundToInt()
            .coerceIn(0, 15)
        if (level <= (lightData and 0x0F)) return lightData
        terrainOverrides.increment()
        return (lightData and 0x0F.inv()) or level
    }

    /**
     * Sodium 不使用原版 QuadInstance，拿不到逐顶点光图，只能按当前方块位置给四边形顶点上色。
     * 方块自身光照按 0 处理：光斑主要落在原本无光的地形上，与逐顶点着色结果接近。
     */
    @JvmStatic
    fun tintSodiumQuadColor(color: Int, x: Double, y: Double, z: Double): Int {
        if (!hasTerrainLightsAt(floor(x).toInt(), floor(y).toInt(), floor(z).toInt())) return color
        var brightest = 0.0
        var weight = 0.0
        var red = 0.0
        var green = 0.0
        var blue = 0.0
        visitContributions(x, y, z, TERRAIN_SAMPLE_RADIUS) { source, level ->
            if (level > 0.0) {
                if (level > brightest) brightest = level
                weight += level
                red += ((source.rgb shr 16) and 255) * level
                green += ((source.rgb shr 8) and 255) * level
                blue += (source.rgb and 255) * level
            }
        }
        if (brightest <= 0.0) return color
        return tintTerrainColor(color, 0, brightest, weight, red, green, blue)
    }

    private fun packVertex(color: Int, lightmap: Int): Long =
        (color.toLong() shl 32) or (lightmap.toLong() and 0xffffffffL)

    /**
     * 把方块坐标映射为空间哈希的 cell 坐标。
     */
    private fun cellCoord(coord: Double): Int = floor(coord).toInt() shr CELL_BITS

    /**
     * 把 cell 坐标打包成哈希键（各轴 21 bit，共 63 bit）。
     */
    private fun cellKey(cx: Int, cy: Int, cz: Int): Long =
        (cx.toLong() and CELL_MASK.toLong()) or
            ((cy.toLong() and CELL_MASK.toLong()) shl 21) or
            ((cz.toLong() and CELL_MASK.toLong()) shl 42)

    /**
     * 把指定位置周围受光照影响的区块 section 收进集合。
     */
    internal fun markSectionsAround(
        out: MutableSet<Long>,
        x: Double, y: Double, z: Double,
        radius: Double, shape: LightShape?,
    ) {
        // 保留原来的一格 AO 邻域。对移动前后的光源分别用当时的方向和锥角。
        val margin = radius + 1.0
        val axis = if (shape != null && shape.isSpot && shape.outerDeg < 90.0)
            LightMath.directionOf(shape.yawDeg, shape.pitchDeg).normalize() else null
        val cos = shape?.outerCos() ?: 0.0
        val sin = sqrt(maxOf(0.0, 1.0 - cos * cos))
        val back = if (axis == null) 0.0 else
            -SECTION_HALF * (abs(axis.x) + abs(axis.y) + abs(axis.z)) - TERRAIN_SAMPLE_RADIUS * sin
        for (sx in cellCoord(x - margin)..cellCoord(x + margin)) {
            val dx = sx * 16.0 + 8.0 - x
            val mx = maxOf(0.0, abs(dx) - SECTION_HALF)
            for (sy in cellCoord(y - margin)..cellCoord(y + margin)) {
                val dy = sy * 16.0 + 8.0 - y
                val my = maxOf(0.0, abs(dy) - SECTION_HALF)
                val budget = radius * radius - mx * mx - my * my
                if (budget < 0.0) continue
                for (sz in cellCoord(z - margin)..cellCoord(z + margin)) {
                    val dz = sz * 16.0 + 8.0 - z
                    val mz = maxOf(0.0, abs(dz) - SECTION_HALF)
                    if (mz * mz > budget) continue
                    if (axis != null && outsideCone(dx, dy, dz, axis, cos, sin, back)) continue
                    out.add(SectionPos.asLong(sx, sy, sz))
                }
            }
        }
    }

    // 区段半宽 + 一格邻域 + 小位移累计至触发重建前的余量。
    private const val SECTION_HALF = 8.0 + 1.0 + 0.0625

    private fun outsideCone(
        x: Double, y: Double, z: Double, axis: Vec3, cos: Double, sin: Double, back: Double,
    ): Boolean {
        // 先排除完全处于灯后的区段，也覆盖恰好在反向轴上的退化情况。
        val axial = x * axis.x + y * axis.y + z * axis.z
        if (axial < back) return true
        // 取朝区段中心的径向单位向量 u，外切平面的法线 n = u cosθ - axis sinθ。
        // 当 φ 为入射角且 φ > θ 时，sinθ sin(φ-θ) <= cosθ - cosφ。
        // 因此 coneFactorOf 的过滤带沿法线最多越出 TERRAIN_SAMPLE_RADIUS 格。
        val rx = x - axial * axis.x
        val ry = y - axial * axis.y
        val rz = z - axial * axis.z
        val radial = sqrt(rx * rx + ry * ry + rz * rz)
        if (radial < 1e-6) return false
        val scale = cos / radial
        val nx = rx * scale - axis.x * sin
        val ny = ry * scale - axis.y * sin
        val nz = rz * scale - axis.z * sin
        // 区段投影半宽是半边长乘以法线分量绝对值之和。只有整盒都在平面外才舍弃。
        val extent = SECTION_HALF * (abs(nx) + abs(ny) + abs(nz))
        return radial * cos - axial * sin > extent + TERRAIN_SAMPLE_RADIUS
    }

    private fun sectionQueue(shadowed: Boolean) = if (shadowed) pendingShadowSections else pendingSections

    private fun resetPendingSections() {
        pendingSections.clear()
        pendingShadowSections.clear()
    }

    /** 切关卡时丢掉上一关的 pending 键与基准；同一关则保留跨帧积压。 */
    private fun ensurePendingLevel(level: ClientLevel) {
        val previous = pendingLevel
        if (previous != null && previous !== level) {
            ClientLightOccluders.clear()
            resetPendingSections()
            lastBaked.clear()
        }
        pendingLevel = level
    }

    /**
     * 把排队的脏 section 按固定间隔分批交给渲染器。
     *
     * 没提交的条目留在 [pendingSections] 里，下一帧继续；预算耗尽时也会保留请求。
     * 换关卡时旧 section 键作废，避免在新世界重建一批无关区块。
     */
    private fun applyPendingSections() {
        if (pendingSections.isEmpty() && pendingShadowSections.isEmpty()) return
        val mc = Minecraft.getInstance()
        val level = mc.level
        if (level == null) {
            resetPendingSections()
            pendingLevel = null
            return
        }
        val previous = pendingLevel
        pendingLevel = level
        if (previous != null && previous !== level) {
            resetPendingSections()
            return
        }

        // 阴影优先：它决定影子边界，视觉上最敏感；两张队列都按每帧预算推进。
        submitSections(pendingShadowSections, pendingSections, MAX_SHADOW_REBUILDS_PER_FRAME)
        submitSections(pendingSections, pendingShadowSections, MAX_REBUILDS_PER_FRAME)
    }

    private fun submitSections(queue: MutableSet<Long>, other: MutableSet<Long>, max: Int) {
        var budget = max
        val it = queue.iterator()
        while (it.hasNext() && budget > 0) {
            val packed = it.next()
            PlatformCompat.markSectionDirty(SectionPos.x(packed), SectionPos.y(packed), SectionPos.z(packed))
            it.remove()
            other.remove(packed)
            sectionsMarked++
            budget--
        }
    }
}










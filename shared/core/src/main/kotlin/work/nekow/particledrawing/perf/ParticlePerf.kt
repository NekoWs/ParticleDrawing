package work.nekow.particledrawing.perf

import java.util.concurrent.atomic.AtomicLongArray

/** Opt-in CPU spans for the recording tool. Frame stages run on the owning render thread. */
internal object ParticlePerf {
    val enabled = System.getenv("PD_CAPTURE_STAGES") == "1" && System.getenv("PD_CAPTURE_DIR") != null
    const val RECIPE_INIT = 0
    const val BYTECODE_COMPILE = 1
    const val BYTECODE_EMIT = 2
    const val CLASS_LOAD = 3
    const val CORE_TICK = 4
    const val GRID_BIRTH = 5
    const val CURVE_RESAMPLE = 6
    const val BRIDGE_SYNC = 7
    const val INSTANCE_PACK = 8
    const val DEPTH_PROJECT = 9
    const val DEPTH_SORT = 10
    const val INSTANCE_COMPACT = 11
    const val STAGING_COPY = 12
    const val BUFFER_UPLOAD = 13
    const val DRAW_SUBMIT = 14
    const val DECLARATION_READ = 15
    const val DECLARATION_WRITE = 16
    const val PARALLEL_WAIT = 17
    private const val WORKER_TIME = 18
    private const val DIRECT_SYNC = 19

    val names = arrayOf("recipe_init", "bytecode_compile", "bytecode_emit", "class_load", "core_tick",
        "grid_birth", "curve_resample", "bridge_sync", "instance_pack", "depth_project", "depth_sort",
        "instance_compact", "staging_copy", "buffer_upload", "draw_submit", "declaration_read", "declaration_write",
        "parallel_wait", "worker_time", "direct_sync")
    private val renderTimes = LongArray(names.size)
    private val networkTimes = AtomicLongArray(2)
    private var owner: Thread? = null
    private var renderDraws = 0L
    val instanceNames = arrayOf("instance_draws", "instance_count", "instance_texel_draws", "instance_texel_bytes")
    private val instanceCounts = LongArray(instanceNames.size)

    fun attach() {
        java.util.Arrays.fill(renderTimes, 0L)
        renderDraws = 0L
        instanceCounts.fill(0L)
        owner = Thread.currentThread()
    }

    fun start(): Long = if (enabled) System.nanoTime() else 0L

    fun end(stage: Int, start: Long) {
        if (start == 0L) return
        val elapsed = System.nanoTime() - start
        if (stage in DECLARATION_READ..DECLARATION_WRITE) networkTimes.addAndGet(stage - DECLARATION_READ, elapsed)
        else if (Thread.currentThread() === owner) renderTimes[stage] += elapsed
    }

    /** 同步等待结束后由主线程汇总各分段的耗时。分段彼此重叠，不能当作帧耗时。 */
    fun work(nanos: Long) {
        if (enabled && Thread.currentThread() === owner) renderTimes[WORKER_TIME] += nanos
    }

    /** 各计算分段整理端点的时间之和，包含在 core_tick 内，各段可重叠。 */
    fun directSync(nanos: Long) {
        if (enabled && Thread.currentThread() === owner) renderTimes[DIRECT_SYNC] += nanos
    }

    fun draw(count: Int = 1) {
        if (enabled && Thread.currentThread() === owner) renderDraws += count
    }

    /** 在后端实际提交时计数，包括深度与排序拆分出的 draw。 */
    fun instanceDraw(count: Int, texels: Boolean) {
        if (!enabled || Thread.currentThread() !== owner) return
        renderDraws++
        instanceCounts[0]++
        instanceCounts[1] += count.toLong()
        if (texels) instanceCounts[2]++
    }

    fun instanceTexelUpload(bytes: Long) {
        if (enabled && Thread.currentThread() === owner) instanceCounts[3] += bytes
    }

    fun drainInstances(values: LongArray) {
        instanceCounts.copyInto(values)
        instanceCounts.fill(0L)
    }

    fun drainDraws(): Long {
        val draws = renderDraws
        renderDraws = 0L
        return draws
    }

    inline fun <T> measure(stage: Int, body: () -> T): T {
        val start = start()
        try {
            return body()
        } finally {
            end(stage, start)
        }
    }

    fun drain(values: LongArray) {
        renderTimes.copyInto(values)
        java.util.Arrays.fill(renderTimes, 0L)
        for (stage in DECLARATION_READ..DECLARATION_WRITE) {
            values[stage] = networkTimes.getAndSet(stage - DECLARATION_READ, 0L)
        }
    }
}

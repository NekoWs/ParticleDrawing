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

    val names = arrayOf("recipe_init", "bytecode_compile", "bytecode_emit", "class_load", "core_tick",
        "grid_birth", "curve_resample", "bridge_sync", "instance_pack", "depth_project", "depth_sort",
        "instance_compact", "staging_copy", "buffer_upload", "draw_submit", "declaration_read", "declaration_write")
    private val renderTimes = LongArray(names.size)
    private val networkTimes = AtomicLongArray(2)
    private var owner: Thread? = null
    private var renderDraws = 0L

    fun attach() {
        java.util.Arrays.fill(renderTimes, 0L)
        renderDraws = 0L
        owner = Thread.currentThread()
    }

    fun start(): Long = if (enabled) System.nanoTime() else 0L

    fun end(stage: Int, start: Long) {
        if (start == 0L) return
        val elapsed = System.nanoTime() - start
        if (stage >= DECLARATION_READ) networkTimes.addAndGet(stage - DECLARATION_READ, elapsed)
        else if (Thread.currentThread() === owner) renderTimes[stage] += elapsed
    }

    fun draw(count: Int = 1) {
        if (enabled && Thread.currentThread() === owner) renderDraws += count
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

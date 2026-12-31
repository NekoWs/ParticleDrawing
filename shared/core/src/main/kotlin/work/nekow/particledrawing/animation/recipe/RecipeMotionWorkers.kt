package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.perf.ParticlePerf
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 一个来源的一次积分。调用者参与运算，并在处理出生、移除和事件之前等齐所有分段。
 * 线程池仅供独立的数值计算使用。任务只保存当刻的索引范围，不持有跨刻队列。
 */
internal class RecipeMotionWorkers(
    private val count: Int,
    private val executor: Executor,
    private val advance: Advance,
) {
    fun interface Advance {
        fun run(lane: Int, from: Int, until: Int): Boolean
    }

    /** 已积分的区间可并行写入独占的数值缓冲，发布仍在所有分段返回之后。 */
    fun interface Output {
        /** 允许直接消费行列坐标。同一刻同一分片的写入可分多次按下标连续追加。 */
        val supportsGridMotion: Boolean get() = false
        fun write(runtime: RecipeRuntime, lane: Int, from: Int, until: Int)
        /** 选区提交可能发生在分片写完之后、发布之前。 */
        fun invalidatePendingFrame() {}
    }

    private inner class Range(val lane: Int) : Runnable {
        var from = 0
        var until = 0
        var dead = false
        var elapsed = 0L
        var failure: Throwable? = null

        override fun run() {
            val start = ParticlePerf.start()
            try {
                dead = advance.run(lane, from, until)
            } catch (error: Throwable) {
                failure = error
            } finally {
                if (start != 0L) elapsed = System.nanoTime() - start
                if (lane != 0) completed.countDown()
            }
        }
    }

    private val ranges = Array(count) { Range(it) }
    private lateinit var completed: CountDownLatch

    fun run(size: Int, grid: RecipeGridMotion? = null): Boolean {
        completed = CountDownLatch(count - 1)
        var from = 0
        for (i in ranges.indices) {
            val task = ranges[i]
            task.failure = null
            task.from = from
            task.until = grid?.boundary(i + 1, count) ?: (size * (i + 1) / count)
            from = task.until
            if (i == 0) continue
            try {
                executor.execute(task)
            } catch (_: RejectedExecutionException) {
                // 队列已满或池已关闭。本段没有开始，调用线程只补这一段。
                task.run()
            } catch (_: SecurityException) {
                task.run()
            }
        }
        ranges[0].run()
        val wait = ParticlePerf.start()
        var interrupted = false
        while (true) {
            try {
                completed.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
        ParticlePerf.end(ParticlePerf.PARALLEL_WAIT, wait)
        var dead = false
        for (range in ranges) {
            if (ParticlePerf.enabled && range.lane != 0) ParticlePerf.work(range.elapsed)
            // 公式失败由原有来源错误处理回收。不能重新推进已修改的粒子。
            range.failure?.let { throw it }
            if (range.dead) dead = true
        }
        return dead
    }

    companion object {
        const val MIN_SIZE = 16_384
        val lanes = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val pool by lazy {
            val workers = maxOf(1, lanes - 1)
            val sequence = AtomicInteger()
            ThreadPoolExecutor(workers, workers, 15, TimeUnit.SECONDS, ArrayBlockingQueue(workers), { task ->
                Thread(task, "PD-Recipe-" + sequence.incrementAndGet()).apply { isDaemon = true }
            }).apply { allowCoreThreadTimeOut(true) }
        }
    }
}

package work.nekow.particledrawing.core.server

import java.util.UUID
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import work.nekow.particledrawing.i18n.translation

/** 服务端主线程使用的调度器。每个本地关卡另有独立队列。 */
object AnimationScheduler {
    private val LOGGER: Logger = LogManager.getLogger("ParticleDrawing")
    internal val tasks = ParticleTasks()

    internal fun pendingCount() = tasks.pendingCount()
    internal fun nextDueTick() = tasks.nextDueTick()

    @JvmStatic fun currentTick() = tasks.currentTick()
    @JvmStatic fun schedule(dimensionId: UUID, delayTicks: Int, action: () -> Unit) =
        tasks.schedule(dimensionId, delayTicks, action)

    internal fun scheduleOwned(dimensionId: UUID, delayTicks: Int, owner: UUID, action: () -> Unit) =
        tasks.scheduleOwned(dimensionId, delayTicks, owner, action)

    internal fun scheduleOwned(dimensionId: UUID, delayTicks: Long, owner: UUID, action: () -> Unit) =
        tasks.scheduleOwned(dimensionId, delayTicks, owner, action)

    internal fun cancelOwned(owner: UUID) = tasks.cancelOwned(owner)
    internal fun cancelOwned(owners: Set<UUID>) = tasks.cancelOwned(owners)
    @JvmStatic fun tick() = tasks.tick()
    @JvmStatic fun clearDimension(dimensionId: UUID) = tasks.clearDimension(dimensionId)
    @JvmStatic fun clearAll() = tasks.clearAll()

    internal fun reportFailure(error: Throwable) {
        LOGGER.error(translation("log.scheduler.task_failed").resolve(), error)
    }
}

/** 按逻辑刻执行延迟任务，只由所属游戏线程访问。 */
internal class ParticleTasks {
    private var tickNumber = 0L

    // 任务带维度标识：关卡卸载时只清这个维度的任务，别的维度刚排的编排不受影响
    private class Task(
        val dimensionId: UUID, val dueTick: Long, val order: Long, val owner: UUID?, val action: () -> Unit,
    )

    private var nextOrder = 0L
    // 按序号区分同刻的任务，允许在重定向时直接移除旧任务，不扫描整个队列。
    private val queue = java.util.TreeSet(compareBy<Task> { it.dueTick }.thenBy { it.order })
    private val byOwner = HashMap<UUID, MutableSet<Task>>()

    internal fun pendingCount(): Int = queue.size
    internal fun hasOwner(id: UUID): Boolean = id in byOwner
    internal fun nextDueTick(): Long? = queue.firstOrNull()?.dueTick

    /** 当前累计 tick（调度器启动以来）。 */
    fun currentTick(): Long = tickNumber

    /** 安排一个 [dimensionId] 维度内的延迟任务；delayTicks<=0 表示下一 tick 执行。 */
    fun schedule(dimensionId: UUID, delayTicks: Int, action: () -> Unit) {
        enqueue(dimensionId, delayTicks.toLong(), null, action)
    }

    internal fun scheduleOwned(dimensionId: UUID, delayTicks: Int, owner: UUID, action: () -> Unit) {
        scheduleOwned(dimensionId, delayTicks.toLong(), owner, action)
    }

    internal fun scheduleOwned(dimensionId: UUID, delayTicks: Long, owner: UUID, action: () -> Unit) {
        enqueue(dimensionId, delayTicks, owner, action)
    }

    private fun enqueue(dimensionId: UUID, delayTicks: Long, owner: UUID?, action: () -> Unit) {
        val task = Task(dimensionId, tickNumber + delayTicks.coerceAtLeast(1), nextOrder++, owner, action)
        queue.add(task)
        if (owner != null) byOwner.getOrPut(owner) { HashSet() }.add(task)
    }

    internal fun cancelOwned(owner: UUID) {
        val owned = byOwner.remove(owner) ?: return
        for (task in owned) queue.remove(task)
    }

    internal fun cancelOwned(owners: Set<UUID>) {
        for (owner in owners) cancelOwned(owner)
    }

    private fun unlink(task: Task) {
        val owner = task.owner ?: return
        val owned = byOwner[owner] ?: return
        owned.remove(task)
        if (owned.isEmpty()) byOwner.remove(owner)
    }

    /** 每 tick 推进：到期任务按先后出队执行。 */
    fun tick() {
        tickNumber++
        while (queue.isNotEmpty()) {
            val top = queue.first()
            if (top.dueTick > tickNumber) break
            queue.pollFirst()
            unlink(top)
            try {
                top.action()
            } catch (e: Exception) {
                AnimationScheduler.reportFailure(e)
            }
        }
    }

    /** 清掉 [dimensionId] 维度的待执行任务（关卡卸载时调用，别的维度不受影响）。 */
    fun clearDimension(dimensionId: UUID) {
        queue.removeIf {
            if (it.dimensionId != dimensionId) return@removeIf false
            unlink(it)
            true
        }
    }

    /** 清空全部待执行任务。 */
    fun clearAll() {
        queue.clear()
        byOwner.clear()
    }
}

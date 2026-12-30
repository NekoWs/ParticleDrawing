package work.nekow.particledrawing.fabric

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor

/**
 * Fabric 也会从 Netty 的 channelInactive 触发断线。遍历粒子表、清理贴图和玩家状态
 * 都必须在各自的游戏线程上执行。排队期间可能已重连，旧事件不能清掉新连接的状态。
 */
internal fun <T : Any> onPlayDisconnect(owner: Executor, listener: T, current: () -> T?, clear: () -> Unit) {
    owner.execute(cleanup(listener, current, clear))
}

private fun <T : Any> cleanup(listener: T, current: () -> T?, clear: () -> Unit) = Runnable {
    val active = current()
    if (active == null || active === listener) clear()
}

/**
 * Minecraft.disconnect 会清空游戏线程的待执行任务。Netty 提交的清理可能恰好在其中。
 * 在客户端自己持有任务，游戏线程正常执行或下次客户端 tick 时取走，每次断线只处理一次。
 */
internal class ClientPlayDisconnects : Runnable {
    private val pending = ConcurrentLinkedQueue<Runnable>()

    fun <T : Any> submit(owner: Executor, listener: T, current: () -> T?, clear: () -> Unit) {
        pending.add(cleanup(listener, current, clear))
        owner.execute(this)
    }

    override fun run() {
        while (true) (pending.poll() ?: return).run()
    }
}

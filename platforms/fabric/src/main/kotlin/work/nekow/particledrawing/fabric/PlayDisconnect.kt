package work.nekow.particledrawing.fabric

import java.util.concurrent.Executor

/**
 * Fabric 也会从 Netty 的 channelInactive 触发断线。遍历粒子表、清理贴图和玩家状态
 * 都必须在各自的游戏线程上执行。排队期间可能已重连，旧事件不能清掉新连接的状态。
 */
internal fun <T : Any> onPlayDisconnect(owner: Executor, listener: T, current: () -> T?, clear: () -> Unit) {
    owner.execute {
        val active = current()
        if (active == null || active === listener) clear()
    }
}

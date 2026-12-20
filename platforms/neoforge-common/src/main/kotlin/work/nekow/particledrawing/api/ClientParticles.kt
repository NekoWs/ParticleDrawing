package work.nekow.particledrawing.api

import net.minecraft.world.level.Level
import work.nekow.particledrawing.core.client.ClientTextureSyncManager
import work.nekow.particledrawing.core.client.LocalParticleSession

/** 本地绘制入口，始终只在本客户端执行。请在客户端主线程传入当前关卡。 */
object ClientParticles {
    @JvmStatic
    fun of(level: Level): ParticleManager = ParticleManager.local(LocalParticleSession.of(level))

    /** 同一客户端关卡和命名空间复用预算，不与服务端同名预算合并。 */
    @JvmStatic
    fun of(level: Level, namespace: String, budget: ParticleBudget): ParticleManager =
        ParticleManager.local(LocalParticleSession.of(level), namespace, budget)

    /**
     * 在客户端主线程登记本机 PNG。返回传给 texture(...) 的私有名字，解码失败返回 null。
     * 同名首次登记生效，切换服务器及重载贴图后仍可使用。不会登记到服务端贴图表。
     */
    @JvmStatic
    fun registerTexture(name: String, pngBytes: ByteArray): String? =
        ClientTextureSyncManager.registerPrivate(name, pngBytes)
}

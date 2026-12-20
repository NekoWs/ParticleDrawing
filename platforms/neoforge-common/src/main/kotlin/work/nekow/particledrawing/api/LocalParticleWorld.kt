package work.nekow.particledrawing.api

import net.minecraft.client.Minecraft
import net.minecraft.world.level.Level
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.translation

/** 客户端 API 只操作当前关卡，不能在集成服务端线程访问渲染状态。 */
internal object LocalParticleWorld {
    fun requireCurrent(level: Level) {
        val client = Minecraft.getInstance()
        checkLocalized(client.isSameThread) { translation("error.manager.client_thread") }
        checkLocalized(client.level === level) { translation("error.manager.client_level") }
    }
}

package work.nekow.particledrawing.api

import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.client.ClientParticleKeyframes

/** 直接从客户端资源包读取并播放预烘焙关键帧。 */
object ClientKeyframes {
    @JvmStatic
    @JvmOverloads
    fun play(name: String, pos: Vec3, yaw: Float = 0f): Boolean = play(parseKeyframeAsset(name), pos, yaw)

    /** 返回 true 表示已提交异步读取请求；资源读取失败时结束播放状态。 */
    @JvmStatic
    @JvmOverloads
    fun play(asset: Identifier, pos: Vec3, yaw: Float = 0f): Boolean {
        validateKeyframeAsset(asset)
        val level = Minecraft.getInstance().level ?: return false
        LocalParticleWorld.requireCurrent(level)
        return ClientParticleKeyframes.playLocal(asset, pos, yaw)
    }

    @JvmStatic
    fun stop() {
        val level = Minecraft.getInstance().level ?: return
        LocalParticleWorld.requireCurrent(level)
        ClientParticleKeyframes.stopLocal()
    }

    /** 包含等待资源读取和实际播放两个阶段。 */
    @JvmStatic
    fun isActive(): Boolean = ClientParticleKeyframes.isLocalActive()
}

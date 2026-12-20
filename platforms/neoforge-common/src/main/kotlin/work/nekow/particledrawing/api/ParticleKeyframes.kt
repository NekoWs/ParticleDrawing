package work.nekow.particledrawing.api

import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.network.ParticleKeyframesPayload
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.platform.LoaderPlatform

/** 从收件玩家的资源包播放预烘焙关键帧。返回收到播放或停止指令的玩家数量。 */
object ParticleKeyframes {
    @JvmStatic
    @JvmOverloads
    fun play(players: Collection<ServerPlayer>, name: String, pos: Vec3, yaw: Float = 0f): Int {
        val asset = parseKeyframeAsset(name)
        return play(players, asset, pos, yaw)
    }

    @JvmStatic
    @JvmOverloads
    fun play(players: Collection<ServerPlayer>, asset: Identifier, pos: Vec3, yaw: Float = 0f): Int {
        validateKeyframeAsset(asset)
        val payload = ParticleKeyframesPayload(asset, pos.x, pos.y, pos.z, yaw)
        for (player in players) LoaderPlatform.sendToPlayer(player, payload)
        return players.size
    }

    @JvmStatic
    fun stop(players: Collection<ServerPlayer>): Int {
        val payload = ParticleKeyframesPayload(null)
        for (player in players) LoaderPlatform.sendToPlayer(player, payload)
        return players.size
    }
}

internal fun parseKeyframeAsset(name: String): Identifier {
    val asset = Identifier.tryParse(name)
    requireLocalized(asset != null && name.length <= 240) {
        translation("error.resource.invalid", "particle_keyframes", name)
    }
    return asset
}

internal fun validateKeyframeAsset(asset: Identifier) {
    requireLocalized(asset.toString().length <= 256 && asset.path.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
        translation("error.resource.invalid", "particle_keyframes", asset)
    }
}

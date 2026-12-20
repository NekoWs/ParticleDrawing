package work.nekow.particledrawing.api

import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.network.CameraPosePayload
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.platform.LoaderPlatform
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/** 服务端主线程控制指定玩家的自由镜头。角度与视野使用度。 */
object ParticleCameras {
    @JvmStatic
    @JvmOverloads
    fun set(player: ServerPlayer, pos: Vec3, yaw: Float, pitch: Float, fov: Float = 70f, smooth: Float = 12f) {
        validateCameraPose(pos, yaw, pitch, fov, smooth)
        LoaderPlatform.sendToPlayer(player, CameraPosePayload(true, pos.x, pos.y, pos.z, yaw, pitch, fov, smooth))
    }

    @JvmStatic
    @JvmOverloads
    fun lookAt(player: ServerPlayer, pos: Vec3, target: Vec3, fov: Float = 70f, smooth: Float = 12f) {
        val (yaw, pitch) = cameraLookAngles(pos, target)
        set(player, pos, yaw, pitch, fov, smooth)
    }

    @JvmStatic
    fun stop(player: ServerPlayer) {
        LoaderPlatform.sendToPlayer(player, CameraPosePayload.stop())
    }
}

internal fun validateCameraPose(pos: Vec3, yaw: Float, pitch: Float, fov: Float, smooth: Float) {
    require(pos.x.isFinite() && pos.y.isFinite() && pos.z.isFinite()) { "Camera position must be finite" }
    require(yaw in -180f..180f && pitch in -90f..90f) { "Camera rotation is out of range" }
    require(fov in 1f..179f && smooth in 0f..60f) { "Camera FOV or smoothing is out of range" }
}

internal fun cameraLookAngles(pos: Vec3, target: Vec3): Pair<Float, Float> {
    val direction = target.subtract(pos)
    val length = sqrt(direction.lengthSqr())
    requireLocalized(length.isFinite() && length >= 1.0E-4) { translation("error.free_camera.direction") }
    val yaw = Math.toDegrees(atan2(-direction.x, direction.z)).toFloat()
    val pitch = Math.toDegrees(-asin((direction.y / length).coerceIn(-1.0, 1.0))).toFloat()
    return yaw to pitch
}

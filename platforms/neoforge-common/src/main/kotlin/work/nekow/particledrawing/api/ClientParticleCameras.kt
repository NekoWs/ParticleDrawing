package work.nekow.particledrawing.api

import net.minecraft.client.Minecraft
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.client.CameraController
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.platform.PlatformCompat

/** 仅在当前客户端控制自由镜头，无需服务器安装 ParticleDrawing。 */
object ClientParticleCameras {
    @JvmStatic
    @JvmOverloads
    fun set(pos: Vec3, yaw: Float, pitch: Float, fov: Float = 70f, smooth: Float = 12f) {
        LocalParticleWorld.requireCurrent(checkNotNull(Minecraft.getInstance().level))
        checkLocalized(PlatformCompat.supportsCameraOverride) { translation("error.camera.unsupported") }
        validateCameraPose(pos, yaw, pitch, fov, smooth)
        CameraController.setLocalFreeCamera(pos.x, pos.y, pos.z, yaw, pitch, fov, smooth.toDouble())
    }

    @JvmStatic
    @JvmOverloads
    fun lookAt(pos: Vec3, target: Vec3, fov: Float = 70f, smooth: Float = 12f) {
        val (yaw, pitch) = cameraLookAngles(pos, target)
        set(pos, yaw, pitch, fov, smooth)
    }

    @JvmStatic
    fun stop() {
        val level = Minecraft.getInstance().level ?: return
        LocalParticleWorld.requireCurrent(level)
        CameraController.clearLocalFreeCamera()
    }

    @JvmStatic
    fun isActive(): Boolean = CameraController.isLocalFreeCameraActive()
}

package work.nekow.particledrawing.lighting

import com.mojang.blaze3d.vertex.PoseStack
import org.joml.Matrix4f

internal fun Matrix4f.particlePose() = PoseStack().apply { mulPose(this@particlePose) }.last()

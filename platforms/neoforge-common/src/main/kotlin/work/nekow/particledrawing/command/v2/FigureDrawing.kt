package work.nekow.particledrawing.command.v2

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.api.ParticleManager
import work.nekow.particledrawing.command.ParticleCommandOptions
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.translation
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal object FigureDrawing {
    data class Plan(
        val shape: String,
        val options: ParticleCommandOptions,
        val lifetime: Int,
        val start: Vec3,
        val end: Vec3?,
        val numbers: Map<String, Double>,
    )

    fun textRight(facing: String, center: Vec3, source: Vec3, yaw: Float): Vec3 =
        when (facing) {
            "south" -> Vec3(1.0, 0.0, 0.0)
            "north" -> Vec3(-1.0, 0.0, 0.0)
            "east" -> Vec3(0.0, 0.0, -1.0)
            "west" -> Vec3(0.0, 0.0, 1.0)
            "source" -> {
                val dx = source.x - center.x
                val dz = source.z - center.z
                val distance = hypot(dx, dz)
                if (distance > 1e-7) Vec3(dz / distance, 0.0, -dx / distance)
                else {
                    val radians = Math.toRadians(yaw.toDouble())
                    Vec3(-cos(radians), 0.0, -sin(radians))
                }
            }
            else -> error("Unknown text facing: $facing")
        }

    internal fun render(plan: Plan, m: ParticleManager, group: ParticleGroup) {
        // 错峰和边间隔由 DrawCommands 统一排程。
        val o = plan.options
        when (plan.shape) {
            "dot" -> Draw.dot(m, plan.start, o.color, o.scale, group, o.visual, o.lifeCurve, plan.lifetime)
            "line" -> Draw.line(
                m, plan.start, checkNotNull(plan.end),
                plan.numbers.getValue("count").toInt(), o.color, o.scale, 0, group, o.visual, o.taper, o.lifeCurve, plan.lifetime,
            )
            "beam" -> Draw.polyline(
                m, listOf(plan.start, checkNotNull(plan.end)),
                o.thickness, o.taper, o.visual, o.color, 0,
                group, o.lifeCurve, plan.lifetime,
            )
            "helix" -> Draw.helix(
                m, plan.start, plan.numbers.getValue("radius"), plan.numbers.getValue("height"),
                plan.numbers.getValue("turns"), plan.numbers.getValue("count").toInt(),
                o.color, o.scale, 0, group, o.visual, o.taper, o.lifeCurve, plan.lifetime,
            )
            "sin" -> Draw.sineWave(
                m, plan.start, plan.numbers.getValue("width"), plan.numbers.getValue("height"),
                plan.numbers.getValue("cycles"), plan.numbers.getValue("count").toInt(),
                o.axis, o.color, o.scale, 0, group, o.visual, o.lifeCurve, plan.lifetime,
            )
            "circle" -> Draw.circle(
                m, plan.start, plan.numbers.getValue("radius"),
                plan.numbers.getValue("count").toInt(), o.axis, o.color, o.scale, 0, group, o.visual, o.lifeCurve, plan.lifetime,
            )
            "disc" -> Draw.disc(
                m, plan.start, plan.numbers.getValue("radius"),
                plan.numbers.getValue("perimeter").toInt(), plan.numbers.getValue("layers").toInt(), o.axis,
                o.color, o.scale, 0, group, o.visual, o.lifeCurve, plan.lifetime,
            )
            "triangle" -> Draw.triangle(
                m, plan.start, plan.numbers.getValue("radius"),
                plan.numbers.getValue("segments").toInt(), 0.0, o.axis, o.color, o.scale, 0, group, o.visual, o.lifeCurve, plan.lifetime,
            )
            "hexagram" -> Draw.hexagram(
                m, plan.start, plan.numbers.getValue("radius"),
                plan.numbers.getValue("segments").toInt(), o.axis, o.color, o.color, o.scale, 0, group, o.visual, o.lifeCurve, plan.lifetime,
            )
            "rect" -> Draw.rect(
                m, plan.start, plan.numbers.getValue("width"), plan.numbers.getValue("height"),
                plan.numbers.getValue("density").toInt(), o.hollow, o.axis, o.color, o.scale, 0, group, o.visual, o.lifeCurve, plan.lifetime,
            )
            "sphere" -> Draw.sphere(
                m, plan.start, plan.numbers.getValue("radius"),
                plan.numbers.getValue("count").toInt(), o.color, o.scale, 0, group, o.visual, o.lifeCurve, plan.lifetime,
            )
            "cuboid" -> Draw.cuboid(
                m, plan.start, plan.numbers.getValue("width"), plan.numbers.getValue("height"),
                plan.numbers.getValue("depth"), plan.numbers.getValue("density").toInt(), o.hollow,
                o.color, o.scale, 0, group, o.visual, o.lifeCurve, plan.lifetime,
            )
            else -> throw LocalizedArgumentException(translation("error.command.v2.expected", "shape", plan.shape))
        }
    }
}

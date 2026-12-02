package work.nekow.particledrawing.core.client

import com.mojang.logging.LogUtils
import java.util.function.IntPredicate

/** 把粒子画进镜头采样的场景颜色，让光影自己的鱼眼、晃动和画幅裁剪同时作用于两者。 */
object IrisFinalParticles {
    private var draw: IntPredicate? = null
    private var drawn = false
    private val diagnostics = System.getenv("PD_CAPTURE_DIAGNOSTICS") == "1"
    private var lastStatus = ""

    private fun status(message: String) {
        if (diagnostics && lastStatus != message) {
            lastStatus = message
            LogUtils.getLogger().info("[PD-compat] Iris final particles {}", message)
        }
    }
    @JvmStatic fun enabled() = IrisParticlePrograms.finalColor >= 0
    @JvmStatic fun arm(callback: IntPredicate?) {
        draw = callback
        drawn = false
    }
    @JvmStatic fun drawn() = drawn

    private val channels = Regex("""\bcolor\.([rgb])\s*=\s*texture(?:2D)?\s*\(\s*colortex(\d+)\s*,\s*(\w+)\s*\)\s*\.\1\s*;""")

    internal fun lensColor(source: String): Int {
        if (!source.contains("fisheyeUV")) return -1
        val samples = channels.findAll(source).toList()
        if (samples.size != 3 || samples.map { it.groupValues[1] }.toSet().size != 3) return -1
        val green = samples.single { it.groupValues[1] == "g" }.groupValues[3]
        if (!green.equals("fisheyeUV", true) && !green.equals("sampleFisheyeUV", true)) return -1
        return samples.map { it.groupValues[2] }.distinct().singleOrNull()?.toIntOrNull()?.takeIf { it in 0..15 } ?: -1
    }

    private class Targets {
        private val renderer = Class.forName("net.irisshaders.iris.pipeline.FinalPassRenderer")
        private val targets = renderer.getDeclaredField("renderTargets").also { it.isAccessible = true }
        private val pass = renderer.getDeclaredField("finalPass").also { it.isAccessible = true }
        private val flipped = pass.type.getDeclaredField("stageReadsFromAlt").also { it.isAccessible = true }
        private val get = targets.type.getMethod("get", Int::class.javaPrimitiveType)
        private val main = get.returnType.getMethod("getMainTexture")
        private val alt = get.returnType.getMethod("getAltTexture")

        fun color(renderer: Any, slot: Int): Int {
            val finalPass = pass.get(renderer) ?: return 0
            val target = get.invoke(targets.get(renderer), slot) ?: return 0
            val read = if ((flipped.get(finalPass) as Set<*>).contains(slot)) alt else main
            return read.invoke(target) as Int
        }
    }

    private val targets by lazy {
        try {
            Targets()
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    @JvmStatic fun beforeFinal(renderer: Any) {
        val slot = IrisParticlePrograms.finalColor
        if (slot < 0 || drawn) return
        val callback = draw ?: run { status("no active view"); return }
        draw = null
        val texture = try {
            targets?.color(renderer, slot) ?: 0
        } catch (e: ReflectiveOperationException) {
            LogUtils.getLogger().debug("Cannot read Iris final color", e)
            0
        }
        if (texture > 0) {
            drawn = callback.test(texture)
            status(if (drawn) "submitted" else "no submission")
        } else {
            status("unresolved color attachment")
        }
    }
}

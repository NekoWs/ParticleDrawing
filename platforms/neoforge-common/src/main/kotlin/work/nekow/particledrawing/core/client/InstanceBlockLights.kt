package work.nekow.particledrawing.core.client

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import work.nekow.particledrawing.lighting.DynamicLightManager

/** Cache repeated vanilla block-light queries within a single instance pack. */
internal class InstanceBlockLights {
    private val stamps = IntArray(1024)
    private val xs = IntArray(stamps.size)
    private val ys = IntArray(stamps.size)
    private val zs = IntArray(stamps.size)
    private val values = IntArray(stamps.size)
    private var stamp = 0
    private var level: ClientLevel? = null
    var enabled = false
        private set
    var version = 0
        private set

    fun begin() {
        level = Minecraft.getInstance().level
        version = DynamicLightManager.version()
        enabled = level != null && !DynamicLightManager.hasActiveLights()
        if (!enabled) return
        if (++stamp == 0) {
            stamps.fill(0)
            stamp = 1
        }
    }

    fun get(level: ClientLevel, x: Int, y: Int, z: Int): Int {
        if (level !== this.level) return -1
        val i = index(x, y, z)
        if (stamps[i] == stamp && xs[i] == x && ys[i] == y && zs[i] == z) return values[i]
        return -1
    }

    fun put(level: ClientLevel, x: Int, y: Int, z: Int, light: Int) {
        if (level !== this.level) return
        val i = index(x, y, z)
        stamps[i] = stamp
        xs[i] = x
        ys[i] = y
        zs[i] = z
        values[i] = light
    }

    fun end() {
        level = null
        enabled = false
    }

    private fun index(x: Int, y: Int, z: Int): Int {
        val mix = (x * 73856093) xor (y * 19349663) xor (z * 83492791)
        return (mix xor (mix ushr 16)) and (stamps.size - 1)
    }
}
